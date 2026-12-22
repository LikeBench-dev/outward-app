package app.outward.core

import java.util.concurrent.Executor
import kotlin.test.*

class SessionCoordinatorTest {
    private class Queue : Executor {
        private val queue = ArrayDeque<Runnable>()
        override fun execute(command: Runnable) { queue.add(command) }
        fun drain() { while (queue.isNotEmpty()) queue.removeFirst().run() }
    }
    private class Engine : SessionEngine {
        var starts = 0; var closes = 0; var closeFailures = 0; var valid = true
        var duringVerify: () -> Unit = {}
        override fun start(cancellation: SessionCancellation) { starts++ }
        override fun verify(cancellation: SessionCancellation): Boolean { duringVerify(); return valid }
        override fun close() { closes++; if (closeFailures-- > 0) error("synthetic-close-secret") }
    }
    private val profile = ProfileCollection().add("ss://aes-128-gcm:synthetic-secret@127.0.0.1:8388", "Original").selected!!
    @Test fun cancelBeforeWorkerStartsNeverOpensEngineAndClosesOnce() {
        val queue = Queue(); val c = SessionCoordinator(queue) {}; val engine = Engine()
        assertTrue(c.connect(profile, Any(), engine))
        assertTrue(c.disconnect()); assertTrue(c.disconnect())
        assertFalse(c.connect(profile, Any(), Engine()))
        queue.drain()
        assertEquals(0, engine.starts); assertEquals(1, engine.closes)
        assertEquals(SessionStage.OFFLINE, c.snapshot().stage)
    }
    @Test fun lateVerificationCannotResurrectCancelledSessionAndRetryWorks() {
        val queue = Queue(); val c = SessionCoordinator(queue) {}; val engine = Engine()
        engine.duringVerify = { c.disconnect() }
        c.connect(profile, Any(), engine); queue.drain()
        assertEquals(SessionStage.OFFLINE, c.snapshot().stage)
        assertEquals(1, engine.closes)
        assertTrue(c.connect(profile, Any(), Engine())); queue.drain()
        assertEquals(SessionStage.CONNECTED, c.snapshot().stage)
    }
    @Test fun runningMetadataIsSnapshotAndOldOwnerCannotStopNewAttempt() {
        val queue = Queue(); val c = SessionCoordinator(queue) {}; val old = Any(); val next = Any()
        c.connect(profile, old, Engine()); queue.drain()
        val collection = ProfileCollection(listOf(profile), profile.id).update(profile.id, profile.source, "Edited", 1)
        assertEquals("Original", c.snapshot().profileName)
        assertEquals(1, c.snapshot().profileRevision)
        assertNull(collection.delete(profile.id).selected)
        assertEquals(profile.id, c.snapshot().profileId)
        c.disconnect(); queue.drain()
        c.connect(collection.selected!!, next, Engine()); queue.drain()
        assertFalse(c.disconnect(old))
        assertEquals("Edited", c.snapshot().profileName)
        assertFalse(c.snapshot().toString().contains("synthetic-secret"))
    }
    @Test fun failedVerificationClosesBeforeErrorAndAllowsManualRetry() {
        val queue = Queue(); val c = SessionCoordinator(queue) {}; val engine = Engine().apply { valid = false }
        c.connect(profile, Any(), engine); queue.drain()
        assertEquals(SessionStage.ERROR, c.snapshot().stage)
        assertEquals(1, engine.closes); assertFalse(c.isBusy())
        assertTrue(c.connect(profile, Any(), Engine())); queue.drain()
        assertEquals(SessionStage.CONNECTED, c.snapshot().stage)
    }
    @Test fun cleanupFailureRetainsOwnershipUntilExplicitStopSucceeds() {
        val queue = Queue(); val c = SessionCoordinator(queue) {}; val owner = Any()
        val engine = Engine().apply { closeFailures = 1 }
        c.connect(profile, owner, engine); queue.drain(); c.disconnect(); queue.drain()
        assertEquals("CLEANUP_FAILED", c.snapshot().errorCode)
        assertTrue(c.isBusy()); assertFalse(c.connect(profile, Any(), Engine()))
        assertEquals("CLEANUP_FAILED", c.failureDetail)
        c.disconnect(); queue.drain()
        assertEquals(SessionStage.OFFLINE, c.snapshot().stage); assertFalse(c.isBusy())
    }
    @Test fun processEpochRejectsOldWidgetEvenWhenGenerationMatches() {
        val old = SessionMachine().snapshot(); val current = SessionMachine().snapshot()
        assertEquals(old.generation, current.generation)
        assertEquals(WidgetAction.REFRESH, WidgetActionResolver.resolve(current, old.generation, true, true, old.epoch))
    }
    @Test fun realWorkerCancellationKeepsStoppingUntilResourcesAreReleased() {
        val pool = java.util.concurrent.Executors.newSingleThreadExecutor()
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val closed = java.util.concurrent.CountDownLatch(1)
        val c = SessionCoordinator(pool) {}
        val engine = object : SessionEngine {
            override fun start(cancellation: SessionCancellation) {}
            override fun verify(cancellation: SessionCancellation): Boolean { entered.countDown(); release.await(); return true }
            override fun close() { closed.countDown() }
        }
        try {
            c.connect(profile, Any(), engine)
            assertTrue(entered.await(3, java.util.concurrent.TimeUnit.SECONDS))
            c.disconnect()
            assertEquals(SessionStage.STOPPING, c.snapshot().stage)
            assertFalse(c.connect(profile, Any(), Engine()))
            release.countDown()
            assertTrue(closed.await(3, java.util.concurrent.TimeUnit.SECONDS))
            pool.submit {}.get(3, java.util.concurrent.TimeUnit.SECONDS)
            assertEquals(SessionStage.OFFLINE, c.snapshot().stage)
        } finally { release.countDown(); pool.shutdownNow() }
    }
    @Test fun blockedDnsProbeCannotDelayResourceCleanupOrPublishLateConnected() {
        val worker = java.util.concurrent.Executors.newSingleThreadExecutor()
        val probes = java.util.concurrent.Executors.newSingleThreadExecutor()
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val closed = java.util.concurrent.CountDownLatch(1)
        val c = SessionCoordinator(worker, {}, probes)
        val engine = object : SessionEngine {
            override fun start(cancellation: SessionCancellation) {}
            override fun verify(cancellation: SessionCancellation): Boolean { entered.countDown(); release.await(); return true }
            override fun close() { closed.countDown() }
        }
        try {
            c.connect(profile, Any(), engine)
            assertTrue(entered.await(3, java.util.concurrent.TimeUnit.SECONDS))
            c.disconnect()
            assertTrue(closed.await(3, java.util.concurrent.TimeUnit.SECONDS))
            worker.submit {}.get(3, java.util.concurrent.TimeUnit.SECONDS)
            assertEquals(SessionStage.OFFLINE, c.snapshot().stage)
            release.countDown()
            probes.submit {}.get(3, java.util.concurrent.TimeUnit.SECONDS)
            worker.submit {}.get(3, java.util.concurrent.TimeUnit.SECONDS)
            assertEquals(SessionStage.OFFLINE, c.snapshot().stage)
        } finally { release.countDown(); probes.shutdownNow(); worker.shutdownNow() }
    }
}
