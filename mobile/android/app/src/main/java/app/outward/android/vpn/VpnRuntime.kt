package app.outward.android.vpn

import android.content.Context
import app.outward.android.widget.PowerWidget
import app.outward.core.SessionCoordinator
import app.outward.core.SessionSnapshot
import java.util.concurrent.Executors
import java.time.Instant
import java.time.YearMonth
import app.outward.android.data.TrafficStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

object VpnRuntime {
    data class Event(val time: String, val stage: String, val code: String?)
    private val mutableEvents = MutableStateFlow<List<Event>>(emptyList())
    val events = mutableEvents.asStateFlow()
    private val mutableMetrics = MutableStateFlow(SessionMetrics())
    val metrics = mutableMetrics.asStateFlow()
    internal fun updateMetrics(change: (SessionMetrics) -> SessionMetrics) { synchronized(mutableMetrics) { mutableMetrics.value = change(mutableMetrics.value) } }
    private val mutableState = MutableStateFlow(SessionSnapshot())
    val state = mutableState.asStateFlow()
    @Volatile private var context: Context? = null
    private val worker = Executors.newSingleThreadExecutor()
    private val probeWorker = java.util.concurrent.ThreadPoolExecutor(2, 2, 0L, java.util.concurrent.TimeUnit.MILLISECONDS,
        java.util.concurrent.ArrayBlockingQueue(2))
    private val timers = Executors.newSingleThreadScheduledExecutor()
    internal val cancellationWorker = Executors.newSingleThreadExecutor()
    internal val profileWorker = Executors.newSingleThreadExecutor()
    internal val coordinator = SessionCoordinator(worker, { snapshot ->
        mutableState.value = snapshot
        mutableEvents.value = (mutableEvents.value + Event(Instant.now().toString(), snapshot.stage.name, snapshot.errorCode)).takeLast(100)
        context?.let { app -> PowerWidget.updateAll(app) }
    }, probeWorker, { milliseconds, action -> timers.schedule({ action() }, milliseconds, java.util.concurrent.TimeUnit.MILLISECONDS); Unit })
    init { mutableState.value = coordinator.snapshot() }
    internal fun attach(context: Context) {
        if (this.context == null) {
            this.context = context.applicationContext
            profileWorker.execute { val total = runCatching { TrafficStore(context.applicationContext).load()[YearMonth.now().toString()] }.getOrNull() ?: 0L
                updateMetrics { if (it.startedAt == 0L && !it.trafficAvailable) it.copy(monthBytes = total) else it }
            }
        }
    }
    val failureDetail: String get() = coordinator.failureDetail
}
