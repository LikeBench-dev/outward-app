from __future__ import annotations

from pathlib import Path

from outward_app.ui.i18n import tr

from PySide6.QtCore import QSignalBlocker, QSize, Qt, QTimer
from PySide6.QtWidgets import (
    QApplication,
    QButtonGroup,
    QDialog,
    QFrame,
    QHBoxLayout,
    QLabel,
    QComboBox,
    QLineEdit,
    QFileDialog,
    QScrollArea,
    QListWidget,
    QMessageBox,
    QPushButton,
    QVBoxLayout,
)

from outward_app.core.connections import ParsedConnection, parse_connection, sanitize_connection_error
from outward_app.core.countries import country_options, guess_country_code, normalize_country_code
from outward_app.core.models import ConnectionProfile
from outward_app.ui.country_flags import country_icon
from outward_app.ui.widgets import CloseButton, PlusBadge, ElidedLabel, SelectCombo
from outward_app.core.wireguard import MAX_CONFIG_BYTES, is_full_tunnel, validate_probe


class ProfileDialog(QDialog):
    def __init__(self, parent=None, profile: ConnectionProfile | None = None, *, groups=()) -> None:
        super().__init__(parent)
        self.setWindowTitle(tr('Изменить профиль') if profile else tr('Новый профиль'))
        self.setModal(True)
        self.setWindowFlags(Qt.WindowType.Dialog | Qt.WindowType.FramelessWindowHint)
        self.setAttribute(Qt.WidgetAttribute.WA_TranslucentBackground, True)
        self.setFixedWidth(460)
        self.profile = profile
        self.parsed: ParsedConnection | None = None
        self._input_protocol = "vless"
        self._wireguard_text = ""
        self._config_filename = ""
        self.country_options = [(tr('Определить автоматически'), "")] + [(f"{code} {name}", code) for code, name in country_options()]

        root = QVBoxLayout(self)
        root.setContentsMargins(0, 0, 0, 0)

        panel = QFrame()
        panel.setObjectName("profileDialogPanel")
        root.addWidget(panel)

        layout = QVBoxLayout(panel)
        layout.setContentsMargins(24, 24, 24, 22)
        layout.setSpacing(14)

        header = QHBoxLayout()
        header.setSpacing(12)
        badge = PlusBadge()
        title = QLabel(tr('Новый профиль') if profile is None else tr('Редактировать профиль'))
        title.setObjectName("dialogTitle")
        close_button = CloseButton()
        close_button.setObjectName("iconButton")
        close_button.setFixedSize(24, 24)
        close_button.setAccessibleName(tr('Закрыть диалог профиля'))
        close_button.clicked.connect(self.reject)
        header.addWidget(badge)
        header.addWidget(title, 1)
        header.addWidget(close_button)
        layout.addLayout(header)

        self.panel_layout, self.header_layout = layout, header
        self.form = QFrame()
        self.form.setObjectName('profileForm')
        self.form_scroll = QScrollArea()
        self.form_scroll.setObjectName('profileFormScroll')
        self.form_scroll.viewport().setObjectName('profileFormViewport')
        self.form_scroll.setFrameShape(QFrame.Shape.NoFrame)
        self.form_scroll.setWidgetResizable(True)
        self.form_scroll.setHorizontalScrollBarPolicy(Qt.ScrollBarPolicy.ScrollBarAlwaysOff)
        self.form_scroll.setMinimumHeight(100)
        self.form_scroll.setWidget(self.form)
        layout.addWidget(self.form_scroll, 1)
        layout = QVBoxLayout(self.form)
        layout.setContentsMargins(0, 0, 0, 0)
        layout.setSpacing(14)
        self.form_layout = layout

        protocol_label = QLabel(tr('Протокол'))
        protocol_label.setObjectName("fieldLabel")
        layout.addWidget(protocol_label)
        protocol_row = QHBoxLayout()
        protocol_row.setSpacing(8)
        self.protocol_group = QButtonGroup(self)
        self.protocol_buttons = {}
        for protocol, title, available in (
            ('vless', 'VLESS', True), ('shadowsocks', 'SHADOWSOCKS', True),
            ('wireguard', 'WIREGUARD', True), ('trojan', 'TROJAN', False), ('vmess', 'VMESS', False),
        ):
            button = QPushButton(title)
            button.setObjectName('protocolPill')
            button.setCheckable(True)
            button.setEnabled(available)
            if protocol == 'wireguard':
                hint = tr('Доступен. Выберите конфигурационный файл .conf.')
            elif available:
                hint = tr('Доступен. При вводе ссылки протокол определяется автоматически.')
            else:
                hint = tr('Этот протокол пока не поддерживается.')
            button.setToolTip(hint)
            button.setAccessibleName(title)
            button.setAccessibleDescription(hint)
            self.protocol_group.addButton(button)
            self.protocol_buttons[protocol] = button
            protocol_row.addWidget(button)
            button.clicked.connect(lambda _checked=False, value=protocol: self._choose_protocol(value))
        self.protocol_buttons['vless'].setChecked(True)
        layout.addLayout(protocol_row)

        link_label = QLabel(tr('Вставьте ссылку подключения'))
        self.link_label = link_label
        link_label.setObjectName("fieldLabel")
        layout.addWidget(link_label)

        link_frame = QFrame()
        link_frame.setObjectName("inputShell")
        link_layout = QHBoxLayout(link_frame)
        link_layout.setContentsMargins(0, 0, 6, 0)
        link_layout.setSpacing(8)
        self.link_edit = QLineEdit()
        self.link_edit.setObjectName("flatLineEdit")
        self.link_edit.setPlaceholderText(tr('vless://… или ss://…'))
        self.link_edit.setAccessibleName(tr('Ссылка подключения'))
        link_label.setBuddy(self.link_edit)
        self.link_frame = link_frame
        paste_button = QPushButton("⧉")
        paste_button.setObjectName("pasteButton")
        paste_button.setFixedSize(30, 30)
        paste_button.setToolTip(tr('Вставить ссылку из буфера обмена'))
        paste_button.setAccessibleName(tr('Вставить ссылку из буфера обмена'))
        paste_button.clicked.connect(self.paste_link)
        link_layout.addWidget(self.link_edit, 1)
        link_layout.addWidget(paste_button)
        layout.addWidget(link_frame)

        self.file_label = QLabel(tr('Конфигурационный файл WireGuard'))
        self.file_label.setObjectName('fieldLabel')
        layout.addWidget(self.file_label)
        self.file_frame = QFrame()
        self.file_frame.setObjectName('inputShell')
        file_layout = QHBoxLayout(self.file_frame)
        file_layout.setContentsMargins(10, 6, 6, 6)
        file_layout.setSpacing(8)
        self.file_name = ElidedLabel(tr('Файл не выбран'))
        self.file_name.setAccessibleName(tr('Файл WireGuard'))
        self.import_button = QPushButton(tr('Выбрать .conf'))
        self.import_button.setObjectName('ghostButton')
        self.import_button.clicked.connect(self.import_wireguard)
        file_layout.addWidget(self.file_name, 1)
        file_layout.addWidget(self.import_button)
        layout.addWidget(self.file_frame)

        self.probe_label = QLabel(tr('Ресурс проверки раздельного туннеля'))
        self.probe_label.setObjectName('fieldLabel')
        self.probe_edit = QLineEdit()
        self.probe_edit.setPlaceholderText('http://10.0.0.1:8080/health')
        self.probe_edit.setAccessibleName(tr('Ресурс проверки раздельного туннеля'))
        self.probe_edit.setToolTip(tr('Укажите http://IP:порт/путь или https://IP/путь внутри AllowedIPs. Проверяется ответ HTTP; HTTPS также проверяет сертификат.'))
        self.probe_label.setBuddy(self.probe_edit)
        layout.addWidget(self.probe_label)
        layout.addWidget(self.probe_edit)
        self.probe_label.hide()
        self.probe_edit.hide()

        self.summary = QLabel('')
        self.summary.setObjectName('profileSummary')
        self.summary.setTextFormat(Qt.TextFormat.PlainText)
        self.summary.setWordWrap(True)
        self.summary.hide()
        layout.addWidget(self.summary)

        name_label = QLabel(tr('Название профиля'))
        name_label.setObjectName("fieldLabel")
        layout.addWidget(name_label)
        self.name_edit = QLineEdit()
        self.name_edit.setPlaceholderText("HomeServer")
        self.name_edit.setAccessibleName(tr('Название профиля'))
        name_label.setBuddy(self.name_edit)
        layout.addWidget(self.name_edit)

        country_label = QLabel(tr('Страна подключения'))
        country_label.setObjectName("fieldLabel")
        layout.addWidget(country_label)
        self.country_combo = QComboBox()
        self.country_combo.setAccessibleName(tr('Страна подключения'))
        self.country_combo.setIconSize(QSize(24, 18))
        country_label.setBuddy(self.country_combo)
        for label, code in self.country_options:
            self.country_combo.addItem(country_icon(code), label, code)
        layout.addWidget(self.country_combo)

        self.group_combo = None
        if groups and profile is None:
            label = QLabel(tr('Группа (необязательно)'))
            label.setObjectName('fieldLabel')
            self.group_combo = SelectCombo()
            self.group_combo.setSizeAdjustPolicy(QComboBox.SizeAdjustPolicy.AdjustToMinimumContentsLengthWithIcon)
            self.group_combo.setAccessibleName(label.text())
            self.group_combo.currentTextChanged.connect(self.group_combo.setToolTip)
            label.setBuddy(self.group_combo)
            self.group_combo.addItem(tr('Без группы'), '')
            for group in groups:
                self.group_combo.addItem(group.name, group.id)
                self.group_combo.setItemData(self.group_combo.count() - 1, group.name, Qt.ItemDataRole.ToolTipRole)
            layout.addWidget(label)
            layout.addWidget(self.group_combo)

        actions = QHBoxLayout()
        actions.setSpacing(12)
        actions.addStretch(1)
        cancel_button = QPushButton(tr('Отмена'))
        cancel_button.setObjectName("ghostButton")
        submit_button = QPushButton(tr('Сохранить') if profile else tr('Добавить'))
        submit_button.setObjectName("primaryButton")
        cancel_button.clicked.connect(self.reject)
        submit_button.clicked.connect(self.accept)
        actions.addWidget(cancel_button)
        actions.addWidget(submit_button)
        self.panel_layout.addLayout(actions)
        self.actions_layout = actions

        self.validation_timer = QTimer(self)
        self.validation_timer.setSingleShot(True)
        self.validation_timer.setInterval(300)
        self.validation_timer.timeout.connect(lambda: self.validate_link(show_success=False))
        self.link_edit.textChanged.connect(self._link_changed)
        self.probe_edit.textChanged.connect(lambda: self.validation_timer.start())

        if profile:
            self.probe_edit.setText(profile.probe_url)
            self.name_edit.setText(profile.name)
            try:
                wireguard = parse_connection(profile.link).protocol == 'wireguard'
            except ValueError:
                wireguard = profile.protocol == 'wireguard'
            if wireguard:
                self._input_protocol = 'wireguard'
                self._wireguard_text = profile.link
                self._config_filename = profile.config_filename
                self.file_name.setText(self._config_filename or tr('Сохранённая конфигурация'))
            else:
                self.link_edit.setText(profile.link)
            self._set_country(profile.country_code or self._guess_country(profile.name, profile.remark, profile.server))
        self._show_input()
        if profile:
            self.validate_link(show_success=False)
        (self.import_button if self._input_protocol == 'wireguard' else self.link_edit).setFocus()
        self._fit_height()

    def _show_input(self):
        wireguard = self._input_protocol == 'wireguard'
        self.link_label.setVisible(not wireguard)
        self.link_frame.setVisible(not wireguard)
        self.file_label.setVisible(wireguard)
        self.file_frame.setVisible(wireguard)
        self.probe_label.hide()
        self.probe_edit.hide()

    def _choose_protocol(self, protocol):
        self._input_protocol = protocol
        self._select_detected_protocol(protocol)
        self.parsed = None
        self._show_input()
        self.summary.hide()
        self._set_link_error(False)
        if (self._wireguard_text if protocol == 'wireguard' else self.link_edit.text()).strip():
            self.validate_link(show_success=False)
        else:
            self._fit_height()
        (self.import_button if protocol == 'wireguard' else self.link_edit).setFocus()

    def _source_text(self):
        return (self._wireguard_text if self._input_protocol == 'wireguard' else self.link_edit.text()).strip()

    def _fit_height(self):
        self.ensurePolished()
        self.form_layout.activate()
        self.form.setMinimumHeight(self.form_layout.sizeHint().height())
        margins = self.panel_layout.contentsMargins()
        panel_margins = self.panel_layout.parentWidget().contentsMargins()
        height = (self.form_layout.sizeHint().height() + self.header_layout.sizeHint().height()
                  + self.actions_layout.sizeHint().height() + margins.top() + margins.bottom()
                  + 2 * self.panel_layout.spacing() + panel_margins.top() + panel_margins.bottom())
        self.resize(self.width(), min(height, self.screen().availableGeometry().height() - 40))

    def _link_changed(self) -> None:
        self.parsed = None
        self._select_detected_protocol(None)
        self.summary.clear()
        self.summary.hide()
        self._set_link_error(False)
        if self.link_edit.text().strip():
            self.validation_timer.start()
        else:
            self.validation_timer.stop()
        self._fit_height()

    def import_wireguard(self):
        filename, _ = QFileDialog.getOpenFileName(self, tr('Загрузить WireGuard'), '', 'WireGuard (*.conf)')
        if not filename:
            return
        def show_error(reason):
            self.summary.setText(tr('Не удалось загрузить WireGuard: {0}', reason))
            self.summary.show()
            self._fit_height()

        if Path(filename).suffix.lower() != '.conf':
            show_error(tr('Выберите файл с расширением .conf.'))
            return
        try:
            with open(filename, 'rb') as source:
                content = source.read(MAX_CONFIG_BYTES + 1)
        except OSError:
            show_error(tr('Не удалось прочитать файл. Проверьте доступ к нему.'))
            return
        if len(content) > MAX_CONFIG_BYTES:
            show_error(tr('Файл превышает допустимый размер 24 КиБ.'))
            return
        try:
            text = content.decode('utf-8-sig')
        except UnicodeError:
            show_error(tr('Сохраните конфигурацию в кодировке UTF-8.'))
            return
        try:
            from outward_app.core.connections import parse_wireguard_config
            parse_wireguard_config(text)
        except ValueError as exc:
            show_error(sanitize_connection_error(str(exc)).removeprefix('WireGuard: '))
            return
        self._wireguard_text = text
        self._config_filename = Path(filename).name
        self.file_name.setText(self._config_filename)
        self._input_protocol = 'wireguard'
        self._show_input()
        self.validate_link(show_success=False)

    def _select_detected_protocol(self, protocol: str | None) -> None:
        self.protocol_group.setExclusive(False)
        for key, button in self.protocol_buttons.items():
            button.setChecked(key == protocol)
        self.protocol_group.setExclusive(True)

    def _set_link_error(self, invalid: bool) -> None:
        frame = self.file_frame if self._input_protocol == 'wireguard' else self.link_frame
        frame.setProperty('invalid', 'true' if invalid else 'false')
        frame.style().unpolish(frame)
        frame.style().polish(frame)

    def paste_link(self) -> None:
        self.link_edit.setText(QApplication.clipboard().text().strip())

    def _set_country(self, code: str) -> None:
        index = self.country_combo.findData(normalize_country_code(code))
        self.country_combo.setCurrentIndex(index if index >= 0 else 0)

    def _guess_country(self, *parts: str) -> str:
        return guess_country_code(*parts)

    def validate_link(self, show_success: bool = True) -> bool:
        self.validation_timer.stop()
        link = self._source_text()
        self.parsed = None
        try:
            self.parsed = parse_connection(link)
            wg = self.parsed.protocol == 'wireguard'
            if wg and self._input_protocol != 'wireguard':
                raise ValueError(tr('Для WireGuard выберите конфигурационный файл .conf.'))
            self._input_protocol = self.parsed.protocol
            self._show_input()
            if wg:
                split = not is_full_tunnel(self.parsed.data)
                self.probe_label.setVisible(split or bool(self.probe_edit.text().strip()))
                self.probe_edit.setVisible(split or bool(self.probe_edit.text().strip()))
                validate_probe(self.parsed.data, self.probe_edit.text().strip())
        except Exception as exc:
            self.parsed = None
            self._select_detected_protocol('wireguard' if self._input_protocol == 'wireguard' else None)
            if not link:
                reason = tr('Выберите конфигурационный файл .conf.') if self._input_protocol == 'wireguard' else tr('Вставьте ссылку подключения.')
            elif str(exc) == 'Unsupported connection profile format':
                reason = tr('Формат не распознан. Используйте полную ссылку vless://… или ss://….')
            else:
                reason = tr('Проверьте полную ссылку подключения: ') + sanitize_connection_error(str(exc))
            self.summary.setText(reason)
            self.summary.show()
            self._set_link_error(True)
            self._fit_height()
            return False

        self._set_link_error(False)
        self._select_detected_protocol(self.parsed.protocol)
        remark = self.parsed.remark or tr('без описания')
        summary = [
            tr('Протокол: {0}', self.parsed.protocol_label),
            tr('Сервер: {0}:{1}', self.parsed.server, self.parsed.port or '-'),
        ]
        server_name = self.parsed.data.get("server_name")
        if server_name:
            summary.append(f"SNI: {server_name}")
        summary.append(tr('Описание: {0}', remark))
        if self.parsed.protocol == 'wireguard':
            summary = [tr('Сервер: {0}:{1}', self.parsed.server, self.parsed.port),
                       tr('Режим: полный туннель') if is_full_tunnel(self.parsed.data) else tr('Режим: раздельный туннель'),
                       tr('DNS: {0}', ', '.join(self.parsed.data.get('dns', [])) or tr('из настроек приложения'))]
            if len(self.parsed.data['peers']) > 1:
                summary.append(tr('Узлов: {0}', len(self.parsed.data['peers'])))
            if not is_full_tunnel(self.parsed.data):
                summary.append(tr('В TUN идут только AllowedIPs; остальной системный трафик идёт напрямую.'))
        self.summary.setText("\n".join(summary))
        self.summary.show()
        self._fit_height()
        guessed_country = self._guess_country(self.name_edit.text(), remark, self.parsed.server)
        if guessed_country and not self.country_combo.currentData():
            self._set_country(guessed_country)
        if show_success:
            QMessageBox.information(self, tr('Профиль'), tr('Профиль выглядит корректным.'))
        return True
    def accept(self) -> None:
        if not self.validate_link(show_success=False):
            (self.import_button if self._input_protocol == 'wireguard' else self.link_edit).setFocus()
            return

        name = self.name_edit.text().strip()
        if not name:
            name = self.parsed.remark or self.parsed.server or "Connection"
        self.name_edit.setText(name)
        super().accept()

    def build_profile(self) -> ConnectionProfile:
        parsed = self.parsed or parse_connection(self._source_text())
        if self.profile:
            profile = self.profile
            profile.name = self.name_edit.text().strip()
            profile.link = self._source_text()
            profile.remark = parsed.remark or ""
            profile.server = parsed.server or ""
            profile.protocol = parsed.protocol
            profile.country_code = normalize_country_code(str(self.country_combo.currentData() or ""))
            profile.probe_url = self.probe_edit.text().strip() if parsed.protocol == 'wireguard' else ''
            profile.config_filename = self._config_filename if parsed.protocol == 'wireguard' else ''
            return profile
        return ConnectionProfile.create(
            name=self.name_edit.text().strip(),
            link=self._source_text(),
            remark=parsed.remark or "",
            server=parsed.server or "",
            country_code=normalize_country_code(str(self.country_combo.currentData() or "")),
            protocol=parsed.protocol,
            probe_url=self.probe_edit.text().strip() if parsed.protocol == 'wireguard' else '',
            config_filename=self._config_filename if parsed.protocol == 'wireguard' else '',
        )
