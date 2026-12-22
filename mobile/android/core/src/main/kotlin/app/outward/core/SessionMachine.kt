package app.outward.core

enum class SessionStage { OFFLINE, PREPARING, CONNECTING, VERIFYING, CONNECTED, WAITING_NETWORK, RECOVERY_FAILED, STOPPING, ERROR }

data class SessionSnapshot(
    val generation: Long = 0,
    val stage: SessionStage = SessionStage.OFFLINE,
    val profileId: String? = null,
    val errorCode: String? = null,
    val epoch: String = "",
    val profileName: String? = null,
    val profileRevision: Long? = null,
    val protocol: ProfileProtocol? = null,
    val profileCountryCode: String? = null,
    val healthUnverified: Boolean = false,
    val recoveryAttempt: Int = 0,
    val tunnelActive: Boolean = false,
    val usingBackup: Boolean = false,
)

/** Service-owned state. A generation is an operation token, never an inferred UI flag. */
class SessionMachine {
    private var state = SessionSnapshot(epoch = java.util.UUID.randomUUID().toString())

    @Synchronized fun snapshot(): SessionSnapshot = state

    @Synchronized fun start(profileId: String, expectedGeneration: Long = state.generation, profile: SavedProfile? = null): Long? {
        if (expectedGeneration != state.generation || state.stage !in setOf(SessionStage.OFFLINE, SessionStage.ERROR) || profileId.isBlank()) return null
        state = SessionSnapshot(state.generation + 1, SessionStage.PREPARING, profileId, epoch = state.epoch,
            profileName = profile?.name, profileRevision = profile?.revision, protocol = profile?.let { ProfileParser.parse(it.source).protocol }, profileCountryCode = profile?.countryCode)
        return state.generation
    }

    @Synchronized fun advance(generation: Long, target: SessionStage): Boolean {
        val allowed = when (state.stage) {
            SessionStage.PREPARING -> setOf(SessionStage.CONNECTING, SessionStage.WAITING_NETWORK)
            SessionStage.CONNECTING -> setOf(SessionStage.VERIFYING, SessionStage.WAITING_NETWORK)
            SessionStage.WAITING_NETWORK -> setOf(SessionStage.CONNECTING)
            else -> emptySet()
        }
        if (generation != state.generation || target !in allowed) return false
        state = state.copy(stage = target)
        return true
    }

    @Synchronized fun routeVerified(generation: Long, profile: SavedProfile? = null, backup: Boolean = false): Boolean {
        if (generation != state.generation || state.stage != SessionStage.VERIFYING) return false
        if (profile != null) state = state.copy(profileId = profile.id, profileName = profile.name,
            profileRevision = profile.revision, profileCountryCode = profile.countryCode,
            protocol = ProfileParser.parse(profile.source).protocol, usingBackup = backup)
        state = state.copy(stage = SessionStage.CONNECTED, errorCode = null, healthUnverified = false, recoveryAttempt = 0)
        return true
    }

    @Synchronized internal fun engineStarted(generation: Long) {
        if (generation == state.generation && state.stage !in setOf(SessionStage.OFFLINE, SessionStage.STOPPING, SessionStage.ERROR)) state = state.copy(tunnelActive = true)
    }

    @Synchronized internal fun recovering(generation: Long, waiting: Boolean, attempt: Int = 0, reason: String? = null): Boolean {
        if (generation != state.generation || state.stage in setOf(SessionStage.OFFLINE, SessionStage.STOPPING, SessionStage.ERROR)) return false
        state = state.copy(stage = if (waiting) SessionStage.WAITING_NETWORK else SessionStage.VERIFYING,
            errorCode = reason, healthUnverified = true, recoveryAttempt = attempt)
        return true
    }
    @Synchronized internal fun health(generation: Long, unverified: Boolean): Boolean {
        if (generation != state.generation || state.stage != SessionStage.CONNECTED) return false
        state = state.copy(healthUnverified = unverified)
        return true
    }
    @Synchronized internal fun recoveryFailed(generation: Long): Boolean {
        if (generation != state.generation || state.stage != SessionStage.VERIFYING) return false
        state = state.copy(stage = SessionStage.RECOVERY_FAILED, errorCode = "RECOVERY_EXHAUSTED", healthUnverified = true)
        return true
    }

    @Synchronized fun stop(expectedGeneration: Long = state.generation): Long? {
        if (expectedGeneration != state.generation || state.stage in setOf(SessionStage.OFFLINE, SessionStage.STOPPING)) return null
        state = state.copy(generation = state.generation + 1, stage = SessionStage.STOPPING, errorCode = null)
        return state.generation
    }

    @Synchronized fun stopped(generation: Long): Boolean {
        if (generation != state.generation || state.stage != SessionStage.STOPPING) return false
        state = SessionSnapshot(generation, epoch = state.epoch)
        return true
    }

    @Synchronized fun failed(generation: Long, safeCode: String): Boolean {
        if (generation != state.generation || state.stage in setOf(SessionStage.OFFLINE, SessionStage.STOPPING)) return false
        require(Regex("[A-Z_]{1,64}").matches(safeCode))
        state = state.copy(stage = SessionStage.ERROR, errorCode = safeCode, tunnelActive = false)
        return true
    }

    @Synchronized fun cleanupFailed(): Boolean {
        state = state.copy(stage = SessionStage.ERROR, errorCode = "CLEANUP_FAILED")
        return true
    }
}

enum class WidgetAction { CONNECT, DISCONNECT, CANCEL, OPEN_SETUP, REFRESH, NONE }

object WidgetActionResolver {
    fun resolve(state: SessionSnapshot, displayedGeneration: Long, hasSelectedProfile: Boolean, hasPermission: Boolean, displayedEpoch: String = state.epoch): WidgetAction {
        if (displayedEpoch != state.epoch || displayedGeneration != state.generation) return WidgetAction.REFRESH
        if (state.errorCode == "CLEANUP_FAILED") return WidgetAction.DISCONNECT
        return when (state.stage) {
            SessionStage.CONNECTED, SessionStage.RECOVERY_FAILED -> WidgetAction.DISCONNECT
            SessionStage.PREPARING, SessionStage.CONNECTING, SessionStage.VERIFYING, SessionStage.WAITING_NETWORK -> WidgetAction.CANCEL
            SessionStage.STOPPING -> WidgetAction.NONE
            SessionStage.OFFLINE, SessionStage.ERROR -> if (hasSelectedProfile && hasPermission) WidgetAction.CONNECT else WidgetAction.OPEN_SETUP
        }
    }
}
