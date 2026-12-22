package app.outward.android.vpn

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.*
import android.os.Build
import android.os.ParcelFileDescriptor
import app.outward.android.MainActivity
import app.outward.android.R
import app.outward.android.data.ProfileStore
import app.outward.android.widget.PowerWidget
import app.outward.android.widget.WidgetCommandStore
import app.outward.core.*
import io.nekohasekai.libbox.*
import java.net.InetSocketAddress
import java.security.KeyStore
import java.util.Base64
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.*

class OutwardVpnService : VpnService(), PlatformInterface {
    companion object {
        const val START = "app.outward.START"
        const val STOP = "app.outward.STOP"
        const val RECHECK = "app.outward.RECHECK"
        const val WIDGET = "app.outward.WIDGET"
        const val GENERATION = "generation"
        const val EPOCH = "epoch"
        const val WIDGET_INTENT = "widget_intent"
        const val WIDGET_TICKET = "widget_ticket"
        private const val CHANNEL = "vpn"
        private const val NOTIFICATION_ID = 1
    }

    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val owner = Any()
    private var latestStartId = 0
    private var destroyed = false
    private var profileRequest = 0L
    private var loadingProfile = false
    private var foregroundShown = false
    private val coordinator get() = VpnRuntime.coordinator
    private val routeProbe by lazy { VpnRouteProbe({ cm.activeNetwork?.takeIf {
        cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
    } }, { elapsed -> VpnRuntime.updateMetrics { it.copy(latencyMs = elapsed) } }) }
    private val attemptCancellation = AtomicReference<SessionCancellation?>(null)
    private var serviceStarted = false
    private var telemetry: SessionTelemetry? = null
    private val cm by lazy { getSystemService(ConnectivityManager::class.java) }
    // libbox invokes openTun on an attached Go/JNI thread, cleanup runs on worker.
    // Atomic transfer guarantees visibility and closes each Java-owned FD once.
    private val tun = AtomicReference<ParcelFileDescriptor?>(null)
    private var engine: CommandServer? = null
    @Volatile private var monitor: InterfaceUpdateListener? = null
    private var physicalKey: String? = null
    private val physical by lazy { PhysicalNetworkMonitor(this) { selected, reason ->
        val key = selected?.key ?: reason
        if (physicalKey != key) {
            physicalKey = key
            coordinator.networkChanged(owner, selected != null, reason)
        }
    } }

