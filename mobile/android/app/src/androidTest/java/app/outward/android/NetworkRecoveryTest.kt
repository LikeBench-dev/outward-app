package app.outward.android

import android.content.Intent
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.outward.android.data.*
import app.outward.android.vpn.*
import app.outward.android.widget.PowerWidget
import app.outward.core.SessionStage
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.*

/** Owned AVD only: real network toggles, retained TUN and controlled backend loss. */
@RunWith(AndroidJUnit4::class)
class NetworkRecoveryTest {
    @Test fun physicalTransitionsOutageAndRepeatedCleanup() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val args = InstrumentationRegistry.getArguments()
        val port = args.getString("markerPort")!!.toInt()
        val source = java.util.Base64.getDecoder().decode(args.getString("sourceBase64")).toString(Charsets.UTF_8)
        val cycles = args.getString("cycles", "3")!!.toInt()
        val bootstrapHostname = args.getString("bootstrapHostname").orEmpty()
        val stressOnly = args.getString("stressOnly") == "true"
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val prefs = PreferencesStore(context).load()
        fun shell(command: String): String = instrumentation.uiAutomation.executeShellCommand(command).use {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText()
        }
        fun await(timeout: Long = 45000, condition: () -> Boolean) {
            val until = SystemClock.elapsedRealtime() + timeout
            while (!condition() && SystemClock.elapsedRealtime() < until) Thread.sleep(50)
            assertTrue("Timed out; state=${VpnRuntime.state.value.stage}; code=${VpnRuntime.state.value.errorCode}; detail=${VpnRuntime.failureDetail}", condition())
        }
        fun stage(stage: SessionStage, timeout: Long = 45000) = await(timeout) { VpnRuntime.state.value.stage == stage && (stage != SessionStage.CONNECTED || !VpnRuntime.state.value.healthUnverified) }
        fun wifiOff() { shell("svc wifi disable"); await(15000) { shell("cmd wifi status").startsWith("Wifi is disabled") } }
        fun wifiOn() {
            shell("svc wifi enable")
            await(15000) { shell("cmd wifi status").startsWith("Wifi is enabled") }
            shell("cmd wifi connect-network AndroidWifi open")
        }
        fun tunFds() = File("/proc/self/fd").listFiles().orEmpty().filter { fd ->
            runCatching { android.system.Os.readlink(fd.path).let { it == "/dev/tun" || it == "/dev/net/tun" } }.getOrDefault(false)
        }.map { it.name }.toSet()
        fun vpnExists() = cm.allNetworks.any { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true }
        fun start() { context.startForegroundService(Intent(context, OutwardVpnService::class.java).setAction(OutwardVpnService.START)); stage(SessionStage.CONNECTED) }
        fun stop() { context.startService(Intent(context, OutwardVpnService::class.java).setAction(OutwardVpnService.STOP)); stage(SessionStage.OFFLINE); await(10000) { tunFds().isEmpty() && !vpnExists() } }
        fun capture(name: String) { val file = File(context.getExternalFilesDir(null), "a6-$name.png")
            Thread.sleep(700); instrumentation.uiAutomation.takeScreenshot().let { bitmap -> file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }; bitmap.recycle() }
        }
        fun tcp(host: String) {
            val urlHost = if (':' in host) "[$host]" else host
            val connection = URL("http://$urlHost:$port/").openConnection(Proxy.NO_PROXY) as HttpURLConnection
            connection.connectTimeout = 5000; connection.readTimeout = 5000
            try { assertEquals("outward-tun-tcp", connection.inputStream.bufferedReader().readText()) } finally { connection.disconnect() }
        }
        fun traffic() { for (host in listOf("192.0.2.123", "2001:db8::123")) {
            tcp(host)
            DatagramSocket().use { socket -> socket.soTimeout = 5000
                val payload = "outward-network-udp".toByteArray()
                socket.send(DatagramPacket(payload, payload.size, InetAddress.getByName(host), port))
                val reply = DatagramPacket(ByteArray(128), 128); socket.receive(reply)
                assertEquals("outward-network-udp", String(reply.data, 0, reply.length))
            }
        }; tcp("outward-marker.invalid"); if (bootstrapHostname.isNotEmpty()) {
            assertEquals("User DNS mixed with endpoint bootstrap", "192.0.2.123", InetAddress.getByName(bootstrapHostname).hostAddress)
            tcp(bootstrapHostname)
        } }
        fun backend(action: String) {
            val physical = cm.allNetworks.first { cm.getNetworkCapabilities(it)?.let { caps ->
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            } == true }
            val connection = physical.openConnection(URL("http://10.0.2.2:$port/__backend/$action")) as HttpURLConnection
            connection.requestMethod = "POST"; connection.connectTimeout = 5000; connection.readTimeout = 10000
            try { assertEquals(204, connection.responseCode) } finally { connection.disconnect() }
        }
        val wifi = shell("settings get global wifi_on").trim()
        val data = shell("settings get global mobile_data").trim()
        val profile = ProfileStore(context).save(source, "Network acceptance")
        PreferencesStore(context).save(prefs.copy(dns = if (source.startsWith("[Interface]")) "" else "192.0.2.53", theme = "light", language = "ru"))
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        var backendStopped = false
        val samples = mutableListOf<String>()
        try {
            wifiOn(); shell("svc data enable"); Thread.sleep(2500)
            if (bootstrapHostname.isNotEmpty()) {
                val physical = cm.allNetworks.first { cm.getNetworkCapabilities(it)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) == true }
                assertTrue("Bootstrap DNS unavailable before VPN", physical.getAllByName(bootstrapHostname).any { it.hostAddress == "10.0.2.2" })
            }
            if (!stressOnly) {
            // An accepted offline start waits without allocating a TUN.
            wifiOff(); shell("svc data disable")
            await(15000) { cm.allNetworks.none { cm.getNetworkCapabilities(it)?.let { caps ->
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            } == true } }
            context.startForegroundService(Intent(context, OutwardVpnService::class.java).setAction(OutwardVpnService.START))
            stage(SessionStage.WAITING_NETWORK, 10000); assertTrue(tunFds().isEmpty()); assertFalse(VpnRuntime.state.value.tunnelActive)
            capture("waiting-before-tun-real")
            wifiOn(); stage(SessionStage.CONNECTED); traffic()
            // Start with Wi-Fi as the verified physical route. If cellular wins
            // the initial race, disabling unused Wi-Fi is correctly a no-op.
            await { cm.allNetworks.any { network -> cm.getNetworkCapabilities(network)?.let {
                it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            } == true } }
            shell("svc data enable")
            await { cm.allNetworks.any { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true } }
            Thread.sleep(1000)
            val snapshot = VpnRuntime.state.value; val fds = tunFds(); assertTrue(fds.isNotEmpty())
            val eventsBefore = VpnRuntime.events.value.lastOrNull()
            wifiOff()
            await { VpnRuntime.events.value.lastOrNull() != eventsBefore && VpnRuntime.state.value.stage == SessionStage.CONNECTED && !VpnRuntime.state.value.healthUnverified }
            Thread.sleep(2000); stage(SessionStage.CONNECTED); traffic(); assertEquals(fds, tunFds())
            shell("svc data disable"); stage(SessionStage.WAITING_NETWORK, 15000)
            assertEquals(fds, tunFds()); assertTrue(vpnExists()); capture("waiting-real")
            instrumentation.runOnMainSync {
                val view = PowerWidget.createViews(context).apply(context, null)
                assertTrue(view.contentDescription?.contains("Подключено") != true)
            }
            wifiOn(); stage(SessionStage.CONNECTED); traffic()
            assertEquals(snapshot.generation, VpnRuntime.state.value.generation); assertEquals(profile.id, VpnRuntime.state.value.profileId)
            assertEquals(fds, tunFds())
            backend("stop"); backendStopped = true
            shell("svc data enable"); wifiOff()
            stage(SessionStage.RECOVERY_FAILED, 120000)
            assertEquals(fds, tunFds()); assertTrue(vpnExists()); capture("failed-real")
            backend("start"); backendStopped = false
            // Compose exposes virtual accessibility children; provider-side
            // findByText does not necessarily search that virtual subtree.
            fun findText(node: android.view.accessibility.AccessibilityNodeInfo?): android.view.accessibility.AccessibilityNodeInfo? {
                if (node == null) return null
                if (node.text?.toString() == "Проверить снова") return node
                for (index in 0 until node.childCount) findText(node.getChild(index))?.let { return it }
                return null
            }
            val textNode = findText(instrumentation.uiAutomation.rootInActiveWindow)
            var button = textNode
            while (button != null && !button.isClickable) button = button.parent
            assertTrue("Recovery button is inaccessible", button?.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK) == true)
            stage(SessionStage.CONNECTED); traffic(); assertEquals(fds, tunFds()); capture("recovered-real")
            // User stop during network wait must prevent later automatic restart.
            wifiOff(); shell("svc data disable"); stage(SessionStage.WAITING_NETWORK, 15000); stop()
            wifiOn(); shell("svc data enable"); Thread.sleep(2500)
            assertEquals(SessionStage.OFFLINE, VpnRuntime.state.value.stage)
            } else { start(); traffic(); stop() }
            for (i in 1..cycles) {
                start(); if (i == 1 || i == cycles) traffic(); stop()
                if (i == 1 || i % 10 == 0 || i == cycles) {
                    samples.add("$i,${File("/proc/self/fd").listFiles()!!.size},${File("/proc/self/task").listFiles()!!.size},${android.os.Debug.getPss()}")
                    println("A6 cleanup cycles completed: $i/$cycles")
                    if (i == 1 || i == cycles) {
                        val fds = File("/proc/self/fd").listFiles().orEmpty().mapNotNull { runCatching { android.system.Os.readlink(it.path) }.getOrNull() }
                            .groupingBy { if (it.startsWith("socket:")) "socket" else it }.eachCount()
                        val threads = File("/proc/self/task").listFiles().orEmpty().mapNotNull { runCatching { File(it, "comm").readText().trim() }.getOrNull() }.groupingBy { it }.eachCount()
                        File(context.getExternalFilesDir(null), "a6-resources-$i.txt").writeText("FD types: $fds\nThread names: $threads\n")
                    }
                }
            }
            Thread.sleep(2500)
            val first = samples.first().split(',').map { it.toLong() }
            val finalFd = File("/proc/self/fd").listFiles()!!.size
            val finalThreads = File("/proc/self/task").listFiles()!!.size
            samples.add("settled,$finalFd,$finalThreads,${android.os.Debug.getPss()}")
            File(context.getExternalFilesDir(null), "a6-resources.csv").writeText("cycle,fd,threads,pss_kb\n" + samples.joinToString("\n"))
            assertTrue("FD growth after cleanup: ${first[1]} -> $finalFd", finalFd <= first[1] + 8)
            assertTrue("Thread growth after cleanup: ${first[2]} -> $finalThreads", finalThreads <= first[2] + 16)
            println("A6 verified: network mode=${!stressOnly}, IPv4/IPv6 TCP/UDP and $cycles cleanup cycles")
        } finally {
            wifiOn(); shell("svc data enable"); Thread.sleep(1500)
            if (backendStopped) runCatching { backend("start") }
            VpnRuntime.coordinator.disconnect(); await(10000) { !VpnRuntime.coordinator.isBusy() }
            PreferencesStore(context).save(prefs)
            shell("svc wifi ${if (wifi == "1") "enable" else "disable"}")
            shell("svc data ${if (data == "1") "enable" else "disable"}")
        }
    }
}
