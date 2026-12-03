package com.wordnest.ui.auth

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.CredentialManager
import androidx.credentials.exceptions.GetCredentialException
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.wordnest.BuildConfig
import com.wordnest.data.auth.AuthRepository
import com.wordnest.ui.components.WnGhostButton
import com.wordnest.ui.components.WnHeader
import com.wordnest.ui.components.WnPrimaryButton
import com.wordnest.viewmodel.AuthViewModel
import com.wordnest.viewmodel.LoginUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Màn Đăng nhập (FB2): giải thích lợi ích, nút Google (Credential Manager) và
 * lựa chọn dùng không tài khoản. Restyle theo bộ tokens Figma sẵn có.
 *
 * Chế độ khách = nút "Tiếp tục không tài khoản" — app vẫn dùng được đầy đủ,
 * chỉ là dữ liệu chưa đồng bộ lên Firestore (FB3).
 */
@Composable
fun LoginScreen(
    onExit: () -> Unit,
    viewModel: AuthViewModel = viewModel(),
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val user by viewModel.user.collectAsStateWithLifecycle()
    val loginState by viewModel.loginState.collectAsStateWithLifecycle()
    val showMigrationPrompt by viewModel.showMigrationPrompt.collectAsStateWithLifecycle()

    // Web client ID chỉ có khi json Firebase chứa OAuth client web (SHA-1 đã đăng ký).
    val webClientId = remember(context) { AuthRepository.findWebClientId(context) }
    val googleReady = webClientId != null

    // Cờ "máy chưa có tài khoản Google" → hiện hộp thoại mời thêm tài khoản.
    val needGoogleAccount by viewModel.needGoogleAccount.collectAsStateWithLifecycle()

    // Đăng nhập thành công → CHỈ navigate khi KHÔNG có migration prompt.
    // Nếu có prompt, chờ user chọn xong (confirm/decline) thì ViewModel sẽ tự set user và navigate.
    LaunchedEffect(user, showMigrationPrompt, loginState) {
        if (user != null && !showMigrationPrompt && loginState == LoginUiState.Idle) onExit()
    }

    // Hộp thoại giống Duolingo: mời người dùng thêm tài khoản Google vào máy.
    if (needGoogleAccount) {
        AlertDialog(
            onDismissRequest = viewModel::consumeNeedGoogleAccount,
            shape = RoundedCornerShape(20.dp),
            containerColor = MaterialTheme.colorScheme.surface,
            titleContentColor = MaterialTheme.colorScheme.onBackground,
            textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            title = { Text("Thêm tài khoản Google") },
            text = {
                Text(
                    "Máy chưa có tài khoản Google nào. Thêm tài khoản trong Cài đặt " +
                        "hệ thống để đăng nhập bằng Google.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.consumeNeedGoogleAccount()
                    // Mở thẳng màn hình thêm tài khoản Google của hệ thống.
                    val intent = Intent(Settings.ACTION_ADD_ACCOUNT).apply {
                        putExtra(Settings.EXTRA_ACCOUNT_TYPES, arrayOf("com.google"))
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    runCatching { context.startActivity(intent) }
                }) { Text("Thêm tài khoản") }
            },
            dismissButton = {
                TextButton(onClick = viewModel::consumeNeedGoogleAccount) { Text("Để sau") }
            },
        )
    }

    // Hộp thoại hỏi gộp dữ liệu khách vào tài khoản vừa đăng nhập.
    if (showMigrationPrompt) {
        val isMigrating = loginState == LoginUiState.Loading
        val migrationError = (loginState as? LoginUiState.Error)?.message
        AlertDialog(
            onDismissRequest = viewModel::declineMigration,
            shape = RoundedCornerShape(20.dp),
            containerColor = MaterialTheme.colorScheme.surface,
            titleContentColor = MaterialTheme.colorScheme.onBackground,
            textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            title = { Text("Đồng bộ dữ liệu hiện tại?") },
            text = {
                Text(
                    text = when {
                        isMigrating -> "Đang gộp dữ liệu khách…"
                        migrationError != null -> migrationError
                        else -> "Bạn đã tạo một số bộ thẻ khi chưa đăng nhập. Bạn có muốn đưa " +
                            "chúng vào tài khoản này để dùng trên nhiều thiết bị không?"
                    },
                    color = if (migrationError != null) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            confirmButton = {
                TextButton(onClick = viewModel::confirmMigration, enabled = !isMigrating) {
                    Text(if (migrationError != null) "Thử lại" else "Có, gộp vào tài khoản")
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::declineMigration, enabled = !isMigrating) {
                    Text("Không, để riêng")
                }
            },
        )
    }

    // Gọi hộp thoại chọn tài khoản Google; idToken trả về đưa cho ViewModel đổi thành
    // phiên Firebase. Người dùng hủy hộp thoại thì trở về trạng thái bình thường.
    fun startGoogleSignIn() {
        val clientId = webClientId ?: return
        if (!viewModel.beginSignIn()) return
        scope.launch {
            try {
                val googleIdOption = GetGoogleIdOption.Builder()
                    .setServerClientId(clientId)
                    // false = hiện mọi tài khoản Google trên máy + cho phép "Thêm tài khoản khác"
                    .setFilterByAuthorizedAccounts(false)
                    .setAutoSelectEnabled(false)
                    .build()
                val request = GetCredentialRequest.Builder()
                    .addCredentialOption(googleIdOption)
                    .build()
                val result = CredentialManager.create(context).getCredential(context, request)
                val idToken = (result.credential as? CustomCredential)
                    ?.takeIf { it.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL }
                    ?.let { GoogleIdTokenCredential.createFrom(it.data).idToken }
                if (idToken != null) {
                    viewModel.signInWithGoogleIdToken(idToken)
                } else {
                    viewModel.onCredentialInvalid()
                }
            } catch (e: GetCredentialException) {
                viewModel.onCredentialCancelledOrFailed(e)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                viewModel.onCredentialInvalid()
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        WnHeader(title = "Đăng nhập", onBack = onExit)

        Spacer(Modifier.height(8.dp))

        // Huy hiệu đàn chim
        Text(
            text = "🐣",
            style = MaterialTheme.typography.displayLarge,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = "Nuôi lớn vốn từ mỗi ngày",
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onBackground,
                textAlign = TextAlign.Center,
            )
            Text(
                text = "Đăng nhập để đồng bộ từ vựng và tiến độ học trên nhiều thiết bị.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Text(
                text = "Dữ liệu học hiện được lưu trên thiết bị này.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }

        Spacer(Modifier.height(8.dp))

        if (user == null || loginState == LoginUiState.Loading) {
            when (val state = loginState) {
                is LoginUiState.Error -> Text(
                    text = "😢 ${state.message}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                )
                LoginUiState.Loading -> Text(
                    text = "Đang đăng nhập...",
                    style = MaterialTheme.typography.bodyMedium,
                )
                LoginUiState.Idle -> Unit
            }

            WnPrimaryButton(
                text = "Đăng nhập với Google",
                onClick = ::startGoogleSignIn,
                enabled = googleReady && loginState != LoginUiState.Loading,
            )
            if (!googleReady) {
                Text(
                    text = "Google Sign-In chưa cấu hình xong: cần đăng ký SHA-1 trên Firebase Console và bật Google trong Authentication.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            if (BuildConfig.FACEBOOK_LOGIN_ENABLED) {
                FacebookSignInButton(
                    enabled = loginState != LoginUiState.Loading,
                    viewModel = viewModel,
                )
            }
            WnGhostButton(
                text = "Tiếp tục không tài khoản",
                onClick = onExit,
                enabled = loginState != LoginUiState.Loading,
            )
        }
    }
}
