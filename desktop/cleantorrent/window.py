"""The main window."""
import logging
from pathlib import Path

import libtorrent as lt
from PySide6.QtCore import QByteArray, QEvent, QSettings, Qt, QTimer
from PySide6.QtGui import QAction, QGuiApplication, QKeySequence, QPalette
from PySide6.QtWidgets import (
    QApplication, QCheckBox, QDialog, QFileDialog, QFormLayout, QHBoxLayout, QHeaderView, QLabel, QLineEdit,
    QListWidget, QMainWindow, QMenu, QMessageBox, QPushButton, QSizePolicy, QSplitter, QStackedWidget,
    QSystemTrayIcon, QTableView, QTabWidget, QToolBar, QTreeWidget, QTreeWidgetItem, QVBoxLayout, QWidget,
)

from . import fmt, system
from .dialogs import AddDialog, MagnetDialog, SettingsDialog
from .engine import Engine, Item
from .icons import app_icon, line_icon
from .model import ADDED, FILTERS, ITEM_ROLE, NAME, PROGRESS, ProgressDelegate, TorrentFilter, TorrentModel

log = logging.getLogger(__name__)
USER = Qt.ItemDataRole.UserRole

STYLE = """
QToolBar { border: 0; padding: 8px; spacing: 6px; }
QToolBar QToolButton { padding: 6px 10px; border-radius: 6px; }
QToolBar QToolButton:hover { background: rgba(127,127,127,45); }
QListWidget#filters { border: 0; background: transparent; outline: 0; padding: 4px 8px; }
QListWidget#filters::item { padding: 9px 10px; border-radius: 6px; margin-bottom: 2px; }
QListWidget#filters::item:hover { background: rgba(127,127,127,30); }
QListWidget#filters::item:selected { background: #1E6B52; color: white; }
QTableView { border: 0; selection-background-color: rgba(46,158,120,60); selection-color: palette(text); }
QHeaderView::section { border: 0; padding: 7px 6px; background: transparent; }
QLineEdit { padding: 6px 8px; border-radius: 6px; border: 1px solid rgba(127,127,127,90); }
QLineEdit:focus { border: 1px solid #2E9E78; }
QPushButton { padding: 6px 14px; border-radius: 6px; border: 1px solid rgba(127,127,127,90); }
QPushButton:hover { background: rgba(127,127,127,40); }
QPushButton#primary { background: #1E6B52; color: white; border: 0; padding: 7px 18px; }
QPushButton#primary:hover { background: #24805F; }
QPushButton#primary:disabled { background: rgba(127,127,127,80); }
QLabel#title { font-size: 15px; font-weight: 600; }
QLabel#empty { font-size: 18px; font-weight: 600; }
QLabel#muted { color: #8A9490; }
QTreeWidget { border: 0; }
"""


