package com.wordnest.data.auth

import android.content.Context
import com.facebook.FacebookSdk
import com.facebook.login.LoginManager
import com.google.android.gms.tasks.Task
import com.google.firebase.auth.AuthCredential
import com.google.firebase.auth.FacebookAuthProvider
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.wordnest.BuildConfig
import com.wordnest.data.analytics.AnalyticsLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.tasks.await
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Quản lý phiên đăng nhập (FB2): đọc trạng thái người dùng hiện tại, đăng nhập bằng
 * idToken Google (Credential Manager trả về) và đăng xuất.
 *
 * FirebaseAuth là singleton nên mọi instance của repository luôn nhìn thấy cùng một
 * trạng thái — an toàn khi các màn khác nhau (Đăng nhập, Cài đặt) giữ ViewModel riêng.
 */
class AuthRepository(context: Context) {

    private val auth = FirebaseAuth.getInstance()

    /** Người dùng hiện tại; null = dùng chế độ khách (dữ liệu chỉ lưu máy). */
    private val _user = MutableStateFlow(auth.currentUser)
    val user: StateFlow<FirebaseUser?> = _user

    /** userId hiện tại: FirebaseUser.uid khi đăng nhập, hoặc DEFAULT_USER_ID khi khách. */
    private val _currentUserId = MutableStateFlow(auth.currentUser?.uid ?: DEFAULT_USER_ID)
    val currentUserId: StateFlow<String> = _currentUserId

    init {
        auth.addAuthStateListener { firebaseAuth ->
            val currentUser = firebaseAuth.currentUser
            _user.value = currentUser
            // Cập nhật userId: nếu có Firebase user thì dùng uid, ngược lại dùng DEFAULT_USER_ID
            _currentUserId.value = currentUser?.uid ?: DEFAULT_USER_ID
        }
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

    /** Đăng xuất khỏi thiết bị (chế độ khách không cần thao tác gì thêm). */
    fun signOut() {
        auth.signOut()
        clearFacebookSession()
    }

    internal fun clearFacebookSession() {
        if (BuildConfig.FACEBOOK_LOGIN_ENABLED && FacebookSdk.isInitialized()) {
            LoginManager.getInstance().logOut()
        }
    }

    companion object {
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

/** Chờ Task google-services kiểu suspend, tránh thêm dependency kotlinx-coroutines-play-services. */
private suspend fun <T> Task<T>.awaitTask(): T = suspendCancellableCoroutine { continuation ->
    addOnSuccessListener { value -> continuation.resume(value) }
    addOnFailureListener { error -> continuation.resumeWithException(error) }
}
