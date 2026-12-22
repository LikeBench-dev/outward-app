package app.outward.android

import android.content.Intent
import android.net.VpnService
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.outward.android.data.ProfileStore
import app.outward.android.vpn.OutwardVpnService
import app.outward.android.vpn.VpnRuntime
import app.outward.android.widget.PowerWidget
import app.outward.core.ProfileParser
import app.outward.core.ProfileProtocol
import app.outward.core.SessionStage
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.net.*

@RunWith(AndroidJUnit4::class)
class VpnSmokeTest {
    @Test fun encryptedProfileRealTunTcpUdpAndCancellation() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val arguments = InstrumentationRegistry.getArguments()
        val port = arguments.getString("serverPort")!!.toInt()
        val markerPort = arguments.getString("markerPort")!!.toInt()
        val password = arguments.getString("password")!!
        val source = arguments.getString("sourceBase64")?.let { java.util.Base64.getDecoder().decode(it).toString(Charsets.UTF_8) }
            ?: "ss://aes-128-gcm:$password@10.0.2.2:$port"
        val profile = ProfileStore(context).save(source, "Local VPN acceptance")
        val backupSource = arguments.getString("backupSource")?.let { java.util.Base64.getDecoder().decode(it).toString(Charsets.UTF_8) }
        val alternate = ProfileStore(context).add(backupSource ?: source, "Alternate saved profile")
        if (backupSource != null) ProfileStore(context).failover(true, listOf(alternate.id))
        assertEquals(profile.id, ProfileStore(context).load()!!.id)
        val ciphertext = java.io.File(context.noBackupFilesDir, "profile.enc").readBytes().toString(Charsets.ISO_8859_1)
        assertFalse(ciphertext.contains(password))
        assertFalse(ciphertext.contains("Local VPN acceptance"))
        assertNull("Grant ACTIVATE_VPN to the test app before running", VpnService.prepare(context))
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        Thread.sleep(1000)
        fun tapWidget(views: android.widget.RemoteViews? = null) {
            instrumentation.runOnMainSync {
                val view = (views ?: PowerWidget.createViews(context)).apply(context, null)
                assertTrue(view.findViewById<android.view.View>(R.id.widget_root).performClick())
            }
        }
        fun tapPower(vararg descriptions: String) {
            fun find(node: android.view.accessibility.AccessibilityNodeInfo?): android.view.accessibility.AccessibilityNodeInfo? {
                if (node == null) return null
                if (node.isClickable && node.contentDescription?.toString() in descriptions) return node
                for (index in 0 until node.childCount) find(node.getChild(index))?.let { return it }
                return null
            }
            val deadline = android.os.SystemClock.elapsedRealtime() + 5000
            while (android.os.SystemClock.elapsedRealtime() < deadline) {
                val node = find(instrumentation.uiAutomation.rootInActiveWindow)
                if (node != null) {
                    assertTrue("Power button click was rejected", node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
                    return
                }
                Thread.sleep(100)
            }
            fail("Accessible power button not found")
        }
        fun tunFdCount() = java.io.File("/proc/self/fd").listFiles().orEmpty().count { file ->
            runCatching { android.system.Os.readlink(file.path).let { it == "/dev/tun" || it == "/dev/net/tun" } }.getOrDefault(false)
        }
        fun awaitTunClosed() {
            val cm = context.getSystemService(ConnectivityManager::class.java)
            fun vpnExists() = cm.allNetworks.any { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true }
            val deadline = android.os.SystemClock.elapsedRealtime() + 5000
            while ((vpnExists() || tunFdCount() != 0) && android.os.SystemClock.elapsedRealtime() < deadline) Thread.sleep(50)
            assertEquals("TUN file descriptor leaked after cleanup", 0, tunFdCount())
            val interfaceExists = NetworkInterface.getByName("tun0") != null
            assertFalse("Android still exposes a VPN network after cleanup; tun0=$interfaceExists; detail=${VpnRuntime.failureDetail}", vpnExists())
        }
        try {
            val cachedStart = PowerWidget.createViews(context)
            val held = java.util.concurrent.CountDownLatch(1)
            val release = java.util.concurrent.CountDownLatch(1)
            VpnRuntime.profileWorker.execute { held.countDown(); release.await(5, java.util.concurrent.TimeUnit.SECONDS) }
            assertTrue(held.await(5, java.util.concurrent.TimeUnit.SECONDS))
            try {
                tapWidget(cachedStart)
                Thread.sleep(200)
                context.startForegroundService(Intent(context, OutwardVpnService::class.java).setAction(OutwardVpnService.WIDGET)
                    .putExtra(OutwardVpnService.WIDGET_INTENT, "TURN_OFF").putExtra(OutwardVpnService.EPOCH, "expired-process").putExtra(OutwardVpnService.GENERATION, -1L))
                Thread.sleep(200)
            } finally { release.countDown() }
            await(SessionStage.CONNECTED, 40_000)
            PowerWidget.createViews(context) // Mint the newer stop command as a real host update would.
            tapWidget(cachedStart)
            Thread.sleep(200)
            assertEquals("A cached connect PendingIntent changed into stop", SessionStage.CONNECTED, VpnRuntime.state.value.stage)
            assertEquals(profile.id, VpnRuntime.state.value.profileId)
            assertEquals(profile.revision, VpnRuntime.state.value.profileRevision)
            val primaryProtocol = ProfileParser.parse(source).protocol
            assertEquals(primaryProtocol, VpnRuntime.state.value.protocol)
            if (backupSource == null) {
                ProfileStore(context).update(profile.id, source, "Edited while connected", profile.revision)
                ProfileStore(context).select(alternate.id)
            }
            assertEquals("Local VPN acceptance", VpnRuntime.state.value.profileName)
            assertEquals(profile.id, VpnRuntime.state.value.profileId)
            assertTrue("FD inspection must see the active TUN", tunFdCount() > 0)
            // TEST-NET destination is routed only by the controlled server to its
            // localhost marker service. Success cannot come from the emulator's direct internet.
            if (primaryProtocol == ProfileProtocol.WIREGUARD && backupSource != null) {
                assertEquals("outward-tun-tcp", markerGet("outward-marker.invalid", markerPort))
            }
            assertEquals("outward-tun-tcp", markerGet("192.0.2.123", markerPort))
            if (backupSource != null) {
                val backupProtocol = ProfileParser.parse(backupSource).protocol
                val cm = context.getSystemService(ConnectivityManager::class.java)
                val network = cm.activeNetwork
                assertNotNull(network)
                assertTrue(cm.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true)
                val generation = VpnRuntime.state.value.generation
                val started = android.os.SystemClock.elapsedRealtime()
                val deadline = started + 45000
                var detected = 0L
                var switching = 0L
                while (android.os.SystemClock.elapsedRealtime() < deadline) {
                    val state = VpnRuntime.state.value
                    assertEquals(generation, state.generation)
                    assertEquals(network, cm.activeNetwork)
                    assertTrue(state.tunnelActive && tunFdCount() > 0)
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (state.healthUnverified && detected == 0L) detected = now
                    if (state.errorCode == "FAILOVER_SWITCH" && switching == 0L) switching = now
                    if (state.usingBackup && state.stage == SessionStage.CONNECTED && !state.healthUnverified) break
                    Thread.sleep(100)
                }
                val verified = android.os.SystemClock.elapsedRealtime()
                val active = VpnRuntime.state.value
                assertTrue("No verified backup: ${active.stage} ${active.errorCode}",
                    active.usingBackup && active.stage == SessionStage.CONNECTED && !active.healthUnverified)
                assertTrue("Recovery window skipped", detected > 0 && switching - detected >= 5800)
                assertEquals(backupProtocol, active.protocol)
                assertEquals(alternate.id, active.profileId)
                assertEquals(profile.id, ProfileStore(context).load()!!.id)
                instrumentation.sendStatus(2, android.os.Bundle().apply {
                    putString("failover", "$primaryProtocol->$backupProtocol detect_ms=${detected - started} " +
                        "grace_ms=${switching - detected} verify_ms=${verified - switching}")
                })
                assertEquals("outward-tun-tcp", markerGet("192.0.2.123", markerPort))
            }
            if (arguments.getString("checkPrivateDns") == "true") {
                assertEquals("outward-tun-tcp", markerGet("outward-marker.invalid", markerPort))
            }
            DatagramSocket().use { socket ->
                socket.soTimeout = 5000
                val payload = "outward-tun-udp".toByteArray()
                socket.send(DatagramPacket(payload, payload.size, InetAddress.getByName("192.0.2.123"), markerPort))
                val reply = DatagramPacket(ByteArray(128), 128)
                socket.receive(reply)
                assertEquals("outward-tun-udp", String(reply.data, 0, reply.length))
            }
            if (backupSource != null) {
                tapWidget()
                await(SessionStage.OFFLINE, 10000)
                awaitTunClosed()
                return
            }
            val metricsDeadline = android.os.SystemClock.elapsedRealtime() + 5000
            fun trafficReady() = VpnRuntime.metrics.value.let { it.trafficAvailable && (it.upload > 0 || it.download > 0) }
            while (!trafficReady() && android.os.SystemClock.elapsedRealtime() < metricsDeadline) Thread.sleep(100)
            assertTrue("Native traffic counters unavailable", VpnRuntime.metrics.value.trafficAvailable)
            assertTrue("Native traffic did not increase", VpnRuntime.metrics.value.upload + VpnRuntime.metrics.value.download > 0)
            assertNotNull("HTTPS latency was not recorded", VpnRuntime.metrics.value.latencyMs)
            // The main screen's icon is the only connect/disconnect control.
            tapPower("Отключить", "Disconnect")
            await(SessionStage.OFFLINE, 10_000); awaitTunClosed()
            tapPower("Подключить", "Connect")
            await(SessionStage.CONNECTED, 40_000)
            assertEquals(alternate.id, VpnRuntime.state.value.profileId)
            assertEquals("outward-tun-tcp", markerGet("192.0.2.123", markerPort))
            instrumentation.uiAutomation.executeShellCommand("input keyevent KEYCODE_HOME").close()
            tapWidget()
            await(SessionStage.OFFLINE, 10_000)
            awaitTunClosed()
            val markerReached = runCatching { markerGet("192.0.2.123", markerPort, 1000) == "outward-tun-tcp" }.getOrDefault(false)
            assertFalse("Marker must not be reachable directly after disconnect", markerReached)
            // Exercise the actual widget RemoteViews/PendingIntent from the background,
            // not just its pure state resolver or a direct service start.
            tapWidget()
            await(SessionStage.CONNECTED, 40_000)
            assertEquals(alternate.id, VpnRuntime.state.value.profileId)
            tapWidget()
            await(SessionStage.OFFLINE, 10_000)
            awaitTunClosed()
            ProfileStore(context).delete(alternate.id)
            assertNull(ProfileStore(context).load())
            ProfileStore(context).select(profile.id)
            arguments.getString("rejectedSourceBase64")?.let { encoded ->
                val rejected = java.util.Base64.getDecoder().decode(encoded).toString(Charsets.UTF_8)
                ProfileStore(context).save(rejected, "Invalid credentials acceptance")
                tapWidget()
                await(SessionStage.ERROR, 45_000)
                awaitTunClosed()
                assertEquals("CONNECTION_FAILED", VpnRuntime.state.value.errorCode)
                assertFalse("Diagnostic contains a source profile", VpnRuntime.failureDetail.orEmpty().contains(rejected))
                // Explicit retry after error must use the current encrypted selection.
                ProfileStore(context).save(source, "Retry acceptance")
                val failedGeneration = VpnRuntime.state.value.generation
                tapWidget()
                val retryDeadline = android.os.SystemClock.elapsedRealtime() + 5000
                while (VpnRuntime.state.value.generation == failedGeneration && android.os.SystemClock.elapsedRealtime() < retryDeadline) Thread.sleep(50)
                assertTrue("Retry command was not accepted", VpnRuntime.state.value.generation > failedGeneration)
                await(SessionStage.CONNECTED, 40_000)
                val current = VpnRuntime.state.value
                context.startForegroundService(Intent(context, OutwardVpnService::class.java).setAction(OutwardVpnService.WIDGET)
                    .putExtra(OutwardVpnService.EPOCH, current.epoch).putExtra(OutwardVpnService.GENERATION, current.generation - 1))
                Thread.sleep(200)
                assertEquals(SessionStage.CONNECTED, VpnRuntime.state.value.stage)
                tapWidget(); await(SessionStage.OFFLINE, 10_000); awaitTunClosed()
                // Cancel during a real unanswered authentication/HTTPS probe.
                ProfileStore(context).save(rejected, "Cancellation acceptance")
                tapWidget(); await(SessionStage.VERIFYING, 15_000)
                context.startService(Intent(context, OutwardVpnService::class.java).setAction(OutwardVpnService.STOP))
                await(SessionStage.OFFLINE, 10_000); awaitTunClosed()
                Thread.sleep(300)
                assertEquals(SessionStage.OFFLINE, VpnRuntime.state.value.stage)
            }
        } finally {
            context.startService(Intent(context, OutwardVpnService::class.java).setAction(OutwardVpnService.STOP))
            ProfileStore(context).save(source, "Local VPN acceptance")
            runCatching { ProfileStore(context).delete(alternate.id) }
        }
    }

    // Raw TEST-NET socket keeps the release HTTP policy intact. Only the owned
    // server can route this marker; production probes still require HTTPS.
    private fun markerGet(host: String, port: Int, timeout: Int = 5000): String = Socket().use { socket ->
        socket.connect(InetSocketAddress(host, port), timeout)
        socket.soTimeout = timeout
        socket.getOutputStream().write("GET / HTTP/1.0\r\nHost: $host\r\nConnection: close\r\n\r\n".toByteArray())
        socket.getInputStream().bufferedReader().readText().substringAfter("\r\n\r\n")
    }

    private fun await(stage: SessionStage, timeout: Long) {
        val deadline = android.os.SystemClock.elapsedRealtime() + timeout
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            if (VpnRuntime.state.value.stage == stage) return
            if (VpnRuntime.state.value.stage == SessionStage.ERROR) fail("VPN failed before $stage: ${VpnRuntime.state.value.errorCode}; ${VpnRuntime.failureDetail}")
            Thread.sleep(100)
        }
        fail("Expected $stage, actual ${VpnRuntime.state.value.stage}")
    }
}
