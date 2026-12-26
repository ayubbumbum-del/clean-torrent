"""Things that differ between operating systems."""
import os
import subprocess
import sys
from pathlib import Path

from PySide6.QtCore import QUrl
from PySide6.QtGui import QDesktopServices

WINDOWS = sys.platform == "win32"
# Files that run code when opened; a torrent may contain anything, so ask first.
RUNNABLE = {
    ".exe", ".msi", ".bat", ".cmd", ".com", ".scr", ".pif", ".ps1", ".vbs", ".vbe", ".js", ".jse",
    ".wsf", ".wsh", ".hta", ".lnk", ".url", ".reg", ".jar", ".msix", ".appx", ".cpl", ".chm", ".iso", ".img",
}


def data_dir() -> Path:
    if WINDOWS:
        return Path(os.environ.get("LOCALAPPDATA", Path.home())) / "CleanTorrent"
    return Path(os.environ.get("XDG_DATA_HOME", Path.home() / ".local/share")) / "CleanTorrent"


def open_path(path: Path) -> bool:
    return QDesktopServices.openUrl(QUrl.fromLocalFile(str(path)))


def show_in_folder(path: Path) -> None:
    """Open the folder with the item selected, or the nearest folder that exists."""
    if WINDOWS and path.exists():
        subprocess.Popen(f'explorer /select,"{path}"')
        return
    while not path.is_dir() and path != path.parent:
        path = path.parent
    open_path(path)


def keep_awake(on: bool) -> None:
    """Stop Windows from sleeping while something downloads (the screen may still turn off)."""
    if WINDOWS:
        import ctypes

        continuous, system_required = 0x80000000, 0x00000001
        ctypes.windll.kernel32.SetThreadExecutionState(continuous | (system_required if on else 0))
