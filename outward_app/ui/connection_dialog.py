from __future__ import annotations

from outward_app.ui.i18n import tr

from PySide6.QtCore import QModelIndex, QPoint, QSize, Qt, QTimer
from PySide6.QtGui import QPainter, QPen
from PySide6.QtWidgets import (QAbstractItemView, QApplication, QCheckBox, QDialog, QFrame, QGridLayout, QHBoxLayout, QLabel,
                               QListWidget, QListWidgetItem, QPushButton, QSpinBox, QStyle, QStyledItemDelegate,
                               QStyleOptionViewItem, QVBoxLayout)
from outward_app.core.countries import guess_country_code
from outward_app.ui.connection_card import ResourceCombo
from outward_app.ui.country_flags import country_icon
from outward_app.ui.themes import theme_color


class ConnectionDialog(QDialog):
    def __init__(self, parent, title, profiles, selected_id, settings, connection=None, *, system=False, switch_factory=QCheckBox):
        super().__init__(parent)
        self.setWindowTitle(title)
        self.setWindowFlags(Qt.WindowType.Dialog | Qt.WindowType.FramelessWindowHint)
        self.setAttribute(Qt.WidgetAttribute.WA_TranslucentBackground, True)
        self.setFixedWidth(460)
        self.system = system
        root = QVBoxLayout(self)
        root.setContentsMargins(0, 0, 0, 0)
        panel = QFrame()
        panel.setObjectName("profileDialogPanel")
        root.addWidget(panel)
        layout = QVBoxLayout(panel)
        layout.setContentsMargins(24, 24, 24, 22)
        layout.setSpacing(14)
        heading = QLabel(title)
        heading.setWordWrap(True)
        heading.setObjectName("dialogTitle")
        layout.addWidget(heading)
        profile_label = QLabel(tr('Профиль подключения'))
        profile_label.setObjectName("fieldLabel")
        self.profile = ResourceCombo()
        self.profile.setStyleSheet('QComboBox { padding-right: 28px; }')
        self.profile.setAccessibleName(tr('Профиль подключения'))
        for item in profiles:
            self.profile.addItem(item.name, item.id)
        self.profile.setCurrentIndex(max(0, self.profile.findData(selected_id)))
        profile_label.setBuddy(self.profile)
        layout.addWidget(profile_label)
        layout.addWidget(self.profile)
        if not system:
            hint = QLabel(tr('У окна будут собственные HTTP- и SOCKS5-порты. Браузер запускается через SOCKS5 этого окна.'))
            hint.setObjectName("mutedLabel")
            hint.setWordWrap(True)
            layout.addWidget(hint)
            self.fixed = switch_factory()
            self.fixed.setAccessibleName(tr('Закрепить порты вручную'))
            self.fixed.setChecked(connection.fixed_ports if connection else False)
            fixed_row = QHBoxLayout()
            fixed_label = QLabel(tr('Закрепить порты вручную'))
            fixed_label.setBuddy(self.fixed)
            fixed_row.addWidget(fixed_label, 1)
            fixed_row.addWidget(self.fixed)
            layout.addLayout(fixed_row)
            ports = QGridLayout()
            self.http, self.socks = QSpinBox(), QSpinBox()
            for spin, name, value, column in ((self.http, "HTTP Port", connection.http_port if connection else settings.http_port, 0),
                                              (self.socks, "SOCKS5 Port", connection.socks_port if connection else settings.socks_port, 1)):
                spin.setRange(1024, 65535)
                spin.setValue(value)
                spin.setAccessibleName(name)
                label = QLabel(name)
                label.setObjectName("fieldLabel")
                label.setBuddy(spin)
                ports.addWidget(label, 0, column)
                ports.addWidget(spin, 1, column)
                spin.setEnabled(self.fixed.isChecked())
                self.fixed.toggled.connect(spin.setEnabled)
            layout.addLayout(ports)
            hint = QLabel(tr('В автоматическом режиме приложение выберет свободные порты. Закрепленный занятый порт не будет заменен.'))
            hint.setObjectName("mutedLabel")
            hint.setWordWrap(True)
            layout.addWidget(hint)
        self.error = QLabel()
        self.error.setWordWrap(True)
        self.error.setObjectName("connectionMessage")
        self.error.hide()
        layout.addWidget(self.error)
        actions = QHBoxLayout()
        actions.addStretch(1)
        cancel = QPushButton(tr('Отмена'))
        cancel.setObjectName("ghostButton")
        cancel.clicked.connect(self.reject)
        accept = QPushButton(tr('Сохранить') if connection or system else tr('Добавить окно'))
        accept.setObjectName("primaryButton")
        accept.clicked.connect(self.accept)
        actions.addWidget(cancel)
        actions.addWidget(accept)
        layout.addLayout(actions)

    def accept(self):
        if not self.profile.currentData():
            self.error.setText(tr('Добавьте и выберите профиль подключения.'))
            self.error.show()
            return
        if not self.system and self.http.value() == self.socks.value():
            self.error.setText(tr('HTTP и SOCKS5 должны использовать разные порты.'))
            self.error.show()
            return
        super().accept()

    def values(self):
        result = {"profile_id": self.profile.currentData()}
        if not self.system:
            result.update(http_port=self.http.value(), socks_port=self.socks.value(), fixed_ports=self.fixed.isChecked())
        return result


