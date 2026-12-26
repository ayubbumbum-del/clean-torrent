"""The torrent table."""
from PySide6.QtCore import QAbstractTableModel, QModelIndex, QRectF, QSortFilterProxyModel, Qt
from PySide6.QtGui import QColor, QPainter, QPalette
from PySide6.QtWidgets import QApplication, QStyle, QStyledItemDelegate, QStyleOptionViewItem

from . import fmt
from .engine import Item

ACCENT = QColor("#2E9E78")
BLUE = QColor("#3B82D6")
GREY = QColor("#8A9490")
RED = QColor("#D9534F")

COLUMNS = ["Name", "Size", "Progress", "Status", "Download", "Upload", "People", "Time left", "Added"]
NAME, SIZE, PROGRESS, STATUS, DOWN, UP, PEERS, ETA, ADDED = range(len(COLUMNS))
SORT_ROLE = Qt.ItemDataRole.UserRole
ITEM_ROLE = Qt.ItemDataRole.UserRole + 1


def _text(i: Item, col: int) -> str:
    match col:
        case 0: return i.name
        case 1: return fmt.size(i.total) if i.has_metadata else ""
        case 2: return f"{int(i.progress * 1000) / 10:g}%" if i.has_metadata else ""
        case 3: return i.state
        case 4: return fmt.speed(i.down) if i.down >= 1024 else ""
        case 5: return fmt.speed(i.up) if i.up >= 1024 else ""
        case 6: return str(i.peers) if i.peers else ""
        case 7: return "" if i.finished else fmt.eta(i.total - i.done, i.down)
    return ""


def _sort_key(i: Item, col: int):
    match col:
        case 0: return i.name.casefold()
        case 1: return float(i.total)
        case 2: return i.progress
        case 3: return i.state
        case 4: return i.down
        case 5: return i.up
        case 6: return i.peers
        case 7: return (i.total - i.done) / i.down if i.down and not i.finished else float("inf")
    return i.added


class TorrentModel(QAbstractTableModel):
    def __init__(self, parent=None):
        super().__init__(parent)
        self.rows: list[Item] = []

    def update(self, items: dict[str, Item]) -> None:
        """Change only what's different, so selection and scrolling stay put."""
        for r in range(len(self.rows) - 1, -1, -1):
            if self.rows[r].hash not in items:
                self.beginRemoveRows(QModelIndex(), r, r)
                del self.rows[r]
                self.endRemoveRows()
        known = set()
        for r, old in enumerate(self.rows):
            known.add(old.hash)
            new = items[old.hash]
            if new != old:
                self.rows[r] = new
                self.dataChanged.emit(self.index(r, 0), self.index(r, len(COLUMNS) - 1))
        fresh = [i for k, i in items.items() if k not in known]
        if fresh:
            n = len(self.rows)
            self.beginInsertRows(QModelIndex(), n, n + len(fresh) - 1)
            self.rows += fresh
            self.endInsertRows()

    def rowCount(self, parent=QModelIndex()):
        return 0 if parent.isValid() else len(self.rows)

    def columnCount(self, parent=QModelIndex()):
        return 0 if parent.isValid() else len(COLUMNS)

    def headerData(self, section, orientation, role=Qt.ItemDataRole.DisplayRole):
        if orientation == Qt.Orientation.Horizontal and role == Qt.ItemDataRole.DisplayRole:
            return COLUMNS[section]
        return None

    def data(self, index, role=Qt.ItemDataRole.DisplayRole):
        item, col = self.rows[index.row()], index.column()
        if role == Qt.ItemDataRole.DisplayRole:
            return _text(item, col)
        if role == Qt.ItemDataRole.ToolTipRole:
            return item.error or (item.name if col == NAME else None)
        if role == SORT_ROLE:
            return _sort_key(item, col)
        if role == ITEM_ROLE:
            return item
        if role == Qt.ItemDataRole.ForegroundRole and col == STATUS:
            return RED if item.error else None
        return None


FILTERS = {
    "All": lambda i: True,
    "Downloading": lambda i: not i.finished and not i.paused,
    "Finished": lambda i: i.finished,
    "Paused": lambda i: i.paused and not i.finished,
}


class TorrentFilter(QSortFilterProxyModel):
    def __init__(self, parent=None):
        super().__init__(parent)
        self.setSortRole(SORT_ROLE)
        self.wanted, self.search = "All", ""

    def set_filter(self, wanted: str | None = None, search: str | None = None) -> None:
        self.beginFilterChange()
        if wanted is not None:
            self.wanted = wanted
        if search is not None:
            self.search = search.casefold().strip()
        self.endFilterChange()

    def filterAcceptsRow(self, row, parent):
        item = self.sourceModel().rows[row]
        return FILTERS[self.wanted](item) and self.search in item.name.casefold()

    def lessThan(self, left, right):
        a, b = left.data(SORT_ROLE), right.data(SORT_ROLE)
        if a != b:
            return a < b
        return left.data(ITEM_ROLE).added < right.data(ITEM_ROLE).added


class ProgressDelegate(QStyledItemDelegate):
    """A slim rounded bar with the percentage next to it."""

    def paint(self, painter, option, index):
        opt = QStyleOptionViewItem(option)
        self.initStyleOption(opt, index)
        text, opt.text = opt.text, ""
        style = opt.widget.style() if opt.widget else QApplication.style()
        style.drawControl(QStyle.ControlElement.CE_ItemViewItem, opt, painter, opt.widget)
        item: Item = index.data(ITEM_ROLE)
        painter.save()
        painter.setRenderHint(QPainter.RenderHint.Antialiasing)
        text_w = 48
        r = opt.rect
        bar = QRectF(r.x() + 8, r.center().y() - 2.5, max(10, r.width() - text_w - 16), 6)
        color = RED if item.error else ACCENT if item.finished else GREY if item.paused else BLUE
        track = opt.palette.color(QPalette.ColorRole.Text)
        track.setAlpha(35)
        painter.setPen(Qt.PenStyle.NoPen)
        painter.setBrush(track)
        painter.drawRoundedRect(bar, 3, 3)
        if item.progress > 0:
            painter.setBrush(color)
            painter.drawRoundedRect(QRectF(bar.x(), bar.y(), max(6, bar.width() * item.progress), 6), 3, 3)
        painter.setPen(opt.palette.color(QPalette.ColorRole.Text))
        painter.drawText(QRectF(r.right() - text_w, r.y(), text_w - 6, r.height()),
                         Qt.AlignmentFlag.AlignVCenter | Qt.AlignmentFlag.AlignRight, text)
        painter.restore()
