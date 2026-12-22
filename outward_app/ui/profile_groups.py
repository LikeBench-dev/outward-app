"""Profile organization in the sidebar and the profiles route."""
from __future__ import annotations

from functools import lru_cache

from PySide6.QtCore import QPoint, QSize, Qt, QTimer
from PySide6.QtGui import QIcon, QPainter, QPen, QPixmap
from PySide6.QtSvg import QSvgRenderer
from PySide6.QtWidgets import (
    QApplication, QCheckBox, QDialog, QFrame, QHBoxLayout, QLabel, QLineEdit,
    QMenu, QMessageBox, QPushButton, QScrollArea, QSizePolicy, QVBoxLayout, QWidget,
)

from outward_app.core.connections import protocol_label_for_link
from outward_app.core.profile_layout import ProfileGroup
from outward_app.ui.country_flags import CountryFlagBadge
from outward_app.ui.i18n import tr
from outward_app.ui.themes import theme_color
from outward_app.ui.widgets import CloseButton, ElidedLabel, MenuButton


_PIN = 'M15 3L21 9L18 10L14 14L14 19L5 10L10 10L14 6Z M9.5 14.5L3 21'
_PATHS = {
    'pin': _PIN, 'pinned': _PIN, 'unpin': _PIN + ' M3 3L21 21',
    'edit': 'M4 15L16 3Q17 2 18 3L21 6Q22 7 21 8L9 20L3 21Z M14 5L19 10',
    'delete': 'M3 6H21 M9 6V3H15V6 M6 6L7 21H17L18 6 M10 10V17 M14 10V17',
    'back': 'M21 12H3 M11 4L3 12L11 20',
    'minus': 'M5 12H19',
    'down': 'M6 9L12 15L18 9',
    'right': 'M9 6L15 12L9 18',
    'sliders': ('M2 5H13 M17 5H22 M2 12H7 M11 12H22 M2 19H13 M17 19H22 '
                'M13 5a2 2 0 1 0 4 0a2 2 0 1 0 -4 0 M7 12a2 2 0 1 0 4 0a2 2 0 1 0 -4 0 '
                'M13 19a2 2 0 1 0 4 0a2 2 0 1 0 -4 0'),
    'grip': 'M8 5h.2 M16 5h.2 M8 12h.2 M16 12h.2 M8 19h.2 M16 19h.2',
}


def icon(name):
    color = theme_color('pin' if name == 'pinned' else 'accent').name()
    return _icon(name, color)


@lru_cache(maxsize=24)
def _icon(name, color):
    fill = color if name == 'pinned' else 'none'
    svg = (f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24">'
           f'<path d="{_PATHS[name]}" stroke="{color}" fill="{fill}" stroke-width="{3 if name == "grip" else 1.8}" '
           'stroke-linecap="round" stroke-linejoin="round"/></svg>')
    pixmap = QPixmap(48, 48)
    pixmap.fill(Qt.GlobalColor.transparent)
    painter = QPainter(pixmap)
    QSvgRenderer(svg.encode()).render(painter)
    painter.end()
    return QIcon(pixmap)


def icon_button(name, title):
    button = QPushButton()
    button.setObjectName('profileMenuButton')
    button.setIcon(icon(name))
    button.setIconSize(QSize(18, 18))
    button.setFixedSize(28, 28)
    button.setToolTip(title)
    button.setAccessibleName(title)
    return button


def pin_badge():
    label = QLabel()
    label.setObjectName('pinBadge')
    label.setPixmap(icon('pinned').pixmap(16, 16))
    label.setAccessibleName(tr('Закреплено'))
    label.setToolTip(label.accessibleName())
    return label