class _ProfileRow(QStyledItemDelegate):
    def paint(self, painter, option, index):
        super().paint(painter, option, index)
        painter.save()
        painter.setRenderHint(QPainter.RenderHint.Antialiasing)
        painter.setPen(QPen(theme_color('muted'), 2.6, Qt.PenStyle.SolidLine, Qt.PenCapStyle.RoundCap))
        for x in (12, 17):
            for y in (-5, 0, 5):
                painter.drawPoint(option.rect.left() + x, option.rect.center().y() + y)
        if index.data(Qt.ItemDataRole.CheckStateRole) == Qt.CheckState.Checked.value:
            opt = QStyleOptionViewItem(option)
            self.initStyleOption(opt, index)
            box = opt.widget.style().subElementRect(QStyle.SubElement.SE_ItemViewItemCheckIndicator, opt, opt.widget)
            painter.setBrush(theme_color('primary'))
            painter.setPen(Qt.PenStyle.NoPen)
            painter.drawRoundedRect(box, 3, 3)
            painter.setPen(QPen(theme_color('on_primary'), 1.7, Qt.PenStyle.SolidLine, Qt.PenCapStyle.RoundCap))
            center = box.center()
            painter.drawPolyline([center + QPoint(-3, 0), center + QPoint(0, 3), center + QPoint(4, -2)])
        painter.restore()


