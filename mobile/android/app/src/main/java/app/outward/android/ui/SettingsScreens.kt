package app.outward.android.ui

import android.appwidget.AppWidgetManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.outward.android.BuildConfig
import app.outward.android.data.AppPreferences
import app.outward.android.vpn.VpnRuntime
import app.outward.android.widget.PowerWidget
import app.outward.core.*

@Composable fun SettingsScreen(preferences: AppPreferences, collection: ProfileCollection, onDetail: (String) -> Unit) {
    val w = LocalWords.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        Grouped {
            SettingsRow(w.t("Оформление", "Appearance"), themeName(preferences.theme, w), tag = "settings-theme", onClick = { onDetail("theme") })
            InsetDivider(); SettingsRow(w.t("Язык", "Language"), if (preferences.language == "en") "English" else "Русский", tag = "settings-language", onClick = { onDetail("language") })
        }
        Grouped {
            SettingsRow("DNS", if (preferences.dns.isBlank()) w.t("Через VPN", "Through VPN") else w.t("Свой DNS", "Custom DNS"), tag = "settings-dns", onClick = { onDetail("dns") })
            InsetDivider(); SettingsRow(w.t("Резервные профили", "Backup profiles"),
                if (collection.failoverEnabled) collection.backupIds.size.toString() else w.t("Выкл.", "Off"),
                tag = "settings-failover", onClick = { onDetail("failover") })
            InsetDivider(); SettingsRow(w.t("Поведение VPN", "VPN behavior"), onClick = { onDetail("behavior") })
            InsetDivider(); SettingsRow(w.t("Виджет", "Widget"), w.t("Как добавить", "How to add"), onClick = { onDetail("widget") })
        }
        Grouped {
            SettingsRow(w.t("Диагностика", "Diagnostics"), tag = "settings-diagnostics", onClick = { onDetail("diagnostics") })
            InsetDivider(); SettingsRow(w.t("Конфиденциальность", "Privacy"), onClick = { onDetail("privacy") })
            InsetDivider(); SettingsRow(w.t("О приложении", "About"), onClick = { onDetail("about") })
        }
        Text(w.t("Настройки сети применятся при следующем подключении.", "Network settings apply to the next connection."), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
private fun themeName(value: String, w: Words) = when (value) { "light" -> w.t("Светлое", "Light"); "dark" -> w.t("Тёмное", "Dark"); else -> w.t("Системное", "System") }

@Composable fun SettingsDetail(page: String, preferences: AppPreferences, selected: SavedProfile?, busy: Boolean, model: AppModel, onBack: () -> Unit) {
    val w = LocalWords.current
    val context = LocalContext.current
    val state by VpnRuntime.state.collectAsStateWithLifecycle()
    val events by VpnRuntime.events.collectAsStateWithLifecycle()
    val title = when (page) {
        "failover" -> w.t("Резервные профили", "Backup profiles")
        "theme" -> w.t("Оформление", "Appearance"); "language" -> w.t("Язык", "Language"); "dns" -> "DNS"
        "widget" -> w.t("Виджет", "Widget"); "diagnostics" -> w.t("Диагностика", "Diagnostics")
        "privacy" -> w.t("Конфиденциальность", "Privacy"); "behavior" -> w.t("Поведение VPN", "VPN behavior"); else -> w.t("О приложении", "About")
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack, modifier = Modifier.testTag("detail-back")) { Icon(Icons.Outlined.ArrowBack, w.t("Назад", "Back")) }
            Text(title, style = MaterialTheme.typography.titleMedium)
        }
        if (page == "failover") {
            val ui by model.state.collectAsStateWithLifecycle()
            key(ui.collection.profiles.map { it.id }, ui.collection.selectedId) {
                FailoverScreen(ui.collection, busy, onSave = { enabled, ids -> model.failover(enabled, ids); onBack() })
            }
            return@Column
        }
        Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            when (page) {
                "theme", "language" -> {
                    val options = if (page == "theme") listOf("system", "light", "dark") else listOf("ru", "en")
                    Grouped { options.forEachIndexed { index, value ->
                        val checked = if (page == "theme") preferences.theme == value else preferences.language == value
                        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).selectable(checked, enabled = !busy, role = Role.RadioButton,
                            onClick = { model.preferences(if (page == "theme") preferences.copy(theme = value) else preferences.copy(language = value)) })
                            .padding(horizontal = 12.dp, vertical = 6.dp).testTag("option-$value"), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(checked, onClick = null); Spacer(Modifier.width(12.dp))
                            Text(if (page == "theme") themeName(value, w) else if (value == "en") "English" else "Русский", style = MaterialTheme.typography.bodyLarge)
                        }
                        if (index != options.lastIndex) InsetDivider()
                    } }
                    Text(w.t("Изменение применяется сразу и не прерывает VPN.", "Changes apply immediately without interrupting VPN."), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                "dns" -> {
                    var dns by remember(preferences.dns) { mutableStateOf(preferences.dns) }
                    var error by remember { mutableStateOf(false) }
                    OutlinedTextField(dns, { dns = it.take(512); error = false }, Modifier.fillMaxWidth().testTag("dns-input"),
                        label = { Text(w.t("IP-адреса DNS", "DNS IP addresses")) }, placeholder = { Text("1.1.1.1, 9.9.9.9") }, isError = error)
                    Text(w.t("До четырёх IP-адресов через запятую. Пустое поле — DNS по умолчанию. Пользовательские запросы идут через VPN.", "Up to four comma-separated IP addresses. Leave empty for the default DNS. User queries go through VPN."), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(w.t("DNS из профиля WireGuard имеет приоритет. Без него DNS должен входить в доступные маршруты профиля.", "WireGuard profile DNS takes priority. Without it, DNS must be within the profile's reachable routes."), style = MaterialTheme.typography.bodyMedium)
                    if (error) Text(errorText("INVALID_DNS", w), color = MaterialTheme.colorScheme.error)
                    Button(onClick = {
                        val valid = runCatching { val servers = DnsOptions.parse(dns); selected?.let { DnsOptions.validate(ProfileParser.parse(it.source), servers) } }.isSuccess
                        if (valid) model.preferences(preferences.copy(dns = dns.trim())) else error = true
                    }, enabled = !busy && dns != preferences.dns, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("dns-save")) { Text(w.t("Сохранить", "Save")) }
                    if (state.stage !in setOf(SessionStage.OFFLINE, SessionStage.ERROR)) Text(w.t("Применится при следующем подключении.", "Applies to the next connection."))
                }
                "widget" -> {
                    Text(w.t("Виджет 1×1 подключает заранее выбранный профиль. Повторное нажатие отключает активный VPN.", "The 1×1 widget connects the profile selected in the app. Tap again to disconnect the active VPN."))
                    Grouped { SettingsRow(w.t("Выбранный профиль", "Selected profile"), selected?.name ?: w.t("Не выбран", "Not selected")) }
                    Text(w.t("Нажмите и удерживайте свободное место на домашнем экране → Виджеты → Outward. Добавьте переключатель на экран.", "Touch and hold an empty area on the home screen → Widgets → Outward. Add the switch to your home screen."))
                    val manager = AppWidgetManager.getInstance(context)
                    if (manager.isRequestPinAppWidgetSupported) OutlinedButton(onClick = { manager.requestPinAppWidget(ComponentName(context, PowerWidget::class.java), null, null) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(w.t("Добавить виджет", "Add widget")) }
                }
                "behavior" -> {
                    Text(w.t("При обрыве Outward перепроверит связь и попробует резервные профили по порядку. Если первый резерв доступен, переключение обычно занимает до 30 секунд с момента обрыва. Если все недоступны, Outward повторит попытку через минуту. Вручную вы подключаетесь к основному профилю.", "After a drop, Outward rechecks the connection and tries backups in order. If the first backup is reachable, switching usually takes up to 30 seconds from the outage. If none respond, Outward retries in a minute. Manual connections use the primary profile."))
                    Text(w.t("Один VPN для всего устройства. Подключение запускается вручную из приложения или виджета.", "One VPN for the whole device. Connect manually from the app or widget."))
                    Text(w.t("При обрыве приложение ждёт сеть, сохраняя VPN. После смены сети проверяет связь и делает до трёх попыток восстановления. Если они не помогли, проверку можно повторить вручную.", "After a loss, the app waits for a network while keeping VPN active. On network changes it checks the connection and retries up to three times. If recovery fails, retry the check manually."))
                    Text(w.t("С настроенной автосменой Outward проверяет связь примерно каждые 5 секунд, без неё — раз в минуту. В спящем режиме Android может отложить проверку.", "Outward checks the connection about every 5 seconds with automatic switching enabled and once a minute otherwise. Android may delay checks during sleep."))
                    Text(w.t("Always-on и системный lockdown требуют отдельной проверки и в этой версии не включены.", "Always-on and system lockdown need separate validation and are not enabled in this version."), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                "privacy" -> {
                    Text(w.t("Профили хранятся на устройстве в зашифрованном файле; ключ находится в Android Keystore. Облачной синхронизации и аккаунтов нет.", "Profiles stay in an encrypted file on your device; the key is held by Android Keystore. There is no cloud sync or account."))
                    Text(w.t("QR разбирается локально. Камера нужна только для сканирования. Доступ к файлу выдаётся через системный выбор документа; библиотека файлов целиком не читается.", "QR codes are decoded locally. Camera access is used only for scanning. Files are accessed through the system document picker; the app does not read your entire library."))
                    Text(w.t("Трафик идёт к серверу из выбранного профиля. Для проверки связи приложение использует контрольные HTTPS-запросы; имя VPN-сервера разрешается отдельным bootstrap DNS.", "Traffic goes to the server in your selected profile. Connection checks use HTTPS probes; VPN server names use a separate bootstrap DNS."))
                    Text(w.t("Журнал содержит состояния и коды ошибок. Диагностика передаётся другому приложению только по вашему действию. Секретные исходники не включаются.", "The journal contains states and error codes. Diagnostics are shared only when you choose to share them. Secret profile sources are excluded."))
                }
                "diagnostics" -> {
                    val summary = "Outward Android ${BuildConfig.VERSION_NAME}\nAndroid ${Build.VERSION.RELEASE} / API ${Build.VERSION.SDK_INT}\nsing-box 1.13.14\n${state.stage.name}\n${state.errorCode.orEmpty()}\n${VpnRuntime.failureDetail}\n" + events.joinToString("\n") { "${it.time} ${it.stage} ${it.code.orEmpty()}" }
                    Text(w.t("Сводка не содержит ключей и исходников профилей.", "The summary excludes keys and profile sources."), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(w.t("Журнал текущего процесса", "Current process journal"), style = MaterialTheme.typography.titleSmall)
                    if (state.errorCode != null) Text("${state.errorCode}\n${VpnRuntime.failureDetail}", style = MaterialTheme.typography.bodyMedium)
                    OutlinedButton(onClick = { context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Outward diagnostics", summary)) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(w.t("Скопировать сводку", "Copy summary")) }
                    OutlinedButton(onClick = { context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, summary), w.t("Поделиться сводкой", "Share summary"))) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(w.t("Поделиться сводкой", "Share summary")) }
                    if (events.isEmpty()) Text(w.t("Событий пока нет.", "No events yet."))
                    else Grouped { events.asReversed().forEachIndexed { index, event ->
                        Column(Modifier.fillMaxWidth().padding(16.dp)) {
                            Text(event.stage + event.code?.let { " · $it" }.orEmpty(), style = MaterialTheme.typography.bodyMedium)
                            Text(event.time, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (index != events.lastIndex) InsetDivider()
                    } }
                }
                else -> {
                    Text("Outward", style = MaterialTheme.typography.titleMedium)
                    Text(w.t("Версия", "Version") + " ${BuildConfig.VERSION_NAME}\nsing-box 1.13.14\nAndroid 10+")
                    Text(w.t("Клиент для ваших профилей подключения. Приложение не предоставляет серверы.", "A client for your own connection profiles. The app does not provide servers."))
                    Text(w.t("Компоненты: sing-box (GPL-3.0), ZXing / Android Embedded и AndroidSVG (Apache-2.0). Флаги flag-icons (MIT) включены в приложение.", "Components: sing-box (GPL-3.0), ZXing / Android Embedded and AndroidSVG (Apache-2.0). flag-icons flags (MIT) are bundled."), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("github.com/LikeBench-dev/outward-app", style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}
