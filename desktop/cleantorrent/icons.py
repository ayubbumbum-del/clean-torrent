"""Small line icons drawn from SVG so they stay sharp and follow the theme colour."""
from PySide6.QtCore import QByteArray, Qt
from PySide6.QtGui import QIcon, QPainter, QPixmap
from PySide6.QtSvg import QSvgRenderer

_LINES = {
    "add": '<path d="M12 5v14M5 12h14"/>',
    "file": '<path d="M14 3H6v18h12V7zM14 3v4h4M12 11v6M9 14l3 3 3-3"/>',
    "pause": '<path d="M9 5v14M15 5v14"/>',
    "resume": '<path d="M7 5l12 7-12 7z"/>',
    "remove": '<path d="M4 7h16M9 7V4h6v3M6 7l1 13h10l1-13M10 11v5M14 11v5"/>',
    "folder": '<path d="M3 6h6l2 2h10v11H3z"/>',
    "settings": '<path d="M4 7h9M17 7h3M4 17h3M11 17h9"/><circle cx="15" cy="7" r="2"/>'
                '<circle cx="9" cy="17" r="2"/>',
}
_APP = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 108 108">
<rect x="4" y="4" width="100" height="100" rx="24" fill="#1E6B52"/>
<g transform="translate(54 54) scale(1.45) translate(-54 -54)" fill="#fff">
<path d="M50,30h8v26l9,-9 5.6,5.6L54,71.2 35.4,52.6 41,47l9,9z"/><path d="M34,72h40v6H34z"/></g></svg>"""


def _render(svg: str, px: int) -> QPixmap:
    pm = QPixmap(px, px)
    pm.fill(Qt.GlobalColor.transparent)
    painter = QPainter(pm)
    QSvgRenderer(QByteArray(svg.encode())).render(painter)
    painter.end()
    return pm


def line_icon(name: str, color: str) -> QIcon:
    svg = (f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24" fill="none" stroke="{color}" '
           f'stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">{_LINES[name]}</svg>')
    return QIcon(_render(svg, 64))


def app_pixmap(px: int) -> QPixmap:
    return _render(_APP, px)


def app_icon() -> QIcon:
    icon = QIcon()
    for px in (16, 24, 32, 48, 64, 128, 256):
        icon.addPixmap(app_pixmap(px))
    return icon