class GroupDialog(QDialog):
    def __init__(self, parent, title, action):
        super().__init__(parent)
        self.setWindowTitle(title)
        self.setWindowFlags(Qt.WindowType.Dialog | Qt.WindowType.FramelessWindowHint)
        self.setAttribute(Qt.WidgetAttribute.WA_TranslucentBackground)
        self.setFixedWidth(480)
        root = QVBoxLayout(self)
        root.setContentsMargins(0, 0, 0, 0)
        panel = QFrame()
        panel.setObjectName('profileDialogPanel')
        root.addWidget(panel)
        layout = QVBoxLayout(panel)
        layout.setContentsMargins(20, 20, 20, 20)
        layout.setSpacing(14)
        header = QHBoxLayout()
        heading = ElidedLabel(title)
        heading.setObjectName('dialogTitle')
        header.addWidget(heading, 1)
        close = CloseButton()
        close.setObjectName('iconButton')
        close.setFixedSize(26, 26)
        close.setAccessibleName(tr('Закрыть'))
        close.clicked.connect(self.reject)
        header.addWidget(close)
        layout.addLayout(header)
        self.body = QVBoxLayout()
        layout.addLayout(self.body)
        self.hint = QLabel()
        self.hint.setObjectName('mutedLabel')
        self.hint.setTextFormat(Qt.TextFormat.PlainText)
        self.hint.setWordWrap(True)
        self.hint.hide()
        layout.addWidget(self.hint)
        actions = QHBoxLayout()
        actions.addStretch()
        cancel = QPushButton(tr('Отмена'))
        cancel.setObjectName('ghostButton')
        cancel.clicked.connect(self.reject)
        actions.addWidget(cancel)
        self.submit = QPushButton(action)
        self.submit.setObjectName('primaryButton')
        self.submit.setDefault(True)
        self.submit.clicked.connect(self.accept)
        actions.addWidget(self.submit)
        layout.addLayout(actions)


