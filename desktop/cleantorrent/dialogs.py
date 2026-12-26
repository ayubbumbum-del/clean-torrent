"""Add and Settings dialogs."""
from pathlib import Path

import libtorrent as lt
from PySide6.QtCore import Qt
from PySide6.QtGui import QGuiApplication
from PySide6.QtWidgets import (
    QCheckBox, QComboBox, QDialog, QDialogButtonBox, QFileDialog, QFormLayout, QHBoxLayout, QHeaderView,
    QLabel, QLineEdit, QPlainTextEdit, QPushButton, QSpinBox, QTreeWidget, QTreeWidgetItem, QVBoxLayout,
)

from . import __version__, fmt
from .engine import real_files
from .prefs import Prefs


def _buttons(dialog: QDialog, ok_text: str) -> QDialogButtonBox:
    box = QDialogButtonBox(QDialogButtonBox.StandardButton.Ok | QDialogButtonBox.StandardButton.Cancel)
    ok = box.button(QDialogButtonBox.StandardButton.Ok)
    ok.setText(ok_text)
    ok.setObjectName("primary")
    box.accepted.connect(dialog.accept)
    box.rejected.connect(dialog.reject)
    return box


class FolderPicker(QHBoxLayout):
    def __init__(self, path: str):
        super().__init__()
        self.edit = QLineEdit(path)
        button = QPushButton("Change…")
        button.clicked.connect(self._pick)
        self.addWidget(self.edit, 1)
        self.addWidget(button)

    def _pick(self):
        if d := QFileDialog.getExistingDirectory(self.edit, "Save downloads in", self.edit.text()):
            self.edit.setText(str(Path(d)))

    def path(self, fallback: str) -> str:
        p = self.edit.text().strip()
        return p if p and Path(p).is_absolute() else fallback


class MagnetDialog(QDialog):
    """Paste one or more magnet links; one on the clipboard is filled in already."""

    def __init__(self, parent):
        super().__init__(parent)
        self.setWindowTitle("Add magnet link")
        self.setMinimumWidth(520)
        self.edit = QPlainTextEdit()
        self.edit.setPlaceholderText("magnet:?xt=urn:btih:…")
        self.edit.setFixedHeight(110)
        clip = QGuiApplication.clipboard().text().strip()
        if clip.lower().startswith("magnet:"):
            self.edit.setPlainText(clip)
        buttons = _buttons(self, "Next")
        ok = buttons.button(QDialogButtonBox.StandardButton.Ok)
        self.edit.textChanged.connect(lambda: ok.setEnabled(bool(self.links())))
        ok.setEnabled(bool(self.links()))
        layout = QVBoxLayout(self)
        layout.addWidget(QLabel("Paste a magnet link. For several, put each on its own line."))
        layout.addWidget(self.edit)
        layout.addWidget(buttons)

    def links(self) -> list[str]:
        lines = (line.strip() for line in self.edit.toPlainText().splitlines())
        return [line for line in lines if line.lower().startswith("magnet:")]