    override fun onCreate() {
        super.onCreate()
        VpnRuntime.attach(this)
        physical.start()
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL, "VPN", NotificationManager.IMPORTANCE_LOW))
        scope.launch { VpnRuntime.state.collect { state ->
            if (coordinator.ownedBy(owner) && foregroundShown) when (state.stage) {
                SessionStage.WAITING_NETWORK -> showNotification("Ожидание сети")
                SessionStage.VERIFYING -> showNotification(when (state.errorCode) {
                    "FAILOVER_PAUSE" -> "Нет связи · повтор через минуту"
                    "FAILOVER_SWITCH" -> "Проверка резервного подключения…"
                    else -> "Проверка соединения…"
                })
                SessionStage.RECOVERY_FAILED -> showNotification("Связь не восстановлена · VPN активен")
                SessionStage.CONNECTED -> showNotification(when {
                    state.healthUnverified -> "VPN активен · связь не проверена"
                    state.usingBackup -> "Резервный профиль · ${state.profileName}"
                    else -> "Подключено · ${state.profileName}"
                })
                else -> Unit
            }
            if (latestStartId > 0) finishIfIdle()
        } }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        var action = intent?.action
        if (action == START && intent?.hasExtra(EPOCH) == true) {
            if (!foregroundShown && prepare(this) == null) showNotification("Обновление виджета…")
            val state = coordinator.snapshot()
            if (intent.getStringExtra(EPOCH) != state.epoch || intent.getLongExtra(GENERATION, -1) != state.generation) action = null
        }
        if (action == WIDGET) {
            // A cached tap may only refresh state, but getForegroundService still
            // requires the foreground handshake before the temporary service exits.
            if (!foregroundShown && prepare(this) == null) showNotification("Обновление виджета…")
            val state = coordinator.snapshot()
            val selected = runCatching { ProfileStore(this).load() }.getOrNull()
            val expectedEpoch = intent?.getStringExtra(EPOCH).orEmpty()
            val expectedGeneration = intent?.getLongExtra(GENERATION, -1) ?: -1
            val desired = runCatching { WidgetIntent.valueOf(intent?.getStringExtra(WIDGET_INTENT).orEmpty()) }.getOrNull()
            val ticket = if (desired == WidgetIntent.CONNECT) WidgetCommandStore(this).consume(intent?.getStringExtra(WIDGET_TICKET), expectedEpoch, expectedGeneration) else false
            action = when (WidgetCommandResolver.resolve(state, desired, expectedEpoch, expectedGeneration,
                selected != null, prepare(this) == null, ticket)) {
                WidgetAction.CONNECT -> START
                WidgetAction.DISCONNECT, WidgetAction.CANCEL -> STOP
                else -> null
            }
        }
        // A notification from an earlier attempt must not stop the current VPN.
        if (action == STOP && intent?.action != WIDGET && intent?.hasExtra(EPOCH) == true) {
            val state = coordinator.snapshot()
            if (intent.getStringExtra(EPOCH) != state.epoch || intent.getLongExtra(GENERATION, -1) != state.generation) action = null
        }
        when (action) {
            START -> startConnection()
            STOP -> { profileRequest++; loadingProfile = false; WidgetCommandStore(this).invalidate(); coordinator.disconnect(); PowerWidget.updateAll(this); finishIfIdle() }
            RECHECK -> { coordinator.retryRecovery(owner); finishIfIdle() }
            else -> { PowerWidget.updateAll(this); finishIfIdle() }
        }
        return START_NOT_STICKY
    }

    private fun startConnection() {
        if (prepare(this) != null) { finishIfIdle(); return }
        WidgetCommandStore(this).invalidate()
        if (coordinator.isBusy()) {
            if (!coordinator.ownedBy(owner)) showNotification("Отключение…")
            return
        }
        if (loadingProfile) return
        val requestId = ++profileRequest
        loadingProfile = true
        showNotification("Подготовка…")
        VpnRuntime.profileWorker.execute {
            val collection = runCatching { ProfileStore(this).collection() }.getOrNull()
            val dns = runCatching { DnsOptions.parse(app.outward.android.data.PreferencesStore(this).load().dns) }
            main.post {
                if (!destroyed && profileRequest == requestId) {
                    loadingProfile = false
                    val profile = collection?.selected
                    if (profile == null || dns.isFailure) finishIfIdle() else connectProfile(profile, collection.backups, dns.getOrThrow())
                }
            }
        }
    }

    private fun connectProfile(primary: SavedProfile, backups: List<SavedProfile>, dns: List<String>) {
        if (prepare(this) != null) { finishIfIdle(); return }
        val adapter = object : SessionEngine {
            private var profile = primary
            override fun switchProfile(profile: SavedProfile, cancellation: SessionCancellation) {
                cancellation.check()
                cleanup(keepTunnel = true)
                this.profile = profile
                try { start(cancellation) }
                catch (error: Exception) {
                    cleanup(keepTunnel = true)
                    throw error
                }
            }
            override fun start(cancellation: SessionCancellation) {
                attemptCancellation.set(cancellation)
                cancellation.check()
                val parsed = ProfileParser.parse(profile.source)
                updateNetwork()
                val directory = java.io.File(noBackupFilesDir, "engine").apply { mkdirs() }
                Libbox.setup(SetupOptions().apply {
                    basePath = directory.path; workingPath = directory.path
                    tempPath = cacheDir.path; logMaxLines = 64
                })
                val config = ConfigFactory.build(parsed, dns)
                Libbox.checkConfig(config)
                cancellation.check()
                val server = Libbox.newCommandServer(object : CommandServerHandler {
                    override fun serviceStop() { main.post { coordinator.disconnect(owner) } }
                    override fun serviceReload() { main.post { coordinator.disconnect(owner) } }
                    override fun getSystemProxyStatus() = SystemProxyStatus()
                    override fun setSystemProxyEnabled(enabled: Boolean) { check(!enabled) }
                    override fun writeDebugMessage(message: String?) { }
                }, this@OutwardVpnService)
                engine = server
                server.start()
                cancellation.check()
                server.startOrReloadService(config, OverrideOptions())
                serviceStarted = true
                VpnRuntime.updateMetrics { SessionMetrics(monthBytes = it.monthBytes) }
                telemetry = runCatching { SessionTelemetry(this@OutwardVpnService).also { it.start() } }.getOrNull()
                cancellation.check()
            }
            override fun verify(cancellation: SessionCancellation) = routeProbe.verify(cancellation)
            override fun resetNetwork() {
                // Pinned WG does not implement InterfaceUpdateListener. A plain
                // Router.ResetNetwork leaves its UDP socket bound to old Wi-Fi.
                // NetworkPause/Wake runs WG Down/Up, retaining the Android TUN.
                monitor?.updateDefaultInterface("", -1, false, false)
                updateNetwork()
                engine?.resetNetwork()
            }
            override fun isAlive() = serviceStarted && tun.get()?.fileDescriptor?.valid() == true
            override fun cancel() {
                val sockets = routeProbe.takeSockets()
                if (sockets.isNotEmpty()) VpnRuntime.cancellationWorker.execute { sockets.forEach { runCatching { it.close() } } }
            }
            override fun connected() { main.post {
                if (coordinator.ownedBy(owner) && coordinator.snapshot().stage == SessionStage.CONNECTED) {
                    VpnRuntime.updateMetrics { if (it.startedAt == 0L) it.copy(startedAt = android.os.SystemClock.elapsedRealtime()) else it }
                }
            } }
            override fun close() { cleanup() }
            override fun safeFailure(error: Exception): String {
                val secrets = when (val parsed = runCatching { ProfileParser.parse(profile.source) }.getOrNull()) {
                    is VlessProfile -> listOf(parsed.uuid, parsed.publicKey, parsed.shortId)
                    is ShadowsocksProfile -> listOf(parsed.password)
                    is WireGuardProfile -> listOf(parsed.privateKey, parsed.publicKey, parsed.preSharedKey.orEmpty())
                    else -> emptyList()
                }
                return SafeDiagnostics.sanitize(error.message.orEmpty(), secrets + profile.source)
            }
        }
        physicalKey = physical.current?.key
        if (coordinator.connect(primary, owner, adapter, physical.current != null, backups) { main.post { finishIfIdle() } }) {
            if (physical.current == null && physical.unavailableReason == "CAPTIVE_PORTAL") coordinator.networkChanged(owner, false, "CAPTIVE_PORTAL")
            showNotification(if (physical.current == null) "Ожидание сети" else "Подключение…")
        }
    }

    private fun cleanup(keepTunnel: Boolean = false) {
        telemetry?.close(); telemetry = null
        var failed = false
        if (serviceStarted) {
            if (runCatching { engine?.closeService() }.isSuccess) serviceStarted = false else failed = true
        }
        if (!serviceStarted) {
            if (runCatching { engine?.close() }.isSuccess) engine = null else failed = true
        }
        val descriptor = tun.get()
        if (!keepTunnel && descriptor != null) {
            if (runCatching { descriptor.close() }.isSuccess) tun.compareAndSet(descriptor, null) else failed = true
        }
        monitor = null
        if (!failed) attemptCancellation.set(null)
        check(!failed) { "CLEANUP_FAILED" }
    }

    private fun finishIfIdle() {
        if (destroyed) return
        if (!coordinator.isBusy() && !loadingProfile) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            foregroundShown = false
            stopSelfResult(latestStartId)
        } else if (coordinator.ownedBy(owner) && coordinator.snapshot().errorCode == "CLEANUP_FAILED") {
            showNotification("Не удалось остановить VPN")
        }
    }
    override fun onRevoke() { main.post { profileRequest++; loadingProfile = false; WidgetCommandStore(this).invalidate(); coordinator.disconnect(owner); PowerWidget.updateAll(this); finishIfIdle() } }
    override fun onDestroy() {
        destroyed = true
        profileRequest++; loadingProfile = false
        scope.cancel()
        physical.close()
        // Only this instance's attempt may be cancelled; the global queue owns cleanup.
        coordinator.disconnect(owner)
        super.onDestroy()
    }

    private fun showNotification(text: String) {
        val en = app.outward.android.data.PreferencesStore(this).load().language == "en"
        val localized = if (!en) text else when {
            text.startsWith("Подключено · ") -> "Connected · " + text.removePrefix("Подключено · ")
            text.startsWith("Резервный профиль · ") -> "Backup profile · " + text.removePrefix("Резервный профиль · ")
            text == "Нет связи · повтор через минуту" -> "Offline · retrying in a minute"
            text == "Проверка резервного подключения…" -> "Checking backup connection…"
            text == "Подключение…" -> "Connecting…"
            text == "Подготовка…" -> "Preparing…"
            text == "Отключение…" -> "Disconnecting…"
            text == "Обновление виджета…" -> "Updating widget…"
            text == "Ожидание сети" -> "Waiting for network"
            text == "Проверка соединения…" -> "Checking connection…"
            text == "Связь не восстановлена · VPN активен" -> "Recovery failed · VPN active"
            text == "VPN активен · связь не проверена" -> "VPN active · connection unverified"
            else -> "Could not stop VPN"
        }
        val state = coordinator.snapshot()
        val stop = PendingIntent.getService(this, 1, Intent(this, OutwardVpnService::class.java).setAction(STOP)
            .putExtra(EPOCH, state.epoch).putExtra(GENERATION, state.generation)
            .setData(Uri.parse("outward://notification/stop/${state.epoch}/${state.generation}")), PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = android.app.Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_power).setContentTitle("Outward").setContentText(localized).setContentIntent(open).setOngoing(true).addAction(android.app.Notification.Action.Builder(null, if (en) "Disconnect" else "Отключить", stop).build()).build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED)
        else startForeground(NOTIFICATION_ID, notification)
        foregroundShown = true
    }

    private fun updateNetwork() {
        val selected = physical.current
        setUnderlyingNetworks(selected?.let { arrayOf(it.network) } ?: emptyArray())
        val link = selected?.links
        val iface = link?.interfaceName?.let { java.net.NetworkInterface.getByName(it) }
        monitor?.updateDefaultInterface(link?.interfaceName.orEmpty(), iface?.index ?: -1, selected?.metered ?: false, false)
    }

    override fun openTun(options: TunOptions): Int {
        attemptCancellation.get()?.check()
        check(prepare(this) == null)
        // All generated profiles use the same device routes, MTU and DNS stub.
        // libbox duplicates this FD. Only a terminal stop releases Android's copy.
        tun.get()?.let { check(it.fileDescriptor.valid()); return it.fd }
        val builder = Builder().setSession("Outward").setMtu(options.getMTU()).setMetered(false)
        val ipv4 = options.inet4Address
        while (ipv4.hasNext()) { val prefix = ipv4.next(); builder.addAddress(prefix.address(), prefix.prefix()) }
        val ipv6 = options.inet6Address
        while (ipv6.hasNext()) { val prefix = ipv6.next(); builder.addAddress(prefix.address(), prefix.prefix()) }
        builder.addRoute("0.0.0.0", 0).addRoute("::", 0)
        builder.addDnsServer(options.getDNSServerAddress().value)
        val descriptor = builder.establish() ?: error("TUN_UNAVAILABLE")
        if (attemptCancellation.get()?.isCancelled == true) { descriptor.close(); error("CANCELLED") }
        if (!tun.compareAndSet(null, descriptor)) {
            descriptor.close()
            error("TUN_ALREADY_OPEN")
        } // libbox duplicates this FD and owns its copy.
        return descriptor.fd
    }

    override fun autoDetectInterfaceControl(fd: Int) {
        check(protect(fd)) { "UPSTREAM_PROTECT_FAILED" }
        val network = physical.current?.network ?: error("NO_NETWORK")
        ParcelFileDescriptor.fromFd(fd).use { network.bindSocket(it.fileDescriptor) }
    }
    override fun usePlatformAutoDetectInterfaceControl() = true
    override fun useProcFS() = false
    override fun underNetworkExtension() = false
    override fun includeAllNetworks() = false
    override fun readWIFIState(): WIFIState? = null
    override fun clearDNSCache() = Unit
    override fun localDNSTransport(): LocalDNSTransport = PhysicalDnsTransport { physical.current?.network }
    override fun sendNotification(notification: io.nekohasekai.libbox.Notification?) = Unit
    override fun findConnectionOwner(ipProtocol: Int, sourceAddress: String, sourcePort: Int, destinationAddress: String, destinationPort: Int): ConnectionOwner {
        val uid = cm.getConnectionOwnerUid(ipProtocol, InetSocketAddress(sourceAddress, sourcePort), InetSocketAddress(destinationAddress, destinationPort))
        return ConnectionOwner().apply { userId = uid; userName = uid.toString() }
    }
    override fun startDefaultInterfaceMonitor(listener: InterfaceUpdateListener) {
        monitor = listener
        updateNetwork()
    }
    override fun closeDefaultInterfaceMonitor(listener: InterfaceUpdateListener?) { monitor = null }
    override fun getInterfaces(): NetworkInterfaceIterator {
        val interfaces = cm.allNetworks.mapNotNull { network ->
            val caps = cm.getNetworkCapabilities(network) ?: return@mapNotNull null
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) return@mapNotNull null
            val link = cm.getLinkProperties(network) ?: return@mapNotNull null
            val name = link.interfaceName ?: return@mapNotNull null
            val javaInterface = java.net.NetworkInterface.getByName(name) ?: return@mapNotNull null
            io.nekohasekai.libbox.NetworkInterface().apply {
                this.name = name; index = javaInterface.index; setMTU(javaInterface.mtu)
                flags = 1 or 64 or 4096
                addresses = StringValues(link.linkAddresses.map { "${it.address.hostAddress?.substringBefore('%')}/${it.prefixLength}" })
                setDNSServer(StringValues(link.dnsServers.mapNotNull { it.hostAddress }))
                type = when { caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> Libbox.InterfaceTypeWIFI; caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> Libbox.InterfaceTypeCellular; else -> Libbox.InterfaceTypeEthernet }
                metered = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            }
        }.iterator()
        return object : NetworkInterfaceIterator {
            override fun hasNext() = interfaces.hasNext()
            override fun next() = interfaces.next()
        }
    }
    override fun systemCertificates(): StringIterator {
        val store = KeyStore.getInstance("AndroidCAStore").apply { load(null) }
        val certificates = store.aliases().toList().mapNotNull { alias -> store.getCertificate(alias)?.encoded?.let { "-----BEGIN CERTIFICATE-----\n${Base64.getMimeEncoder(64, byteArrayOf(10)).encodeToString(it)}\n-----END CERTIFICATE-----" } }
        return StringValues(certificates)
    }
    private class StringValues(values: List<String>) : StringIterator {
        private val remaining = values.toMutableList()
        override fun hasNext() = remaining.isNotEmpty()
        override fun len() = remaining.size
        override fun next() = remaining.removeAt(0)
    }
}