class Window(QMainWindow):
    def __init__(self, engine: Engine, prefs_path: Path):
        super().__init__()
        self.engine, self.prefs, self.prefs_path = engine, engine.prefs, prefs_path
        self._quitting = False
        self._awake = False
        self._details_key: str | None = None
        self._filling_files = False
        self.setWindowTitle("Clean Torrent")
        self.setWindowIcon(app_icon())
        self.setAcceptDrops(True)
        self.resize(1080, 680)

        self.model = TorrentModel(self)
        self.proxy = TorrentFilter(self)
        self.proxy.setSourceModel(self.model)
        self._make_actions()
        self._make_toolbar()
        self._make_body()
        self._make_tray()
        self.setStyleSheet(STYLE)
        self._tint_icons()

        self._state = QSettings(str(engine.dir / "window.ini"), QSettings.Format.IniFormat)
        self.restoreGeometry(self._state.value("geometry", QByteArray()))
        self.table.horizontalHeader().restoreState(self._state.value("columns", QByteArray()))
        self.table.horizontalHeader().setSectionResizeMode(NAME, QHeaderView.ResizeMode.Stretch)

        engine.on_finished = self._finished
        engine.on_error = lambda text: self.tray.showMessage("Clean Torrent", text)
        self.timer = QTimer(self, interval=500, timeout=self.refresh)
        self.timer.start()
        self.refresh()

    # ---------- building ----------

    def _action(self, name, text, slot, shortcut=None, tip=None) -> QAction:
        a = QAction(text, self)
        a.setData(name)
        a.triggered.connect(lambda *_: slot())
        if shortcut:
            a.setShortcut(QKeySequence(shortcut))
        a.setToolTip(tip or text)
        self.addAction(a)
        return a

    def _make_actions(self):
        self.a_magnet = self._action("add", "Add magnet", self.add_magnet, "Ctrl+N", "Paste a magnet link")
        self.a_file = self._action("file", "Open .torrent", self.pick_files, "Ctrl+O")
        self.a_resume = self._action("resume", "Resume", lambda: self._each(self.engine.resume))
        self.a_pause = self._action("pause", "Pause", lambda: self._each(self.engine.pause))
        self.a_remove = self._action("remove", "Remove", self.remove_selected, "Delete")
        self.a_folder = self._action("folder", "Open folder", self.open_folder)
        self.a_settings = self._action("settings", "Settings", self.open_settings, "Ctrl+,")
        self.a_paste = self._action("add", "Paste magnet", self.paste, "Ctrl+V")
        self._iconed = [self.a_magnet, self.a_file, self.a_resume, self.a_pause, self.a_remove,
                        self.a_folder, self.a_settings]

    def _make_toolbar(self):
        bar = QToolBar(movable=False)
        bar.setContextMenuPolicy(Qt.ContextMenuPolicy.PreventContextMenu)
        bar.setToolButtonStyle(Qt.ToolButtonStyle.ToolButtonTextBesideIcon)
        bar.addActions([self.a_magnet, self.a_file])
        bar.addSeparator()
        bar.addActions([self.a_resume, self.a_pause, self.a_remove, self.a_folder])
        spacer = QWidget()
        spacer.setSizePolicy(QSizePolicy.Policy.Expanding, QSizePolicy.Policy.Preferred)
        bar.addWidget(spacer)
        self.search = QLineEdit(placeholderText="Search", clearButtonEnabled=True)
        self.search.setMaximumWidth(190)
        self.search.textChanged.connect(lambda t: self.proxy.set_filter(search=t))
        bar.addWidget(self.search)
        bar.addAction(self.a_settings)
        self.addToolBar(bar)

    def _make_body(self):
        self.filters = QListWidget(objectName="filters")
        self.filters.setFixedWidth(170)
        self.filters.addItems(list(FILTERS))
        self.filters.setCurrentRow(0)
        self.filters.currentRowChanged.connect(self._filter_changed)

        self.table = t = QTableView()
        t.setModel(self.proxy)
        t.setSortingEnabled(True)
        t.sortByColumn(ADDED, Qt.SortOrder.DescendingOrder)
        t.setSelectionBehavior(QTableView.SelectionBehavior.SelectRows)
        t.setSelectionMode(QTableView.SelectionMode.ExtendedSelection)
        t.setShowGrid(False)
        t.setWordWrap(False)
        t.verticalHeader().hide()
        t.verticalHeader().setDefaultSectionSize(40)
        t.setItemDelegateForColumn(PROGRESS, ProgressDelegate(t))
        t.setContextMenuPolicy(Qt.ContextMenuPolicy.CustomContextMenu)
        t.customContextMenuRequested.connect(self._context_menu)
        t.doubleClicked.connect(lambda _: self.open_selected())
        head = t.horizontalHeader()
        head.setHighlightSections(False)
        head.setDefaultAlignment(Qt.AlignmentFlag.AlignLeft | Qt.AlignmentFlag.AlignVCenter)
        head.setMinimumSectionSize(50)
        for col, width in enumerate((300, 70, 170, 125, 85, 80, 60, 75, 60)):
            t.setColumnWidth(col, width)
        t.setColumnHidden(ADDED, True)
        t.selectionModel().selectionChanged.connect(lambda *_: self._selection_changed())

        empty = QWidget()
        col = QVBoxLayout(empty)
        col.setAlignment(Qt.AlignmentFlag.AlignCenter)
        title = QLabel("No torrents yet", objectName="empty", alignment=Qt.AlignmentFlag.AlignCenter)
        hint = QLabel("Paste a magnet link, or drop a .torrent file here.", objectName="muted")
        button = QPushButton("Add magnet link", objectName="primary")
        button.clicked.connect(self.add_magnet)
        col.addWidget(title)
        col.addWidget(hint)
        col.addSpacing(8)
        col.addWidget(button, 0, Qt.AlignmentFlag.AlignCenter)
        self.stack = QStackedWidget()
        self.stack.addWidget(self.table)
        self.stack.addWidget(empty)

        self.details = QTabWidget(documentMode=True)
        self.info: dict[str, QLabel] = {}
        page = QWidget()
        form = QFormLayout(page)
        form.setContentsMargins(16, 12, 16, 12)
        for name in ("Name", "Status", "Downloaded", "Shared", "Connected to", "Saved in"):
            label = QLabel(textInteractionFlags=Qt.TextInteractionFlag.TextSelectableByMouse, wordWrap=True)
            label.setTextFormat(Qt.TextFormat.PlainText)
            self.info[name] = label
            form.addRow(name, label)
        self.in_order = QCheckBox("Download in order (start watching a video before it's finished)")
        self.in_order.clicked.connect(
            lambda on: self._details_key and self.engine.set_sequential(self._details_key, on))
        form.addRow(self.in_order)
        self.files = self._tree(["File", "Size", "Done"])
        self.files.itemChanged.connect(self._file_checked)
        self.files.itemDoubleClicked.connect(lambda row, _: self._open_file(row))
        self.peers = self._tree(["Address", "App", "Download", "Upload", "Has"])
        self.details.addTab(page, "Info")
        self.details.addTab(self.files, "Files")
        self.details.addTab(self.peers, "People")
        self.details.currentChanged.connect(lambda _: self._refresh_details())
        self.details.hide()

        split = QSplitter(Qt.Orientation.Vertical, childrenCollapsible=False)
        split.addWidget(self.stack)
        split.addWidget(self.details)
        split.setSizes([400, 230])
        body = QWidget()
        row = QHBoxLayout(body)
        row.setContentsMargins(0, 0, 0, 0)
        row.setSpacing(0)
        row.addWidget(self.filters)
        row.addWidget(split, 1)
        self.setCentralWidget(body)
        self.total = QLabel()
        self.statusBar().addPermanentWidget(self.total)
        self.statusBar().setSizeGripEnabled(False)

    @staticmethod
    def _tree(headers) -> QTreeWidget:
        t = QTreeWidget()
        t.setHeaderLabels(headers)
        t.setRootIsDecorated(False)
        t.setUniformRowHeights(True)
        t.header().setStretchLastSection(False)
        t.header().setSectionResizeMode(0, QHeaderView.ResizeMode.Stretch)
        return t

    def _make_tray(self):
        self.tray = QSystemTrayIcon(app_icon(), self)
        menu = QMenu(self)
        menu.addAction("Open Clean Torrent", self.bring_to_front)
        menu.addAction("Pause all", lambda: [self.engine.pause(k) for k in list(self.engine.items)])
        menu.addAction("Resume all", lambda: [self.engine.resume(k) for k in list(self.engine.items)])
        menu.addSeparator()
        menu.addAction("Quit", self.quit)
        self.tray.setContextMenu(menu)
        self.tray.activated.connect(
            lambda why: why == QSystemTrayIcon.ActivationReason.Trigger and self.bring_to_front())
        self.tray.messageClicked.connect(self.bring_to_front)
        self.tray.setToolTip("Clean Torrent")
        self.tray.show()

    def _tint_icons(self):
        color = self.palette().color(QPalette.ColorRole.WindowText).name()
        for a in self._iconed:
            a.setIcon(line_icon(a.data(), color))

    def changeEvent(self, e):
        if e.type() == QEvent.Type.PaletteChange and hasattr(self, "_iconed"):
            self._tint_icons()
        super().changeEvent(e)

    # ---------- refreshing ----------

    def refresh(self):
        self.engine.poll()
        items = self.engine.items
        self.model.update(items)
        self.stack.setCurrentIndex(0 if items else 1)
        for row, (name, test) in enumerate(FILTERS.items()):
            n = sum(map(test, items.values()))
            self.filters.item(row).setText(f"{name}  {n}" if n else name)
        down, up = (sum(getattr(i, d) for i in items.values()) for d in ("down", "up"))
        text = f"↓ {fmt.speed(down)}    ↑ {fmt.speed(up)}"
        self.total.setText(text + "  ")
        self.tray.setToolTip(f"Clean Torrent\n{text}")
        busy = any(not i.finished and not i.paused and not i.error for i in items.values())
        awake = busy and self.prefs.keep_awake
        if awake != self._awake:
            self._awake = awake
            system.keep_awake(awake)
        self._update_actions()
        if self.isVisible():
            self._refresh_details()

    def _filter_changed(self, row):
        self.proxy.set_filter(wanted=list(FILTERS)[row])

    def selected(self) -> list[Item]:
        return [i.data(ITEM_ROLE) for i in self.table.selectionModel().selectedRows()]

    def _update_actions(self):
        sel = self.selected()
        self.a_resume.setEnabled(any(i.paused or i.error for i in sel))
        self.a_pause.setEnabled(any(not i.paused for i in sel))
        self.a_remove.setEnabled(bool(sel))
        self.a_folder.setEnabled(len(sel) == 1)

    def _selection_changed(self):
        self._update_actions()
        self._refresh_details()

    def _refresh_details(self):
        sel = self.selected()
        self.details.setVisible(len(sel) == 1)
        if len(sel) != 1:
            self._details_key = None
            return
        i = sel[0]
        changed = i.hash != self._details_key
        self._details_key = i.hash
        tab = self.details.currentIndex()
        if tab == 0:
            for name, value in {
                "Name": i.name,
                "Status": f"{i.state}: {i.error}" if i.error else i.state,
                "Downloaded": f"{fmt.size(i.done)} of {fmt.size(i.total)}" if i.has_metadata else "Getting info…",
                "Shared": fmt.size(i.uploaded),
                "Connected to": f"{i.peers} people, {i.seeds} with the whole download",
                "Saved in": i.save_path,
            }.items():
                if self.info[name].text() != value:  # keeps selected text selected
                    self.info[name].setText(value)
            self.in_order.setChecked(i.sequential)
        elif tab == 1:
            self._fill_files(self.engine.files(i.hash), changed)
        else:
            self._fill_peers(self.engine.peers(i.hash))

    def _fill_files(self, files, changed):
        self._filling_files = True
        try:
            if changed or self.files.topLevelItemCount() != len(files):
                self.files.clear()
                self.files.addTopLevelItems([QTreeWidgetItem([f.path, fmt.size(f.size)]) for f in files])
            for n, f in enumerate(files):
                row = self.files.topLevelItem(n)
                row.setText(0, f.path)
                row.setText(1, fmt.size(f.size))
                row.setData(0, USER, f.index)
                row.setData(1, USER, f.done >= f.size)
                row.setText(2, f"{100 * f.done // f.size if f.size else 100}%")
                row.setCheckState(0, Qt.CheckState.Checked if f.wanted else Qt.CheckState.Unchecked)
        finally:
            self._filling_files = False

    def _fill_peers(self, peers):
        while self.peers.topLevelItemCount() > len(peers):
            self.peers.takeTopLevelItem(self.peers.topLevelItemCount() - 1)
        while self.peers.topLevelItemCount() < len(peers):
            self.peers.addTopLevelItem(QTreeWidgetItem())
        for n, p in enumerate(peers):
            row = self.peers.topLevelItem(n)
            values = (p.ip, p.client, fmt.speed(p.down), fmt.speed(p.up), f"{p.progress:.0%}")
            for col, value in enumerate(values):
                row.setText(col, value)

    def _file_checked(self, row, col):
        if col == 0 and not self._filling_files and self._details_key:
            on = row.checkState(0) == Qt.CheckState.Checked
            self.engine.set_wanted(self._details_key, [row.data(0, USER)], on)

    # ---------- adding ----------

    def add_magnet(self):
        d = MagnetDialog(self)
        if d.exec() == QDialog.DialogCode.Accepted:
            self.open_sources(d.links())

    def paste(self):
        text = QGuiApplication.clipboard().text().strip()
        if text.lower().startswith("magnet:"):
            self.open_sources([line.strip() for line in text.splitlines() if line.strip()])

    def pick_files(self):
        names, _ = QFileDialog.getOpenFileNames(self, "Open .torrent files", "", "Torrent files (*.torrent)")
        self.open_sources(names)

    def open_sources(self, sources: list[str]):
        """Magnet links or .torrent paths, from the window, a browser or Explorer."""
        for source in sources:
            self.bring_to_front()
            try:
                if source.lower().startswith("magnet:"):
                    params = lt.parse_magnet_uri(source)
                else:
                    params = lt.load_torrent_buffer(Path(source).read_bytes())
            except (RuntimeError, OSError, ValueError) as e:
                log.info("could not read %r: %s", source, e)
                self._warn("That link or file doesn't work", "It isn't a valid magnet link or .torrent file.")
                continue
            d = AddDialog(self, params, self.prefs.save_dir)
            if d.exec() != QDialog.DialogCode.Accepted:
                continue
            if d.in_order.isChecked():
                params.flags |= lt.torrent_flags.sequential_download
            try:
                key = self.engine.add(params, d.save_dir(), d.wanted())
            except (RuntimeError, OSError) as e:
                self._warn("Couldn't add the torrent", str(e))
                continue
            self.refresh()
            self._select(key)

    def _select(self, key):
        for row in range(self.proxy.rowCount()):
            if self.proxy.index(row, 0).data(ITEM_ROLE).hash == key:
                self.table.selectRow(row)

    def _warn(self, title, text):
        box = QMessageBox(QMessageBox.Icon.Warning, "Clean Torrent", title, parent=self)
        box.setInformativeText(text)
        box.exec()

    def dragEnterEvent(self, e):
        if e.mimeData().hasUrls() or e.mimeData().text().lower().startswith("magnet:"):
            e.acceptProposedAction()

    def dropEvent(self, e):
        mime = e.mimeData()
        sources = [u.toLocalFile() for u in mime.urls() if u.toLocalFile().lower().endswith(".torrent")]
        sources += [u.toString() for u in mime.urls() if u.scheme() == "magnet"]
        if not sources and mime.text().lower().startswith("magnet:"):
            sources = [mime.text().strip()]
        e.acceptProposedAction()
        # Let the drag finish first: a dialog here would freeze the app it came from.
        QTimer.singleShot(0, lambda: self.open_sources(sources))

    # ---------- actions on the selection ----------

    def _each(self, action):
        for i in self.selected():
            action(i.hash)

    def remove_selected(self):
        sel = self.selected()
        if not sel:
            return
        what = f"“{sel[0].name}”" if len(sel) == 1 else f"{len(sel)} torrents"
        box = QMessageBox(QMessageBox.Icon.Question, "Remove", f"Remove {what} from the list?", parent=self)
        box.setTextFormat(Qt.TextFormat.PlainText)
        delete = QCheckBox("Also delete the downloaded files")
        box.setCheckBox(delete)
        yes = box.addButton("Remove", QMessageBox.ButtonRole.AcceptRole)
        box.addButton(QMessageBox.StandardButton.Cancel)
        box.exec()
        if box.clickedButton() is yes:
            for i in sel:
                self.engine.remove(i.hash, delete.isChecked())
            self.refresh()

    def _content_path(self, i: Item) -> Path:
        """The single file, or the folder holding all of them."""
        files = self.engine.files(i.hash)
        return Path(i.save_path) / Path(files[0].path).parts[0] if files else Path(i.save_path)

    def open_folder(self):
        for i in self.selected()[:1]:
            system.show_in_folder(self._content_path(i))

    def open_selected(self):
        for i in self.selected()[:1]:
            path = self._content_path(i)
            if i.finished and path.exists():
                self._open(path)
            else:
                system.show_in_folder(path)

    def _open_file(self, row):
        item = next(iter(self.selected()), None)
        if not item:
            return
        path = Path(item.save_path) / row.text(0)
        if path.exists() and (row.data(1, USER) or item.sequential):
            self._open(path)
        else:
            self.statusBar().showMessage("That file isn't finished yet.", 4000)

    def _open(self, path: Path):
        if path.suffix.lower() in system.RUNNABLE:
            answer = QMessageBox.warning(
                self, "Open this file?",
                f"{path.name} is a program or disk image, and could harm your laptop. "
                "Only open it if you trust where it came from.",
                QMessageBox.StandardButton.Open | QMessageBox.StandardButton.Cancel,
                QMessageBox.StandardButton.Cancel)
            if answer != QMessageBox.StandardButton.Open:
                return
        if not system.open_path(path):
            system.show_in_folder(path)

    def _context_menu(self, pos):
        sel = self.selected()
        if not sel:
            return
        menu = QMenu(self)
        if len(sel) == 1:
            menu.addAction("Open", self.open_selected)
        menu.addActions([self.a_folder, self.a_resume, self.a_pause])
        menu.addSeparator()
        menu.addAction("Find more people", lambda: self._each(self.engine.find_more_peers))
        menu.addAction("Check files again", lambda: self._each(self.engine.recheck))
        menu.addAction("Copy magnet link", lambda: QGuiApplication.clipboard().setText(
            "\n".join(self.engine.magnet(i.hash) for i in sel)))
        menu.addSeparator()
        menu.addAction(self.a_remove)
        menu.exec(self.table.viewport().mapToGlobal(pos))

    # ---------- app ----------

    def open_settings(self):
        d = SettingsDialog(self, self.prefs)
        if d.exec() == QDialog.DialogCode.Accepted:
            d.apply()
            self.save_prefs()
            self.engine.apply_prefs()
            apply_theme(self.prefs.theme)

    def save_prefs(self):
        try:
            self.prefs.save(self.prefs_path)
        except OSError as e:
            self._warn("Couldn't save your settings", str(e))

    def _finished(self, item: Item):
        if self.prefs.notify_done:
            self.tray.showMessage("Download finished", item.name, app_icon())

    def bring_to_front(self):
        self.setWindowState(self.windowState() & ~Qt.WindowState.WindowMinimized)
        self.show()
        self.raise_()
        self.activateWindow()

    def closeEvent(self, e):
        self._state.setValue("geometry", self.saveGeometry())
        self._state.setValue("columns", self.table.horizontalHeader().saveState())
        if self._quitting:
            e.accept()
            return
        e.ignore()
        if self.prefs.close_to_tray and self.tray.isSystemTrayAvailable():
            self.hide()
            if not self.prefs.tray_hint_shown:
                self.prefs.tray_hint_shown = True
                self.save_prefs()
                self.tray.showMessage(
                    "Clean Torrent is still running",
                    "Downloads continue. To stop, right-click this icon and choose Quit.")
        else:
            self.quit()

    def quit(self):
        if self._quitting:
            return
        self._quitting = True
        self.timer.stop()
        self.close()
        self.tray.hide()
        system.keep_awake(False)
        self.engine.stop()
        QApplication.quit()


def apply_theme(theme: str) -> None:
    scheme = {"light": Qt.ColorScheme.Light, "dark": Qt.ColorScheme.Dark}.get(theme, Qt.ColorScheme.Unknown)
    QGuiApplication.styleHints().setColorScheme(scheme)
