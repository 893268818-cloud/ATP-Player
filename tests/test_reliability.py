"""片库忙、片源慢、程序出错时的行为。"""
import asyncio
import logging
import os
from pathlib import Path
import socket
import sqlite3
import subprocess
import sys
import tempfile
import threading
import time
import unittest
from unittest.mock import MagicMock, patch

from fastapi import HTTPException
import httpx
from PySide6.QtCore import QCoreApplication, QProcess

import app_log
import atp_config
from app_log import without_queries
from atp_config import ROOT
from downloads import DownloadJob
from progress_reports import ProgressReports
from server.db import Database
from server.indexer import Indexer
from server.relay import Relay
import stream_prober


class IndexerFailureTest(unittest.TestCase):
    def setUp(self):
        self.folder = tempfile.TemporaryDirectory(ignore_cleanup_errors=True)
        self.addCleanup(self.folder.cleanup)
        root = Path(self.folder.name)
        self.playlist = root / "list.m3u"
        self.playlist.write_text(
            "#EXTM3U\n#EXTINF:-1,谷雨 第1集\nhttp://example.invalid/1.mp4\n"
            "#EXTINF:-1,谷雨 第2集\nhttp://example.invalid/2.mp4\n"
            "#EXTINF:-1,谷雨 (2020)\nhttp://example.invalid/3.mp4\n", encoding="utf-8")
        self.db = Database(root / "library.sqlite3")
        with self.db.connect() as db:
            self.source = db.execute("INSERT INTO source (kind, path, name) VALUES ('playlist', ?, 'x')",
                                     (str(self.playlist),)).lastrowid
        self.indexer = Indexer(self.db)
        self.addCleanup(self.indexer.pool.shutdown)

    def status(self):
        with self.db.connect() as db:
            return tuple(db.execute("SELECT status, message FROM source WHERE id=?", (self.source,)).fetchone())

    def wait_idle(self):
        deadline = time.monotonic() + 5
        while self.indexer.running and time.monotonic() < deadline:
            time.sleep(0.01)
        self.assertFalse(self.indexer.running)

    def test_unexpected_error_is_shown_and_can_be_retried(self):
        with patch.object(self.indexer, "_merge", side_effect=RuntimeError("boom")), \
                self.assertLogs("hls.indexer", "ERROR"):
            self.indexer.schedule(self.source)
            self.wait_idle()
        self.assertEqual(self.status()[0], "error")
        self.indexer.schedule(self.source)
        self.wait_idle()
        self.assertEqual(self.status(), ("ready", ""))

    def test_failed_schedule_does_not_block_later_scans(self):
        with patch.object(self.indexer, "_set_status", side_effect=sqlite3.OperationalError("database is locked")):
            with self.assertRaises(sqlite3.OperationalError):
                self.indexer.schedule(self.source)
        self.assertFalse(self.indexer.running)

    def test_rescan_keeps_the_same_titles(self):
        def titles():
            with self.db.connect() as db:
                return [tuple(row) for row in db.execute("SELECT id, slug, year FROM title ORDER BY id")]
        self.indexer.scan(self.source)
        first = titles()
        self.indexer.scan(self.source)
        self.assertTrue(first)
        self.assertEqual(titles(), first)

    def test_large_library_does_not_hold_the_write_lock_for_long(self):
        self.playlist.write_text("#EXTM3U\n" + "".join(
            f"#EXTINF:-1,影片名称{i} ({1980 + i % 40})\nhttp://example.invalid/{i}.mp4\n" for i in range(4000)),
            encoding="utf-8")
        self.indexer.scan(self.source)
        held = []
        merge = self.indexer._merge

        def timed(*args):
            started = time.monotonic()
            merge(*args)
            held.append(time.monotonic() - started)
        with patch.object(self.indexer, "_merge", timed):
            self.indexer.scan(self.source)
        self.assertLess(held[0], 1.5)


class ProgressReportsTest(unittest.TestCase):
    def test_slow_report_does_not_block_and_only_latest_is_sent(self):
        reports, sent, release = ProgressReports(), [], threading.Event()
        started = time.monotonic()
        reports.put("busy", lambda: (release.wait(5), sent.append("busy")))
        time.sleep(0.05)
        for seconds in range(5):
            reports.put("episode", lambda value=seconds: sent.append(value))
        self.assertLess(time.monotonic() - started, 1)
        self.assertFalse(reports.flush(0.05))
        release.set()
        reports.close(5)
        self.assertEqual(sent, ["busy", 4])

    def test_failed_report_does_not_stop_later_ones(self):
        reports, sent = ProgressReports(), []
        with self.assertLogs("hls.reports", "ERROR"):
            reports.put("a", lambda: 1 / 0)
            reports.put("b", lambda: sent.append("b"))
            self.assertTrue(reports.flush(5))
        self.assertEqual(sent, ["b"])
        reports.close(1)