class LaunchSitesDialog(QDialog):
    def __init__(self, parent=None, sites: list[str] | None = None) -> None:
        super().__init__(parent)
        self.setWindowTitle(tr('Ресурсы для запуска'))
        self.setModal(True)
        self.setWindowFlags(Qt.WindowType.Dialog | Qt.WindowType.FramelessWindowHint)
        self.setAttribute(Qt.WidgetAttribute.WA_TranslucentBackground, True)
        self.setFixedWidth(440)

        root = QVBoxLayout(self)
        root.setContentsMargins(0, 0, 0, 0)

        panel = QFrame()
        panel.setObjectName("profileDialogPanel")
        root.addWidget(panel)

        layout = QVBoxLayout(panel)
        layout.setContentsMargins(24, 24, 24, 22)
        layout.setSpacing(14)

        header = QHBoxLayout()
        header.setSpacing(12)
        badge = PlusBadge()
        title = QLabel(tr('Ресурсы запуска'))
        title.setObjectName("dialogTitle")
        close_button = CloseButton()
        close_button.setObjectName("iconButton")
        close_button.setFixedSize(24, 24)
        close_button.setAccessibleName(tr('Закрыть диалог ресурсов'))
        close_button.clicked.connect(self.reject)
        header.addWidget(badge)
        header.addWidget(title, 1)
        header.addWidget(close_button)
        layout.addLayout(header)

        list_label = QLabel(tr('Добавленные ресурсы'))
        list_label.setObjectName("fieldLabel")
        layout.addWidget(list_label)

        self.site_list = QListWidget()
        self.site_list.setObjectName("launchSiteList")
        self.site_list.setMinimumHeight(150)
        layout.addWidget(self.site_list)

        edit_label = QLabel(tr('Ссылка'))
        edit_label.setObjectName("fieldLabel")
        layout.addWidget(edit_label)
        self.site_edit = QLineEdit()
        self.site_edit.setAccessibleName(tr('Ссылка ресурса'))
        edit_label.setBuddy(self.site_edit)
        self.site_edit.setPlaceholderText("example.com")
        layout.addWidget(self.site_edit)

        edit_actions = QHBoxLayout()
        edit_actions.setSpacing(10)
        add_button = QPushButton(tr('Добавить'))
        add_button.setObjectName("successButton")
        save_button = QPushButton(tr('Сохранить ссылку'))
        save_button.setObjectName("outlineButton")
        delete_button = QPushButton(tr('Удалить'))
        delete_button.setObjectName("dangerButton")
        add_button.clicked.connect(self.add_site)
        save_button.clicked.connect(self.update_site)
        delete_button.clicked.connect(self.delete_site)
        edit_actions.addWidget(add_button)
        edit_actions.addWidget(save_button)
        edit_actions.addWidget(delete_button)
        layout.addLayout(edit_actions)

        save_hint = QLabel(tr('«Готово» сохранит изменения текущей ссылки.'))
        save_hint.setObjectName('mutedLabel')
        save_hint.setWordWrap(True)
        layout.addWidget(save_hint)

        actions = QHBoxLayout()
        actions.setSpacing(12)
        actions.addStretch(1)
        cancel_button = QPushButton(tr('Отмена'))
        cancel_button.setObjectName("ghostButton")
        submit_button = QPushButton(tr('Готово'))
        submit_button.setObjectName("primaryButton")
        cancel_button.clicked.connect(self.reject)
        submit_button.clicked.connect(self.accept)
        actions.addWidget(cancel_button)
        actions.addWidget(submit_button)
        layout.addLayout(actions)

        for site in self._dedupe_sites(sites or ["example.com"]):
            self.site_list.addItem(site)
        self._editing_item = None
        self.site_list.currentRowChanged.connect(self._load_selected_site)
        if self.site_list.count() > 0:
            self.site_list.setCurrentRow(0)

    def _dedupe_sites(self, sites: list[str]) -> list[str]:
        cleaned = []
        for item in sites:
            site = str(item).strip()
            if site and site not in cleaned:
                cleaned.append(site)
        return cleaned or ["example.com"]

    def _sites(self) -> list[str]:
        return [self.site_list.item(index).text() for index in range(self.site_list.count())]

    def _load_selected_site(self, row: int) -> None:
        item = self.site_list.item(row)
        previous = self._editing_item
        if previous is not None and previous is not item and not self._apply_site_edit(previous):
            with QSignalBlocker(self.site_list):
                self.site_list.setCurrentItem(previous)
            return
        self._editing_item = item
        self.site_edit.setText(item.text() if item else "")

    def _select_site(self, row: int) -> None:
        with QSignalBlocker(self.site_list):
            self.site_list.setCurrentRow(row)
        self._editing_item = self.site_list.item(row)
        self.site_edit.setText(self._editing_item.text() if self._editing_item else '')

    def _apply_site_edit(self, item) -> bool:
        site = self._edited_site()
        if not site:
            QMessageBox.warning(self, tr('Ресурсы'), tr('Введите ссылку ресурса или нажмите «Отмена».'))
            self.site_edit.setFocus()
            return False
        if any(self.site_list.item(index) is not item and self.site_list.item(index).text() == site
               for index in range(self.site_list.count())):
            QMessageBox.warning(self, tr('Ресурсы'), tr('Такая ссылка уже есть в списке.'))
            self.site_edit.setFocus()
            return False
        item.setText(site)
        return True

    def _edited_site(self) -> str:
        return self.site_edit.text().strip()

    def add_site(self) -> None:
        site = self._edited_site()
        if not site:
            QMessageBox.warning(self, tr('Ресурсы'), tr('Введите ссылку ресурса.'))
            return
        sites = self._sites()
        if site in sites:
            self._select_site(sites.index(site))
            return
        self.site_list.addItem(site)
        self._select_site(self.site_list.count() - 1)

    def update_site(self) -> None:
        if self._editing_item is not None:
            self._apply_site_edit(self._editing_item)

    def delete_site(self) -> None:
        row = self.site_list.currentRow()
        if row < 0:
            return
        if self.site_list.count() == 1:
            QMessageBox.warning(self, tr('Ресурсы'), tr('Оставьте хотя бы один ресурс в списке.'))
            return
        with QSignalBlocker(self.site_list):
            item = self.site_list.takeItem(row)
        self._editing_item = None
        del item
        self._select_site(min(row, self.site_list.count() - 1))

    def accept(self) -> None:
        if not self._sites():
            QMessageBox.warning(self, tr('Ресурсы'), tr('Добавьте хотя бы один ресурс.'))
            return
        if self._editing_item is not None and not self._apply_site_edit(self._editing_item):
            return
        super().accept()

    def build_sites(self) -> list[str]:
        return self._sites()









