"""播放进度在后台线程上报，片库忙时不会卡住播放界面。"""
from collections import OrderedDict
import logging
import threading
import time
from typing import Callable

log = logging.getLogger("hls.reports")


class ProgressReports:
    """同一集只留最新一条，按先后依次执行。"""

    def __init__(self):
        self._jobs: OrderedDict[object, Callable[[], None]] = OrderedDict()
        self._wake = threading.Condition()
        self._busy = False
        self._closed = False
        self._thread: threading.Thread | None = None

    def put(self, key: object, job: Callable[[], None]) -> None:
        with self._wake:
            if self._closed:
                return
            self._jobs.pop(key, None)
            self._jobs[key] = job
            if self._thread is None:
                self._thread = threading.Thread(target=self._run, name="progress-reports", daemon=True)
                self._thread.start()
            self._wake.notify_all()

    def flush(self, timeout: float) -> bool:
        """等已有的上报写完，最多等 timeout 秒。"""
        deadline = time.monotonic() + timeout
        with self._wake:
            while self._jobs or self._busy:
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    return False
                self._wake.wait(remaining)
        return True

    def close(self, timeout: float) -> None:
        if not self.flush(timeout):
            log.warning("退出时仍有播放进度没有写入片库")
        with self._wake:
            self._closed = True
            self._jobs.clear()
            self._wake.notify_all()

    def _run(self) -> None:
        while True:
            with self._wake:
                while not self._jobs and not self._closed:
                    self._wake.wait()
                if self._closed:
                    return
                _, job = self._jobs.popitem(last=False)
                self._busy = True
            try:
                job()
            except Exception:
                log.exception("播放进度上报失败")
            finally:
                with self._wake:
                    self._busy = False
                    self._wake.notify_all()
