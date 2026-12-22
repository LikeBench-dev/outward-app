"""Shared DNS editor for application defaults and individual connections."""
from PySide6.QtCore import Qt
from PySide6.QtWidgets import QDialog, QFrame, QHBoxLayout, QLabel, QLineEdit, QPushButton, QVBoxLayout

from outward_app.core.dns import DnsSettings
from outward_app.ui.i18n import tr
from outward_app.ui.widgets import SelectCombo


def dns_error(field):
    return {
        'remote': tr('Укажите IP или адрес DNS через VPN, например https://dns.google/dns-query.'),
        'direct': tr('Укажите IP или адрес DNS для прямого подключения либо оставьте поле пустым.'),
        'bootstrap': tr('Для начального DNS нужен IP, например 77.88.8.8 или https://1.1.1.1/dns-query.'),
        'strategy': tr('Выберите приоритет IP.'),
    }[field]


class DnsDialog(QDialog):
    def __init__(self, parent, defaults, connection=None):
        super().__init__(parent)
        title = tr('Общие настройки DNS')
        if connection:
            title = (tr('DNS системного подключения') if connection.kind == 'system'
                     else tr('DNS окна №{0}', connection.number))
        self.setWindowTitle(title)
        self.setWindowFlags(Qt.WindowType.Dialog | Qt.WindowType.FramelessWindowHint)
        self.setAttribute(Qt.WidgetAttribute.WA_TranslucentBackground, True)
        self.setFixedWidth(488)
        root = QVBoxLayout(self)
        root.setContentsMargins(0, 0, 0, 0)
        panel = QFrame()
        panel.setObjectName('profileDialogPanel')
        root.addWidget(panel)
        layout = QVBoxLayout(panel)
        layout.setContentsMargins(24, 22, 24, 22)
        layout.setSpacing(12)
        heading = QLabel(title)
        heading.setObjectName('dialogTitle')
        layout.addWidget(heading)

        self.defaults = defaults
        self.draft = (connection.dns_override if connection else None) or defaults
        self.inherit = None
        if connection:
            row = QHBoxLayout()
            label = QLabel(tr('Использовать общие настройки'))
            self.inherit = parent._make_switch()
            self.inherit.setAccessibleName(label.text())
            label.setBuddy(self.inherit)
            row.addWidget(label, 1)
            row.addWidget(self.inherit)
            layout.addLayout(row)

        self.remote, self.direct, self.bootstrap = QLineEdit(), QLineEdit(), QLineEdit()
        self.remote.setPlaceholderText('https://dns.google/dns-query')
        self.direct.setPlaceholderText(tr('Использовать начальный DNS'))
        self.bootstrap.setPlaceholderText('77.88.8.8')
        self.strategy = SelectCombo()
        for text, value in [(tr('Автоматически'), ''), (tr('Сначала IPv4'), 'prefer_ipv4'),
                            (tr('Сначала IPv6'), 'prefer_ipv6'), (tr('Только IPv4'), 'ipv4_only'),
                            (tr('Только IPv6'), 'ipv6_only')]:
            self.strategy.addItem(text, value)
        self.fields = (self.remote, self.direct, self.bootstrap, self.strategy)
        for widget, name, hint in (
                (self.remote, tr('DNS через VPN'), tr('Для сайтов. Если адресов несколько, используется первый.')),
                (self.direct, tr('Прямой DNS'), tr('Находит адрес сервера VPN до подключения.')),
                (self.bootstrap, tr('Начальный DNS (Bootstrap)'), tr('Находит адрес прямого DNS без VPN. Укажите IP или URL с IP.')),
                (self.strategy, tr('Приоритет IP для прямого подключения'), '')):
            group = QVBoxLayout()
            group.setSpacing(4)
            label = QLabel(name)
            label.setObjectName('fieldLabel')
            label.setBuddy(widget)
            widget.setAccessibleName(name)
            widget.setAccessibleDescription(hint)
            group.addWidget(label)
            group.addWidget(widget)
            if hint:
                caption = QLabel(hint)
                caption.setWordWrap(True)
                caption.setObjectName('mutedLabel')
                group.addWidget(caption)
            layout.addLayout(group)

        note = QLabel(tr('DNS из профиля WireGuard имеет приоритет.') if connection
                      else tr('Чтобы применить изменения, нажмите «Сохранить настройки».'))
        note.setObjectName('mutedLabel')
        note.setWordWrap(True)
        layout.addWidget(note)
        self.error = QLabel()
        self.error.setObjectName('connectionMessage')
        self.error.setProperty('error', True)
        self.error.setWordWrap(True)
        self.error.hide()
        layout.addWidget(self.error)
        actions = QHBoxLayout()
        actions.addStretch()
        cancel = QPushButton(tr('Отмена'))
        cancel.setObjectName('ghostButton')
        cancel.clicked.connect(self.reject)
        save = QPushButton(tr('Сохранить') if connection else tr('Готово'))
        save.setObjectName('primaryButton')
        save.setDefault(True)
        save.clicked.connect(self.accept)
        actions.addWidget(cancel)
        actions.addWidget(save)
        layout.addLayout(actions)
        self._show_values(self.draft)
        if self.inherit:
            self.inherit.toggled.connect(self._toggle)
            self.inherit.setChecked(connection.dns_override is None)

    def _show_values(self, dns):
        for widget, value in zip(self.fields, (dns.remote, dns.direct, dns.bootstrap)):
            widget.setText(value)
            widget.setCursorPosition(0)
        self.strategy.setCurrentIndex(max(0, self.strategy.findData(dns.strategy)))

    def _toggle(self, inherit):
        if inherit:
            self.draft = self._values()
        self._show_values(self.defaults if inherit else self.draft)
        for widget in self.fields:
            widget.setEnabled(not inherit)
        self.error.hide()

    def _values(self):
        return DnsSettings(self.remote.text().strip(), self.direct.text().strip(),
                           self.bootstrap.text().strip(), self.strategy.currentData())

    def accept(self):
        self.selection = None if self.inherit and self.inherit.isChecked() else self._values()
        if self.selection:
            try:
                self.selection.validate()
            except ValueError as exc:
                field = str(exc)
                self.error.setText(dns_error(field))
                self.error.show()
                getattr(self, field).setFocus()
                self.adjustSize()
                return
        super().accept()
