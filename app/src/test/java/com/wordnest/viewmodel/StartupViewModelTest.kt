package com.wordnest.viewmodel

import com.wordnest.data.auth.AppSessionRepository
import com.wordnest.data.auth.AuthProvider
import com.wordnest.data.auth.SessionAdmission
import com.wordnest.data.auth.StartupFixtures
import com.wordnest.data.auth.StartupTestAuth
import com.wordnest.data.auth.StartupTestDecisions
import com.wordnest.data.auth.StartupTestLocal
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StartupViewModelTest {
    @Test fun `two screen models share one attempt and cannot open two pickers`() = runTest {
        val auth = StartupTestAuth()
        val sessions = AppSessionRepository(auth, StartupTestLocal(), StartupTestDecisions(), backgroundScope)
        val first = StartupViewModel(sessions)
        val second = StartupViewModel(sessions)
        auth.observe(null)
        runCurrent()
        val attempt = first.beginSignIn(AuthProvider.GOOGLE)!!
        assertNull(second.beginSignIn(AuthProvider.FACEBOOK))
        assertSame(first.admission, second.admission)
        second.cancelSignIn(attempt)
        assertTrue(first.admission.value is SessionAdmission.NeedsLogin)
        assertNull(first.activeSession.value)
    }

    @Test fun `cancelled screen callback cannot submit token for the next screen attempt`() = runTest {
        val auth = StartupTestAuth()
        val sessions = AppSessionRepository(auth, StartupTestLocal(), StartupTestDecisions(), backgroundScope)
        val oldScreen = StartupViewModel(sessions)
        auth.observe(null)
        runCurrent()
        val oldAttempt = oldScreen.beginSignIn(AuthProvider.GOOGLE)!!
        oldScreen.cancelSignIn(oldAttempt)
        val currentScreen = StartupViewModel(sessions)
        val currentAttempt = currentScreen.beginSignIn(AuthProvider.GOOGLE)!!
        oldScreen.submitGoogleIdToken(oldAttempt, "stale-provider-token")
        oldScreen.cancelSignIn(oldAttempt)
        currentScreen.submitGoogleIdToken(currentAttempt, "current-provider-token")
        runCurrent()
        assertEquals(1, auth.exchanges)
        auth.results.send(StartupFixtures.accountB)
        runCurrent()
        assertEquals(StartupFixtures.accountB.uid, currentScreen.activeSession.value?.uid)
    }

    @Test fun `duplicate provider callbacks produce one preparation and one ready generation`() = runTest {
        val auth = StartupTestAuth()
        val local = StartupTestLocal()
        val sessions = AppSessionRepository(auth, local, StartupTestDecisions(), backgroundScope)
        val startup = StartupViewModel(sessions)
        auth.observe(null)
        runCurrent()
        val attempt = startup.beginSignIn(AuthProvider.FACEBOOK)!!
        startup.submitFacebookAccessToken(attempt, "provider-token")
        startup.submitFacebookAccessToken(attempt, "duplicate-token")
        runCurrent()
        auth.results.send(StartupFixtures.accountA)
        runCurrent()
        val lease = startup.activeSession.value!!
        startup.submitFacebookAccessToken(attempt, "late-duplicate")
        runCurrent()
        assertEquals(1, auth.exchanges)
        assertEquals(1, local.ensures)
        assertEquals(lease, startup.activeSession.value)
    }

    @Test fun `recreated startup model observes ongoing preparation without repeating it`() = runTest {
        val auth = StartupTestAuth()
        val local = StartupTestLocal().apply { waitForEnsure = CompletableDeferred() }
        val sessions = AppSessionRepository(auth, local, StartupTestDecisions(), backgroundScope)
        val original = StartupViewModel(sessions)
        auth.observe(StartupFixtures.accountA)
        runCurrent()
        val recreated = StartupViewModel(sessions)
        assertSame(original.admission, recreated.admission)
        assertTrue(recreated.admission.value is SessionAdmission.PreparingLocal)
        assertNull(recreated.activeSession.value)
        assertEquals(1, local.ensures)
        local.waitForEnsure!!.complete(Unit)
        runCurrent()
        assertEquals(StartupFixtures.accountA.uid, recreated.activeSession.value?.uid)
        assertEquals(1, local.ensures)
    }

    @Test fun `failed or cancelled provider leaves gate closed and allows a fresh user intent`() = runTest {
        val auth = StartupTestAuth()
        val sessions = AppSessionRepository(auth, StartupTestLocal(), StartupTestDecisions(), backgroundScope)
        val startup = StartupViewModel(sessions)
        auth.observe(null)
        runCurrent()
        val first = startup.beginSignIn(AuthProvider.GOOGLE)!!
        startup.failSignIn(first, "Không mở được đăng nhập.")
        assertTrue(startup.admission.value is SessionAdmission.Error)
        assertNull(startup.activeSession.value)
        startup.retry()
        val next = startup.beginSignIn(AuthProvider.GOOGLE)!!
        assertTrue(next > first)
        startup.cancelSignIn(next)
        assertTrue(startup.admission.value is SessionAdmission.NeedsLogin)
        assertEquals(0, auth.exchanges)
    }

    @Test fun `rotation during guest decision keeps single prompt and ignores duplicate merge or keep taps`() = runTest {
        val auth = StartupTestAuth()
        val plan = com.wordnest.data.repository.ImportPlan(
            targetUid = StartupFixtures.A,
            sourceUids = setOf(StartupFixtures.GUEST),
            deckCount = 1,
            wordCount = 2,
            historyCount = 1,
            renames = emptyList(),
            intent = com.wordnest.data.repository.ImportIntent(
                targetUid = StartupFixtures.A,
                sourceUids = setOf(StartupFixtures.GUEST),
                plannedUpdatedAt = StartupFixtures.NOW,
                preSourceDigest = "ps",
                preTargetDigest = "pt",
                postSourceDigest = "pos",
                postTargetDigest = "pot",
                planDigest = "pd",
                renames = emptyList(),
            ),
        )
        val applyGate = CompletableDeferred<Unit>()
        var applyCalls = 0
        val local = object : com.wordnest.data.auth.SessionLocalData {
            override suspend fun ensureAccount(account: com.wordnest.data.auth.SessionAccount) = Unit
            override suspend fun prepare(targetUid: String, sourceUids: Set<String>) = plan
            override suspend fun apply(plan: com.wordnest.data.repository.ImportPlan, isLeaseValid: () -> Boolean): com.wordnest.data.repository.ImportResult {
                applyCalls++
                applyGate.await()
                return com.wordnest.data.repository.ImportResult.Committed
            }
            override suspend fun recover(intent: com.wordnest.data.repository.ImportIntent, isLeaseValid: () -> Boolean) =
                com.wordnest.data.repository.ImportResult.AlreadyApplied
        }
        val sessions = AppSessionRepository(auth, local, StartupTestDecisions(), backgroundScope)
        val original = StartupViewModel(sessions)
        auth.observe(StartupFixtures.accountA)
        runCurrent()
        assertTrue(original.admission.value is SessionAdmission.AwaitGuestDecision)

        // Xoay màn hình -> ViewModel mới đọc cùng state, không tự gộp hay lặp prompt.
        val recreated = StartupViewModel(sessions)
        assertTrue(recreated.admission.value is SessionAdmission.AwaitGuestDecision)
        assertEquals(0, applyCalls)

        // Nhấn đúp Gộp -> chỉ chạy 1 transaction duy nhất.
        recreated.mergeGuestData()
        recreated.mergeGuestData()
        runCurrent()
        assertTrue(recreated.admission.value is SessionAdmission.MergingLocal)
        assertEquals(1, applyCalls)

        applyGate.complete(Unit)
        runCurrent()
        assertEquals(StartupFixtures.A, recreated.activeSession.value?.uid)
        assertEquals(1, applyCalls)

        // Đăng xuất qua StartupViewModel đóng phiên ngay lập tức.
        recreated.signOut()
        runCurrent()
        assertTrue(recreated.admission.value is SessionAdmission.NeedsLogin)
        assertNull(recreated.activeSession.value)
    }
}
