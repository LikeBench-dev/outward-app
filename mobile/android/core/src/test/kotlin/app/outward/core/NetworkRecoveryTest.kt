package app.outward.core

import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import kotlin.test.*

class NetworkRecoveryTest {
    private class Queue : Executor {
        val tasks = ArrayDeque<Runnable>()
        override fun execute(command: Runnable) { tasks.add(command) }
        fun drain() { while (tasks.isNotEmpty()) tasks.removeFirst().run() }
    }
    private class Clock {
        var now = 0L
        val tasks = mutableListOf<Pair<Long, () -> Unit>>()
        fun schedule(delay: Long, action: () -> Unit) { tasks.add(now + delay to action) }
        fun advance(delay: Long) {
            now += delay
            val due = tasks.filter { it.first <= now }.toList()
            tasks.removeAll(due.toSet()); due.forEach { it.second() }
        }
    }
    private class Engine : SessionEngine {
        val switches = mutableListOf<String>()
        var working = ""
        var switchError: String? = null
        override fun switchProfile(profile: SavedProfile, cancellation: SessionCancellation) {
            switches.add(profile.name)
            switchError?.let { error(it) }
            valid = profile.name == working
        }
        var starts = 0; var closes = 0; var resets = 0; var valid = true; var alive = true
        override fun start(cancellation: SessionCancellation) { starts++ }
        override fun verify(cancellation: SessionCancellation) = valid
        override fun resetNetwork() { resets++ }
        override fun isAlive() = alive
        override fun close() { closes++ }
    }
    private class Rig {
        val kernel = Queue(); val probes = Queue(); val clock = Clock(); val owner = Any(); val engine = Engine()
        val coordinator = SessionCoordinator(kernel, {}, probes, clock::schedule)
        val profile = ProfileCollection().add("ss://aes-128-gcm:test@127.0.0.1:8388", "Snapshot").selected!!
        val backups = listOf("B", "A").map { ProfileCollection().add(profile.source, it).selected!! }
        fun loseRoute() {
            assertTrue(coordinator.connect(profile, owner, engine, backups = backups))
            drain()
            engine.valid = false
            coordinator.checkHealth(owner); drain()
            advance(1000); advance(1000); advance(3000)
            advance(999)
            assertTrue(engine.switches.isEmpty())
        }
        fun settle() { repeat(6) { drain() } }
        fun drain() { kernel.drain(); probes.drain(); kernel.drain() }
        fun connect(available: Boolean = true) { assertTrue(coordinator.connect(profile, owner, engine, available)); drain() }
        fun advance(delay: Long) { clock.advance(delay); drain() }
    }
    @Test fun stalledChecksLeaveTimeForBackupEvenWhenOutageFollowsSuccess() {
        val r = Rig()
        r.engine.working = "B"
        r.coordinator.connect(r.profile, r.owner, r.engine, backups = r.backups)
        r.drain()
        // Keep the probe queue blocked. Only the scheduled timeouts can advance recovery.
        fun tick(ms: Long) { r.clock.advance(ms); r.kernel.drain() }
        tick(5000); tick(4000)
        assertTrue(r.coordinator.snapshot().healthUnverified)
        tick(1000); tick(4000)
        tick(1000)
        assertTrue(r.engine.switches.isEmpty())
        tick(4000)
        assertEquals(19000L, r.clock.now)
        assertEquals(listOf("B"), r.engine.switches)
        r.settle()
        assertTrue(r.coordinator.snapshot().usingBackup)
    }
    @Test fun enablingBackupsWhileConnectedReplacesSlowHealthTimerAndRecoveryCancelsSwitch() {
        val r = Rig(); r.connect()
        r.engine.valid = false
        r.advance(6000)
        assertFalse(r.coordinator.snapshot().healthUnverified)
        r.coordinator.updateBackups(r.backups); r.drain()
        assertTrue(r.coordinator.snapshot().healthUnverified)
        r.engine.valid = true; r.advance(1000); r.advance(5000)
        assertFalse(r.coordinator.snapshot().healthUnverified)
        assertTrue(r.engine.switches.isEmpty())
        r.engine.valid = false; r.advance(5000)
        assertTrue(r.coordinator.snapshot().healthUnverified)
    }
    @Test fun graceEndsWithSuccessfulFinalProbeOrOrderedSwitchWithoutClosingTun() {
        val brief = Rig(); brief.loseRoute(); brief.engine.valid = true; brief.advance(1)
        assertTrue(brief.engine.switches.isEmpty())
        assertEquals(SessionStage.CONNECTED, brief.coordinator.snapshot().stage)
        val r = Rig(); r.engine.working = "A"; r.loseRoute()
        val generation = r.coordinator.snapshot().generation
        r.advance(1); r.settle()
        assertEquals(listOf("B", "A"), r.engine.switches)
        val active = r.coordinator.snapshot()
        assertTrue(active.usingBackup && active.tunnelActive && !active.healthUnverified)
        assertEquals(r.backups.last().id, active.profileId)
        assertEquals(generation, active.generation)
        r.coordinator.networkChanged(r.owner, true); r.drain(); r.advance(1000)
        assertEquals(active, r.coordinator.snapshot())
        assertEquals(0, r.engine.closes)
        r.coordinator.disconnect(); r.drain(); r.connect()
        assertEquals(r.profile.id, r.coordinator.snapshot().profileId)
    }
    @Test fun exhaustedRoundPausesAndStopInvalidatesDelayedWork() {
        val r = Rig(); r.loseRoute(); r.advance(1); r.settle()
        assertEquals("FAILOVER_PAUSE", r.coordinator.snapshot().errorCode)
        r.engine.working = "B"; r.advance(59999)
        assertEquals(listOf("B", "A"), r.engine.switches)
        r.advance(1); r.settle()
        assertEquals(listOf("B", "A", "Snapshot", "B"), r.engine.switches)
        assertEquals("B", r.coordinator.snapshot().profileName)
        val stopped = Rig(); stopped.loseRoute(); stopped.advance(1); stopped.settle()
        stopped.coordinator.disconnect(); stopped.drain(); stopped.advance(60000)
        assertEquals(listOf("B", "A"), stopped.engine.switches)
        assertEquals(SessionStage.OFFLINE, stopped.coordinator.snapshot().stage)
    }
    @Test fun offlineOrDisabledNeverStartsAnotherProfile() {
        val r = Rig(); r.loseRoute(); r.coordinator.networkChanged(r.owner, false); r.drain(); r.advance(90000)
        assertEquals(SessionStage.WAITING_NETWORK, r.coordinator.snapshot().stage)
        assertTrue(r.engine.switches.isEmpty())
        val disabled = Rig(); disabled.loseRoute(); disabled.coordinator.updateBackups(emptyList()); disabled.advance(90000)
        assertTrue(disabled.engine.switches.isEmpty())
        assertEquals(SessionStage.RECOVERY_FAILED, disabled.coordinator.snapshot().stage)
    }
    @Test fun cleanupFailureBlocksNextCandidateAndInitialFailureDoesNotRotate() {
        val r = Rig(); r.engine.switchError = "CLEANUP_FAILED"; r.loseRoute(); r.advance(1); r.settle()
        assertEquals(listOf("B"), r.engine.switches)
        assertEquals("CLEANUP_FAILED", r.coordinator.snapshot().errorCode)
        assertTrue(r.coordinator.isBusy())
        val bad = Rig(); bad.engine.valid = false
        bad.coordinator.connect(bad.profile, bad.owner, bad.engine, backups = bad.backups)
        bad.drain(); bad.advance(90000)
        assertEquals(SessionStage.ERROR, bad.coordinator.snapshot().stage)
        assertTrue(bad.engine.switches.isEmpty())
    }
    @Test fun startsOfflineThenOpensOnlyWhenNetworkArrives() {
        val r = Rig(); r.connect(false)
        assertEquals(SessionStage.WAITING_NETWORK, r.coordinator.snapshot().stage); assertEquals(0, r.engine.starts)
        r.coordinator.networkChanged(r.owner, true); r.drain()
        assertEquals(SessionStage.CONNECTED, r.coordinator.snapshot().stage); assertEquals(1, r.engine.starts)
    }
    @Test fun lossKeepsTunAndRecoveryKeepsTheSameSessionSnapshot() {
        val r = Rig(); r.connect(); val before = r.coordinator.snapshot()
        r.coordinator.networkChanged(r.owner, false); r.drain()
        assertEquals(SessionStage.WAITING_NETWORK, r.coordinator.snapshot().stage); assertEquals(0, r.engine.closes)
        r.coordinator.networkChanged(r.owner, true); r.drain(); r.advance(1000)
        assertEquals(before, r.coordinator.snapshot()); assertEquals(1, r.engine.starts); assertEquals(0, r.engine.closes)
    }
    @Test fun oldSuccessfulProbeCannotRestoreGreenAfterLoss() {
        val r = Rig(); r.coordinator.connect(r.profile, r.owner, r.engine); r.kernel.drain()
        r.coordinator.networkChanged(r.owner, false); r.drain()
        assertEquals(SessionStage.WAITING_NETWORK, r.coordinator.snapshot().stage)
        r.coordinator.disconnect(); r.drain(); r.advance(30000)
        assertEquals(SessionStage.OFFLINE, r.coordinator.snapshot().stage); assertEquals(1, r.engine.closes)
    }
    @Test fun networkChangeBeforeFirstSuccessDoesNotTurnBadCredentialsIntoRecoveryLoop() {
        val r = Rig(); r.engine.valid = false
        r.coordinator.connect(r.profile, r.owner, r.engine); r.kernel.drain()
        r.coordinator.networkChanged(r.owner, true); r.drain()
        assertEquals(SessionStage.ERROR, r.coordinator.snapshot().stage)
        assertEquals(0, r.coordinator.snapshot().recoveryAttempt)
        assertFalse(r.coordinator.isBusy()); assertEquals(1, r.engine.closes)
        r.advance(30000); assertEquals(SessionStage.ERROR, r.coordinator.snapshot().stage)
    }
    @Test fun lossDuringEngineStartPublishesTheRetainedTunnel() {
        val q = Queue(); val owner = Any(); var published = SessionSnapshot(); lateinit var c: SessionCoordinator
        val engine = object : SessionEngine {
            override fun start(cancellation: SessionCancellation) { c.networkChanged(owner, false) }
            override fun verify(cancellation: SessionCancellation) = true
            override fun close() {}
        }
        c = SessionCoordinator(q, { published = it }, q)
        c.connect(Rig().profile, owner, engine); q.drain()
        assertEquals(SessionStage.WAITING_NETWORK, published.stage)
        assertTrue(published.tunnelActive); assertEquals(c.snapshot(), published)
        c.disconnect(); q.drain(); assertFalse(published.tunnelActive)
    }
    @Test fun twoHealthFailuresLeadToThreeBoundedRetriesAndExplicitRetry() {
        val r = Rig(); r.connect(); r.engine.valid = false
        r.coordinator.checkHealth(r.owner); r.drain()
        assertTrue(r.coordinator.snapshot().healthUnverified); assertEquals(SessionStage.CONNECTED, r.coordinator.snapshot().stage)
        r.advance(5000); r.advance(1000); r.advance(3000); r.advance(10000)
        assertEquals(SessionStage.RECOVERY_FAILED, r.coordinator.snapshot().stage); assertTrue(r.coordinator.isBusy())
        assertEquals(0, r.engine.closes); assertEquals(WidgetAction.DISCONNECT, WidgetActionResolver.resolve(r.coordinator.snapshot(), r.coordinator.snapshot().generation, true, true))
        r.engine.valid = true; assertTrue(r.coordinator.retryRecovery(r.owner)); r.drain(); r.advance(1000)
        assertEquals(SessionStage.CONNECTED, r.coordinator.snapshot().stage); assertFalse(r.coordinator.snapshot().healthUnverified)
    }
    @Test fun stopDuringBackoffCancelsPendingRecovery() {
        val r = Rig(); r.connect(); r.coordinator.networkChanged(r.owner, true); r.drain()
        r.coordinator.disconnect(); r.drain(); val resets = r.engine.resets; r.advance(30000)
        assertEquals(resets, r.engine.resets); assertEquals(1, r.engine.closes); assertEquals(SessionStage.OFFLINE, r.coordinator.snapshot().stage)
    }
    @Test fun deadlineReleasesOwnershipWithoutWaitingForBlockedProbe() {
        val r = Rig(); r.coordinator.connect(r.profile, r.owner, r.engine); r.kernel.drain()
        r.clock.advance(20000); r.kernel.drain()
        assertEquals(SessionStage.ERROR, r.coordinator.snapshot().stage); assertFalse(r.coordinator.isBusy()); assertEquals(1, r.engine.closes)
        r.probes.drain(); r.kernel.drain(); assertEquals(SessionStage.ERROR, r.coordinator.snapshot().stage)
    }
    @Test fun saturatedProbeQueueFailsSafelyInsteadOfHanging() {
        val q = Queue(); val engine = Engine()
        val c = SessionCoordinator(q, {}, Executor { throw RejectedExecutionException() })
        val r = Rig(); c.connect(r.profile, r.owner, engine); q.drain()
        assertEquals(SessionStage.ERROR, c.snapshot().stage); assertEquals(1, engine.closes)
    }
    @Test fun missingNativeEngineCannotRemainConnected() {
        val r = Rig(); r.connect(); r.engine.alive = false; r.coordinator.checkHealth(r.owner); r.drain()
        assertEquals(SessionStage.ERROR, r.coordinator.snapshot().stage); assertEquals(1, r.engine.closes)
    }
    @Test fun failedPartialCleanupBlocksAlreadyQueuedNetworkRestart() {
        val q = Queue(); val owner = Any(); val r = Rig()
        lateinit var c: SessionCoordinator
        var starts = 0; var closes = 0
        val engine = object : SessionEngine {
            override fun start(cancellation: SessionCancellation) { starts++; c.networkChanged(owner, true); error("synthetic-start") }
            override fun verify(cancellation: SessionCancellation) = true
            override fun close() { if (++closes == 1) error("synthetic-cleanup") }
        }
        c = SessionCoordinator(q, {}, q)
        c.connect(r.profile, owner, engine); q.drain()
        assertEquals(1, starts); assertEquals("CLEANUP_FAILED", c.snapshot().errorCode); assertTrue(c.isBusy())
        assertFalse(c.networkChanged(owner, true)); c.disconnect(); q.drain()
        assertEquals(SessionStage.OFFLINE, c.snapshot().stage); assertEquals(2, closes)
    }
    @Test fun engineLostDuringSuccessfulProbeCannotTurnGreen() {
        val q = Queue(); var alive = true
        val engine = object : SessionEngine {
            override fun start(cancellation: SessionCancellation) {}
            override fun verify(cancellation: SessionCancellation): Boolean { alive = false; return true }
            override fun isAlive() = alive
            override fun close() {}
        }
        val c = SessionCoordinator(q, {}, q); c.connect(Rig().profile, Any(), engine); q.drain()
        assertEquals(SessionStage.ERROR, c.snapshot().stage); assertFalse(c.isBusy())
    }
    @Test fun fatalProbeCleanupDoesNotHoldCoordinatorLock() {
        val worker = java.util.concurrent.Executors.newSingleThreadExecutor()
        val probes = java.util.concurrent.Executors.newSingleThreadExecutor()
        val caller = java.util.concurrent.Executors.newSingleThreadExecutor()
        val entered = java.util.concurrent.CountDownLatch(1); val release = java.util.concurrent.CountDownLatch(1)
        val c = SessionCoordinator(worker, {}, probes)
        val engine = object : SessionEngine {
            override fun start(cancellation: SessionCancellation) {}
            override fun verify(cancellation: SessionCancellation) = false
            override fun close() { entered.countDown(); release.await() }
        }
        try {
            c.connect(Rig().profile, Any(), engine)
            assertTrue(entered.await(3, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(SessionStage.STOPPING, caller.submit<SessionStage> { c.disconnect(); c.snapshot().stage }.get(3, java.util.concurrent.TimeUnit.SECONDS))
            release.countDown(); worker.submit {}.get(3, java.util.concurrent.TimeUnit.SECONDS)
            assertEquals(SessionStage.OFFLINE, c.snapshot().stage)
        } finally { release.countDown(); caller.shutdownNow(); probes.shutdownNow(); worker.shutdownNow() }
    }
}
