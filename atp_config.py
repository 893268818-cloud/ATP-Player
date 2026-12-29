import ctypes
import os
import sys
from pathlib import Path
from uuid import uuid4


APP_NAME = "ATP"  # 用于数据目录和任务栏标识，不能改
DISPLAY_NAME = "ATP Player"
ROOT = Path(__file__).resolve().parent
# Windows 单独编号；VERSION 固定给已停更的其他平台
VERSION = (ROOT / ("VERSION-windows" if sys.platform == "win32" else "VERSION")).read_text(encoding="ascii").strip()
ICON = ROOT / "server" / "static" / "atp.ico"


def program_directory() -> Path:
    """程序所在的文件夹；从源码运行时是仓库根目录。"""
    return Path(sys.executable).resolve().parent if getattr(sys, "frozen", False) else ROOT


def can_write(folder: Path) -> bool:
    probe = folder / f".{uuid4().hex}.tmp"
    try:
        probe.touch()
        probe.unlink()
    except OSError:
        return False
    return True


def download_directory() -> Path:
    """Windows 上默认下载到程序旁边；写不进去时和其他系统一样放在用户的下载文件夹。"""
    if sys.platform == "win32" and can_write(program_directory()):
        return program_directory() / "下载"
    return Path.home() / "Downloads" / "ATP"


def data_directory() -> Path:
    if override := os.environ.get("ATP_DATA_DIR"):
        return Path(override).expanduser()
    if sys.platform == "darwin":
        return Path.home() / "Library" / "Application Support" / APP_NAME
    if not getattr(sys, "frozen", False):
        return ROOT / "data"
    adjacent = program_directory() / "data"
    if adjacent.is_dir():
        return adjacent
    local = Path(os.environ.get("LOCALAPPDATA") or Path.home() / "AppData" / "Local") / APP_NAME
    # 旧版本把记录存在那里的，继续用，免得看起来全没了
    if any((local / name).is_file() for name in ("progress.sqlite3", "library.sqlite3", "player.ini", "settings.json")):
        return local
    return adjacent if can_write(program_directory()) else local


DATA = data_directory()


def find_tool(name: str) -> str | None:
    """查找命令行工具，兼容从 Finder 打开时精简的 PATH。"""
    from shutil import which

    if sys.platform == "win32":
        executable = ROOT / "runtime" / "download-tools" / name / f"{name}.exe"
        if executable.is_file():
            return os.fspath(executable)
        return which(f"{name}.exe")
    if path := which(name):
        return path
    for directory in ("/opt/homebrew/bin", "/usr/local/bin", "/opt/local/bin"):
        path = Path(directory) / name
        if path.is_file() and os.access(path, os.X_OK):
            return os.fspath(path)
    return None


def configure_web_rendering() -> None:
    """Windows 上改用 CPU 合成网页：QtWebEngine 的 D3D11 路径会把未画完的帧送上屏，滚动和移动鼠标时闪黑块。"""
    flags = os.environ.get("QTWEBENGINE_CHROMIUM_FLAGS", "").split()
    if "--disable-gpu-compositing" not in flags:
        os.environ["QTWEBENGINE_CHROMIUM_FLAGS"] = " ".join([*flags, "--disable-gpu-compositing"])


def create_application():
    from PySide6.QtCore import Qt
    from PySide6.QtGui import QIcon
    from PySide6.QtWidgets import QApplication

    if sys.platform == "darwin":
        from mac_video import configure_graphics

        configure_graphics()
    if sys.platform == "win32":
        configure_web_rendering()
        set_app_id = ctypes.windll.shell32.SetCurrentProcessExplicitAppUserModelID
        set_app_id.argtypes = [ctypes.c_wchar_p]
        set_app_id(APP_NAME)
    application = QApplication(sys.argv)
    if sys.platform == "darwin":
        application.styleHints().setColorScheme(Qt.ColorScheme.Dark)
    application.setApplicationName(APP_NAME)
    application.setApplicationDisplayName(DISPLAY_NAME)
    application.setApplicationVersion(VERSION)
    application.setWindowIcon(QIcon(str(ICON)))
    return application
