package com.wordnest.data.auth

import android.content.Context
import com.facebook.FacebookSdk
import com.facebook.login.LoginManager
import com.google.firebase.auth.AuthCredential
import com.google.firebase.auth.FacebookAuthProvider
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.wordnest.BuildConfig
import com.wordnest.data.analytics.AnalyticsLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

/**
 * Quản lý phiên đăng nhập (FB2): đọc trạng thái người dùng hiện tại, đăng nhập bằng
 * idToken Google (Credential Manager trả về) và đăng xuất.
 *
 * FirebaseAuth là singleton nên mọi instance của repository luôn nhìn thấy cùng một
 * trạng thái — an toàn khi các màn khác nhau (Đăng nhập, Cài đặt) giữ ViewModel riêng.
 */
class AuthRepository internal constructor(
    private val auth: FirebaseAuth,
    private val clearFacebookSessionAction: () -> Unit,
) : SessionAuthSource {

    constructor(context: Context) : this(
        auth = FirebaseAuth.getInstance(),
        clearFacebookSessionAction = ::defaultClearFacebookSession,
    )

    private val exchangeMutex = Mutex()
    private val _identity = MutableStateFlow(RawAuthIdentity())
    override val identity: StateFlow<RawAuthIdentity> = _identity

    /** Người dùng hiện tại; null = chưa có phiên xác thực. */
    private val _user = MutableStateFlow(auth.currentUser)
    val user: StateFlow<FirebaseUser?> = _user

    /** userId hiện tại: FirebaseUser.uid khi đăng nhập, hoặc DEFAULT_USER_ID khi chưa có phiên. */
    private val _currentUserId = MutableStateFlow(auth.currentUser?.uid ?: DEFAULT_USER_ID)
    val currentUserId: StateFlow<String> = _currentUserId

    private val authStateListener = FirebaseAuth.AuthStateListener { firebaseAuth ->
        val currentUser = firebaseAuth.currentUser
        _user.value = currentUser
        // Cập nhật userId: nếu có Firebase user thì dùng uid, ngược lại dùng DEFAULT_USER_ID
        _currentUserId.value = currentUser?.uid ?: DEFAULT_USER_ID
        _identity.value = RawAuthIdentity(initialized = true, account = currentUser?.toSessionAccount())
    }

    init {
        auth.addAuthStateListener(authStateListener)
    }

    /** Gỡ listener khi dọn dẹp trong kiểm thử để tránh giữ tham chiếu dư. */
    internal fun close() {
        auth.removeAuthStateListener(authStateListener)
    }

    override fun currentAccount(): SessionAccount? = auth.currentUser?.toSessionAccount()

    override suspend fun authenticate(
        provider: AuthProvider,
        token: String,
        stillValid: () -> Boolean,
    ): SessionAccount = exchangeMutex.withLock {
        if (!stillValid()) throw CancellationException("Obsolete authentication attempt")
        val credential = when (provider) {
            AuthProvider.GOOGLE -> GoogleAuthProvider.getCredential(token, null)
            AuthProvider.FACEBOOK -> FacebookAuthProvider.getCredential(token)
        }
        // Firebase Tasks cannot be cancelled by cancelling a UI coroutine. Retain the
        // exchange lock until this Task is terminal, so a new attempt cannot overlap.
        withContext(NonCancellable) {
            signIn(credential).toSessionAccount().also { account ->
                // Run this before releasing the exchange lock even if the caller was
                // cancelled. A delayed Firebase success must not remain restorable.
                if (!stillValid() && auth.currentUser?.uid == account.uid) {
                    // A newer provider picker may already be open. Clear only this
                    // obsolete Firebase identity, not that picker's provider session.
                    auth.signOut()
                }
            }
        }
    }

    override fun signOutIfCurrent(expectedUid: String?) {
        if (expectedUid != null && auth.currentUser?.uid == expectedUid) signOut()
    }

    /**
     * Đăng nhập Firebase bằng idToken từ Google Sign-In (Credential Manager).
     * Trả về FirebaseUser khi thành công; ném ngoại lệ khi thất bại (caller hiển thị lỗi).
     */
    suspend fun signInWithGoogleIdToken(idToken: String): FirebaseUser =
        signIn(GoogleAuthProvider.getCredential(idToken, null))

    suspend fun signInWithFacebookAccessToken(accessToken: String): FirebaseUser =
        signIn(FacebookAuthProvider.getCredential(accessToken))

    private suspend fun signIn(credential: AuthCredential): FirebaseUser {
        val result = auth.signInWithCredential(credential).await()
        val user = result.user
            ?: throw IllegalStateException("Đăng nhập thất bại: không nhận được tài khoản.")
        AnalyticsLogger.signIn(credential.provider)
        return user
    }

    /** Đăng xuất khỏi thiết bị (không xóa dữ liệu đã lưu trong Room). */
    fun signOut() {
        auth.signOut()
        clearFacebookSession()
    }

    internal fun clearFacebookSession() {
        clearFacebookSessionAction()
    }

    companion object {
        private fun defaultClearFacebookSession() {
            if (BuildConfig.FACEBOOK_LOGIN_ENABLED && FacebookSdk.isInitialized()) {
                LoginManager.getInstance().logOut()
            }
        }
        /**
         * Web client ID của project Firebase (dùng cho serverClientId trong Credential
         * Manager). Plugin google-services sinh tài nguyên "default_web_client_id" khi
         * json chứa OAuth client web; nếu chưa có (SHA-1 chưa đăng ký) trả về null
         * để UI khóa nút đăng nhập thay vì crash.
         */
        fun findWebClientId(context: Context): String? {
            val resId = context.resources.getIdentifier(
                "default_web_client_id",
                "string",
                context.packageName,
            )
            return if (resId != 0) context.getString(resId) else null
        }

        const val DEFAULT_USER_ID = "user_default"
    }
}

private fun FirebaseUser.toSessionAccount() = SessionAccount(
    uid = uid,
    isAnonymous = isAnonymous,
    profile = SessionProfile(displayName, email, photoUrl?.toString()),
)
