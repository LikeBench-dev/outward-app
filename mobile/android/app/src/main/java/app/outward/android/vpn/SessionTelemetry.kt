package app.outward.android.vpn

import android.content.Context
import android.os.SystemClock
import app.outward.android.data.TrafficStore
import app.outward.core.TrafficCounter
import io.nekohasekai.libbox.*
import java.time.YearMonth

data class SessionMetrics(val startedAt: Long = 0, val latencyMs: Long? = null, val trafficAvailable: Boolean = false,
    val upload: Long = 0, val download: Long = 0, val monthBytes: Long = 0)

internal class SessionTelemetry(context: Context) {
    private val store = TrafficStore(context)
    private val counter = TrafficCounter(store.load())
    private var client: CommandClient? = null
    private var closed = false
    private var lastFlush = 0L
    fun start() {
        val handler = object : CommandClientHandler {
            override fun connected() {}
            override fun disconnected(message: String?) {}
            override fun setDefaultLogLevel(level: Int) {}
            override fun clearLogs() {}
            override fun writeLogs(messages: LogIterator?) {}
            override fun writeGroups(groups: OutboundGroupIterator?) {}
            override fun initializeClashMode(modes: StringIterator?, currentMode: String?) {}
            override fun updateClashMode(newMode: String?) {}
            override fun writeConnectionEvents(events: ConnectionEvents?) {}
            override fun writeStatus(message: StatusMessage?) {
                if (message == null || !message.trafficAvailable) return
                synchronized(this@SessionTelemetry) {
                    if (closed) return
                    val up = message.uplinkTotal.coerceAtLeast(0); val down = message.downlinkTotal.coerceAtLeast(0)
                    val total = counter.sample(YearMonth.now().toString(), up, down)
                    VpnRuntime.updateMetrics { it.copy(trafficAvailable = true, upload = up, download = down, monthBytes = total) }
                    if (SystemClock.elapsedRealtime() - lastFlush > 5000) {
                        runCatching { store.save(counter.totals()) }
                        lastFlush = SystemClock.elapsedRealtime()
                    }
                }
            }
        }
        val options = CommandClientOptions().apply { addCommand(Libbox.CommandStatus); statusInterval = 1_000_000_000L }
        val command = Libbox.newCommandClient(handler, options)
        client = command
        try { command.connect() } catch (error: Exception) { runCatching { command.disconnect() }; client = null; throw error }
    }
    fun close() {
        synchronized(this) { closed = true; runCatching { store.save(counter.totals()) } }
        runCatching { client?.disconnect() }; client = null
    }
}
