package app.outward.android.vpn

import android.net.Network
import android.os.SystemClock
import app.outward.core.SessionCancellation
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** A bounded HTTPS/1.1 readiness request on the actual VPN. Every socket is owned
 * and closed; Network.openConnection would create a new Android HTTP pool per
 * Network object, keeping cleanup threads alive across frequent starts. */
internal class VpnRouteProbe(private val network: () -> Network?, private val latency: (Long) -> Unit) {
    private val active = ConcurrentHashMap<SessionCancellation, Socket>()
    private val hosts = listOf("www.gstatic.com", "cp.cloudflare.com")
    @Volatile private var preferredHost = hosts.first()
    fun takeSockets(): List<Socket> = active.values.toList().also { active.clear() }

    fun verify(cancellation: SessionCancellation): Boolean {
        var vpn: Network? = null
        val readyUntil = SystemClock.elapsedRealtime() + 3000
        while (vpn == null && SystemClock.elapsedRealtime() < readyUntil) {
            cancellation.check(); vpn = network()
            if (vpn == null) Thread.sleep(50)
        }
        val selected = vpn ?: return false
        val first = preferredHost
        val other = hosts.first { it != first }
        // A short probe can time out in DNS/TLS before reaching the second host.
        // Start the retry there, then keep whichever endpoint actually answered.
        preferredHost = other
        for (host in listOf(first, other)) {
            cancellation.check()
            val started = SystemClock.elapsedRealtime()
            val addresses = try { selected.getAllByName(host).sortedBy { if (it is Inet4Address) 0 else 1 }.take(4) }
                catch (_: Exception) { cancellation.check(); continue }
            for (address in addresses) {
                cancellation.check()
                val raw = selected.socketFactory.createSocket()
                var tls: SSLSocket? = null
                active[cancellation] = raw
                try {
                    cancellation.check()
                    raw.soTimeout = 5000
                    raw.connect(InetSocketAddress(address, 443), 5000)
                    tls = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(raw, host, 443, true) as SSLSocket
                    active[cancellation] = tls
                    tls.soTimeout = 5000
                    tls.sslParameters = tls.sslParameters.apply {
                        endpointIdentificationAlgorithm = "HTTPS"
                        applicationProtocols = arrayOf("http/1.1")
                    }
                    cancellation.check(); tls.startHandshake()
                    tls.outputStream.write("GET /generate_204 HTTP/1.1\r\nHost: $host\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
                    tls.outputStream.flush()
                    val line = StringBuilder()
                    var complete = false
                    val input = tls.inputStream
                    while (line.length < 1024) {
                        val byte = input.read()
                        if (byte < 0) break
                        if (byte == 10) { complete = true; break }
                        if (byte != 13) line.append(byte.toChar())
                    }
                    cancellation.check()
                    val status = line.toString().split(' ', limit = 3)
                    if (complete && status.size >= 2 && status[0] in setOf("HTTP/1.1", "HTTP/1.0") && status[1] == "204") {
                        preferredHost = host
                        latency(SystemClock.elapsedRealtime() - started); return true
                    }
                } catch (_: Exception) { cancellation.check() }
                finally { active.remove(cancellation); runCatching { tls?.close() }; runCatching { raw.close() } }
            }
        }
        return false
    }
}
