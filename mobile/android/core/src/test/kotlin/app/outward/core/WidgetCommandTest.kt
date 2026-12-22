package app.outward.core

import kotlin.test.assertEquals
import kotlin.test.Test

class WidgetCommandTest {
    @Test fun explicitConnectCannotBecomeDisconnectAndOldTurnOffCannotStart() {
        val connected = SessionSnapshot(3, SessionStage.CONNECTED, epoch = "live")
        assertEquals(WidgetAction.REFRESH, WidgetCommandResolver.resolve(connected, WidgetIntent.CONNECT, "live", 3, true, true))
        assertEquals(WidgetAction.DISCONNECT, WidgetCommandResolver.resolve(connected, WidgetIntent.TURN_OFF, "live", 3, false, false))
        assertEquals(WidgetAction.REFRESH, WidgetCommandResolver.resolve(connected, WidgetIntent.TURN_OFF, "old", 3, true, true))
        assertEquals(WidgetAction.REFRESH, WidgetCommandResolver.resolve(connected, WidgetIntent.TURN_OFF, "live", 2, true, true))
        assertEquals(WidgetAction.REFRESH, WidgetCommandResolver.resolve(SessionSnapshot(epoch = "live"), WidgetIntent.TURN_OFF, "live", 0, true, true))
    }
    @Test fun coldTicketOnlyAuthorizesConnectFromFreshOfflineProcess() {
        val fresh = SessionSnapshot(epoch = "new")
        assertEquals(WidgetAction.REFRESH, WidgetCommandResolver.resolve(fresh, WidgetIntent.CONNECT, "new", 0, true, true))
        assertEquals(WidgetAction.CONNECT, WidgetCommandResolver.resolve(fresh, WidgetIntent.CONNECT, "new", 0, true, true, true))
        assertEquals(WidgetAction.REFRESH, WidgetCommandResolver.resolve(fresh, WidgetIntent.CONNECT, "old", 4, true, true))
        assertEquals(WidgetAction.CONNECT, WidgetCommandResolver.resolve(fresh, WidgetIntent.CONNECT, "old", 4, true, true, true))
        assertEquals(WidgetAction.OPEN_SETUP, WidgetCommandResolver.resolve(fresh, WidgetIntent.CONNECT, "old", 4, false, true, true))
        assertEquals(WidgetAction.OPEN_SETUP, WidgetCommandResolver.resolve(fresh, WidgetIntent.CONNECT, "old", 4, true, false, true))
        assertEquals(WidgetAction.REFRESH, WidgetCommandResolver.resolve(fresh, WidgetIntent.TURN_OFF, "old", 4, true, true, true))
        assertEquals(WidgetAction.REFRESH, WidgetCommandResolver.resolve(fresh.copy(generation = 1), WidgetIntent.CONNECT, "old", 4, true, true, true))
        assertEquals(WidgetAction.REFRESH, WidgetCommandResolver.resolve(fresh.copy(stage = SessionStage.CONNECTED), WidgetIntent.CONNECT, "old", 4, true, true, true))
    }
}
