import subprocess
import tempfile
import threading
import time
from contextlib import contextmanager
from functools import partial
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

from PySide6.QtCore import QCoreApplication, QEvent, QEventLoop, QPoint, Qt, QTimer
from PySide6.QtTest import QTest
from app import ROOT, PlayerWindow
from atp_config import create_application
from resume_store import ResumeStore


class FixtureHandler(SimpleHTTPRequestHandler):
    def log_message(self, *_):
        pass


@contextmanager
def local_hls(directory):
    from atp_config import find_tool

    ffmpeg = find_tool("ffmpeg")
    if not ffmpeg:
        raise RuntimeError("本地 HLS 播放测试需要 FFmpeg。")
    command = [
        ffmpeg, "-nostdin", "-v", "error",
        "-f", "lavfi", "-i", "testsrc2=size=160x90:rate=12:duration=24",
        "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000:duration=24",
        "-c:v", "libx264", "-preset", "ultrafast", "-g", "12", "-c:a", "aac", "-f", "hls",
        "-hls_time", "4", "-hls_list_size", "0", "-hls_playlist_type", "vod",
        str(directory / "sample.m3u8"),
    ]
    subprocess.run(command, check=True, timeout=45)
    handler = partial(FixtureHandler, directory=str(directory))
    with ThreadingHTTPServer(("127.0.0.1", 0), handler) as server:
        thread = threading.Thread(target=server.serve_forever)
        thread.start()
        try:
            yield f"http://127.0.0.1:{server.server_port}/sample.m3u8"
        finally:
            server.shutdown()
            thread.join()


def wait_for(window, predicate, action, *, timeout=25):
    deadline = time.monotonic() + timeout
    while not predicate():
        if time.monotonic() >= deadline:
            raise RuntimeError(
                f"{action} timed out: {window.status.text()} "
                f"(position {window.position:.2f}, duration {window.duration:.2f})"
            )
        # QTest.qWait 会占住 Python 全局锁，拖慢同进程的本机服务；事件循环不会
        pause = QEventLoop()
        QTimer.singleShot(50, pause.quit)
        pause.exec()


@contextmanager
def player_window(database):
    window = PlayerWindow(ResumeStore(database))
    window.show()
    try:
        yield window
    finally:
        window.close()
        QCoreApplication.sendPostedEvents(None, QEvent.Type.DeferredDelete)


def check_mpv_properties(window, **expected):
    properties = {}

    def record(name, value):
        if name in expected:
            properties[name] = value

    window.player.property_changed.connect(record)
    try:
        for name in expected:
            window.player._send(["get_property", name], f"property:{name}")
        wait_for(window, lambda: properties == expected, f"mpv properties {expected}")
    finally:
        window.player.property_changed.disconnect(record)


def smoke(directory):
    database = directory / "test.sqlite3"
    with local_hls(directory) as address:
        with player_window(database) as window:
            window._play(address, "测试剧 · 第1集")
            wait_for(window, lambda: window.url == address and window.playable and window.progress.isEnabled()
                     and window.position > 0.25, "HLS playback")

            window.player.set_volume(23)
            check_mpv_properties(window, volume=23, mute=False, speed=1.0)
            window.player.set_mute(True)
            window.player.set_speed(1.75)
            check_mpv_properties(window, volume=23, mute=True, speed=1.75)

            slider = window.progress
            left = Qt.MouseButton.LeftButton
            center = slider.height() // 2
            QTest.mousePress(slider, left, pos=QPoint(8, center))
            halfway = QPoint(slider.width() // 2, center)
            QTest.mouseMove(slider, halfway)
            QTest.mouseRelease(slider, left, pos=halfway)
            wait_for(window, lambda: window.position > 10 and window.seek_target is None
                     and not window.seeking, "HLS slider seek")
            window.pause_button.click()
            wait_for(window, lambda: window.paused, "HLS pause")

        saved = ResumeStore(database).position(address)
        if not 10 <= saved < 18:
            raise RuntimeError(f"Unexpected saved position: {saved:.2f}")

        with player_window(database) as window:
            window._play(address)
            wait_for(window, lambda: window.playable and window.position_known
                     and abs(window.position - saved) < 2, "Resume the same address")
            resumed = window.position
        print(f"HLS playback, audio controls, speed, seek, pause and resume passed ({saved:.2f}s -> {resumed:.2f}s).")


def main():
    application = create_application()
    application.setQuitOnLastWindowClosed(False)
    data = ROOT / "data"
    data.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=data) as scratch:
        smoke(Path(scratch))


if __name__ == "__main__":
    main()
