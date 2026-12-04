package com.wordnest.ui.auth

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.wordnest.data.auth.AuthProvider
import com.wordnest.data.auth.AuthRepository
import com.wordnest.data.auth.SessionAdmission
import com.wordnest.ui.components.WnGhostButton
import com.wordnest.ui.components.WordNestBrand
import com.wordnest.ui.theme.WordNestTheme
import com.wordnest.viewmodel.StartupViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Provider picker is launched only by a user action; it never navigates into content. */
@Composable
fun LoginScreen(
    viewModel: StartupViewModel,
    state: SessionAdmission,
    googleSignInAction: ((Long) -> Unit)? = null,
    webClientIdProvider: (() -> String?)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var configCheckTick by remember { mutableIntStateOf(0) }
    val webClientId = remember(context, configCheckTick, webClientIdProvider) {
        if (webClientIdProvider != null) webClientIdProvider() else AuthRepository.findWebClientId(context)
    }
    val busy = state is SessionAdmission.Authenticating
    LoginScreenContent(
        busy = busy,
        googleAvailable = webClientId != null || googleSignInAction != null,
        reason = (state as? SessionAdmission.NeedsLogin)?.reason,
        onGoogleSignIn = googleSignIn@{
            val attempt = viewModel.beginSignIn(AuthProvider.GOOGLE) ?: return@googleSignIn
            if (googleSignInAction != null) {
                googleSignInAction(attempt)
                return@googleSignIn
            }
            val clientId = webClientId ?: run {
                viewModel.cancelSignIn(attempt)
                return@googleSignIn
            }
            scope.launch {
                try {
                    val option = GetGoogleIdOption.Builder().setServerClientId(clientId)
                        .setFilterByAuthorizedAccounts(false).setAutoSelectEnabled(false).build()
                    val request = GetCredentialRequest.Builder().addCredentialOption(option).build()
                    val result = CredentialManager.create(context).getCredential(context, request)
                    val token = (result.credential as? CustomCredential)
                        ?.takeIf { it.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL }
                        ?.let { GoogleIdTokenCredential.createFrom(it.data).idToken }
                    if (token != null) viewModel.submitGoogleIdToken(attempt, token)
                    else viewModel.failSignIn(attempt, "Không xác thực được tài khoản. Hãy thử lại.")
                } catch (_: GetCredentialCancellationException) {
                    viewModel.cancelSignIn(attempt)
                } catch (_: NoCredentialException) {
                    viewModel.failSignIn(
                        attempt,
                        "Chưa có tài khoản Google trên máy. Hãy thêm tài khoản Google trong Cài đặt của điện thoại rồi thử lại.",
                    )
                } catch (error: CancellationException) {
                    viewModel.cancelSignIn(attempt)
                    throw error
                } catch (_: Exception) {
                    val message = if (!isNetworkValidated(context)) {
                        "Cần kết nối mạng để đăng nhập Google. Hãy kiểm tra kết nối rồi thử lại."
                    } else {
                        "Không mở được đăng nhập Google. Hãy kiểm tra kết nối rồi thử lại."
                    }
                    viewModel.failSignIn(attempt, message)
                }
            }
        },
        onRetryConfig = { configCheckTick++ },
        facebookButton = {
            FacebookSignInButton(enabled = !busy, viewModel = viewModel)
        },
    )
}

/** Scrolls as one surface on short screens; the provider group rests at the bottom otherwise. */
@Composable
internal fun LoginScreenContent(
    busy: Boolean,
    googleAvailable: Boolean,
    reason: String?,
    onGoogleSignIn: () -> Unit,
    onRetryConfig: () -> Unit,
    facebookButton: @Composable () -> Unit,
) {
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .testTag("login_screen"),
        contentAlignment = Alignment.TopCenter,
    ) {
        val mascotSize = when {
            maxHeight < 520.dp -> 180.dp
            maxHeight < 640.dp -> 220.dp
            else -> 260.dp
        }.coerceAtMost((maxWidth - 64.dp).coerceAtLeast(0.dp))

        Column(
            modifier = Modifier
                .widthIn(max = 480.dp)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .heightIn(min = maxHeight)
                .padding(horizontal = 24.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "Đăng nhập",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().testTag("login_title"),
            )

            WordNestBrand(
                mascotSize = mascotSize,
                modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
            )

            Column(
                modifier = Modifier.fillMaxWidth().testTag("login_provider_actions"),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "Đăng nhập để học và đồng bộ Tổ từ vựng của bạn.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                if (!reason.isNullOrBlank()) {
                    Text(
                        text = reason,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
                if (busy) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = "Đang đăng nhập…",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                    }
                }
                SignInProviderButton(
                    text = "Đăng nhập với Google",
                    enabled = googleAvailable && !busy,
                    primary = true,
                    onClick = onGoogleSignIn,
                    modifier = Modifier.fillMaxWidth().testTag("login_google_button"),
                )
                facebookButton()
                if (!googleAvailable) {
                    Text(
                        text = "Đăng nhập Google hiện chưa khả dụng trên bản cài này. Hãy thử kiểm tra lại hoặc cập nhật ứng dụng.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                    WnGhostButton(
                        text = "Thử lại",
                        enabled = !busy,
                        onClick = onRetryConfig,
                    )
                }
            }
        }
    }
}

@Preview(name = "Login", widthDp = 360, heightDp = 800, showBackground = true)
@Preview(name = "Login dark", widthDp = 360, heightDp = 800, uiMode = 0x20, showBackground = true)
@Preview(name = "Login large text", widthDp = 320, heightDp = 568, fontScale = 1.5f, showBackground = true)
@Composable
private fun LoginScreenPreview() {
    WordNestTheme {
        LoginScreenContent(
            busy = false,
            googleAvailable = true,
            reason = null,
            onGoogleSignIn = {},
            onRetryConfig = {},
            facebookButton = {
                SignInProviderButton(text = "Đăng nhập với Facebook", onClick = {})
            },
        )
    }
}

private fun isNetworkValidated(context: Context): Boolean = runCatching {
    val manager = context.getSystemService(ConnectivityManager::class.java) ?: return@runCatching true
    val capabilities = manager.activeNetwork?.let(manager::getNetworkCapabilities) ?: return@runCatching false
    capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
}.getOrDefault(true)
