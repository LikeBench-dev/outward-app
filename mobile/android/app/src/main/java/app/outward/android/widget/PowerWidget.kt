package app.outward.android.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.widget.RemoteViews
import app.outward.android.MainActivity
import app.outward.android.R
import app.outward.android.data.ProfileStore
import app.outward.android.data.PreferencesStore
import app.outward.android.vpn.OutwardVpnService
import app.outward.android.vpn.VpnRuntime
import app.outward.core.SessionStage
import app.outward.core.SessionSnapshot
import app.outward.core.WidgetIntent
import app.outward.core.WidgetAction
import app.outward.core.WidgetCommandResolver
import java.util.concurrent.Executors

class PowerWidget : AppWidgetProvider() {
    companion object {
        const val SETUP = "app.outward.WIDGET_SETUP"
        const val TAP = "app.outward.WIDGET_TAP"
        private val worker = Executors.newSingleThreadExecutor()
        fun updateAll(context: Context) {
            val app = context.applicationContext
            worker.execute {
                val manager = AppWidgetManager.getInstance(app)
                render(app, manager, manager.getAppWidgetIds(ComponentName(app, PowerWidget::class.java)))
            }
        }

        private fun render(context: Context, manager: AppWidgetManager, ids: IntArray, forceSetup: Boolean = false) {
            if (ids.isEmpty()) return
            repeat(3) {
                val state = VpnRuntime.state.value
                val views = createViews(context, state, forceSetup)
                if (state == VpnRuntime.state.value) { ids.forEach { manager.updateAppWidget(it, views) }; return }
            }
            updateAll(context)
        }

        internal fun createViews(context: Context, state: SessionSnapshot = VpnRuntime.state.value, forceSetup: Boolean = false): RemoteViews {
            val preferences = PreferencesStore(context).load()
            val en = preferences.language == "en"
            fun word(ru: String, english: String) = if (en) english else ru
            val connected = state.stage == SessionStage.CONNECTED && !state.healthUnverified
            val profile = runCatching { ProfileStore(context).load() }.getOrNull()
            val idle = state.stage in setOf(SessionStage.OFFLINE, SessionStage.ERROR) && state.errorCode != "CLEANUP_FAILED"
            if (!idle) WidgetCommandStore(context).invalidate()
            val ticket = if (idle && profile != null && VpnService.prepare(context) == null)
                runCatching { WidgetCommandStore(context).issue(state) }.getOrNull() else null
            val setup = forceSetup || (idle && (profile == null || VpnService.prepare(context) != null || ticket == null))
            val pending = if (state.stage == SessionStage.STOPPING) null else if (setup) {
                PendingIntent.getActivity(context, 3, Intent(context, MainActivity::class.java).setAction(SETUP)
                    .setData(Uri.parse("outward://widget/setup/${state.epoch}/${state.generation}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
            } else {
                val desired = if (idle) WidgetIntent.CONNECT else WidgetIntent.TURN_OFF
                val command = Intent(context, PowerWidget::class.java).setAction(TAP).addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                    .putExtra(OutwardVpnService.GENERATION, state.generation).putExtra(OutwardVpnService.EPOCH, state.epoch)
                    .putExtra(OutwardVpnService.WIDGET_INTENT, desired.name).putExtra(OutwardVpnService.WIDGET_TICKET, ticket)
                    .setData(Uri.parse("outward://widget/${desired.name}/${state.epoch}/${state.generation}/${ticket.orEmpty()}"))
                PendingIntent.getBroadcast(context, 4, command, PendingIntent.FLAG_IMMUTABLE)
            }
            val action = when {
                forceSetup -> word("Открыть приложение", "Open app")
                state.errorCode == "CLEANUP_FAILED" -> word("Повторить отключение", "Retry disconnect")
                state.tunnelActive || state.stage in setOf(SessionStage.CONNECTED, SessionStage.RECOVERY_FAILED) -> word("Отключить", "Disconnect")
                state.stage == SessionStage.STOPPING -> word("Отключение", "Disconnecting")
                !idle -> word("Отменить подключение", "Cancel connection")
                setup -> word("Настроить VPN", "Set up VPN")
                state.stage == SessionStage.ERROR -> word("Повторить подключение", "Retry connection")
                else -> word("Подключить", "Connect")
            }
            val status = when (state.stage) {
                SessionStage.CONNECTED -> if (state.healthUnverified) word("Связь не проверена", "Connection unverified") else word("Подключено", "Connected")
                SessionStage.RECOVERY_FAILED -> word("Связь не восстановлена", "Recovery failed")
                SessionStage.STOPPING -> word("Отключение", "Disconnecting")
                SessionStage.PREPARING, SessionStage.CONNECTING -> word("Подключение", "Connecting")
                SessionStage.VERIFYING -> word("Проверка соединения", "Checking connection")
                SessionStage.WAITING_NETWORK -> word("Ожидание сети", "Waiting for network")
                SessionStage.ERROR -> if (state.errorCode == "CLEANUP_FAILED") word("Ошибка остановки", "Disconnect failed") else word("Ошибка подключения", "Connection failed")
                else -> word("Не подключено", "Not connected")
            }
            val busy = !idle && !connected && state.errorCode != "CLEANUP_FAILED"
            val warning = setup || state.stage in setOf(SessionStage.ERROR, SessionStage.RECOVERY_FAILED) || state.healthUnverified
            val background = if (connected) R.drawable.widget_on else R.drawable.widget_off
            val lightInk = Color.parseColor(if (connected) "#167749" else "#62625E")
            val darkInk = Color.parseColor(if (connected) "#58D59B" else "#A8A8A8")
            val dark = preferences.theme == "dark" || (preferences.theme == "system" && context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES)
            return RemoteViews(context.packageName, R.layout.power_widget).apply {
                val fixedBackground = when {
                    preferences.theme == "system" -> background
                    connected && dark -> R.drawable.widget_on_dark
                    connected -> R.drawable.widget_on_light
                    dark -> R.drawable.widget_off_dark
                    else -> R.drawable.widget_off_light
                }
                setInt(R.id.widget_root, "setBackgroundResource", fixedBackground)
                setImageViewResource(R.id.widget_root, when { warning -> R.drawable.ic_widget_warning; busy -> R.drawable.ic_widget_busy; else -> R.drawable.ic_widget_power })
                if (Build.VERSION.SDK_INT >= 31 && preferences.theme == "system") setColorInt(R.id.widget_root, "setColorFilter", lightInk, darkInk)
                else setInt(R.id.widget_root, "setColorFilter", if (dark) darkInk else lightInk)
                val name = (if (!idle) state.profileName else profile?.name) ?: word("Профиль не выбран", "No profile selected")
                setContentDescription(R.id.widget_root, "Outward, $status, $name, $action")
                if (Build.VERSION.SDK_INT >= 30) setCharSequence(R.id.widget_root, "setStateDescription", status)
                setOnClickPendingIntent(R.id.widget_root, pending)
                setBoolean(R.id.widget_root, "setEnabled", pending != null)
            }
        }
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val pending = goAsync()
        worker.execute { try {
            render(context.applicationContext, appWidgetManager, appWidgetManager.getAppWidgetIds(ComponentName(context, PowerWidget::class.java)))
        } finally { pending.finish() } }
    }
    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: android.os.Bundle) = onUpdate(context, manager, intArrayOf(id))
    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == TAP) {
            val pending = goAsync()
            worker.execute { try {
                val app = context.applicationContext
                val state = VpnRuntime.state.value
                val epoch = intent.getStringExtra(OutwardVpnService.EPOCH).orEmpty()
                val generation = intent.getLongExtra(OutwardVpnService.GENERATION, -1)
                val desired = runCatching { WidgetIntent.valueOf(intent.getStringExtra(OutwardVpnService.WIDGET_INTENT).orEmpty()) }.getOrNull()
                val ticket = desired == WidgetIntent.CONNECT && WidgetCommandStore(app).consume(intent.getStringExtra(OutwardVpnService.WIDGET_TICKET), epoch, generation)
                val profile = runCatching { ProfileStore(app).load() }.getOrNull()
                val action = WidgetCommandResolver.resolve(state, desired, epoch, generation, profile != null, VpnService.prepare(app) == null, ticket)
                val command = Intent(app, OutwardVpnService::class.java).putExtra(OutwardVpnService.EPOCH, state.epoch)
                    .putExtra(OutwardVpnService.GENERATION, state.generation)
                when (action) {
                    WidgetAction.CONNECT -> app.startForegroundService(command.setAction(OutwardVpnService.START))
                    WidgetAction.CANCEL, WidgetAction.DISCONNECT -> app.startService(command.setAction(OutwardVpnService.STOP))
                    else -> Unit
                }
                val manager = AppWidgetManager.getInstance(app)
                render(app, manager, manager.getAppWidgetIds(ComponentName(app, PowerWidget::class.java)))
            } catch (_: Exception) {
                // A launcher/OEM may refuse a background service. Keep truthful
                // state and give the next deliberate tap a direct Activity path.
                val manager = AppWidgetManager.getInstance(context)
                runCatching { render(context.applicationContext, manager, manager.getAppWidgetIds(ComponentName(context, PowerWidget::class.java)), true) }
            } finally { pending.finish() } }
        }
        if (intent.action in setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)) {
            val manager = AppWidgetManager.getInstance(context)
            onUpdate(context, manager, manager.getAppWidgetIds(ComponentName(context, PowerWidget::class.java)))
        }
    }
}
