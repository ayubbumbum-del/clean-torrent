"""Starts the app, making sure only one copy runs at a time."""
import json
import logging
import sys
from logging.handlers import RotatingFileHandler
from pathlib import Path

from PySide6.QtCore import QTimer
from PySide6.QtNetwork import QLocalServer, QLocalSocket
from PySide6.QtWidgets import QApplication

from . import system
from .engine import Engine
from .prefs import Prefs
from .theme import apply_theme
from .window import Window

SOCKET = "CleanTorrent-single-instance"


def _hand_over(sources: list[str]) -> bool:
    """If the app is already running, give it the links and let it come to the front."""
    sock = QLocalSocket()
    sock.connectToServer(SOCKET)
    if not sock.waitForConnected(500):
        return False
    if system.WINDOWS:
        import ctypes

        ctypes.windll.user32.AllowSetForegroundWindow(-1)
    sock.write(json.dumps(sources).encode() + b"\n")
    sock.waitForBytesWritten(2000)
    sock.disconnectFromServer()
    return True


def _listen(window: Window) -> QLocalServer:
    server = QLocalServer(window)
    server.setSocketOptions(QLocalServer.SocketOption.UserAccessOption)
    QLocalServer.removeServer(SOCKET)

    def connected():
        sock = server.nextPendingConnection()
        sock.disconnected.connect(sock.deleteLater)

        def read():
            if not sock.canReadLine():
                return
            try:
                sources = [s for s in json.loads(sock.readLine().data()) if isinstance(s, str)]
            except (ValueError, TypeError):
                return
            window.bring_to_front()
            QTimer.singleShot(0, lambda: window.open_sources(sources))

        sock.readyRead.connect(read)
        read()

    server.newConnection.connect(connected)
    server.listen(SOCKET)
    return server


def _sources(args: list[str]) -> list[str]:
    # The second copy may start in another folder, so send full paths.
    return [a if a.lower().startswith("magnet:") else str(Path(a).absolute())
            for a in args if not a.startswith("-")]


def main() -> int:
    if "--selftest" in sys.argv:
        from .selftest import run

        return run(Path(sys.argv[sys.argv.index("--selftest") + 1]))

    app = QApplication(sys.argv)
    app.setApplicationName("Clean Torrent")
    app.setStyle("Fusion")
    app.setQuitOnLastWindowClosed(False)
    sources = _sources(sys.argv[1:])
    if _hand_over(sources):
        return 0

    data = system.data_dir()
    data.mkdir(parents=True, exist_ok=True)
    logging.basicConfig(
        level=logging.INFO,
        format="%(asctime)s %(levelname)s %(message)s",
        handlers=[RotatingFileHandler(data / "log.txt", maxBytes=500_000, backupCount=1, encoding="utf-8")],
    )
    sys.excepthook = lambda *exc: logging.error("unexpected error", exc_info=exc)

    prefs_path = data / "settings.json"
    prefs = Prefs.load(prefs_path)
    prefs.save(prefs_path)  # keeps the port chosen on the first run
    apply_theme(prefs.theme)
    window = Window(Engine(data, prefs), prefs_path)
    _listen(window)
    # Windows shutting down or signing out: save progress first.
    app.commitDataRequest.connect(lambda _: window.quit())
    window.show()
    if sources:
        QTimer.singleShot(0, lambda: window.open_sources(sources))
    return app.exec()