class AddDialog(QDialog):
    """Confirm a torrent: where to save it and, when known, which files to download."""

    def __init__(self, parent, params: lt.add_torrent_params, save_dir: str):
        super().__init__(parent)
        self.setWindowTitle("Add torrent")
        self.setMinimumWidth(600)
        self._default_dir = save_dir
        ti = params.ti
        title = QLabel((ti.name() if ti else params.name) or "Magnet link")
        title.setObjectName("title")
        title.setTextFormat(Qt.TextFormat.PlainText)
        title.setWordWrap(True)
        self.folder = FolderPicker(save_dir)
        self.in_order = QCheckBox("Download in order (start watching a video before it's finished)")
        self.tree = None
        self.buttons = _buttons(self, "Download")

        layout = QVBoxLayout(self)
        layout.setSpacing(10)
        layout.addWidget(title)
        layout.addWidget(QLabel("Save in"))
        layout.addLayout(self.folder)
        if ti:
            self.tree = QTreeWidget()
            self.tree.setHeaderLabels(["File", "Size"])
            self.tree.setRootIsDecorated(False)
            self.tree.setUniformRowHeights(True)
            for index, path, size in real_files(ti):
                row = QTreeWidgetItem([path, fmt.size(size)])
                row.setData(0, Qt.ItemDataRole.UserRole, (index, size))
                row.setCheckState(0, Qt.CheckState.Checked)
                self.tree.addTopLevelItem(row)
            header = self.tree.header()
            header.setStretchLastSection(False)
            header.setSectionResizeMode(0, QHeaderView.ResizeMode.Stretch)
            self.tree.setMinimumHeight(240)
            self.summary = QLabel()
            select_all, select_none = QPushButton("All"), QPushButton("None")
            select_all.clicked.connect(lambda: self._check_all(Qt.CheckState.Checked))
            select_none.clicked.connect(lambda: self._check_all(Qt.CheckState.Unchecked))
            row = QHBoxLayout()
            row.addWidget(self.summary, 1)
            row.addWidget(select_all)
            row.addWidget(select_none)
            layout.addLayout(row)
            layout.addWidget(self.tree)
            self.tree.itemChanged.connect(self._summarize)
            self._summarize()
        else:
            layout.addWidget(QLabel("The file list appears after the download starts."))
        layout.addWidget(self.in_order)
        layout.addWidget(self.buttons)

    def _rows(self):
        return [self.tree.topLevelItem(i) for i in range(self.tree.topLevelItemCount())]

    def _check_all(self, state):
        self.tree.blockSignals(True)
        for row in self._rows():
            row.setCheckState(0, state)
        self.tree.blockSignals(False)
        self._summarize()

    def _checked(self) -> list[tuple[int, int]]:
        return [tuple(r.data(0, Qt.ItemDataRole.UserRole)) for r in self._rows()
                if r.checkState(0) == Qt.CheckState.Checked]

    def _summarize(self):
        checked = self._checked()
        total = sum(size for _, size in checked)
        self.summary.setText(f"{len(checked)} of {self.tree.topLevelItemCount()} files, {fmt.size(total)}")
        self.buttons.button(QDialogButtonBox.StandardButton.Ok).setEnabled(bool(checked))

    def wanted(self) -> set[int] | None:
        return {i for i, _ in self._checked()} if self.tree else None

    def save_dir(self) -> str:
        return self.folder.path(self._default_dir)


class SettingsDialog(QDialog):
    def __init__(self, parent, prefs: Prefs):
        super().__init__(parent)
        self.setWindowTitle("Settings")
        self.setMinimumWidth(520)
        self.prefs = prefs
        self.folder = FolderPicker(prefs.save_dir)
        self.down, self.up = self._limit(prefs.down_limit_kb), self._limit(prefs.up_limit_kb)
        self.active = QSpinBox()
        self.active.setRange(1, 50)
        self.active.setValue(prefs.max_active)
        self.theme = QComboBox()
        for label, value in (("Same as Windows", "system"), ("Light", "light"), ("Dark", "dark")):
            self.theme.addItem(label, value)
        self.theme.setCurrentIndex(self.theme.findData(prefs.theme))
        self.checks = {
            "extra_trackers": QCheckBox("Find more people to download from (faster)"),
            "keep_awake": QCheckBox("Keep the laptop awake while downloading"),
            "notify_done": QCheckBox("Tell me when a download finishes"),
            "stop_when_done": QCheckBox("Stop sharing when a download finishes"),
            "close_to_tray": QCheckBox("Keep downloading when I close the window"),
        }
        form = QFormLayout()
        form.setSpacing(10)
        form.addRow("Save downloads in", self.folder)
        form.addRow("Download speed limit", self.down)
        form.addRow("Upload speed limit", self.up)
        form.addRow("Downloads at the same time", self.active)
        form.addRow("Look", self.theme)
        for name, box in self.checks.items():
            box.setChecked(getattr(prefs, name))
            form.addRow(box)
        about = QLabel(f"Clean Torrent {__version__}. No ads, no tracking.")
        about.setObjectName("muted")
        layout = QVBoxLayout(self)
        layout.addLayout(form)
        layout.addWidget(about)
        layout.addWidget(_buttons(self, "Save"))

    @staticmethod
    def _limit(value: int) -> QSpinBox:
        box = QSpinBox()
        box.setRange(0, 1_000_000)
        box.setSingleStep(100)
        box.setSuffix(" KB/s")
        box.setSpecialValueText("No limit")
        box.setValue(value)
        return box

    def apply(self) -> None:
        p = self.prefs
        p.save_dir = self.folder.path(p.save_dir)
        p.down_limit_kb, p.up_limit_kb = self.down.value(), self.up.value()
        p.max_active = self.active.value()
        p.theme = self.theme.currentData()
        for name, box in self.checks.items():
            setattr(p, name, box.isChecked())
