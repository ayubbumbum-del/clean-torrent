"""Light and dark colours. Set explicitly so that switching while the app is open repaints everything."""
from PySide6.QtCore import Qt
from PySide6.QtGui import QColor, QGuiApplication, QPalette
from PySide6.QtWidgets import QApplication

ROLE = QPalette.ColorRole
LIGHT = {ROLE.Window: "#F3F5F4", ROLE.Base: "#FFFFFF", ROLE.AlternateBase: "#F7F9F8", ROLE.Button: "#F3F5F4",
         ROLE.Text: "#1B211F", ROLE.ToolTipBase: "#FFFFFF", ROLE.Mid: "#C9D0CD", ROLE.Dark: "#A5AEAA",
         ROLE.Light: "#FFFFFF", ROLE.Midlight: "#E6EAE8", ROLE.Shadow: "#808986"}
DARK = {ROLE.Window: "#1B201E", ROLE.Base: "#222826", ROLE.AlternateBase: "#262D2A", ROLE.Button: "#2A312E",
        ROLE.Text: "#E6ECE9", ROLE.ToolTipBase: "#2A312E", ROLE.Mid: "#3A433F", ROLE.Dark: "#141817",
        ROLE.Light: "#3F4945", ROLE.Midlight: "#343C39", ROLE.Shadow: "#0C0F0E"}


def _palette(colors: dict) -> QPalette:
    p = QPalette()
    for role, color in colors.items():
        p.setColor(role, QColor(color))
    text = QColor(colors[ROLE.Text])
    for role in (ROLE.WindowText, ROLE.ButtonText, ROLE.ToolTipText):
        p.setColor(role, text)
    p.setColor(ROLE.Highlight, QColor("#1E6B52"))
    p.setColor(ROLE.HighlightedText, QColor("white"))
    p.setColor(ROLE.Accent, QColor("#2E9E78"))
    p.setColor(ROLE.PlaceholderText, QColor("#8A9490"))
    for role in (ROLE.Text, ROLE.WindowText, ROLE.ButtonText):
        p.setColor(QPalette.ColorGroup.Disabled, role, QColor("#8A9490"))
    return p


def apply_theme(theme: str) -> None:
    """theme is "system", "light" or "dark"."""
    hints = QGuiApplication.styleHints()
    hints.setColorScheme({"light": Qt.ColorScheme.Light, "dark": Qt.ColorScheme.Dark}.get(
        theme, Qt.ColorScheme.Unknown))
    dark = theme == "dark" or (theme == "system" and hints.colorScheme() == Qt.ColorScheme.Dark)
    QApplication.setPalette(_palette(DARK if dark else LIGHT))
    for w in QApplication.topLevelWidgets():
        if hasattr(w, "restyle"):
            w.restyle()