class _ProfileQueue(QListWidget):
    ROW_HEIGHT = 44

    def __init__(self):
        super().__init__()
        self.setObjectName('fallbackList')
        self.setItemDelegate(_ProfileRow(self))
        self.setIconSize(QSize(24, 18))
        self.setHorizontalScrollBarPolicy(Qt.ScrollBarPolicy.ScrollBarAlwaysOff)
        self.setVerticalScrollMode(QAbstractItemView.ScrollMode.ScrollPerPixel)
        self.setUniformItemSizes(True)
        self._pressed = None
        self._drop = None
        self._scroll = QTimer(self, interval=40)
        self._scroll.timeout.connect(self._scroll_edge)
        self.setMouseTracking(True)
        self.setAccessibleName(tr('Порядок переключения'))
        self.setAccessibleDescription(tr('Пробел — отметить профиль. Alt и стрелки вверх или вниз — переместить.'))

    def mousePressEvent(self, event):
        self._cancel_drag()
        pos = event.position().toPoint()
        # Leave the checkbox to Qt. The grip and name move only within this list.
        if event.button() == Qt.MouseButton.LeftButton and self.itemAt(pos) and not 30 <= pos.x() < 54:
            self.setCurrentItem(self.itemAt(pos))
            self._pressed = pos
            return
        super().mousePressEvent(event)

    def mouseMoveEvent(self, event):
        pos = event.position().toPoint()
        if self._pressed is not None and event.buttons() & Qt.MouseButton.LeftButton:
            if self._drop is not None or (pos - self._pressed).manhattanLength() >= QApplication.startDragDistance():
                self.viewport().setCursor(Qt.CursorShape.ClosedHandCursor)
                self._update_drop(pos.y())
                if not self._scroll.isActive():
                    self._scroll.start()
            return
        cursor = Qt.CursorShape.PointingHandCursor if 30 <= pos.x() < 54 else Qt.CursorShape.OpenHandCursor
        self.viewport().setCursor(cursor)
        super().mouseMoveEvent(event)

    def _scroll_edge(self):
        y = self._pointer_y
        step = -10 if y < 24 else 10 if y >= self.viewport().height() - 24 else 0
        if step:
            bar = self.verticalScrollBar()
            bar.setValue(bar.value() + step)
            self._update_drop(y)

    def _update_drop(self, y):
        self._pointer_y = y
        offset = y + self.verticalScrollBar().value() + self.ROW_HEIGHT // 2
        self._drop = max(0, min(self.count(), offset // self.ROW_HEIGHT))
        self.viewport().update()

    def paintEvent(self, event):
        super().paintEvent(event)
        if self._drop is not None:
            y = self._drop * self.ROW_HEIGHT - self.verticalScrollBar().value()
            y = max(1, min(y, self.viewport().height() - 1))
            painter = QPainter(self.viewport())
            painter.setPen(QPen(theme_color('focus'), 2))
            painter.drawLine(4, y, self.viewport().width() - 4, y)
            painter.end()

    def mouseReleaseEvent(self, event):
        if self._pressed is not None and event.button() == Qt.MouseButton.LeftButton:
            if self._drop is not None and self.viewport().rect().contains(event.position().toPoint()):
                self._update_drop(event.position().toPoint().y())
                self._move_to(self._drop)
            self._cancel_drag()
            return
        super().mouseReleaseEvent(event)

    def focusOutEvent(self, event):
        self._cancel_drag()
        super().focusOutEvent(event)

    def _cancel_drag(self):
        self._scroll.stop()
        self._pressed = self._drop = None
        self.viewport().unsetCursor()
        self.viewport().update()

    def _move_to(self, gap):
        row = self.currentRow()
        if row >= 0 and 0 <= gap <= self.count() and gap not in (row, row + 1):
            self.model().moveRow(QModelIndex(), row, QModelIndex(), gap)
            self.scrollToItem(self.currentItem())

    def keyPressEvent(self, event):
        if self._pressed is not None and event.key() == Qt.Key.Key_Escape:
            self._cancel_drag()
            event.accept()
            return
        if event.modifiers() == Qt.KeyboardModifier.AltModifier and event.key() in (Qt.Key.Key_Up, Qt.Key.Key_Down):
            self._move_to(self.currentRow() + (2 if event.key() == Qt.Key.Key_Down else -1))
            event.accept()
            return
        super().keyPressEvent(event)


class FailoverDialog(QDialog):
    def __init__(self, parent, connection, profiles, switch_factory=QCheckBox):
        super().__init__(parent)
        self.setWindowTitle(tr('Резервные профили'))
        self.setWindowFlags(Qt.WindowType.Dialog | Qt.WindowType.FramelessWindowHint)
        self.setAttribute(Qt.WidgetAttribute.WA_TranslucentBackground)
        self.setFixedWidth(460)
        root = QVBoxLayout(self)
        root.setContentsMargins(0, 0, 0, 0)
        panel = QFrame()
        panel.setObjectName('profileDialogPanel')
        root.addWidget(panel)
        layout = QVBoxLayout(panel)
        layout.setContentsMargins(24, 24, 24, 22)
        layout.setSpacing(12)
        title = QLabel(self.windowTitle())
        title.setObjectName('dialogTitle')
        layout.addWidget(title)
        row = QHBoxLayout()
        label = QLabel(tr('Автоматическая смена профиля'))
        self.toggle = switch_factory()
        label.setBuddy(self.toggle)
        self.toggle.setAccessibleName(label.text())
        row.addWidget(label, 1)
        row.addWidget(self.toggle)
        layout.addLayout(row)
        hint = QLabel()
        hint.setWordWrap(True)
        hint.setObjectName('mutedLabel')
        layout.addWidget(hint)
        header = QHBoxLayout()
        self.order_label = QLabel(tr('Порядок переключения'))
        self.order_label.setObjectName('fieldLabel')
        self.count = QLabel()
        self.count.setObjectName('mutedLabel')
        header.addWidget(self.order_label, 1)
        header.addWidget(self.count)
        layout.addLayout(header)
        self.profiles = _ProfileQueue()
        self.order_label.setBuddy(self.profiles)
        available = {p.id: p for p in profiles if p.id != connection.profile_id}
        selected = connection.fallback_profile_ids
        for key in dict.fromkeys([*selected, *available]):
            if key not in available:
                continue
            profile = available[key]
            code = profile.country_code or guess_country_code(profile.name, profile.remark, profile.server)
            item = QListWidgetItem(country_icon(code), profile.name, self.profiles)
            item.setSizeHint(QSize(0, self.profiles.ROW_HEIGHT))
            item.setData(Qt.ItemDataRole.UserRole, key)
            item.setToolTip(item.text())
            item.setCheckState(Qt.CheckState.Checked if key in selected else Qt.CheckState.Unchecked)
        self.profiles.setFixedHeight(self.profiles.ROW_HEIGHT * min(5, len(available)) + 8)
        layout.addWidget(self.profiles)
        actions = QHBoxLayout()
        actions.addStretch()
        cancel = QPushButton(tr('Отмена'))
        cancel.setObjectName('ghostButton')
        cancel.clicked.connect(self.reject)
        self.save = QPushButton(tr('Сохранить'))
        self.save.setObjectName('primaryButton')
        self.save.setDefault(True)
        self.save.clicked.connect(self.accept)
        actions.addWidget(cancel)
        actions.addWidget(self.save)
        layout.addLayout(actions)
        if available:
            hint.setText(tr('После 30 секунд без связи Outward проверит отмеченные профили по очереди. Меняйте порядок перетаскиванием.'))
            self.profiles.setCurrentRow(0)
        else:
            hint.setText(tr('Добавьте ещё один профиль, чтобы использовать его при обрыве связи.'))
            self.profiles.hide()
            self.order_label.hide()
            self.count.hide()
        self.toggle.setEnabled(bool(available))
        self.toggle.setChecked(connection.failover_enabled and bool(available))
        self.toggle.toggled.connect(self._refresh)
        self.profiles.itemChanged.connect(self._refresh)
        self._refresh()
        # adjustSize() can cap a dialog at two thirds of a scaled screen.
        self.ensurePolished()
        self.setMinimumHeight(self.heightForWidth(self.width()))

    def _refresh(self):
        checked = len(self.selected_ids())
        self.count.setText(tr('Выбрано {0} из {1}', checked, self.profiles.count()))
        self.save.setEnabled(not self.toggle.isChecked() or checked > 0)

    def selected_ids(self):
        return [self.profiles.item(i).data(Qt.ItemDataRole.UserRole) for i in range(self.profiles.count())
                if self.profiles.item(i).checkState() == Qt.CheckState.Checked]
