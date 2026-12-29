"""程序日志：写入 app.log，超过上限时留一份 .old；未处理的异常也写进来。"""
import logging
import os
import re
from pathlib import Path
import sys
import threading

LOG_LIMIT = 2 * 1024 * 1024


def without_queries(text: str) -> str:
    """写日志前去掉网址参数，里面常带签名和令牌。"""
    text = re.sub(r"(?i)(https?://)[^\s/@\"']*@", r"\1", text)
    text = re.sub(r"(?i)(https?://[^\s?#\"']+)[?#][^\s\"']*", r"\1", text)
    return re.sub(r"(?i)magnet:\S+", "magnet:…", text)


def _trim(path: Path) -> None:
    try:
        if path.stat().st_size > LOG_LIMIT:
            os.replace(path, path.with_name(path.name + ".old"))
    except OSError:
        pass  # 还没有日志，或另一个实例正在使用


def _uncaught(kind, value, trace) -> None:
    if issubclass(kind, KeyboardInterrupt):
        sys.__excepthook__(kind, value, trace)
        return
    logging.getLogger("hls.crash").error("未处理的异常", exc_info=(kind, value, trace))
    if sys.stderr is not None:  # 开发时控制台照常显示
        sys.__excepthook__(kind, value, trace)


def _thread_uncaught(args) -> None:
    if args.exc_type is SystemExit:
        return
    logging.getLogger("hls.crash").error(
        "后台线程 %s 异常结束", args.thread.name if args.thread else "?",
        exc_info=(args.exc_type, args.exc_value, args.exc_traceback))
    if sys.stderr is not None:
        threading.__excepthook__(args)


def setup_logging(directory: Path) -> None:
    path = directory / "app.log"
    _trim(path)
    logging.basicConfig(
        filename=path, level=logging.INFO, encoding="utf-8",
        format="%(asctime)s %(levelname)s %(name)s %(message)s",
    )
    # 正式版没有控制台，不接管的话界面回调和线程里的错误不留任何痕迹
    sys.excepthook = _uncaught
    threading.excepthook = _thread_uncaught
