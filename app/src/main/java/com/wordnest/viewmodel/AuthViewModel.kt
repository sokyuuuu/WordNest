package com.wordnest.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.FirebaseAuthUserCollisionException
import com.google.firebase.auth.FirebaseUser
import com.wordnest.data.sync.FirestoreSyncManager
import com.wordnest.di.appContainer
import android.util.Log
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import com.wordnest.util.Constants
import java.time.Instant

/** Trạng thái màn Đăng nhập: idle / đang xử lý / lỗi. */
sealed interface LoginUiState {
    data object Idle : LoginUiState
    data object Loading : LoginUiState
    data class Error(val message: String) : LoginUiState
}

/** Trạng thái đồng bộ hiển thị trong Cài đặt. */
data class SyncUiState(
    val isSyncing: Boolean = false,
    val hasError: Boolean = false,
    val isOffline: Boolean = false,
    val lastSyncedAt: Instant? = null,
)

/**
 * FB2 — logic đăng nhập: gọi Credential Manager qua LoginScreen (cần Context giao diện),
 * đổi idToken Google thành phiên Firebase, và đăng xuất trong Cài đặt.
 */
class AuthViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = application.appContainer().authRepository

    /** Người dùng hiện tại; null = chế độ khách. */
    val user: StateFlow<FirebaseUser?> = repository.user

    /** userId hiện tại dùng trong app (hỗ trợ phân tách dữ liệu Room theo tài khoản). */
    val currentUserId: StateFlow<String> = repository.currentUserId

    private val db = com.wordnest.data.local.AppDatabase.getInstance(application)
    private val syncManager: FirestoreSyncManager = application.appContainer().syncManager

    /** Trạng thái đồng bộ với Cloud. */
    val syncState: StateFlow<SyncUiState> = combine(
        syncManager.isSyncing,
        syncManager.syncError,
        syncManager.lastSyncedAt,
        syncManager.isOffline,
    ) { isSyncing, hasError, lastSyncedAt, isOffline ->
        SyncUiState(isSyncing, hasError, isOffline, lastSyncedAt)
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        SyncUiState(),
    )

    private val _loginState = MutableStateFlow<LoginUiState>(LoginUiState.Idle)
    val loginState: StateFlow<LoginUiState> = _loginState

    /** Cờ báo UI hiển thị Dialog hỏi Migration dữ liệu Khách. */
    private val _showMigrationPrompt = MutableStateFlow(false)
    val showMigrationPrompt: StateFlow<Boolean> = _showMigrationPrompt

    private var pendingFirebaseUser: FirebaseUser? = null

    fun beginSignIn(): Boolean {
        if (_loginState.value == LoginUiState.Loading) return false
        _loginState.value = LoginUiState.Loading
        return true
    }

    fun signInWithGoogleIdToken(idToken: String) =
        completeSignIn { repository.signInWithGoogleIdToken(idToken) }

    fun signInWithFacebookAccessToken(accessToken: String) = completeSignIn(
        onFailure = repository::clearFacebookSession,
    ) {
        repository.signInWithFacebookAccessToken(accessToken)
    }

    private fun completeSignIn(
        onFailure: () -> Unit = {},
        authenticate: suspend () -> FirebaseUser,
    ) {
        _loginState.value = LoginUiState.Loading
        viewModelScope.launch {
            var firebaseUser: FirebaseUser? = null
            try {
                val account = authenticate()
                firebaseUser = account
                syncManager.ensureAccount(account.uid)
                pendingFirebaseUser = account

                // Kiểm tra xem có dữ liệu Khách để hỏi migration không
                val guestDeckCount = db.deckDao().countByUser(Constants.DEFAULT_USER_ID)
                if (guestDeckCount > 0) {
                    _showMigrationPrompt.value = true
                } else {
                    // Không có dữ liệu khách -> Đồng bộ Cloud cho tài khoản này ngay.
                    // Kéo trước rồi đẩy sau để giữ đúng Last-Write-Wins.
                    syncManager.runInBackground {
                        syncManager.syncWithCloud(account.uid)
                    }
                }
                _loginState.value = LoginUiState.Idle
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (firebaseUser != null) repository.signOut() else onFailure()
                val code = (e as? FirebaseAuthException)?.errorCode ?: e.javaClass.simpleName
                Log.w(TAG, "Đăng nhập thất bại ($code)")
                _loginState.value = LoginUiState.Error(
                    if (e is FirebaseAuthUserCollisionException) {
                        "Email này đã có tài khoản. Hãy đăng nhập bằng phương thức bạn đã dùng trước đây."
                    } else {
                        "Đăng nhập thất bại. Vui lòng thử lại."
                    },
                )
            }
        }
    }

    fun onFacebookLoginCancelled() {
        _loginState.value = LoginUiState.Idle
    }

    fun onFacebookLoginFailed() {
        repository.clearFacebookSession()
        _loginState.value = LoginUiState.Error("Không đăng nhập được với Facebook. Vui lòng thử lại.")
    }

    /** Người dùng chọn: CÓ, hãy đưa dữ liệu Khách vào tài khoản này. */
    fun confirmMigration() {
        val user = pendingFirebaseUser ?: return
        if (_loginState.value == LoginUiState.Loading) return
        _loginState.value = LoginUiState.Loading
        viewModelScope.launch {
            try {
                syncManager.migrateFromGuestToUserAccount(
                    oldUserId = Constants.DEFAULT_USER_ID,
                    newUserId = user.uid,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Gộp dữ liệu khách thất bại (${e.javaClass.simpleName})")
                _loginState.value = LoginUiState.Error(
                    "Không thể gộp dữ liệu khách. Dữ liệu vẫn còn trên thiết bị. " +
                        "Bạn có thể thử lại hoặc giữ riêng.",
                )
                return@launch
            }
            finishMigrationPrompt(user.uid)
        }
    }

    /** Người dùng chọn: KHÔNG, hãy giữ riêng dữ liệu Khách. */
    fun declineMigration() {
        val user = pendingFirebaseUser ?: return
        if (_loginState.value == LoginUiState.Loading) return
        finishMigrationPrompt(user.uid)
    }

    private fun finishMigrationPrompt(userId: String) {
        pendingFirebaseUser = null
        _showMigrationPrompt.value = false
        _loginState.value = LoginUiState.Idle
        syncManager.runInBackground {
            // Kéo trước để nhận bản Cloud mới hơn, rồi đẩy dữ liệu cục bộ.
            syncManager.syncWithCloud(userId)
        }
    }

    /** Đăng xuất (dùng trong Cài đặt). */
    fun signOut() = repository.signOut()

    /** Đồng bộ ngay khi người dùng bấm trong Cài đặt. */
    fun syncNow() {
        val uid = currentUserId.value
        if (uid == Constants.DEFAULT_USER_ID) return
        syncManager.runInBackground { syncManager.syncWithCloud(uid) }
    }

    /** Cờ báo UI mở hộp thoại hướng dẫn thêm tài khoản Google (giống Duolingo). */
    private val _needGoogleAccount = MutableStateFlow(false)
    val needGoogleAccount: StateFlow<Boolean> = _needGoogleAccount

    fun consumeNeedGoogleAccount() {
        _needGoogleAccount.value = false
    }

    /** Người dùng hủy hộp thoại Google hoặc hộp thoại lỗi: trở về trạng thái bình thường. */
    fun onCredentialCancelledOrFailed(e: GetCredentialException) {
        Log.e(TAG, "Credential Manager thất bại: type=${e.type}, message=${e.message}", e)
        when (e) {
            // Hủy hộp thoại: không phải lỗi, về bình thường.
            is GetCredentialCancellationException -> _loginState.value = LoginUiState.Idle
            // Máy chưa có tài khoản Google: bật cờ để UI mời thêm tài khoản.
            is NoCredentialException -> {
                _loginState.value = LoginUiState.Error(
                    "Máy chưa có tài khoản Google. Thêm tài khoản để đăng nhập nhé.",
                )
                _needGoogleAccount.value = true
            }
            else -> _loginState.value =
                LoginUiState.Error("Không mở được đăng nhập Google (${e.type}). Vui lòng thử lại.")
        }
    }

    /** Credential trả về không phải Google ID token: báo lỗi cho người dùng kiểm tra. */
    fun onCredentialInvalid() {
        Log.e(TAG, "Credential trả về không phải Google ID token")
        _loginState.value = LoginUiState.Error("Không xác thực được tài khoản Google. Vui lòng thử lại.")
    }

    companion object {
        private const val TAG = "WordNestAuth"
    }
}
