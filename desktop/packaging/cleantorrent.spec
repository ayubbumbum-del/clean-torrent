# Run from the desktop folder: pyinstaller packaging/cleantorrent.spec
from pathlib import Path

root = Path(SPECPATH).parent
a = Analysis([str(root / "run.py")], pathex=[str(root)],
             excludes=["tkinter", "PySide6.QtQml", "PySide6.QtQuick", "PySide6.QtPdf"])
# Software OpenGL (20 MB) and translations are not used by this app.
a.binaries = [b for b in a.binaries if "opengl32sw" not in b[0].lower()]
a.datas = [d for d in a.datas if "translations" not in d[0].lower()]
pyz = PYZ(a.pure)
exe = EXE(pyz, a.scripts, exclude_binaries=True, name="CleanTorrent", console=False, upx=False,
          icon=str(root / "build" / "icon.ico"))
COLLECT(exe, a.binaries, a.datas, name="CleanTorrent", upx=False)
