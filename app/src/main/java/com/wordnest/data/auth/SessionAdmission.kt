package com.wordnest.data.auth

/** SDK identity is an observation; only [SessionAdmission.Ready] admits app content. */
data class SessionProfile(
    val displayName: String? = null,
    val email: String? = null,
    val photoUrl: String? = null,
)

data class SessionAccount(
    val uid: String,
    val isAnonymous: Boolean = false,
    val profile: SessionProfile = SessionProfile(),
)

data class RawAuthIdentity(val initialized: Boolean = false, val account: SessionAccount? = null)

data class ReadySession(
    val uid: String,
    val generation: Long,
    val profile: SessionProfile = SessionProfile(),
)

enum class AuthProvider { GOOGLE, FACEBOOK }
enum class SessionErrorStage { RESTORE, AUTHENTICATION, LOCAL_PREPARATION, IMPORT, RECOVERY }

sealed interface SessionAdmission {
    data class Restoring(val generation: Long) : SessionAdmission
    data class NeedsLogin(val reason: String? = null) : SessionAdmission
    data class Authenticating(val attemptId: Long, val generation: Long, val provider: AuthProvider) : SessionAdmission
    data class PreparingLocal(val uid: String, val generation: Long) : SessionAdmission
    data class AwaitGuestDecision(
        val uid: String,
        val generation: Long,
        val plan: com.wordnest.data.repository.ImportPlan,
    ) : SessionAdmission
    data class MergingLocal(val uid: String, val generation: Long) : SessionAdmission
    data class Ready(val session: ReadySession) : SessionAdmission
    data class Error(val generation: Long, val message: String, val stage: SessionErrorStage) : SessionAdmission
}

interface SessionAuthSource {
    val identity: kotlinx.coroutines.flow.StateFlow<RawAuthIdentity>
    fun currentAccount(): SessionAccount?
    /** Check validity after acquiring the SDK exchange lock, before starting a Task. */
    suspend fun authenticate(provider: AuthProvider, token: String, stillValid: () -> Boolean): SessionAccount
    fun signOutIfCurrent(expectedUid: String?)
}
