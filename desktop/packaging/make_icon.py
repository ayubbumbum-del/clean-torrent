"""Writes build/icon.ico from the same drawing the app uses."""
import struct
import sys
from pathlib import Path

from PySide6.QtCore import QBuffer, QIODevice
from PySide6.QtGui import QGuiApplication

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from cleantorrent.icons import app_pixmap  # noqa: E402

app = QGuiApplication([])
images = []
for px in (16, 24, 32, 48, 64, 128, 256):
    buf = QBuffer()
    buf.open(QIODevice.OpenModeFlag.WriteOnly)
    app_pixmap(px).save(buf, "PNG")
    images.append((px, buf.data().data()))
header, body, offset = struct.pack("<HHH", 0, 1, len(images)), b"", 6 + 16 * len(images)
for px, png in images:
    header += struct.pack("<BBBBHHII", px % 256, px % 256, 0, 0, 1, 32, len(png), offset + len(body))
    body += png
out = Path(__file__).resolve().parents[1] / "build" / "icon.ico"
out.parent.mkdir(exist_ok=True)
out.write_bytes(header + body)