class SlowSourceTest(unittest.TestCase):
    def test_drip_feed_is_given_up_on_time(self):
        server = socket.create_server(("127.0.0.1", 0))
        self.addCleanup(server.close)
        stop = threading.Event()
        self.addCleanup(stop.set)

        def drip(client):
            with client:
                try:
                    client.recv(4096)
                    client.sendall(b"HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\n\r\n#EXTM3U\n")
                    while not stop.wait(0.05):
                        client.sendall(b"#")
                except OSError:
                    pass

        def accept():
            while not stop.is_set():
                try:
                    client, _ = server.accept()
                except OSError:
                    return
                threading.Thread(target=drip, args=(client,), daemon=True).start()

        threading.Thread(target=accept, daemon=True).start()
        started = time.monotonic()
        result = stream_prober.probe_stream(
            f"http://127.0.0.1:{server.getsockname()[1]}/a.m3u8", deadline=started + 1)
        self.assertFalse(result.playable)
        self.assertLess(time.monotonic() - started, 3)


class CrashLogTest(unittest.TestCase):
    def test_uncaught_errors_are_logged_and_large_log_is_kept_once(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "app.log"
            path.write_bytes(b"x" * (app_log.LOG_LIMIT + 1))
            hooks = sys.excepthook, threading.excepthook
            root = logging.getLogger()
            handlers, level = root.handlers[:], root.level
            root.handlers[:] = []
            try:
                app_log.setup_logging(Path(folder))
                try:
                    raise RuntimeError("界面回调出错")
                except RuntimeError:
                    sys.excepthook(*sys.exc_info())
                thread = threading.Thread(target=lambda: 1 / 0)
                thread.start()
                thread.join()
            finally:
                for handler in root.handlers:
                    handler.close()
                root.handlers[:] = handlers
                root.setLevel(level)
                sys.excepthook, threading.excepthook = hooks
            text = path.read_text(encoding="utf-8")
            self.assertIn("界面回调出错", text)
            self.assertIn("ZeroDivisionError", text)
            self.assertTrue(os.path.getsize(path.with_name("app.log.old")) > app_log.LOG_LIMIT)


@unittest.skipUnless(sys.platform == "win32", "只有 Windows 默认存在程序旁边")
class StorageLocationTests(unittest.TestCase):
    def setUp(self):
        scratch = tempfile.TemporaryDirectory()
        self.addCleanup(scratch.cleanup)
        self.program = Path(scratch.name).resolve() / "程序"
        self.program.mkdir()
        self.local = Path(scratch.name) / "local"
        environment = {name: value for name, value in os.environ.items() if name != "ATP_DATA_DIR"}
        for patcher in (
            patch.dict(os.environ, {**environment, "LOCALAPPDATA": str(self.local)}, clear=True),
            patch.object(sys, "frozen", True, create=True),
            patch.object(sys, "executable", str(self.program / "ATP.exe")),
        ):
            patcher.start()
            self.addCleanup(patcher.stop)

    def test_new_copy_keeps_everything_beside_the_program(self):
        self.assertEqual(atp_config.data_directory(), self.program / "data")
        self.assertEqual(atp_config.download_directory(), self.program / "下载")
        self.assertEqual(list(self.program.iterdir()), [])

    def test_old_records_stay_in_use(self):
        old = self.local / "ATP"
        old.mkdir(parents=True)
        (old / "progress.sqlite3").touch()
        self.assertEqual(atp_config.data_directory(), old)
        (self.program / "data").mkdir()
        self.assertEqual(atp_config.data_directory(), self.program / "data")

    def test_read_only_program_folder_falls_back(self):
        with patch.object(Path, "touch", side_effect=PermissionError):
            self.assertEqual(atp_config.data_directory(), self.local / "ATP")
            self.assertEqual(atp_config.download_directory(), Path.home() / "Downloads" / "ATP")

    def test_running_from_source_uses_the_repository(self):
        with patch.object(sys, "frozen", False):
            self.assertEqual(atp_config.data_directory(), ROOT / "data")
            self.assertEqual(atp_config.download_directory(), ROOT / "下载")


class DesktopLogicTests(unittest.TestCase):
    """导入 desktop 会建数据目录、装日志，所以放到单独的进程里，数据目录用临时的。"""

    SETUP = """
import inspect
from types import SimpleNamespace
from unittest.mock import MagicMock
import desktop, stream_prober

class Window:
    pass
for name, item in vars(desktop.DesktopWindow).items():
    if inspect.isfunction(item) and name != "__init__":
        setattr(Window, name, item)
"""

    def check(self, code: str):
        with tempfile.TemporaryDirectory() as directory:
            result = subprocess.run(
                [sys.executable, "-B", "-c", self.SETUP + code], cwd=ROOT, capture_output=True, text=True,
                encoding="utf-8", errors="replace", timeout=60, env={**os.environ, "ATP_DATA_DIR": directory})
        self.assertEqual(result.returncode, 0, result.stderr[-2000:])

    def test_volume_keys(self):
        self.check("""
for volume, muted, delta, expected in (
    (50, False, 5, (55, False)), (50, False, -5, (45, False)), (98, False, 5, (100, False)),
    (3, False, -5, (0, True)), (0, True, 5, (5, False)), (40, True, 5, (45, False)), (40, True, -5, (35, False)),
):
    window = Window()
    window.volume, window.muted = volume, muted
    window.settings, window.player = MagicMock(), MagicMock()
    window._sync_volume_ui = MagicMock()
    window._reveal_fullscreen_chrome = MagicMock()
    window._step_volume(delta)
    assert (window.volume, window.muted) == expected, (volume, muted, delta, window.volume, window.muted)
    assert [call.args for call in window.settings.setValue.call_args_list] == [
        ("player/volume", expected[0]), ("player/muted", expected[1])]
    window.player.set_volume.assert_called_once_with(expected[0])
    window.player.set_mute.assert_called_once_with(expected[1])
    window._sync_volume_ui.assert_called_once_with()
    window._reveal_fullscreen_chrome.assert_called_once_with()
""")

    def test_probe_finishes_once_and_keeps_the_right_reason(self):
        self.check("""
def start(pages=(), streams=0):
    window = Window()
    window.probe_generation, window.probe_inflight_streams = 7, streams
    window.online_probes = {page: (SimpleNamespace(id=str(index), name=str(index)), 0) for index, page in enumerate(pages)}
    window.line_probe_history, window.line_health, window.probe_results = {}, {}, {}
    window.online_tried_lines, window.online_probe_failure = set(), None
    window._commit_best_probe, window._online_failed = MagicMock(), MagicMock()
    return window

line = SimpleNamespace(id="stream", name="stream")
def broken(reason):
    return stream_prober.failed_probe("https://example.com/a.m3u8", reason)

# 解析失败：能换线的原因会顶替不能换线的，之后不再变
one, two, three = MagicMock(), MagicMock(), MagicMock()
window = start((one, two, three))
window._probe_failed(one, "first", False)
window._probe_failed(two, "second", True)
window._online_failed.assert_not_called()
window._probe_failed(three, "third", True)
window._online_failed.assert_called_once_with("second", True)
window._commit_best_probe.assert_not_called()

# 流失败：只记第一个原因，不顶替
window = start((one,), streams=1)
window._probe_failed(one, "page", False)
window._online_failed.assert_not_called()
window._on_stream_probed(7, line, 0, broken("stream"))
window._online_failed.assert_called_once_with("page", False)

# 还有页面没解析完就不收尾；过期的结果不理会
window = start((one,), streams=1)
window._on_stream_probed(6, line, 0, broken("old"))
assert window.probe_inflight_streams == 1 and window.online_probe_failure is None
window._on_stream_probed(7, line, 0, broken(""))
window._online_failed.assert_not_called()
window._probe_failed(one, "page", True)
window._online_failed.assert_called_once_with("该线路流媒体不可用。", True)

# 有能用的线路就提交它
for by_page in (True, False):
    window = start((one,)) if by_page else start(streams=1)
    window.probe_results = {"good": object()}
    if by_page:
        window._probe_failed(one, "page", True)
    else:
        window._on_stream_probed(7, line, 0, broken("stream"))
    window._commit_best_probe.assert_called_once_with()
    window._online_failed.assert_not_called()
""")

    def test_interrupted_stream_is_not_marked_as_watched(self):
        self.check("""
for url, position, target, early in (
    ("https://x.test/a.m3u8", 1200, None, True), ("https://x.test/a.m3u8", 2600, None, False),
    ("https://x.test/a.m3u8", 1200, 2699, False), ("https://x.test/a.m3u8", 2600, 1200, True),
    ("D:/a.mkv", 1200, None, False),
):
    window = Window()
    window.buffer_switch_timer, window.next_timer, window.placeholder = MagicMock(), MagicMock(), MagicMock()
    window.playable, window.loading, window.url = True, False, url
    window.position, window.seek_target, window.duration = position, target, 2700
    assert window._ended_early() == early, (url, position, target)
    if early:
        window._failed, window._write_position, window._report_online = MagicMock(), MagicMock(), MagicMock()
        window._ended()
        assert window._failed.call_args.kwargs == {"can_switch": True}
        window._write_position.assert_not_called()
        window._report_online.assert_not_called()
        window.next_timer.start.assert_not_called()
""")

    def test_repeated_nudges_add_up(self):
        self.check("""
window = Window()
window.playable = window.seekable = True
window.position, window.duration, window.seek_target = 100, 1000, None
window.seek_timer, window.player, window._reveal_fullscreen_chrome = MagicMock(), MagicMock(), MagicMock()
for step in (10, 10, 10, -10):
    window._nudge(step)
assert [call.args[0] for call in window.player.seek.call_args_list] == [110, 120, 130, 120]
""")

    def test_closing_asks_only_while_downloading(self):
        self.check("""
from PySide6.QtCore import QTimer
from PySide6.QtWidgets import QApplication, QMessageBox
app = QApplication([])
asked = []
def answer(text):
    box = app.activeModalWidget()
    assert isinstance(box, QMessageBox) and box.defaultButton().text() == "继续下载"
    asked.append(text)
    box.reject() if text == "Esc" else next(b for b in box.buttons() if b.text() == text).click()

def close(window, text=None):
    if text:
        QTimer.singleShot(50, lambda: answer(text))
    return window.close()

for working, session_ending, text, closes in (
    (None, False, None, True), (False, False, None, True), (True, True, None, True),
    (True, False, "继续下载", False), (True, False, "Esc", False), (True, False, "仍要退出", True),
):
    window = desktop.DesktopWindow(MagicMock())
    window.session_ending = session_ending
    window.next_timer.start(60_000)
    job = SimpleNamespace(working=working, cancel=MagicMock(), waitForFinished=MagicMock())
    if working is not None:
        window.downloads = SimpleNamespace(jobs=[job], shutdown=MagicMock())
    before = len(asked)
    assert close(window, text) == closes, (working, session_ending, text)
    assert len(asked) - before == (text is not None)
    assert window.next_timer.isActive() != closes  # 选不退出时什么都不能动
    if working is not None:
        assert window.downloads.shutdown.called == closes
    if not closes:
        window.downloads = None
        window.close()
""")

    def test_damaged_resume_file_is_kept_and_replaced(self):
        self.check("""
import sqlite3
desktop.QMessageBox = MagicMock()
desktop.DATABASE.write_bytes(b"garbage" * 900)
journal = desktop.Path(f"{desktop.DATABASE}-journal")
journal.write_bytes(b"old")
desktop.open_resume_store().save("a", 5)
assert desktop.open_resume_store().position("a") == 5
kept = list(desktop.DATABASE.parent.glob("progress-damaged-*.sqlite3"))
assert len(kept) == 1 and kept[0].read_bytes() == b"garbage" * 900
assert not journal.exists()
desktop.QMessageBox.warning.assert_called_once()

# 被别的程序锁住不算损坏，不能动文件
desktop.ResumeStore = MagicMock(side_effect=sqlite3.OperationalError("database is locked"))
try:
    desktop.open_resume_store()
except sqlite3.OperationalError:
    pass
else:
    raise AssertionError
assert desktop.DATABASE.exists() and len(list(desktop.DATABASE.parent.glob("progress-damaged-*.sqlite3"))) == 1
""")


class DownloadDeliveryTests(unittest.TestCase):
    """磁力下载有多个文件时，要么整套交付，要么什么都不留下。"""

    def setUp(self):
        scratch = tempfile.TemporaryDirectory()
        self.addCleanup(scratch.cleanup)
        self.folder = Path(scratch.name)
        self.app = QCoreApplication.instance() or QCoreApplication([])
        self.job = DownloadJob("magnet:?xt=urn:btih:" + "a" * 40, "合集", self.folder, MagicMock(), MagicMock(),
                               MagicMock(), None)
        self.job.panel = MagicMock()
        self.job.temporary = tempfile.TemporaryDirectory(prefix=".atp-", dir=self.folder)
        self.job.work = Path(self.job.temporary.name)
        for name in ("a.mkv", "b.mkv"):
            (self.job.work / name).write_bytes(b"video")

    def finish(self):
        self.job._finished(0, QProcess.ExitStatus.NormalExit)

    def test_all_files_are_delivered_without_overwriting(self):
        (self.folder / "合集").mkdir()
        self.finish()
        self.assertEqual(self.job.result, self.folder / "合集 (2)")
        self.assertEqual(sorted(p.name for p in self.job.result.iterdir()), ["a.mkv", "b.mkv"])

    def test_failed_delivery_can_be_retried_and_leaves_nothing_behind(self):
        real = Path.rename

        def rename(path, target):
            if path.name == "b.mkv":
                raise PermissionError("in use")
            return real(path, target)

        with patch.object(Path, "rename", rename), self.assertLogs("hls.downloads", "WARNING"):
            self.finish()
        self.assertIsNone(self.job.result)
        self.assertEqual(list(self.folder.iterdir()), [])

    def test_full_disk_is_named_as_the_reason(self):
        for kind, code, output, full in (
            ("file", 9, "", True), ("hls", 1, "av_interleaved_write_frame(): No space left on device", True),
            ("file", 3, "", False), ("hls", 9, "", False),
        ):
            self.job.kind, self.job.output = kind, output
            self.job.status.reset_mock()
            with self.assertLogs("hls.downloads", "WARNING"):
                self.job._finished(code, QProcess.ExitStatus.NormalExit)
            self.assertEqual("磁盘空间不足" in self.job.status.setText.call_args.args[0], full, (kind, code))


@unittest.skipUnless(sys.platform == "win32", "Windows only")
class ChildJobTests(unittest.TestCase):
    def test_child_ends_when_the_parent_is_killed(self):
        code = ("import subprocess, sys, time; from child_jobs import bind_to_parent; "
                "p = subprocess.Popen([sys.executable, '-c', 'import time; time.sleep(60)']); "
                "print(p.pid, bind_to_parent(p.pid), flush=True); time.sleep(60)")
        parent = subprocess.Popen([sys.executable, "-c", code], cwd=ROOT, stdout=subprocess.PIPE, text=True)
        self.addCleanup(parent.stdout.close)
        pid, bound = parent.stdout.readline().split()
        self.assertEqual(bound, "True")
        import ctypes
        kernel = ctypes.WinDLL("kernel32")
        kernel.OpenProcess.restype = ctypes.c_void_p
        child = ctypes.c_void_p(kernel.OpenProcess(0x00100001, False, int(pid)))  # SYNCHRONIZE | TERMINATE
        parent.kill()
        parent.wait()
        ended = kernel.WaitForSingleObject(child, 5000) == 0
        if not ended:
            kernel.TerminateProcess(child, 1)
        kernel.CloseHandle(child)
        self.assertTrue(ended)


class RelayTests(unittest.TestCase):
    def test_broken_playlist_closes_the_source_connection(self):
        class Broken(httpx.AsyncByteStream):
            closed = False

            async def __aiter__(self):
                yield b"#EXTM3U\n"
                raise httpx.ReadError("reset")

            async def aclose(self):
                self.closed = True

        stream = Broken()

        async def check():
            with tempfile.TemporaryDirectory() as folder:
                relay = Relay(Path(folder))
                await relay.client.aclose()
                relay.client = httpx.AsyncClient(transport=httpx.MockTransport(
                    lambda request: httpx.Response(200, stream=stream)))
                try:
                    with self.assertRaises(HTTPException) as caught:
                        await relay.fetch("https://example.invalid/a.m3u8")
                    self.assertEqual(caught.exception.status_code, 502)
                finally:
                    await relay.client.aclose()

        asyncio.run(check())
        self.assertTrue(stream.closed)


class LogPrivacyTests(unittest.TestCase):
    def test_addresses_lose_their_signatures(self):
        text = without_queries("打开 https://me:pw@cdn.example/a.m3u8?token=secret 失败；magnet:?xt=urn:btih:abc")
        self.assertEqual(text, "打开 https://cdn.example/a.m3u8 失败；magnet:…")


if __name__ == "__main__":
    unittest.main()
