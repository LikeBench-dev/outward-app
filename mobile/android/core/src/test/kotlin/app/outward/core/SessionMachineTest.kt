package app.outward.core

import kotlin.test.*

class SessionMachineTest {
    @Test fun connectedRequiresRouteVerification() {
        val machine = SessionMachine()
        val generation = machine.start("profile-1")!!
        assertFalse(machine.routeVerified(generation))
        assertFalse(machine.advance(generation, SessionStage.CONNECTED))
        assertTrue(machine.advance(generation, SessionStage.CONNECTING))
        assertFalse(machine.routeVerified(generation))
        assertTrue(machine.advance(generation, SessionStage.VERIFYING))
        assertTrue(machine.routeVerified(generation))
        assertEquals(SessionStage.CONNECTED, machine.snapshot().stage)
    }

    @Test fun cancelInvalidatesEveryLateCallback() {
        val machine = SessionMachine()
        val start = machine.start("profile-1")!!
        machine.advance(start, SessionStage.CONNECTING)
        machine.advance(start, SessionStage.VERIFYING)
        val stop = machine.stop()!!
        assertFalse(machine.routeVerified(start))
        assertFalse(machine.failed(start, "SERVER_UNREACHABLE"))
        assertTrue(machine.stopped(stop))
        val next = machine.start("profile-2")!!
        assertFalse(machine.stopped(stop))
        assertEquals(next, machine.snapshot().generation)
        assertEquals("profile-2", machine.snapshot().profileId)
    }

    @Test fun duplicateStartStopAndStaleWidgetsAreNotToggles() {
        val machine = SessionMachine()
        val before = machine.snapshot()
        val start = machine.start("profile-1", before.generation)!!
        assertNull(machine.start("profile-1", before.generation))
        assertEquals(WidgetAction.REFRESH, WidgetActionResolver.resolve(machine.snapshot(), before.generation, true, true))
        assertEquals(WidgetAction.CANCEL, WidgetActionResolver.resolve(machine.snapshot(), start, true, true))
        val stop = machine.stop(start)!!
        assertNull(machine.stop(start))
        assertEquals(WidgetAction.NONE, WidgetActionResolver.resolve(machine.snapshot(), stop, true, true))
    }

    @Test fun setupAndActiveSessionTakePrecedenceOverSelection() {
        assertEquals(WidgetAction.OPEN_SETUP, WidgetActionResolver.resolve(SessionSnapshot(), 0, false, true))
        assertEquals(WidgetAction.OPEN_SETUP, WidgetActionResolver.resolve(SessionSnapshot(), 0, true, false))
        assertEquals(WidgetAction.CONNECT, WidgetActionResolver.resolve(SessionSnapshot(), 0, true, true))
        val active = SessionSnapshot(5, SessionStage.CONNECTED, "old-profile")
        assertEquals(WidgetAction.DISCONNECT, WidgetActionResolver.resolve(active, 5, false, false))
    }
}
