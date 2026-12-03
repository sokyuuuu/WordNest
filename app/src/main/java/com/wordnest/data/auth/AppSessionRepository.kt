package com.wordnest.data.auth

import com.google.firebase.FirebaseNetworkException
import com.google.firebase.auth.FirebaseAuthException
import com.wordnest.data.repository.GuestDataImportRepository
import com.wordnest.data.repository.ImportIntent
import com.wordnest.data.repository.ImportPlan
import com.wordnest.data.repository.ImportResult
import com.wordnest.util.Constants
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** Small seam for state-machine tests; production work remains in the Room repository. */
interface SessionLocalData {
    suspend fun ensureAccount(account: SessionAccount)
    suspend fun prepare(targetUid: String, sourceUids: Set<String>): ImportPlan?
    suspend fun apply(plan: ImportPlan, isLeaseValid: () -> Boolean): ImportResult
    suspend fun recover(intent: ImportIntent, isLeaseValid: () -> Boolean): ImportResult
}

/** The sole owner of admission. No SDK listener or screen can independently open the app. */
class AppSessionRepository(
    private val auth: SessionAuthSource,
    private val local: SessionLocalData,
    private val decisions: GuestImportDecisionStore,
    private val scope: CoroutineScope,
    private val restoreTimeoutMillis: Long = 5_000,
) {
    constructor(
        auth: SessionAuthSource,
        importer: GuestDataImportRepository,
        decisions: GuestImportDecisionStore,
        scope: CoroutineScope,
    ) : this(auth, object : SessionLocalData {
        override suspend fun ensureAccount(account: SessionAccount) =
            importer.ensureAccount(account.uid, account.profile.displayName, account.profile.email)
        override suspend fun prepare(targetUid: String, sourceUids: Set<String>) = importer.prepare(targetUid, sourceUids)
        override suspend fun apply(plan: ImportPlan, isLeaseValid: () -> Boolean) = importer.apply(plan, isLeaseValid)
        override suspend fun recover(intent: ImportIntent, isLeaseValid: () -> Boolean) = importer.recover(intent, isLeaseValid)
    }, decisions, scope)

    private val lock = Any()
    private var generation = 0L
    private var permittedAccount: SessionAccount? = null
    private var work: Job? = null
    private var restoreTimeout: Job? = null
    private val _admission = MutableStateFlow<SessionAdmission>(SessionAdmission.Restoring(generation))
    val admission: StateFlow<SessionAdmission> = _admission
    private val _activeSession = MutableStateFlow<ReadySession?>(null)
    val activeSession: StateFlow<ReadySession?> = _activeSession
    private val _appCurrentUserId = MutableStateFlow(Constants.DEFAULT_USER_ID)
    val appCurrentUserId: StateFlow<String> = _appCurrentUserId

    init {
        armRestoreTimeout(generation)
        scope.launch {
            auth.identity.collect { observed ->
                if (!observed.initialized) return@collect
                // Ignore an event queued before a newer SDK identity became current.
                if (observed.account != auth.currentAccount()) return@collect
                if (observed.account?.isAnonymous == true) {
                    scope.launch {
                        try {
                            decisions.rememberObservedAnonymousUid(observed.account.uid)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            // The exchange path persists this again before changing identity.
                        }
                    }
                }
                synchronized(lock) {
                    when (val state = _admission.value) {
                        is SessionAdmission.Restoring -> {
                            restoreTimeout?.cancel()
                            val account = observed.account
                            if (account == null || account.isAnonymous) {
                                permittedAccount = null
                                publish(SessionAdmission.NeedsLogin())
                            } else {
                                permittedAccount = account
                                startPreparation(account, generation)
                            }
                        }
                        is SessionAdmission.Ready -> {
                            if (observed.account?.uid != state.session.uid || observed.account?.isAnonymous != false) {
                                closeGate()
                                publish(SessionAdmission.NeedsLogin("Vui lòng đăng nhập lại để tiếp tục."))
                            }
                        }
                        is SessionAdmission.PreparingLocal,
                        is SessionAdmission.AwaitGuestDecision,
                        is SessionAdmission.MergingLocal -> {
                            val allowed = permittedAccount
                            if (allowed == null || observed.account?.uid != allowed.uid || observed.account?.isAnonymous != false) {
                                closeGate()
                                publish(SessionAdmission.NeedsLogin("Tài khoản đã thay đổi. Vui lòng đăng nhập lại."))
                            }
                        }
                        else -> Unit // An untagged raw callback cannot complete a picker attempt.
                    }
                }
            }
        }
    }

    private fun armRestoreTimeout(expectedGeneration: Long) {
        restoreTimeout?.cancel()
        restoreTimeout = scope.launch {
            delay(restoreTimeoutMillis)
            synchronized(lock) {
                if (generation == expectedGeneration && _admission.value is SessionAdmission.Restoring) {
                    publish(SessionAdmission.Error(generation, "Chưa thể khôi phục đăng nhập. Hãy thử lại.", SessionErrorStage.RESTORE))
                }
            }
        }
    }

    /** Called before opening the provider UI; the returned id must accompany its result. */
    fun beginSignIn(provider: AuthProvider): Long? = synchronized(lock) {
        val state = _admission.value
        if (state !is SessionAdmission.NeedsLogin && state !is SessionAdmission.Error) return null
        closeGate()
        val attempt = generation
        publish(SessionAdmission.Authenticating(attempt, generation, provider))
        attempt
    }

    fun submitGoogleIdToken(attemptId: Long, token: String) = submit(attemptId, AuthProvider.GOOGLE, token)
    fun submitFacebookAccessToken(attemptId: Long, token: String) = submit(attemptId, AuthProvider.FACEBOOK, token)

    private fun submit(attemptId: Long, provider: AuthProvider, token: String) {
        synchronized(lock) {
            val state = _admission.value as? SessionAdmission.Authenticating ?: return
            if (state.attemptId != attemptId || state.provider != provider || work?.isActive == true) return
            work = scope.launch {
                try {
                    // Anonymous UID is saved before the SDK can replace it with a real user.
                    auth.currentAccount()?.takeIf { it.isAnonymous }?.let {
                        decisions.rememberObservedAnonymousUid(it.uid)
                    }
                    if (!isAttemptCurrent(attemptId, provider)) return@launch
                    val account = auth.authenticate(provider, token) { isAttemptCurrent(attemptId, provider) }
                    synchronized(lock) {
                        if (!isAttemptCurrent(attemptId, provider)) {
                            cleanupLateAccount(account)
                            return@launch
                        }
                        if (account.isAnonymous || auth.currentAccount()?.uid != account.uid) {
                            closeGate()
                            publish(SessionAdmission.NeedsLogin("Không xác thực được tài khoản. Vui lòng thử lại."))
                            return@launch
                        }
                        permittedAccount = account
                        // Do not launch preparation a second time from an SDK callback.
                        publish(SessionAdmission.PreparingLocal(account.uid, generation))
                    }
                    prepareAccount(account, attemptId)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    synchronized(lock) {
                        if (isAttemptCurrent(attemptId, provider)) {
                            publish(
                                SessionAdmission.Error(
                                    generation = generation,
                                    message = mapAuthErrorMessage(error),
                                    stage = SessionErrorStage.AUTHENTICATION,
                                ),
                            )
                        }
                    }
                }
            }
        }
    }

    private fun isAttemptCurrent(attemptId: Long, provider: AuthProvider): Boolean = synchronized(lock) {
        val state = _admission.value as? SessionAdmission.Authenticating
        generation == attemptId && state?.attemptId == attemptId && state.provider == provider
    }

    private fun cleanupLateAccount(account: SessionAccount) {
        // Never clear the account while a newer attempt or admitted session owns the SDK.
        if (_admission.value is SessionAdmission.NeedsLogin && auth.currentAccount()?.uid == account.uid) {
            auth.signOutIfCurrent(account.uid)
        }
    }

    private fun startPreparation(account: SessionAccount, expectedGeneration: Long) {
        publish(SessionAdmission.PreparingLocal(account.uid, expectedGeneration))
        work = scope.launch { prepareAccount(account, expectedGeneration) }
    }

    private suspend fun prepareAccount(account: SessionAccount, expectedGeneration: Long) {
        try {
            if (!leaseValid(account.uid, expectedGeneration)) return
            local.ensureAccount(account)
            if (!leaseValid(account.uid, expectedGeneration)) return
            // Reconcile durable consent before checking whether the source is empty.
            val intent = try {
                decisions.pendingIntent(account.uid)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failLocal(account.uid, expectedGeneration, SessionErrorStage.RECOVERY,
                    "Chưa đọc được trạng thái gộp dữ liệu. Hãy xem lại trước khi tiếp tục.")
                return
            }
            if (intent != null) {
                synchronized(lock) {
                    if (!leaseValid(account.uid, expectedGeneration)) return
                    publish(SessionAdmission.MergingLocal(account.uid, expectedGeneration))
                }
                val result = local.recover(intent) { leaseValid(account.uid, expectedGeneration) }
                if (!acceptImportResult(result, account, expectedGeneration, recovering = true)) return
                clearIntentBestEffort(account.uid)
            }
            val sources = (decisions.observedAnonymousUids() + Constants.DEFAULT_USER_ID) - account.uid -
                decisions.keptSeparateSources(account.uid)
            val plan = local.prepare(account.uid, sources)
            synchronized(lock) {
                if (!leaseValid(account.uid, expectedGeneration)) return
                if (plan == null) openGate(account, expectedGeneration)
                else publish(SessionAdmission.AwaitGuestDecision(account.uid, expectedGeneration, plan))
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failLocal(account.uid, expectedGeneration, SessionErrorStage.LOCAL_PREPARATION,
                "Chưa thể chuẩn bị dữ liệu trên thiết bị. Dữ liệu vẫn được giữ. Hãy thử lại.")
        }
    }

    fun mergeGuestData() {
        synchronized(lock) {
            val state = _admission.value as? SessionAdmission.AwaitGuestDecision ?: return
            val account = permittedAccount ?: return
            if (!leaseValid(state.uid, state.generation)) return
            publish(SessionAdmission.MergingLocal(state.uid, state.generation))
            work = scope.launch {
                try {
                    decisions.saveIntent(state.plan.intent)
                    if (!leaseValid(state.uid, state.generation)) return@launch
                    val result = local.apply(state.plan) { leaseValid(state.uid, state.generation) }
                    if (!leaseValid(state.uid, state.generation)) return@launch
                    if (result == ImportResult.PlanChanged) {
                        // This transaction did not apply. Discard only its consent marker,
                        // then show the changed preview for a new explicit decision.
                        decisions.clearIntent(account.uid)
                        val refreshed = local.prepare(account.uid, state.plan.sourceUids)
                        synchronized(lock) {
                            if (leaseValid(account.uid, state.generation)) {
                                if (refreshed != null) {
                                    publish(SessionAdmission.AwaitGuestDecision(account.uid, state.generation, refreshed))
                                } else {
                                    publish(SessionAdmission.Error(state.generation,
                                        "Dữ liệu nguồn đã thay đổi. Hãy xem lại hoặc giữ dữ liệu hiện có.",
                                        SessionErrorStage.RECOVERY))
                                }
                            }
                        }
                        return@launch
                    }
                    if (!acceptImportResult(result, account, state.generation)) return@launch
                    // If marker cleanup fails after Room commit, the next launch verifies the post-image.
                    clearIntentBestEffort(account.uid)
                    synchronized(lock) {
                        if (leaseValid(account.uid, state.generation)) openGate(account, state.generation)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    failLocal(account.uid, state.generation, SessionErrorStage.IMPORT,
                        "Chưa thể hoàn tất gộp dữ liệu. Hãy thử lại để kiểm tra an toàn.")
                }
            }
        }
    }

    fun keepGuestSeparate() {
        synchronized(lock) {
            val current = _admission.value
            if (current is SessionAdmission.Error && current.stage == SessionErrorStage.RECOVERY) {
                keepCurrentDataAfterRecovery(current)
                return
            }
            val state = current as? SessionAdmission.AwaitGuestDecision ?: return
            val account = permittedAccount ?: return
            if (!leaseValid(state.uid, state.generation)) return
            publish(SessionAdmission.MergingLocal(state.uid, state.generation))
            work = scope.launch {
                try {
                    decisions.keepSeparate(state.uid, state.plan.sourceUids)
                    decisions.clearIntent(state.uid)
                    synchronized(lock) {
                        if (leaseValid(state.uid, state.generation)) openGate(account, state.generation)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    failLocal(state.uid, state.generation, SessionErrorStage.IMPORT,
                        "Chưa lưu được lựa chọn. Dữ liệu vẫn được giữ. Hãy thử lại.")
                }
            }
        }
    }

    /** Explicitly review a new snapshot; a changed recovery marker never auto-opens the gate. */
    fun reviewGuestData() {
        synchronized(lock) {
            val state = _admission.value as? SessionAdmission.Error ?: return
            if (state.stage != SessionErrorStage.RECOVERY) return
            val account = permittedAccount ?: return
            if (!leaseValid(account.uid, state.generation)) return
            publish(SessionAdmission.PreparingLocal(account.uid, state.generation))
            work = scope.launch {
                try {
                    val sources = decisions.observedAnonymousUids() + Constants.DEFAULT_USER_ID
                    val plan = local.prepare(account.uid, sources - account.uid)
                    synchronized(lock) {
                        if (!leaseValid(account.uid, state.generation)) return@launch
                        if (plan == null) {
                            publish(SessionAdmission.Error(state.generation,
                                "Không còn dữ liệu nguồn để gộp. Bạn có thể giữ dữ liệu hiện có hoặc đăng xuất để kiểm tra.",
                                SessionErrorStage.RECOVERY))
                        } else {
                            // Saving this newly reviewed plan on merge replaces the old marker.
                            publish(SessionAdmission.AwaitGuestDecision(account.uid, state.generation, plan))
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    failLocal(account.uid, state.generation, SessionErrorStage.RECOVERY,
                        "Chưa đọc được dữ liệu để xem lại. Hãy thử lại.")
                }
            }
        }
    }

    private fun keepCurrentDataAfterRecovery(state: SessionAdmission.Error) {
        val account = permittedAccount ?: return
        if (!leaseValid(account.uid, state.generation)) return
        publish(SessionAdmission.MergingLocal(account.uid, state.generation))
        work = scope.launch {
            try {
                val sources = (decisions.observedAnonymousUids() + Constants.DEFAULT_USER_ID) - account.uid
                decisions.keepSeparate(account.uid, sources)
                // This is an explicit choice to retain the current Room images. It never
                // replays an unverified import or attempts a guessed rollback.
                decisions.clearIntent(account.uid)
                synchronized(lock) {
                    if (leaseValid(account.uid, state.generation)) openGate(account, state.generation)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failLocal(account.uid, state.generation, SessionErrorStage.RECOVERY,
                    "Chưa lưu được lựa chọn giữ dữ liệu hiện có. Hãy thử lại.")
            }
        }
    }

    private fun acceptImportResult(
        result: ImportResult,
        account: SessionAccount,
        expectedGeneration: Long,
        recovering: Boolean = false,
    ): Boolean {
        if (!leaseValid(account.uid, expectedGeneration)) return false
        return when (result) {
            ImportResult.Committed, ImportResult.AlreadyApplied -> true
            ImportResult.UserChanged -> false
            ImportResult.PlanChanged -> {
                failLocal(account.uid, expectedGeneration, SessionErrorStage.RECOVERY,
                    "Dữ liệu đã thay đổi. Hãy kiểm tra lại trước khi gộp.")
                false
            }
            ImportResult.RecoveryRequired -> {
                failLocal(account.uid, expectedGeneration, SessionErrorStage.RECOVERY,
                    "Cần kiểm tra lại dữ liệu đã gộp. Dữ liệu vẫn được giữ an toàn.")
                false
            }
            is ImportResult.Failed -> {
                failLocal(account.uid, expectedGeneration,
                    if (recovering) SessionErrorStage.RECOVERY else SessionErrorStage.IMPORT,
                    "Chưa thể hoàn tất dữ liệu trên thiết bị. Hãy thử lại.")
                false
            }
        }
    }

    private fun failLocal(uid: String, expectedGeneration: Long, stage: SessionErrorStage, message: String) {
        synchronized(lock) {
            if (leaseValid(uid, expectedGeneration)) publish(SessionAdmission.Error(expectedGeneration, message, stage))
        }
    }

    fun retry() {
        synchronized(lock) {
            val error = _admission.value as? SessionAdmission.Error ?: return
            val account = permittedAccount
            if (error.stage == SessionErrorStage.RESTORE) {
                closeGate()
                publish(SessionAdmission.Restoring(generation))
                armRestoreTimeout(generation)
                val identity = auth.identity.value
                if (identity.initialized) {
                    restoreTimeout?.cancel()
                    val restored = auth.currentAccount()
                    if (restored == null || restored.isAnonymous) publish(SessionAdmission.NeedsLogin())
                    else {
                        permittedAccount = restored
                        startPreparation(restored, generation)
                    }
                }
            } else if (account != null && leaseValid(account.uid, generation)) {
                startPreparation(account, generation)
            } else {
                closeGate()
                publish(SessionAdmission.NeedsLogin())
            }
        }
    }

    fun failSignIn(attemptId: Long, message: String) {
        synchronized(lock) {
            val state = _admission.value as? SessionAdmission.Authenticating ?: return
            if (state.attemptId != attemptId) return
            closeGate()
            publish(SessionAdmission.Error(generation, message, SessionErrorStage.AUTHENTICATION))
        }
    }

    fun cancelSignIn(attemptId: Long? = null) {
        synchronized(lock) {
            val state = _admission.value
            if (attemptId == null && state is SessionAdmission.Ready) return
            if (attemptId != null && (state !is SessionAdmission.Authenticating || state.attemptId != attemptId)) return
            val preparingUid = permittedAccount?.uid
            closeGate()
            publish(SessionAdmission.NeedsLogin())
            if (preparingUid != null) auth.signOutIfCurrent(preparingUid)
        }
    }

    fun signOut(expectedSession: ReadySession? = null) {
        synchronized(lock) {
            // A confirmation belongs to one admitted lease, even if the same UID signs in again.
            if (expectedSession != null && !isCurrent(expectedSession)) return
            val uid = permittedAccount?.uid ?: auth.currentAccount()?.uid
            closeGate()
            val logoutGeneration = generation
            publish(SessionAdmission.NeedsLogin())
            try {
                if (uid != null) auth.signOutIfCurrent(uid)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Keep the app closed if provider cleanup fails; raw SDK events cannot re-admit it.
                if (generation == logoutGeneration && _admission.value is SessionAdmission.NeedsLogin) {
                    publish(SessionAdmission.NeedsLogin("Chưa thể hoàn tất đăng xuất. Vui lòng thử đăng nhập lại."))
                }
            }
        }
    }

    private suspend fun clearIntentBestEffort(uid: String) {
        try {
            decisions.clearIntent(uid)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Room post-condition is already proven; next startup reconciles and clears the marker.
        }
    }

    private fun mapAuthErrorMessage(error: Exception): String = when {
        error is FirebaseNetworkException || error is IOException ->
            "Cần kết nối mạng để đăng nhập. Hãy kiểm tra kết nối rồi thử lại."
        error is FirebaseAuthException ->
            "Không xác thực được tài khoản. Hãy thử đăng nhập lại."
        else ->
            "Đăng nhập chưa thành công. Hãy thử lại."
    }

    fun isCurrent(session: ReadySession): Boolean = synchronized(lock) {
        _activeSession.value == session && leaseValid(session.uid, session.generation)
    }

    private fun leaseValid(uid: String, expectedGeneration: Long): Boolean = synchronized(lock) {
        generation == expectedGeneration && permittedAccount?.uid == uid &&
            auth.currentAccount()?.let { it.uid == uid && !it.isAnonymous } == true
    }

    private fun openGate(account: SessionAccount, expectedGeneration: Long) {
        if (leaseValid(account.uid, expectedGeneration)) {
            publish(SessionAdmission.Ready(ReadySession(account.uid, expectedGeneration, account.profile)))
        }
    }

    private fun closeGate() {
        generation++
        permittedAccount = null
        work?.cancel()
        work = null
        restoreTimeout?.cancel()
        _activeSession.value = null
        _appCurrentUserId.value = Constants.DEFAULT_USER_ID
    }

    private fun publish(state: SessionAdmission) {
        // Publish null before the UI state so background consumers revoke the old lease.
        val session = (state as? SessionAdmission.Ready)?.session
        _activeSession.value = session
        _appCurrentUserId.value = session?.uid ?: Constants.DEFAULT_USER_ID
        _admission.value = state
    }
}