class ProfileChoice(QCheckBox):
    def hitButton(self, position):
        return self.rect().contains(position)

    def paintEvent(self, event):
        super().paintEvent(event)
        if self.isChecked():
            painter = QPainter(self)
            painter.setRenderHint(QPainter.RenderHint.Antialiasing)
            painter.setPen(QPen(theme_color('on_primary'), 1.8, Qt.PenStyle.SolidLine, Qt.PenCapStyle.RoundCap))
            center = QPoint(12, self.height() // 2)
            painter.drawPolyline([center + QPoint(-4, 0), center + QPoint(-1, 3), center + QPoint(4, -3)])


class AddProfilesDialog(GroupDialog):
    def __init__(self, window, target, profiles):
        super().__init__(window, tr('Добавить в группу «{0}»', target.name), tr('Добавить'))
        self.target = target
        self.choices = {}
        area = QScrollArea()
        area.setWidgetResizable(True)
        area.setFrameShape(QFrame.Shape.NoFrame)
        area.setObjectName('profileFormScroll')
        area.viewport().setObjectName('profileFormViewport')
        body = QWidget()
        body.setObjectName('groupRows')
        rows = QVBoxLayout(body)
        rows.setContentsMargins(0, 0, 0, 0)
        rows.setSpacing(0)
        area.setWidget(body)
        self.body.addWidget(area)
        layout = window.profile_layout
        for group in [layout.ungrouped, *layout.groups]:
            if group is target:
                continue
            for key in group.profiles:
                profile = profiles[key]
                origin = group.name or tr('Без группы')
                check = ProfileChoice()
                check.setObjectName('profileChoice')
                check.setFixedHeight(38)
                check.setAccessibleName(f'{profile.name}, {origin}')
                check.toggled.connect(self.update_selection)
                self.choices[key] = (check, profile.name, group.name)
                row = QHBoxLayout(check)
                row.setContentsMargins(26, 0, 8, 0)
                row.addWidget(CountryFlagBadge(window._profile_country_code(profile)))
                row.addWidget(ElidedLabel(profile.name), 2)
                if key in layout.pinned:
                    row.addWidget(pin_badge())
                source = ElidedLabel(origin)
                source.setAlignment(Qt.AlignmentFlag.AlignRight | Qt.AlignmentFlag.AlignVCenter)
                source.setObjectName('mutedLabel')
                row.addWidget(source, 1)
                for child in check.findChildren(QLabel):
                    child.setAttribute(Qt.WidgetAttribute.WA_TransparentForMouseEvents)
                rows.addWidget(check)
        area.setFixedHeight(min(7, len(self.choices)) * 38)
        self.update_selection()

    def update_selection(self):
        self.selected = [key for key, (check, _, _) in self.choices.items() if check.isChecked()]
        moved = [(name, source) for check, name, source in self.choices.values() if check.isChecked() and source]
        self.submit.setEnabled(bool(self.selected))
        self.submit.setText(tr('Добавить ({0})', len(self.selected)) if self.selected else tr('Добавить'))
        if len(moved) == 1:
            self.hint.setText(tr('{0} перейдёт из группы «{1}» в «{2}».', *moved[0], self.target.name))
        else:
            self.hint.setText(tr('Профили из других групп будут перемещены.'))
        self.hint.setVisible(bool(moved))
        self.adjustSize()


class Grip(QLabel):
    """Qt keeps the mouse grab until release, even over another card."""
    def __init__(self, page, group, key, name):
        super().__init__()
        self.page, self.group, self.key = page, group, key
        self.setPixmap(icon('grip').pixmap(18, 18))
        self.setFixedSize(24, 28)
        self.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self.setCursor(Qt.CursorShape.OpenHandCursor)
        self.setFocusPolicy(Qt.FocusPolicy.StrongFocus)
        self.setObjectName('profileGrip')
        self.setAccessibleName(tr('Переместить {0}', name))
        self.setToolTip(tr('Перетащите или нажмите Alt + ↑ / ↓'))
        self.start = None
        self.timer = QTimer(self)
        self.timer.setInterval(40)
        self.timer.timeout.connect(self.scroll)

    def mousePressEvent(self, event):
        if event.button() == Qt.MouseButton.LeftButton:
            self.start = event.globalPosition().toPoint()
            self.setCursor(Qt.CursorShape.ClosedHandCursor)

    def mouseMoveEvent(self, event):
        if self.start is None:
            return
        pos = event.globalPosition().toPoint()
        if not self.timer.isActive() and (pos - self.start).manhattanLength() < QApplication.startDragDistance():
            return
        self.pos = self.page.area.viewport().mapFromGlobal(pos)
        self.page.drop_target(self, self.pos)
        if not self.timer.isActive():
            self.timer.start()

    def scroll(self):
        viewport = self.page.area.viewport()
        if viewport.rect().contains(self.pos):
            step = -12 if self.pos.y() < 24 else 12 if self.pos.y() > viewport.height() - 24 else 0
            if step:
                bar = self.page.area.verticalScrollBar()
                bar.setValue(bar.value() + step)
                self.page.drop_target(self, self.pos)

    def cancel(self):
        self.timer.stop()
        self.start = None
        self.page.marker.hide()
        self.setCursor(Qt.CursorShape.OpenHandCursor)

    def mouseReleaseEvent(self, event):
        if event.button() == Qt.MouseButton.LeftButton and self.start is not None:
            pos = self.page.area.viewport().mapFromGlobal(event.globalPosition().toPoint())
            target = self.page.drop_target(self, pos) if self.timer.isActive() else None
            self.cancel()
            if target:
                self.page.move(self, *target)

    def focusOutEvent(self, event):
        self.cancel()
        super().focusOutEvent(event)

    def keyPressEvent(self, event):
        if event.key() == Qt.Key.Key_Escape:
            self.cancel()
        elif event.modifiers() == Qt.KeyboardModifier.AltModifier and event.key() in (Qt.Key.Key_Up, Qt.Key.Key_Down):
            items = self.group.profiles if self.key else self.page.model.groups
            index = items.index(self.key or self.group)
            gap = index + (-1 if event.key() == Qt.Key.Key_Up else 2)
            if 0 <= gap <= len(items):
                self.page.move(self, self.group, gap)
        else:
            super().keyPressEvent(event)


class ProfileGroupsPage(QWidget):
    def __init__(self, window):
        super().__init__()
        self.host = window
        root = QVBoxLayout(self)
        root.setContentsMargins(0, 0, 0, 0)
        root.setSpacing(10)
        header = QHBoxLayout()
        self.back = icon_button('back', tr('На главную'))
        self.back.clicked.connect(lambda: window._set_route('home'))
        header.addWidget(self.back)
        title = QLabel(tr('Профили подключения'))
        title.setObjectName('statusTitle')
        header.addWidget(title, 1)
        self.create = QPushButton(tr('+ Создать группу'))
        self.create.setObjectName('primaryButton')
        self.create.clicked.connect(lambda: self.edit_group())
        header.addWidget(self.create)
        root.addLayout(header)
        hint = QLabel(tr('Перетаскивайте группы и профили, чтобы изменить порядок.'))
        hint.setObjectName('mutedLabel')
        root.addWidget(hint)
        self.area = QScrollArea()
        self.area.setWidgetResizable(True)
        self.area.setFrameShape(QFrame.Shape.NoFrame)
        self.area.setHorizontalScrollBarPolicy(Qt.ScrollBarPolicy.ScrollBarAlwaysOff)
        root.addWidget(self.area, 1)
        self.marker = QFrame(self.area.viewport())
        self.marker.setObjectName('dropMarker')
        self.marker.setAttribute(Qt.WidgetAttribute.WA_TransparentForMouseEvents)
        self.marker.hide()

    def refresh(self):
        self.model = self.host.profile_layout
        self.profiles = {p.id: p for p in self.host.profiles}
        self.back.setIcon(icon('back'))
        offset = self.area.verticalScrollBar().value()
        previous = self.area.takeWidget()
        if previous:
            previous.hide()
            previous.deleteLater()
        body = QWidget()
        layout = QVBoxLayout(body)
        layout.setContentsMargins(0, 4, 4, 2)
        layout.setSpacing(14)
        self.cards = []
        self.grips = {}
        for group in [*self.model.groups, self.model.ungrouped]:
            card = QFrame()
            card.setObjectName('groupCard')
            rows = QVBoxLayout(card)
            rows.setContentsMargins(12, 4, 12, 4)
            rows.setSpacing(0)
            rows.addWidget(self.header(group))
            lines = []
            for key in group.profiles:
                line = self.profile_row(group, key)
                rows.addWidget(line)
                lines.append(line)
            if not lines:
                empty = QLabel(tr('Нет профилей'))
                empty.setObjectName('mutedLabel')
                empty.setContentsMargins(12, 0, 0, 8)
                rows.addWidget(empty)
            self.cards.append((card, group, lines))
            layout.addWidget(card)
        layout.addStretch()
        self.area.setWidget(body)
        self.area.verticalScrollBar().setValue(offset)

    def header(self, group):
        header = QFrame()
        header.setObjectName('groupRows')
        header.setFixedHeight(46)
        row = QHBoxLayout(header)
        row.setContentsMargins(0, 0, 0, 0)
        row.setSpacing(8)
        if group.id:
            grip = Grip(self, group, None, group.name)
            self.grips[group.id, None] = grip
            row.addWidget(grip)
        title = ElidedLabel(group.name or tr('Без группы'))
        title.setObjectName('settingsHeading')
        row.addWidget(title, 1)
        if group.id:
            add = QPushButton(tr('+ Добавить'))
            add.setObjectName('outlineButton')
            add.setAccessibleName(tr('Добавить в группу «{0}»', group.name))
            add.setEnabled(len(group.profiles) < len(self.profiles))
            add.clicked.connect(lambda: self.add_profiles(group))
            row.addWidget(add)
            menu = MenuButton()
            menu.setObjectName('profileMenuButton')
            menu.setFixedSize(28, 28)
            menu.setAccessibleName(tr('Действия с группой «{0}»', group.name))
            menu.clicked.connect(lambda: self.group_menu(group, menu))
            row.addWidget(menu)
        return header

    def profile_row(self, group, key):
        profile = self.profiles[key]
        line = QFrame()
        line.setObjectName('groupLine')
        line.setFixedHeight(39)
        row = QHBoxLayout(line)
        row.setContentsMargins(10, 0, 0, 0)
        row.setSpacing(10)
        grip = Grip(self, group, key, profile.name)
        self.grips[group.id, key] = grip
        row.addWidget(grip)
        row.addWidget(CountryFlagBadge(self.host._profile_country_code(profile)))
        name = ElidedLabel(profile.name)
        name.setSizePolicy(QSizePolicy.Policy.Preferred, QSizePolicy.Policy.Preferred)
        row.addWidget(name)
        if key in self.model.pinned:
            row.addWidget(pin_badge())
        row.addStretch(1)
        protocol = QLabel(protocol_label_for_link(profile.link))
        protocol.setObjectName('mutedLabel')
        protocol.setFixedWidth(174)
        row.addWidget(protocol)
        if group.id:
            remove = icon_button('minus', tr('Убрать из группы'))
            remove.setAccessibleName(tr('Убрать {0} из группы', profile.name))
            remove.clicked.connect(lambda: self.remove(key))
            row.addWidget(remove)
        else:
            row.addSpacing(28)
        return line

    def edit_group(self, group=None):
        dialog = GroupDialog(self.host, tr('Переименовать группу') if group else tr('Создать группу'),
                             tr('Сохранить') if group else tr('Создать'))
        edit = QLineEdit(group.name if group else '')
        edit.setMaxLength(80)
        edit.setAccessibleName(tr('Название группы'))
        edit.setPlaceholderText(edit.accessibleName())
        dialog.body.addWidget(edit)
        taken = {g.name.casefold() for g in self.model.groups if g is not group}
        taken.update(('без группы', 'ungrouped'))

        def validate():
            name = edit.text().strip()
            duplicate = name.casefold() in taken
            dialog.submit.setEnabled(bool(name) and not duplicate)
            dialog.hint.setText(tr('Это название уже используется.'))
            dialog.hint.setVisible(duplicate)
            dialog.adjustSize()

        edit.textChanged.connect(validate)
        validate()
        edit.setFocus()
        edit.selectAll()
        if self.host._exec_profile_dialog(dialog):
            if group:
                group.name = edit.text().strip()
            else:
                group = ProfileGroup(edit.text().strip())
                self.model.groups.append(group)
            self.host.save_profile_layout()
            if (group.id, None) in self.grips:
                self.area.ensureWidgetVisible(self.grips[group.id, None])
        dialog.deleteLater()

    def group_menu(self, group, button):
        menu = QMenu(self)
        rename = menu.addAction(icon('edit'), tr('Переименовать'))
        delete = menu.addAction(icon('delete'), tr('Удалить группу'))
        chosen = menu.exec(button.mapToGlobal(button.rect().bottomLeft()))
        menu.deleteLater()
        if chosen is rename:
            self.edit_group(group)
        elif chosen is delete and QMessageBox.question(
                self, tr('Удалить группу'), tr('Удалить группу «{0}»? Профили останутся в разделе «Без группы».',
                                              group.name)) == QMessageBox.StandardButton.Yes:
            self.model.remove_group(group)
            self.host.save_profile_layout()

    def add_profiles(self, target):
        dialog = AddProfilesDialog(self.host, target, self.profiles)
        if self.host._exec_profile_dialog(dialog):
            self.model.move(dialog.selected, target)
            self.host.save_profile_layout()
        dialog.deleteLater()

    def remove(self, key):
        self.model.move([key], self.model.ungrouped)
        self.host.save_profile_layout()

    def drop_target(self, grip, pos):
        viewport = self.area.viewport()
        if not viewport.rect().contains(pos):
            self.marker.hide()
            return None
        y = self.area.widget().mapFrom(viewport, pos).y()
        if grip.key:
            card, group, lines = next((entry for entry in self.cards if y <= entry[0].geometry().bottom() + 7),
                                      self.cards[-1])
            gap = sum(y > card.y() + line.geometry().center().y() for line in lines)
            top = card.y() + (lines[gap].y() if gap < len(lines) else card.height() - 4)
            inset = 24
        else:
            gap = sum(y > card.geometry().center().y() for card, _, _ in self.cards[:-1])
            top = self.cards[gap][0].y() - 4
            group = grip.group
            inset = 2
        self.marker.setGeometry(inset, top - self.area.verticalScrollBar().value(), viewport.width() - 2 * inset, 2)
        self.marker.show()
        self.marker.raise_()
        return group, gap

    def move(self, grip, target, gap):
        items = target.profiles if grip.key else self.model.groups
        if target is grip.group and gap - items.index(grip.key or grip.group) in (0, 1):
            return
        before = items[gap] if gap < len(items) else None
        if grip.key:
            self.model.move([grip.key], target, before)
        else:
            items.remove(grip.group)
            items.insert(items.index(before) if before else len(items), grip.group)
        self.host.save_profile_layout()
        moved = self.grips.get((target.id, grip.key))
        if moved:
            moved.setFocus()
            self.area.ensureWidgetVisible(moved)
