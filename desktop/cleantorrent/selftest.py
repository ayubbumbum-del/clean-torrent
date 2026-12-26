"""`CleanTorrent.exe --selftest <folder>`: checks an installed copy really works.

Opens the real window and downloads a file from a second engine on this same machine.
The result and a screenshot are written to the folder, since the app has no console.
"""
import json
import os
import time
import traceback
from pathlib import Path

import libtorrent as lt
from PySide6.QtWidgets import QApplication

from .engine import Engine
from .prefs import Prefs
from .theme import apply_theme
from .window import Window

LOCAL = {"enable_dht": False, "enable_lsd": False, "enable_upnp": False, "enable_natpmp": False,
         "allow_multiple_connections_per_ip": True}


def run(out: Path) -> int:
    out.mkdir(parents=True, exist_ok=True)
    try:
        result = _run(out)
    except Exception:
        result = {"ok": False, "error": traceback.format_exc()}
    (out / "result.json").write_text(json.dumps(result, indent=2), "utf-8")
    return 0 if result["ok"] else 1


def _run(out: Path) -> dict:
    app = QApplication([])
    app.setStyle("Fusion")
    size = 200_000_000
    src = out / "src"
    src.mkdir()
    (src / "Sample video.bin").write_bytes(os.urandom(size))
    ct = lt.create_torrent(lt.list_files(str(src / "Sample video.bin")))
    lt.set_piece_hashes(ct, str(src))
    torrent = lt.bencode(ct.generate())

    def engine(name, port):
        prefs = Prefs(save_dir=str(out / "dl"), port=port, extra_trackers=False)
        return Engine(out / name, prefs, LOCAL | {"listen_interfaces": f"127.0.0.1:{port}"})

    a, b = engine("a", 42301), engine("b", 42302)
    apply_theme("light")
    window = Window(b, out / "settings.json")
    window.show()

    def wait(test, seconds=90):
        end = time.monotonic() + seconds
        while not test():
            if time.monotonic() > end:
                raise TimeoutError(str([a.items, b.items]))
            a.poll()
            app.processEvents()
            time.sleep(0.02)

    key = a.add(lt.load_torrent_buffer(torrent), str(src))
    wait(lambda: a.items[key].finished)
    start = time.monotonic()
    b.add(lt.load_torrent_buffer(torrent), str(out / "dl"))
    window.refresh()
    window._select(key)
    b._handles[key].connect_peer(("127.0.0.1", 42301))
    wait(lambda: b.items[key].finished)
    seconds = time.monotonic() - start
    # "Finished" can come a moment before the last blocks reach the disk.
    wait(lambda: (out / "dl" / "Sample video.bin").read_bytes() == (src / "Sample video.bin").read_bytes(), 20)
    window.refresh()
    app.processEvents()
    window.grab().save(str(out / "window.png"))
    apply_theme("dark")
    app.processEvents()
    window.grab().save(str(out / "window-dark.png"))
    a.stop()
    window.quit()
    return {"ok": True, "MB_per_s": round(size / 1e6 / seconds), "platform": app.platformName()}
