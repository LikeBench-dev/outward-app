package app.outward.android.ui

import android.content.ClipboardManager
import android.content.Context
import android.net.VpnService
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.outward.android.vpn.*
import app.outward.core.*
import kotlinx.coroutines.delay

@Composable fun OutwardApp(model: AppModel, onConnect: () -> Unit, onStop: () -> Unit, onQr: () -> Unit, onFile: () -> Unit, onAppSettings: () -> Unit,
    widgetSetupRequested: Boolean = false, onWidgetSetupHandled: () -> Unit = {}) {
    val ui by model.state.collectAsStateWithLifecycle()
    val session by VpnRuntime.state.collectAsStateWithLifecycle()
    val metrics by VpnRuntime.metrics.collectAsStateWithLifecycle()
    val w = LocalWords.current
    val context = LocalContext.current
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val tabState = rememberSaveableStateHolder()
    var detail by rememberSaveable { mutableStateOf<String?>(null) }
    var permission by remember { mutableStateOf(false) }
    var discard by remember { mutableStateOf(false) }
    LaunchedEffect(widgetSetupRequested, ui.loading) {
        if (widgetSetupRequested && !ui.loading) {
            if (ui.storageError == null && ui.collection.selected == null) {
                tab = 1
                if (ui.draft == null) model.edit()
            } else if (ui.storageError == null && VpnService.prepare(context) != null) permission = true
            else if (ui.draft == null) tab = 0
            onWidgetSetupHandled()
        }
    }
    val snackbar = remember { SnackbarHostState() }
    fun backEditor() { if (ui.draft?.dirty == true) discard = true else model.closeEditor() }
    BackHandler(ui.draft != null || detail != null || tab != 0) {
        if (ui.draft != null) { if (!ui.busy) backEditor() }
        else if (detail != null) detail = null else tab = 0
    }
    LaunchedEffect(ui.error, ui.notice) {
        val message = ui.error?.let { errorText(it, w) } ?: ui.notice?.let { w.t("Профиль сохранён", "Profile saved") }
        if (message != null) { snackbar.showSnackbar(message); model.dismissMessage() }
    }
    if (permission) AlertDialog(onDismissRequest = { permission = false },
        title = { Text(w.t("Разрешение VPN", "VPN permission")) },
        text = { Text(w.t("Outward создаст VPN-соединение для выбранного профиля. Разрешите добавление VPN в системном диалоге.", "Outward will create a VPN connection for your selected profile. Allow it in the system dialog.")) },
        confirmButton = { TextButton(onClick = { permission = false; onConnect() }) { Text(w.t("Продолжить", "Continue")) } },
        dismissButton = { TextButton(onClick = { permission = false }) { Text(w.t("Отмена", "Cancel")) } })
    if (discard) AlertDialog(onDismissRequest = { discard = false }, title = { Text(w.t("Отбросить изменения?", "Discard changes?")) },
        text = { Text(w.t("Несохранённый черновик будет удалён.", "The unsaved draft will be removed.")) },
        confirmButton = { TextButton(onClick = { discard = false; model.closeEditor() }) { Text(w.t("Отбросить", "Discard")) } },
        dismissButton = { TextButton(onClick = { discard = false }) { Text(w.t("Остаться", "Keep editing")) } })
    BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding()) {
        val wide = maxWidth >= 600.dp
        val largeType = LocalDensity.current.fontScale > 1.3f
        val navLabelWidth = maxWidth / 3
        val destinations = listOf(w.t("Подключение", "Connection"), w.t("Профили", "Profiles"), w.t("Настройки", "Settings"))
        val icons = listOf(Icons.Outlined.PowerSettingsNew, Icons.Outlined.Layers, Icons.Outlined.Settings)
        val nav: @Composable (Boolean) -> Unit = { rail ->
            if (rail) NavigationRail(containerColor = MaterialTheme.colorScheme.background, modifier = Modifier.width(108.dp).fillMaxHeight().verticalScroll(rememberScrollState())) {
                destinations.forEachIndexed { index, label -> NavigationRailItem(selected = tab == index, onClick = { tab = index; detail = null }, icon = { Icon(icons[index], null) },
                    label = { Text(label) }, modifier = Modifier.testTag("tab-$index"), colors = NavigationRailItemDefaults.colors(indicatorColor = MaterialTheme.colorScheme.surface)) }
            } else NavigationBar(modifier = Modifier.heightIn(min = if (largeType) 96.dp else 80.dp), containerColor = MaterialTheme.colorScheme.background, tonalElevation = 0.dp, windowInsets = WindowInsets(0)) {
                destinations.forEachIndexed { index, label -> NavigationBarItem(selected = tab == index, onClick = { tab = index; detail = null }, icon = { Icon(icons[index], null) },
                    label = { Text(if (largeType && index == 0) "VPN" else label,
                        modifier = if (largeType) Modifier.requiredWidth(navLabelWidth) else Modifier,
                        textAlign = TextAlign.Center,
                        style = if (largeType) MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.sp) else MaterialTheme.typography.labelMedium) }, modifier = Modifier.testTag("tab-$index").semantics { contentDescription = label },
                    colors = NavigationBarItemDefaults.colors(indicatorColor = MaterialTheme.colorScheme.surface, selectedIconColor = MaterialTheme.colorScheme.onSurface,
                        selectedTextColor = MaterialTheme.colorScheme.onSurface, unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant, unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant)) }
            }
        }
        Row(Modifier.fillMaxSize()) {
            if (wide && ui.draft == null && detail == null) nav(true)
            Scaffold(containerColor = MaterialTheme.colorScheme.background,
                bottomBar = { if (!wide && ui.draft == null && detail == null) { Column { HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant); nav(false) } } },
                snackbarHost = { SnackbarHost(snackbar) }, contentWindowInsets = WindowInsets(0)) { padding ->
                Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
                    Box(Modifier.widthIn(max = 600.dp).fillMaxSize().semantics { paneTitle = if (ui.draft != null) w.t("Импорт профиля", "Profile import") else destinations[tab] }) {
                        when {
                            ui.loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                            ui.draft != null -> CompositionLocalProvider(LocalSaveableStateRegistry provides null) { ProfileEditor(ui.draft!!, ui.busy, model, importBusy = ui.importBusy, onBack = ::backEditor, onQr = onQr, onFile = onFile, onAppSettings = onAppSettings,
                                onPaste = { val clip = context.getSystemService(ClipboardManager::class.java).primaryClip
                                    val text = if (clip != null && clip.itemCount > 0) clip.getItemAt(0).text?.toString() else null
                                    if (text == null) model.importError("INVALID_CONFIG") else model.importText(text)
                                }) }
                            detail != null -> SettingsDetail(detail!!, ui.preferences, ui.collection.selected, ui.busy, model, onBack = { detail = null })
                            else -> tabState.SaveableStateProvider(tab) { when (tab) {
                            0 -> ConnectionScreen(ui, session, metrics,
                                onToggle = { if (session.stage in setOf(SessionStage.OFFLINE, SessionStage.ERROR) && session.errorCode != "CLEANUP_FAILED") {
                                    if (ui.collection.selected == null) { tab = 1; model.edit() }
                                    else if (VpnService.prepare(context) != null) permission = true else onConnect()
                                } else onStop() },
                                onProfiles = { tab = 1 }, onDiagnostics = { detail = "diagnostics" }, onReload = model::refresh,
                                onRecheck = { context.startService(android.content.Intent(context, OutwardVpnService::class.java).setAction(OutwardVpnService.RECHECK)) })
                            1 -> ProfilesScreen(ui, session.profileId, session.profileRevision, model)
                            else -> SettingsScreen(ui.preferences, ui.collection, onDetail = { detail = it })
                            } }
                        }
                    }
                }
            }
        }
    }
}

