package com.wordnest.data.auth

import com.wordnest.data.repository.ImportIntent
import com.wordnest.data.repository.ImportPlan
import com.wordnest.data.repository.ImportResult
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AppSessionRepositoryTest {
    @Test fun `SDK must initialize and a synthetic guest never admits content`() = runTest {
        val auth = FakeAuth()
        val local = FakeLocal()
        val repository = AppSessionRepository(auth, local, FakeDecisions(), backgroundScope)
        runCurrent()
        assertTrue(repository.admission.value is SessionAdmission.Restoring)
        auth.observe(null)
        runCurrent()
        assertTrue(repository.admission.value is SessionAdmission.NeedsLogin)
        assertNull(repository.activeSession.value)
        assertEquals(0, local.preparations)
    }

    @Test fun `restored real account opens local content without a network request`() = runTest {
        val auth = FakeAuth()
        val local = FakeLocal()
        val repository = AppSessionRepository(auth, local, FakeDecisions(), backgroundScope)
        auth.observe(SessionAccount("A"))
        runCurrent()
        assertEquals("A", repository.activeSession.value?.uid)
        assertEquals("A", repository.appCurrentUserId.value)
        assertEquals(1, local.preparations)
        assertEquals(0, auth.exchangeCalls)
        val lease = repository.activeSession.value
        auth.observe(SessionAccount("A", profile = SessionProfile(displayName = "Refreshed")))
        runCurrent()
        assertEquals(lease, repository.activeSession.value)
        assertEquals(1, local.preparations)
    }

    @Test fun `anonymous account is remembered but cannot enter app`() = runTest {
        val auth = FakeAuth()
        val decisions = FakeDecisions()
        val repository = AppSessionRepository(auth, FakeLocal(), decisions, backgroundScope)
        auth.observe(SessionAccount("anonymous-source", isAnonymous = true))
        runCurrent()
        assertTrue(repository.admission.value is SessionAdmission.NeedsLogin)
        assertEquals(setOf("anonymous-source"), decisions.observed)
        assertNull(repository.activeSession.value)
    }

    @Test fun `uninitialized restore times out after five seconds and retry has a new generation`() = runTest {
        val auth = FakeAuth()
        val repository = AppSessionRepository(auth, FakeLocal(), FakeDecisions(), backgroundScope)
        runCurrent()
        advanceTimeBy(5_000)
        runCurrent()
        val error = repository.admission.value as SessionAdmission.Error
        assertEquals(SessionErrorStage.RESTORE, error.stage)
        repository.retry()
        val restoring = repository.admission.value as SessionAdmission.Restoring
        assertTrue(restoring.generation > error.generation)
        auth.observe(SessionAccount("A"))
        runCurrent()
        assertEquals("A", repository.activeSession.value?.uid)
    }

    @Test fun `SDK callback during picker cannot open content and duplicate tap is ignored`() = runTest {
        val auth = FakeAuth()
        val local = FakeLocal()
        val repository = AppSessionRepository(auth, local, FakeDecisions(), backgroundScope)
        auth.observe(null)
        runCurrent()
        val attempt = repository.beginSignIn(AuthProvider.GOOGLE)!!
        assertNull(repository.beginSignIn(AuthProvider.GOOGLE))
        auth.observe(SessionAccount("A"))
        runCurrent()
        assertTrue(repository.admission.value is SessionAdmission.Authenticating)
        assertEquals(0, local.preparations)
        repository.submitGoogleIdToken(attempt, "token")
        repository.submitGoogleIdToken(attempt, "duplicate")
        runCurrent()
        assertEquals(1, auth.exchangeCalls)
        auth.results.send(SessionAccount("A"))
        runCurrent()
        assertEquals("A", repository.activeSession.value?.uid)
        assertEquals(1, local.preparations)
    }

    @Test fun `null revokes ready immediately and late callback cannot reopen it`() = runTest {
        val auth = FakeAuth()
        val repository = AppSessionRepository(auth, FakeLocal(), FakeDecisions(), backgroundScope)
        auth.observe(SessionAccount("A"))
        runCurrent()
        val lease = repository.activeSession.value!!
        auth.observe(null)
        runCurrent()
        assertNull(repository.activeSession.value)
        assertFalse(repository.isCurrent(lease))
        auth.observe(SessionAccount("A"))
        runCurrent()
        assertNull(repository.activeSession.value)
        assertTrue(repository.admission.value is SessionAdmission.NeedsLogin)
    }

    @Test fun `logout closes gate before SDK signout and stale picker result cannot exchange`() = runTest {
        val auth = FakeAuth()
        val repository = AppSessionRepository(auth, FakeLocal(), FakeDecisions(), backgroundScope)
        auth.observe(null)
        runCurrent()
        val attempt = repository.beginSignIn(AuthProvider.GOOGLE)!!
        repository.cancelSignIn(attempt)
        repository.submitGoogleIdToken(attempt, "late-token")
        runCurrent()
        assertEquals(0, auth.exchangeCalls)
        auth.observe(SessionAccount("A"))
        runCurrent()
        assertNull(repository.activeSession.value)
    }

    @Test fun `cancelled SDK task remains serialized and its result cannot complete newer attempt`() = runTest {
        val auth = FakeAuth()
        val repository = AppSessionRepository(auth, FakeLocal(), FakeDecisions(), backgroundScope)
        auth.observe(null)
        runCurrent()
        val first = repository.beginSignIn(AuthProvider.GOOGLE)!!
        repository.submitGoogleIdToken(first, "A-token")
        runCurrent()
        repository.cancelSignIn(first)
        val second = repository.beginSignIn(AuthProvider.GOOGLE)!!
        repository.submitGoogleIdToken(second, "B-token")
        runCurrent()
        assertEquals(1, auth.exchangeCalls)
        auth.results.send(SessionAccount("A"))
        runCurrent()
        assertEquals(2, auth.exchangeCalls)
        assertNull(repository.activeSession.value)
        assertTrue(repository.admission.value is SessionAdmission.Authenticating)
        auth.results.send(SessionAccount("B"))
        runCurrent()
        assertEquals("B", repository.activeSession.value?.uid)
        assertTrue(auth.signedOut.none { it == "B" })
    }

    @Test fun `local preparation must finish before ready and logout discards its late result`() = runTest {
        val auth = FakeAuth()
        val local = FakeLocal().apply { waitForPreparation = CompletableDeferred() }
        val repository = AppSessionRepository(auth, local, FakeDecisions(), backgroundScope)
        auth.observe(SessionAccount("A"))
        runCurrent()
        assertTrue(repository.admission.value is SessionAdmission.PreparingLocal)
        assertNull(repository.activeSession.value)
        auth.onSignOut = { assertNull(repository.activeSession.value) }
        repository.signOut()
        local.waitForPreparation!!.complete(Unit)
        runCurrent()
        assertTrue(repository.admission.value is SessionAdmission.NeedsLogin)
        assertNull(repository.activeSession.value)
    }

    @Test fun `failure preparing local data keeps gate closed and retry uses same SDK identity`() = runTest {
        val auth = FakeAuth()
        val local = FakeLocal().apply { failPreparation = true }
        val repository = AppSessionRepository(auth, local, FakeDecisions(), backgroundScope)
        auth.observe(SessionAccount("A"))
        runCurrent()
        assertTrue(repository.admission.value is SessionAdmission.Error)
        assertNull(repository.activeSession.value)
        local.failPreparation = false
        repository.retry()
        runCurrent()
        assertEquals("A", repository.activeSession.value?.uid)
        assertEquals(0, auth.exchangeCalls)
    }

    @Test fun `legacy payload awaits consent and a failed separate decision cannot admit content`() = runTest {
        val auth = FakeAuth()
        val local = FakeLocal().apply { nextPlan = plan() }
        val decisions = FakeDecisions().apply { failSeparate = true }
        val repository = AppSessionRepository(auth, local, decisions, backgroundScope)
        auth.observe(SessionAccount("A"))
        runCurrent()
        assertTrue(repository.admission.value is SessionAdmission.AwaitGuestDecision)
        assertNull(repository.activeSession.value)
        repository.keepGuestSeparate()
        runCurrent()
        assertTrue(repository.admission.value is SessionAdmission.Error)
        assertNull(repository.activeSession.value)
        assertEquals(0, local.applies)
    }

    @Test fun `merge persists consent before apply and only committed local result opens gate`() = runTest {
        val auth = FakeAuth()
        val decisions = FakeDecisions()
        val local = FakeLocal().apply {
            nextPlan = plan()
            onApply = { assertNotNull(decisions.intent) }
        }
        val repository = AppSessionRepository(auth, local, decisions, backgroundScope)
        auth.observe(SessionAccount("A"))
        runCurrent()
        repository.mergeGuestData()
        runCurrent()
        assertEquals(1, local.applies)
        assertNull(decisions.intent)
        assertEquals("A", repository.activeSession.value?.uid)
    }

    @Test fun `failed guest import allows keeping data separate without replaying it`() = runTest {
        val auth = FakeAuth()
        val decisions = FakeDecisions()
        val local = FakeLocal().apply {
            nextPlan = plan()
            applyResult = ImportResult.Failed(IllegalStateException("Room transaction failed"))
        }
        val repository = AppSessionRepository(auth, local, decisions, backgroundScope)
        auth.observe(SessionAccount("A"))
        runCurrent()
        repository.mergeGuestData()
        runCurrent()

        assertEquals(SessionErrorStage.RECOVERY, (repository.admission.value as SessionAdmission.Error).stage)
        assertNull(repository.activeSession.value)
        assertEquals(plan().intent, decisions.intent)

        repository.keepGuestSeparate()
        runCurrent()
        assertEquals("A", repository.activeSession.value?.uid)
        assertNull(decisions.intent)
        assertEquals(1, local.applies)
        assertEquals(0, local.recoveries)
    }

    @Test fun `pending postcommit intent is reconciled before empty source can open app`() = runTest {
        val auth = FakeAuth()
        val decisions = FakeDecisions().apply { intent = plan().intent }
        val local = FakeLocal().apply { recoveryResult = ImportResult.RecoveryRequired }
        val repository = AppSessionRepository(auth, local, decisions, backgroundScope)
        auth.observe(SessionAccount("A"))
        runCurrent()
        assertEquals(1, local.recoveries)
        assertEquals(0, local.preparations)
        assertEquals(SessionErrorStage.RECOVERY, (repository.admission.value as SessionAdmission.Error).stage)
        assertNull(repository.activeSession.value)
        repository.reviewGuestData()
        runCurrent()
        assertTrue(repository.admission.value is SessionAdmission.Error)
        assertNull(repository.activeSession.value)
        repository.keepGuestSeparate()
        runCurrent()
        assertEquals("A", repository.activeSession.value?.uid)
        assertNull(decisions.intent)
        assertEquals(0, local.applies)
    }

    @Test fun `postcommit marker verified on restart opens app without applying twice`() = runTest {
        val auth = FakeAuth()
        val decisions = FakeDecisions().apply { intent = plan().intent }
        val local = FakeLocal().apply { recoveryResult = ImportResult.AlreadyApplied }
        val repository = AppSessionRepository(auth, local, decisions, backgroundScope)
        auth.observe(SessionAccount("A"))
        runCurrent()
        assertEquals(1, local.recoveries)
        assertEquals(0, local.applies)
        assertNull(decisions.intent)
        assertEquals("A", repository.activeSession.value?.uid)
    }

    @Test fun `changed import plan returns to preview and requires a new decision`() = runTest {
        val auth = FakeAuth()
        val decisions = FakeDecisions()
        val local = FakeLocal().apply { nextPlan = plan(); applyResult = ImportResult.PlanChanged }
        val repository = AppSessionRepository(auth, local, decisions, backgroundScope)
        auth.observe(SessionAccount("A"))
        runCurrent()
        repository.mergeGuestData()
        runCurrent()
        assertTrue(repository.admission.value is SessionAdmission.AwaitGuestDecision)
        assertNull(repository.activeSession.value)
        assertNull(decisions.intent)
        assertEquals(2, local.preparations)
    }

    @Test fun `marker cleanup failure after committed merge still opens gate and reconciles on restart`() = runTest {
        val auth = FakeAuth()
        val decisions = FakeDecisions().apply { failClearIntent = true }
        val local = FakeLocal().apply { nextPlan = plan() }
        val firstSession = AppSessionRepository(auth, local, decisions, backgroundScope)
        auth.observe(SessionAccount("A"))
        runCurrent()
        firstSession.mergeGuestData()
        runCurrent()

        // Room đã commit và xác nhận post-condition: vẫn mở Ready dù xóa marker lỗi.
        assertEquals("A", firstSession.activeSession.value?.uid)
        assertNotNull(decisions.intent)
        assertEquals(1, local.applies)

        // Khởi động lại tiến trình: đối soát post-image -> AlreadyApplied -> dọn marker sạch.
        decisions.failClearIntent = false
        local.nextPlan = null
        local.recoveryResult = ImportResult.AlreadyApplied
        val restarted = AppSessionRepository(auth, local, decisions, backgroundScope)
        runCurrent()
        assertEquals("A", restarted.activeSession.value?.uid)
        assertEquals(1, local.recoveries)
        assertEquals(1, local.applies)
        assertNull(decisions.intent)
    }

    @Test fun `raw SDK callback A during or after attempt B never completes B with A or signs out B`() = runTest {
        val auth = FakeAuth()
        val local = FakeLocal()
        val repository = AppSessionRepository(auth, local, FakeDecisions(), backgroundScope)
        auth.observe(null)
        runCurrent()

        val attemptB = repository.beginSignIn(AuthProvider.GOOGLE)!!
        // Callback raw A chen ngang trong lúc B đang mở picker: KHÔNG được hoàn tất B bằng A.
        auth.observe(SessionAccount("A"))
        runCurrent()
        assertTrue(repository.admission.value is SessionAdmission.Authenticating)
        assertNull(repository.activeSession.value)

        repository.submitGoogleIdToken(attemptB, "B-token")
        runCurrent()
        auth.results.send(SessionAccount("B"))
        runCurrent()
        assertEquals("B", repository.activeSession.value?.uid)
        assertTrue(auth.signedOut.none { it == "B" })
    }

    @Test fun `readyA to null to readyB revokes lease before signOut and isolates generations`() = runTest {
        val auth = FakeAuth()
        val repository = AppSessionRepository(auth, FakeLocal(), FakeDecisions(), backgroundScope)
        auth.observe(SessionAccount("A"))
        runCurrent()
        val leaseA = repository.activeSession.value!!
        assertEquals("A", leaseA.uid)

        // cancelSignIn(null) không được vô tình đóng phiên Ready; phải dùng signOut tường minh.
        repository.cancelSignIn(null)
        assertEquals(leaseA, repository.activeSession.value)

        var activeDuringSignOut: ReadySession? = leaseA
        auth.onSignOut = { activeDuringSignOut = repository.activeSession.value }
        repository.signOut()
        assertNull(activeDuringSignOut)
        assertNull(repository.activeSession.value)
        assertFalse(repository.isCurrent(leaseA))
        assertTrue(repository.admission.value is SessionAdmission.NeedsLogin)

        val attemptB = repository.beginSignIn(AuthProvider.GOOGLE)!!
        repository.submitGoogleIdToken(attemptB, "token-B")
        runCurrent()
        auth.results.send(SessionAccount("B"))
        runCurrent()

        val leaseB = repository.activeSession.value!!
        assertEquals("B", leaseB.uid)
        assertTrue(leaseB.generation > leaseA.generation)
        assertFalse(repository.isCurrent(leaseA))
        assertTrue(repository.isCurrent(leaseB))
    }

    @Test fun `confirmed logout revokes its lease before SDK cleanup and duplicate confirmation is ignored`() = runTest {
        val auth = FakeAuth()
        val repository = AppSessionRepository(auth, FakeLocal(), FakeDecisions(), backgroundScope)
        auth.observe(SessionAccount("A"))
        runCurrent()
        val confirmedSession = repository.activeSession.value!!
        auth.onSignOut = { assertNull(repository.activeSession.value) }

        repository.signOut(confirmedSession)
        repository.signOut(confirmedSession)

        assertEquals(listOf("A"), auth.signedOut)
        assertNull(repository.activeSession.value)
        assertTrue(repository.admission.value is SessionAdmission.NeedsLogin)
    }

    @Test fun `stale logout confirmation cannot close a new account or a new generation of the same account`() = runTest {
        for (replacementUid in listOf("A", "B")) {
            val auth = FakeAuth()
            val repository = AppSessionRepository(auth, FakeLocal(), FakeDecisions(), backgroundScope)
            auth.observe(SessionAccount("A"))
            runCurrent()
            val oldSession = repository.activeSession.value!!
            repository.signOut(oldSession)

            val attempt = repository.beginSignIn(AuthProvider.GOOGLE)!!
            repository.submitGoogleIdToken(attempt, "replacement-token")
            runCurrent()
            auth.results.send(SessionAccount(replacementUid))
            runCurrent()
            val newSession = repository.activeSession.value!!
            assertTrue(newSession.generation > oldSession.generation)

            repository.signOut(oldSession)

            assertEquals(newSession, repository.activeSession.value)
            assertTrue(repository.isCurrent(newSession))
            assertEquals(listOf("A"), auth.signedOut)
        }
    }

    @Test fun `provider cleanup failure leaves login gate closed with safe guidance`() = runTest {
        val auth = FakeAuth()
        val repository = AppSessionRepository(auth, FakeLocal(), FakeDecisions(), backgroundScope)
        auth.observe(SessionAccount("A"))
        runCurrent()
        val confirmedSession = repository.activeSession.value!!
        auth.onSignOut = { throw IOException("private provider details") }

        repository.signOut(confirmedSession)

        assertNull(repository.activeSession.value)
        assertFalse(repository.isCurrent(confirmedSession))
        val login = repository.admission.value as SessionAdmission.NeedsLogin
        val reason = login.reason.orEmpty()
        assertTrue(reason.contains("đăng xuất"))
        assertFalse(reason.contains("private provider details"))
        // A provider callback after the failed cleanup must not silently reopen the app.
        auth.observe(SessionAccount("A", profile = SessionProfile(displayName = "Refreshed")))
        runCurrent()
        assertNull(repository.activeSession.value)
        assertTrue(repository.admission.value is SessionAdmission.NeedsLogin)
    }

    @Test fun `cancel at guest decision signs out preparing account without merging or keeping separate`() = runTest {
        val auth = FakeAuth()
        val decisions = FakeDecisions()
        val local = FakeLocal().apply { nextPlan = plan() }
        val repository = AppSessionRepository(auth, local, decisions, backgroundScope)
        auth.observe(SessionAccount("A"))
        runCurrent()
        assertTrue(repository.admission.value is SessionAdmission.AwaitGuestDecision)

        repository.cancelSignIn()
        runCurrent()
        assertTrue(repository.admission.value is SessionAdmission.NeedsLogin)
        assertNull(repository.activeSession.value)
        assertEquals(listOf("A"), auth.signedOut)
        assertEquals(0, local.applies)
        assertNull(decisions.intent)
    }

    @Test fun `network error during sign in reports network guidance without leaking exception text or token`() = runTest {
        val auth = FakeAuth().apply { nextFailure = IOException("secret-oauth-token-12345 internal host") }
        val repository = AppSessionRepository(auth, FakeLocal(), FakeDecisions(), backgroundScope)
        auth.observe(null)
        runCurrent()
        val attempt = repository.beginSignIn(AuthProvider.GOOGLE)!!
        repository.submitGoogleIdToken(attempt, "secret-oauth-token-12345")
        runCurrent()

        val error = repository.admission.value as SessionAdmission.Error
        assertEquals(SessionErrorStage.AUTHENTICATION, error.stage)
        assertTrue(error.message.contains("kết nối mạng"))
        assertFalse(error.message.contains("secret-oauth-token"))
        assertFalse(error.message.contains("internal host"))
    }

    private fun plan() = ImportPlan(
        targetUid = "A", sourceUids = setOf("user_default"), deckCount = 1,
        wordCount = 2, historyCount = 3, renames = emptyList(),
        intent = ImportIntent("A", setOf("user_default"), "2026-12-03T00:00:00Z",
            "pre-source", "pre-target", "post-source", "post-target", "plan", emptyList()),
    )

    private class FakeAuth : SessionAuthSource {
        override val identity = MutableStateFlow(RawAuthIdentity())
        private var account: SessionAccount? = null
        val results = Channel<SessionAccount>(Channel.UNLIMITED)
        private val mutex = Mutex()
        var exchangeCalls = 0
        var nextFailure: Exception? = null
        val signedOut = mutableListOf<String?>()
        var onSignOut: (() -> Unit)? = null
        fun observe(value: SessionAccount?) {
            account = value
            identity.value = RawAuthIdentity(true, value)
        }
        override fun currentAccount() = account
        override suspend fun authenticate(provider: AuthProvider, token: String, stillValid: () -> Boolean): SessionAccount =
            mutex.withLock {
                if (!stillValid()) throw CancellationException()
                withContext(NonCancellable) {
                    exchangeCalls++
                    nextFailure?.let { failure ->
                        nextFailure = null
                        throw failure
                    }
                    results.receive().also(::observe)
                }
            }
        override fun signOutIfCurrent(expectedUid: String?) {
            if (account?.uid != expectedUid) return
            onSignOut?.invoke()
            signedOut += expectedUid
            observe(null)
        }
    }

    private class FakeLocal : SessionLocalData {
        var preparations = 0
        var failPreparation = false
        var waitForPreparation: CompletableDeferred<Unit>? = null
        var nextPlan: ImportPlan? = null
        var applies = 0
        var recoveries = 0
        var applyResult: ImportResult = ImportResult.Committed
        var recoveryResult: ImportResult = ImportResult.AlreadyApplied
        var onApply: (() -> Unit)? = null
        override suspend fun ensureAccount(account: SessionAccount) {
            if (failPreparation) error("Room unavailable")
            waitForPreparation?.await()
        }
        override suspend fun prepare(targetUid: String, sourceUids: Set<String>): ImportPlan? {
            preparations++
            return nextPlan
        }
        override suspend fun apply(plan: ImportPlan, isLeaseValid: () -> Boolean): ImportResult {
            applies++
            onApply?.invoke()
            return applyResult
        }
        override suspend fun recover(intent: ImportIntent, isLeaseValid: () -> Boolean): ImportResult {
            recoveries++
            return recoveryResult
        }
    }

    private class FakeDecisions : GuestImportDecisionStore {
        val observed = mutableSetOf<String>()
        var intent: ImportIntent? = null
        var failSeparate = false
        var failClearIntent = false
        override suspend fun observedAnonymousUids(): Set<String> = observed.toSet()
        override suspend fun rememberObservedAnonymousUid(uid: String) { observed += uid }
        override suspend fun keptSeparateSources(targetUid: String): Set<String> = emptySet()
        override suspend fun keepSeparate(targetUid: String, sourceUids: Set<String>) { if (failSeparate) error("Store unavailable") }
        override suspend fun pendingIntent(targetUid: String): ImportIntent? = intent?.takeIf { it.targetUid == targetUid }
        override suspend fun saveIntent(intent: ImportIntent) { this.intent = intent }
        override suspend fun clearIntent(targetUid: String) {
            if (failClearIntent) error("Clear marker failed")
            intent = null
        }
    }
}
