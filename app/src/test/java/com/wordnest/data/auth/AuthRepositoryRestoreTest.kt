package com.wordnest.data.auth

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor

/**
 * T022 (FR-002, FR-004, FR-006, FR-015):
 * Kiểm thử trạng thái khôi phục SDK của [AuthRepository] — phân biệt chưa khởi tạo với null đã xác nhận,
 * anonymous với tài khoản thật, timeout 5 giây, và retry không gắn thêm listener hay tạo phiên trùng.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AuthRepositoryRestoreTest {

    private fun mockUser(
        uid: String,
        anonymous: Boolean = false,
        displayName: String? = "Learner",
        email: String? = "$uid@test.local",
    ): FirebaseUser = mock(FirebaseUser::class.java).also { user ->
        `when`(user.uid).thenReturn(uid)
        `when`(user.isAnonymous).thenReturn(anonymous)
        `when`(user.displayName).thenReturn(displayName)
        `when`(user.email).thenReturn(email)
        `when`(user.photoUrl).thenReturn(null)
    }

    @Test
    fun initialStateRemainsUninitializedEvenWhenCurrentUserIsNull_untilFirstListenerCallback() {
        val firebaseAuth = mock(FirebaseAuth::class.java)
        `when`(firebaseAuth.currentUser).thenReturn(null)
        val listenerCaptor = argumentCaptor<FirebaseAuth.AuthStateListener>()

        val repository = AuthRepository(firebaseAuth) {}
        try {
            verify(firebaseAuth, times(1)).addAuthStateListener(listenerCaptor.capture())
            // Trước callback đầu tiên: initialized = false, không kết luận là đã xác định null.
            assertFalse(repository.identity.value.initialized)
            assertNull(repository.identity.value.account)

            // Callback đầu tiên xác nhận null.
            listenerCaptor.firstValue.onAuthStateChanged(firebaseAuth)
            assertTrue(repository.identity.value.initialized)
            assertNull(repository.identity.value.account)
        } finally {
            repository.close()
            verify(firebaseAuth, times(1)).removeAuthStateListener(listenerCaptor.firstValue)
        }
    }

    @Test
    fun firstCallbackDistinguishesAnonymousFromRealAccountWithoutAnyHasLoggedInFlag() {
        val firebaseAuth = mock(FirebaseAuth::class.java)
        val anonUser = mockUser("anon-1", anonymous = true, displayName = null, email = null)
        val realUser = mockUser("real-1", anonymous = false, displayName = "An", email = "an@test.local")
        `when`(firebaseAuth.currentUser).thenReturn(anonUser)
        val listenerCaptor = argumentCaptor<FirebaseAuth.AuthStateListener>()

        val repository = AuthRepository(firebaseAuth) {}
        try {
            verify(firebaseAuth, times(1)).addAuthStateListener(listenerCaptor.capture())

            listenerCaptor.firstValue.onAuthStateChanged(firebaseAuth)
            assertTrue(repository.identity.value.initialized)
            assertEquals("anon-1", repository.identity.value.account?.uid)
            assertTrue(repository.identity.value.account?.isAnonymous == true)

            `when`(firebaseAuth.currentUser).thenReturn(realUser)
            listenerCaptor.firstValue.onAuthStateChanged(firebaseAuth)
            assertEquals("real-1", repository.identity.value.account?.uid)
            assertFalse(repository.identity.value.account?.isAnonymous == true)
            assertEquals("An", repository.identity.value.account?.profile?.displayName)
            assertEquals("an@test.local", repository.identity.value.account?.profile?.email)
        } finally {
            repository.close()
        }
    }

    @Test
    fun fiveSecondTimeoutAndRetryDoNotAttachDuplicateListenersOrDuplicatePreparation() = runTest {
        val firebaseAuth = mock(FirebaseAuth::class.java)
        `when`(firebaseAuth.currentUser).thenReturn(null)
        val listenerCaptor = argumentCaptor<FirebaseAuth.AuthStateListener>()

        val authRepository = AuthRepository(firebaseAuth) {}
        val local = StartupTestLocal()
        val sessions = AppSessionRepository(
            auth = authRepository,
            local = local,
            decisions = StartupTestDecisions(),
            scope = backgroundScope,
            restoreTimeoutMillis = 5_000L,
        )
        try {
            verify(firebaseAuth, times(1)).addAuthStateListener(listenerCaptor.capture())
            runCurrent()
            assertTrue(sessions.admission.value is SessionAdmission.Restoring)

            // Chưa tới 5 giây: vẫn Restoring, không tự vào guest hay Ready.
            advanceTimeBy(4_999L)
            runCurrent()
            assertTrue(sessions.admission.value is SessionAdmission.Restoring)
            assertNull(sessions.activeSession.value)

            // Hết 5 giây: chuyển sang Error(RESTORE) để người dùng Thử lại.
            advanceTimeBy(1L)
            runCurrent()
            val error = sessions.admission.value as SessionAdmission.Error
            assertEquals(SessionErrorStage.RESTORE, error.stage)
            assertNull(sessions.activeSession.value)

            // Retry không gắn thêm listener thứ hai trên FirebaseAuth.
            sessions.retry()
            runCurrent()
            verify(firebaseAuth, times(1)).addAuthStateListener(any())
            assertTrue(sessions.admission.value is SessionAdmission.Restoring)

            // Callback đầu tiên trả tài khoản thật: chuẩn bị đúng 1 lần và mở Ready.
            val realUser = mockUser("restored-a", anonymous = false)
            `when`(firebaseAuth.currentUser).thenReturn(realUser)
            listenerCaptor.firstValue.onAuthStateChanged(firebaseAuth)
            runCurrent()

            assertEquals("restored-a", sessions.activeSession.value?.uid)
            assertEquals(1, local.ensures)
            verify(firebaseAuth, times(1)).addAuthStateListener(any())
        } finally {
            authRepository.close()
        }
    }

    @Test
    fun signOutIfCurrentOnlySignsOutMatchingNonNullUidAndNeverSignsOutNewerAccount() {
        val firebaseAuth = mock(FirebaseAuth::class.java)
        val userB = mockUser("account-B")
        `when`(firebaseAuth.currentUser).thenReturn(userB)
        var facebookCleared = 0

        val repository = AuthRepository(firebaseAuth) { facebookCleared++ }
        try {
            // Không đăng xuất khi expectedUid là null hoặc khác tài khoản hiện tại.
            repository.signOutIfCurrent(null)
            repository.signOutIfCurrent("account-A")
            verify(firebaseAuth, times(0)).signOut()
            assertEquals(0, facebookCleared)

            // Khớp đúng UID hiện tại mới đăng xuất và dọn phiên Facebook.
            repository.signOutIfCurrent("account-B")
            verify(firebaseAuth, times(1)).signOut()
            assertEquals(1, facebookCleared)
        } finally {
            repository.close()
        }
    }
}