@Composable fun Grouped(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surface) { Column(content = content) }
}
@Composable fun SettingsRow(title: String, value: String? = null, enabled: Boolean = true, tag: String = "", onClick: (() -> Unit)? = null) {
    val largeType = LocalDensity.current.fontScale > 1.3f
    Row(Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(enabled = enabled, onClick = onClick) else Modifier)
        .testTag(tag).heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (largeType && value != null) Text(value, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        }
        if (!largeType && value != null) { Spacer(Modifier.width(12.dp)); Text(value, Modifier.widthIn(max = 160.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium) }
        if (onClick != null) { Spacer(Modifier.width(8.dp)); Icon(Icons.Outlined.ChevronRight, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}
@Composable fun InsetDivider() = HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)

@Composable private fun ConnectionScreen(ui: AppUiState, state: SessionSnapshot, metrics: SessionMetrics, onToggle: () -> Unit, onProfiles: () -> Unit, onDiagnostics: () -> Unit, onReload: () -> Unit, onRecheck: () -> Unit) {
    val w = LocalWords.current
    val cleanup = state.errorCode == "CLEANUP_FAILED"
    val idle = state.stage in setOf(SessionStage.OFFLINE, SessionStage.ERROR) && !cleanup
    val connected = state.stage == SessionStage.CONNECTED && !state.healthUnverified
    val selected = ui.collection.selected
    val name = if (!idle) state.profileName else selected?.name
    val protocol = if (!idle) state.protocol?.label else selected?.let { ProfileParser.parse(it.source).protocol.label }
    val country = if (!idle) state.profileCountryCode else selected?.countryCode
    val status = when {
        cleanup -> w.t("Не удалось остановить VPN", "Could not stop VPN")
        idle && selected == null -> w.t("Добавьте профиль", "Add a profile")
        connected && state.usingBackup -> w.t("Резервный профиль", "Backup profile")
        connected -> w.t("Подключено", "Connected")
        state.stage == SessionStage.CONNECTED -> w.t("Связь не проверена", "Connection unverified")
        state.stage == SessionStage.WAITING_NETWORK -> w.t("Ожидание сети", "Waiting for network")
        state.stage == SessionStage.RECOVERY_FAILED -> w.t("Связь не восстановлена", "Recovery failed")
        state.stage == SessionStage.STOPPING -> w.t("Отключение…", "Disconnecting…")
        state.errorCode == "FAILOVER_SWITCH" -> w.t("Смена профиля…", "Switching profiles…")
        state.errorCode == "FAILOVER_PAUSE" -> w.t("Нет связи", "Offline")
        state.errorCode == "FAILOVER_GRACE" -> w.t("Восстановление", "Recovering")
        state.stage == SessionStage.VERIFYING -> if (state.recoveryAttempt > 0) w.t("Восстановление", "Recovering") + " · ${state.recoveryAttempt}/3" else w.t("Проверка связи…", "Checking connection…")
        !idle -> w.t("Подключение…", "Connecting…")
        else -> w.t("Не подключено", "Not connected")
    }
    val action = when {
        cleanup -> w.t("Повторить отключение", "Retry disconnect")
        state.stage == SessionStage.STOPPING -> w.t("Отключение…", "Disconnecting…")
        state.tunnelActive || state.stage in setOf(SessionStage.CONNECTED, SessionStage.RECOVERY_FAILED) -> w.t("Отключить", "Disconnect")
        !idle -> w.t("Отменить", "Cancel")
        selected == null -> w.t("Добавить профиль", "Add profile")
        state.stage == SessionStage.ERROR -> w.t("Повторить", "Retry")
        else -> w.t("Подключить", "Connect")
    }
    val color = if (connected) LocalConnected.current else MaterialTheme.colorScheme.onSurfaceVariant
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    val timed = state.tunnelActive && metrics.startedAt > 0
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(timed, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (timed) { now = SystemClock.elapsedRealtime(); delay(1000) }
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(status, style = MaterialTheme.typography.titleLarge, color = if (connected) color else MaterialTheme.colorScheme.onSurface, modifier = Modifier.testTag("vpn-status").semantics { liveRegion = LiveRegionMode.Polite })
        Spacer(Modifier.height(6.dp))
        Text(w.t("VPN для устройства", "Device VPN"), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(28.dp))
        Box(Modifier.size(128.dp).clip(CircleShape)
            .clickable(enabled = state.stage != SessionStage.STOPPING && (!idle || (ui.error == null && ui.storageError == null)),
                role = Role.Button, onClickLabel = action, onClick = onToggle)
            .testTag("vpn-toggle").semantics(mergeDescendants = true) { contentDescription = action; stateDescription = status },
            contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) { drawCircle(color, radius = size.minDimension / 2 - 2.dp.toPx(), style = Stroke(2.dp.toPx())) }
            Icon(Icons.Outlined.PowerSettingsNew, null, Modifier.size(62.dp), tint = color)
            if (state.stage in setOf(SessionStage.PREPARING, SessionStage.CONNECTING, SessionStage.VERIFYING)) CircularProgressIndicator(Modifier.size(128.dp), color = color, strokeWidth = 2.dp)
        }
        Spacer(Modifier.height(28.dp))
        if (idle && selected == null) {
            Text(w.t("Вставьте ссылку, отсканируйте QR или выберите файл.", "Paste a link, scan a QR code or choose a file."), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(20.dp))
        }
        if (name != null) Grouped {
            Row(Modifier.fillMaxWidth().clickable(onClick = onProfiles).heightIn(min = 72.dp).padding(16.dp).testTag("current-profile"), verticalAlignment = Alignment.CenterVertically) {
                CountryFlag(country); Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) { Text(name, style = MaterialTheme.typography.titleMedium); Text(protocol.orEmpty(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                Icon(Icons.Outlined.ChevronRight, null, Modifier.size(20.dp))
            }
        }
        Spacer(Modifier.height(12.dp))
        Grouped {
            val seconds = if ((connected || state.tunnelActive) && metrics.startedAt > 0) ((now - metrics.startedAt).coerceAtLeast(0) / 1000) else null
            SettingsRow(w.t("Сессия", "Session"), seconds?.let { "%02d:%02d:%02d".format(it / 3600, it / 60 % 60, it % 60) } ?: "—")
            InsetDivider()
            SettingsRow(w.t("За месяц", "This month"), if (metrics.trafficAvailable || metrics.monthBytes > 0) byteText(metrics.monthBytes, w) else "—")
        }
        if (connected) { Spacer(Modifier.height(18.dp)); Text(w.t("Последняя проверка связи", "Last connection check") + " · " + (metrics.latencyMs?.let { "$it " + w.t("мс", "ms") } ?: "—"), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (state.stage in setOf(SessionStage.WAITING_NETWORK, SessionStage.RECOVERY_FAILED) || state.healthUnverified) {
            Spacer(Modifier.height(18.dp))
            Text(if (state.errorCode == "FAILOVER_PAUSE") w.t("Профили не ответили. Повторим попытку через минуту.", "No profile responded. Retrying in a minute.")
                else if (state.errorCode == "FAILOVER_SWITCH") w.t("Проверяем соединение через другой профиль.", "Checking the connection through another profile.")
                else if (state.errorCode == "FAILOVER_GRACE") w.t("Проверим текущий профиль ещё раз перед переключением.", "Checking the current profile once more before switching.")
                else if (state.errorCode == "CAPTIVE_PORTAL") w.t("Сеть требует входа. Отключите VPN и войдите через системное уведомление Wi-Fi.", "This network requires sign-in. Disconnect VPN and sign in through the Wi-Fi system notification.")
                else if (!state.tunnelActive) w.t("Подключение начнётся после появления сети.", "The connection will start when a network becomes available.")
                else if (state.stage == SessionStage.RECOVERY_FAILED) w.t("VPN остаётся активным. Проверьте доступность сервера и повторите проверку или отключите VPN.", "VPN stays active. Check server availability, then retry the check or disconnect VPN.")
                else w.t("Связь не подтверждена. VPN остаётся активным; после появления сети приложение проверит подключение.", "The connection is unverified. VPN stays active; the app checks again when a network becomes available."),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (state.stage == SessionStage.RECOVERY_FAILED) {
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = onRecheck, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("vpn-recheck")) { Text(w.t("Проверить снова", "Check again")) }
                TextButton(onClick = onDiagnostics) { Text(w.t("Открыть диагностику", "Open diagnostics")) }
            }
        }
        if (state.stage == SessionStage.ERROR || ui.error != null || ui.storageError != null) {
            Spacer(Modifier.height(18.dp))
            Text(if (cleanup) w.t("Повторите остановку. Новое подключение недоступно, пока ресурсы не освобождены.", "Retry disconnect. A new connection is blocked until resources are released.") else if (ui.storageError != null || ui.error != null) errorText(ui.storageError ?: ui.error, w) else w.t("Связь не подтверждена. Проверьте профиль и доступность сети.", "The connection was not verified. Check the profile and network."), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            if (ui.storageError != null) TextButton(onClick = onReload, enabled = !ui.busy) { Text(w.t("Повторить чтение", "Reload storage")) }
            TextButton(onClick = onDiagnostics) { Text(w.t("Открыть диагностику", "Open diagnostics")) }
        }
    }
}
fun byteText(bytes: Long, w: Words): String {
    val units = if (w.en) listOf("B", "KB", "MB", "GB", "TB") else listOf("Б", "КБ", "МБ", "ГБ", "ТБ")
    var number = bytes.toDouble(); var unit = 0
    while (number >= 1024 && unit < units.lastIndex) { number /= 1024; unit++ }
    return if (unit == 0) "$bytes ${units[unit]}" else String.format(if (w.en) java.util.Locale.US else java.util.Locale.forLanguageTag("ru"), "%.1f %s", number, units[unit])
}
