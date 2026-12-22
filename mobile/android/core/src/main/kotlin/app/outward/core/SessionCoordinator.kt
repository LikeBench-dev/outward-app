package app.outward.core

import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean

class SessionCancellation {
    private val cancelled = AtomicBoolean(false)
    val isCancelled get() = cancelled.get()
    internal fun cancel() { cancelled.set(true) }
    fun check() { if (isCancelled) throw IllegalStateException("CANCELLED") }
}

/** start/close/connected are serial; verify may run on a separate cancellable probe queue. */
interface SessionEngine {
    fun start(cancellation: SessionCancellation)
    /** Replace the upstream while retaining the platform tunnel. */
    fun switchProfile(profile: SavedProfile, cancellation: SessionCancellation) { error("UNSUPPORTED") }
    fun verify(cancellation: SessionCancellation): Boolean
    fun cancel() {} // Nonblocking signal only; never close the engine on the caller thread.
    fun connected() {}
    fun resetNetwork() {}
    fun isAlive(): Boolean = true
    fun close()
    fun safeFailure(error: Exception): String = "CONNECTION_FAILED"
}

/** Resource owner and immutable attempt snapshot, independent of Android service instances. */
class SessionCoordinator(private val executor: Executor, private val changed: (SessionSnapshot) -> Unit,
    private val verificationExecutor: Executor, private val schedule: ((Long, () -> Unit) -> Unit)? = null) {
    // Outage just after a success: 5s idle + 4s detection + 6s recovery + at most
    // 4s for the last probe. Leave 11s of the 30s target for a reachable backup.
    private companion object {
        const val HEALTH_INTERVAL_MS = 5000L
        const val ROUTE_TIMEOUT_MS = 4000L
        const val RECOVERY_WINDOW_MS = 6000L
    }
    internal constructor(executor: Executor, changed: (SessionSnapshot) -> Unit) : this(executor, changed, executor)
    private val machine = SessionMachine()
    private class Attempt(val generation: Long, val owner: Any, val engine: SessionEngine, val finished: () -> Unit,
        val primary: SavedProfile, var backups: List<SavedProfile>) {
        val cancellation = SessionCancellation()
        var available = true
        var started = false
        var version = 0L
        var probe: SessionCancellation? = null
        var healthFailures = 0
        var retries = 0
        var finishing = false
        var verified = false
        var lastGood = primary
        var candidate: SavedProfile? = null
        var graceStarted = false
        var graceExpired = false
        val tried = mutableSetOf<String>()
        fun clearRecovery() {
            version++
            retries = 0
            healthFailures = 0
            graceStarted = false
            graceExpired = false
            tried.clear()
        }
    }
    private var active: Attempt? = null
    @Volatile var failureDetail: String = ""
        private set

    @Synchronized fun snapshot() = machine.snapshot()
    @Synchronized fun isBusy() = active != null
    @Synchronized fun ownedBy(owner: Any) = active?.owner === owner
    @Synchronized fun updateBackups(profiles: List<SavedProfile>) {
        val attempt = active ?: return
        val wasEmpty = attempt.backups.isEmpty()
        attempt.backups = profiles.filterNot { it.id == attempt.primary.id }
        if (wasEmpty && attempt.backups.isNotEmpty() && machine.snapshot().stage == SessionStage.CONNECTED) {
            // Replace the minute timer (or a slower in-flight check) immediately.
            if (attempt.probe != null) {
                attempt.probe?.cancel()
                attempt.probe = null
                runCatching { attempt.engine.cancel() }
            }
            attempt.clearRecovery()
            checkHealth(attempt.owner)
        }
        if (attempt.backups.isEmpty() && machine.snapshot().errorCode in setOf("FAILOVER_PAUSE", "FAILOVER_GRACE")) {
            attempt.clearRecovery()
            machine.recoveryFailed(attempt.generation)
            publish()
        }
    }

    @Synchronized fun connect(profile: SavedProfile, owner: Any, engine: SessionEngine, networkAvailable: Boolean = true,
        backups: List<SavedProfile> = emptyList(), finished: () -> Unit = {}): Boolean {
        if (active != null) return false
        val generation = machine.start(profile.id, profile = profile) ?: return false
        val attempt = Attempt(generation, owner, engine, finished, profile, backups.filterNot { it.id == profile.id })
        active = attempt
        attempt.available = networkAvailable
        if (!networkAvailable) machine.recovering(generation, true, reason = "NETWORK_UNAVAILABLE")
        failureDetail = ""
        publish()
        executor.execute { start(attempt) }
        return true
    }

    @Synchronized fun disconnect(owner: Any? = null): Boolean {
        val attempt = active
        if (attempt == null) {
            if (owner != null) return false
            machine.stop()?.let { machine.stopped(it); publish() }
            return false
        }
        if (owner != null && owner !== attempt.owner) return false
        if (machine.snapshot().stage == SessionStage.STOPPING) return true
        machine.stop() ?: return false
        attempt.cancellation.cancel()
        attempt.probe?.cancel(); attempt.version++
        runCatching { attempt.engine.cancel() }
        publish()
        executor.execute { finish(attempt, null) }
        return true
    }

    private fun current(attempt: Attempt, version: Long) = active === attempt && !attempt.finishing && !attempt.cancellation.isCancelled &&
        attempt.version == version && machine.snapshot().stage != SessionStage.ERROR

    @Synchronized fun networkChanged(owner: Any, available: Boolean, reason: String = "NETWORK_UNAVAILABLE"): Boolean {
        val attempt = active ?: return false
        if (attempt.owner !== owner || attempt.finishing || attempt.cancellation.isCancelled || machine.snapshot().stage == SessionStage.ERROR) return false
        attempt.available = available
        attempt.probe?.cancel(); attempt.probe = null; attempt.clearRecovery()
        runCatching { attempt.engine.cancel() }
        val version = attempt.version
        machine.recovering(attempt.generation, !available || !attempt.started, reason = if (available) null else reason)
        publish()
        executor.execute {
            if (!synchronized(this) { current(attempt, version) }) return@execute
            try {
                if (attempt.started) attempt.engine.resetNetwork()
                if (attempt.available) {
                    if (!attempt.started) start(attempt, version)
                    else synchronized(this) {
                        if (attempt.verified) recovery(attempt, version)
                        else launchProbe(attempt, version, "initial")
                    }
                }
            } catch (error: Exception) { if (synchronized(this) { current(attempt, version) }) finish(attempt, error) }
        }
        return true
    }

    @Synchronized fun retryRecovery(owner: Any): Boolean {
        val attempt = active ?: return false
        if (attempt.owner !== owner || machine.snapshot().stage != SessionStage.RECOVERY_FAILED) return false
        return networkChanged(owner, attempt.available)
    }

    @Synchronized fun checkHealth(owner: Any): Boolean {
        val attempt = active ?: return false
        if (attempt.owner !== owner || !current(attempt, attempt.version) ||
            machine.snapshot().stage != SessionStage.CONNECTED || attempt.probe != null) return false
        launchProbe(attempt, attempt.version, "health")
        return true
    }

    private fun scheduleHealth(attempt: Attempt, delay: Long) {
        val version = attempt.version
        schedule?.invoke(delay) {
            synchronized(this) { if (current(attempt, version)) checkHealth(attempt.owner) }
        }
    }

    private fun start(attempt: Attempt, version: Long = attempt.version) {
        if (!synchronized(this) { current(attempt, version) && attempt.available }) return
        try {
            attempt.cancellation.check()
            synchronized(this) {
                check(machine.advance(attempt.generation, SessionStage.CONNECTING)) { "CANCELLED" }
                publish()
            }
            attempt.engine.start(attempt.cancellation)
            synchronized(this) { attempt.started = true; machine.engineStarted(attempt.generation); publish() }
            attempt.cancellation.check()
            synchronized(this) {
                if (!current(attempt, version) || !attempt.available) return
                check(machine.advance(attempt.generation, SessionStage.VERIFYING)) { "CANCELLED" }
                publish()
            }
            synchronized(this) { launchProbe(attempt, version, "initial") }
        } catch (error: Exception) {
            if (synchronized(this) { current(attempt, version) }) finish(attempt, error)
            else if (!attempt.cancellation.isCancelled) {
                if (runCatching { attempt.engine.close() }.isSuccess) synchronized(this) { attempt.started = false }
                else synchronized(this) { failureDetail = "CLEANUP_FAILED"; machine.cleanupFailed(); publish() }
            } else finish(attempt, error)
        }
    }

    private fun launchProbe(attempt: Attempt, version: Long, mode: String) {
        if (!current(attempt, version) || !attempt.available || attempt.probe != null) return
        val probe = SessionCancellation()
        attempt.probe = probe
        val fastCheck = attempt.verified && attempt.backups.isNotEmpty() && mode != "backup"
        schedule?.invoke(if (fastCheck) ROUTE_TIMEOUT_MS else 20000L) { executor.execute {
            val expired = synchronized(this) {
                if (!current(attempt, version) || attempt.probe !== probe) false
                else { probe.cancel(); runCatching { attempt.engine.cancel() }; true }
            }
            if (expired) probeResult(attempt, version, probe, mode, Result.failure(IllegalStateException("PROBE_TIMEOUT")))
        } }
        try { verificationExecutor.execute {
            val result = runCatching { probe.check(); check(attempt.engine.isAlive()) { "ENGINE_LOST" }; attempt.engine.verify(probe).also {
                probe.check(); check(attempt.engine.isAlive()) { "ENGINE_LOST" }
            } }
            executor.execute { if (!probe.isCancelled) probeResult(attempt, version, probe, mode, result) }
        } } catch (error: java.util.concurrent.RejectedExecutionException) {
            executor.execute { probeResult(attempt, version, probe, mode, Result.failure(error)) }
        }
    }

    private fun probeResult(attempt: Attempt, version: Long, probe: SessionCancellation, mode: String, result: Result<Boolean>) {
        var fatal: Exception? = null
        var connectedVersion: Long? = null
        synchronized(this) {
                if (!current(attempt, version) || attempt.probe !== probe) return
                attempt.probe = null
                if (result.getOrDefault(false)) {
                    attempt.clearRecovery()
                    attempt.verified = true; failureDetail = ""
                    val candidate = attempt.candidate
                    if (candidate != null) { attempt.lastGood = candidate; attempt.candidate = null }
                    if (mode != "health" || machine.snapshot().healthUnverified) {
                        if (mode == "health") machine.health(attempt.generation, false)
                        else machine.routeVerified(attempt.generation, candidate, attempt.lastGood.id != attempt.primary.id)
                        publish()
                    }
                    scheduleHealth(attempt, if (attempt.backups.isEmpty()) 60000L else HEALTH_INTERVAL_MS)
                    if (mode != "health") connectedVersion = attempt.version
                } else if (mode == "initial" || (result.exceptionOrNull()?.message == "ENGINE_LOST" && !attempt.graceStarted && attempt.backups.isEmpty())) {
                    fatal = result.exceptionOrNull() as? Exception ?: IllegalStateException("ROUTE_UNREACHABLE")
                } else if (mode == "backup" || attempt.graceExpired) {
                    nextProfile(attempt, version)
                } else if (mode == "health" && ++attempt.healthFailures < 2) {
                    beginGrace(attempt, version)
                    machine.health(attempt.generation, true); publish()
                    scheduleHealth(attempt, if (attempt.graceStarted) 1000L else 5000L)
                } else recovery(attempt, version)
        }
        // close/connected may cross JNI; never hold the coordinator lock here.
        if (fatal != null) finish(attempt, fatal)
        else connectedVersion?.let { if (synchronized(this) { current(attempt, it) }) attempt.engine.connected() }
    }

    private fun beginGrace(attempt: Attempt, version: Long) {
        if (attempt.graceStarted || attempt.backups.isEmpty() || !attempt.verified || schedule == null) return
        attempt.graceStarted = true
        schedule.invoke(RECOVERY_WINDOW_MS) { executor.execute {
            synchronized(this) {
                if (!current(attempt, version) || !attempt.available) return@execute
                attempt.graceExpired = true
                // Give a recovered route one final chance, even if all short retries failed early.
                if (attempt.probe == null) {
                    machine.recovering(attempt.generation, false)
                    publish()
                    launchProbe(attempt, version, "final")
                }
            }
        } }
    }

    private fun nextProfile(attempt: Attempt, version: Long) {
        if (!current(attempt, version) || !attempt.available) return
        val token = ++attempt.version
        if (attempt.backups.isEmpty()) {
            machine.recoveryFailed(attempt.generation)
            publish()
            return
        }
        val next = attempt.backups.firstOrNull { it.id != attempt.lastGood.id && it.id !in attempt.tried }
        if (next != null) {
            switchTo(attempt, token, next)
        } else {
            machine.recovering(attempt.generation, false, reason = "FAILOVER_PAUSE")
            publish()
            schedule?.invoke(60000) {
                synchronized(this) {
                    if (!current(attempt, token)) return@synchronized
                    attempt.tried.clear()
                    if (attempt.lastGood.id == attempt.primary.id || attempt.backups.any { it.id == attempt.lastGood.id })
                        switchTo(attempt, token, attempt.lastGood)
                    else nextProfile(attempt, token)
                }
            }
        }
    }

    private fun switchTo(attempt: Attempt, version: Long, profile: SavedProfile) {
        attempt.tried.add(profile.id)
        machine.recovering(attempt.generation, false, reason = "FAILOVER_SWITCH")
        publish()
        executor.execute {
            synchronized(this) {
                if (!current(attempt, version)) return@execute
                if (attempt.backups.isEmpty() || (profile.id != attempt.primary.id && attempt.backups.none { it.id == profile.id })) {
                    nextProfile(attempt, version)
                    return@execute
                }
            }
            try {
                attempt.engine.switchProfile(profile, attempt.cancellation)
                synchronized(this) {
                    attempt.candidate = profile
                    launchProbe(attempt, version, "backup")
                }
            } catch (error: Exception) {
                synchronized(this) {
                    if (error.message == "CLEANUP_FAILED" && active === attempt && !attempt.cancellation.isCancelled) {
                        failureDetail = "CLEANUP_FAILED"
                        machine.cleanupFailed()
                        publish()
                    } else nextProfile(attempt, version)
                }
            }
        }
    }

    private fun recovery(attempt: Attempt, version: Long) {
        if (!current(attempt, version) || !attempt.available) return
        beginGrace(attempt, version)
        if (attempt.retries >= 3) {
            if (attempt.graceStarted) {
                machine.recovering(attempt.generation, false, reason = "FAILOVER_GRACE")
                publish()
                return
            }
            failureDetail = "RECOVERY_EXHAUSTED"
            machine.recoveryFailed(attempt.generation); publish()
            return
        }
        val index = ++attempt.retries
        machine.recovering(attempt.generation, false, index); publish()
        val task: () -> Unit = { executor.execute {
            if (synchronized(this) { current(attempt, version) && attempt.retries == index && attempt.available && !attempt.graceExpired }) {
                try { attempt.engine.resetNetwork(); synchronized(this) { launchProbe(attempt, version, "recovery") } }
                catch (error: Exception) { if (synchronized(this) { current(attempt, version) }) finish(attempt, error) }
            }
        } }
        if (schedule == null) task() else schedule.invoke(listOf(1000L, 3000L, 10000L)[index - 1], task)
    }

    private fun finish(attempt: Attempt, error: Exception?) {
        synchronized(this) { if (active !== attempt) return; attempt.finishing = true; attempt.probe?.cancel(); attempt.probe = null }
        val failure = error?.let { runCatching { attempt.engine.safeFailure(it) }.getOrDefault("CONNECTION_FAILED") }
        val closed = runCatching { attempt.engine.close() }.isSuccess
        synchronized(this) {
            if (active !== attempt) return
            if (!closed) {
                failureDetail = "CLEANUP_FAILED"
                machine.cleanupFailed()
                // Keep ownership: a new connection cannot overlap failed cleanup.
            } else {
                active = null
                if (attempt.cancellation.isCancelled) machine.stopped(machine.snapshot().generation)
                else {
                    failureDetail = failure.orEmpty()
                    machine.failed(attempt.generation, "CONNECTION_FAILED")
                }
            }
            publish()
        }
        attempt.finished()
    }

    private fun publish() { changed(machine.snapshot()) }
}
