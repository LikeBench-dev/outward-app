package app.outward.core

enum class WidgetIntent { CONNECT, TURN_OFF }

/** Explicit intent: a cached connect tap can never turn into a disconnect. */
object WidgetCommandResolver {
    fun resolve(state: SessionSnapshot, intent: WidgetIntent?, epoch: String, generation: Long,
        hasProfile: Boolean, hasPermission: Boolean, connectTicket: Boolean = false): WidgetAction {
        if (intent == null) return WidgetAction.REFRESH
        if (intent == WidgetIntent.CONNECT && !connectTicket) return WidgetAction.REFRESH
        val current = state.epoch == epoch && state.generation == generation
        val cold = connectTicket && intent == WidgetIntent.CONNECT &&
            state.stage == SessionStage.OFFLINE && state.generation == 0L
        if (!current && !cold) return WidgetAction.REFRESH
        val action = WidgetActionResolver.resolve(state, state.generation, hasProfile, hasPermission)
        return when (intent) {
            WidgetIntent.CONNECT -> if (action == WidgetAction.CONNECT || action == WidgetAction.OPEN_SETUP) action else WidgetAction.REFRESH
            WidgetIntent.TURN_OFF -> if (action == WidgetAction.DISCONNECT || action == WidgetAction.CANCEL || action == WidgetAction.NONE) action else WidgetAction.REFRESH
        }
    }
}
