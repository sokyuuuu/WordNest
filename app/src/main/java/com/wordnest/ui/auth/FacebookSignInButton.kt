package com.wordnest.ui.auth

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.facebook.CallbackManager
import com.facebook.FacebookCallback
import com.facebook.FacebookException
import com.facebook.FacebookSdk
import com.facebook.login.LoginManager
import com.facebook.login.LoginResult
import com.wordnest.BuildConfig
import com.wordnest.data.auth.AuthProvider
import com.wordnest.viewmodel.StartupViewModel

@Composable
internal fun FacebookSignInButton(enabled: Boolean, viewModel: StartupViewModel) {
    val manager = remember {
        if (BuildConfig.FACEBOOK_LOGIN_ENABLED && FacebookSdk.isInitialized()) LoginManager.getInstance() else null
    }
    if (manager == null) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SignInProviderButton(
                text = "Đăng nhập với Facebook",
                enabled = false,
                onClick = {},
                modifier = Modifier.fillMaxWidth().testTag("login_facebook_button"),
            )
            Text(
                text = "Đăng nhập Facebook hiện chưa khả dụng trên bản cài này. Hãy dùng phương thức khác hoặc cập nhật ứng dụng.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        return
    }
    val callbacks = remember { CallbackManager.Factory.create() }
    var attempt by remember { mutableStateOf<Long?>(null) }
    DisposableEffect(manager, callbacks, viewModel) {
        manager.registerCallback(callbacks, object : FacebookCallback<LoginResult> {
            override fun onSuccess(result: LoginResult) {
                attempt?.let { viewModel.submitFacebookAccessToken(it, result.accessToken.token) }
                attempt = null
            }
            override fun onCancel() {
                attempt?.let(viewModel::cancelSignIn)
                attempt = null
            }
            override fun onError(error: FacebookException) {
                attempt?.let { viewModel.failSignIn(it, "Không đăng nhập được với Facebook. Vui lòng thử lại.") }
                attempt = null
            }
        })
        onDispose {
            manager.unregisterCallback(callbacks)
            attempt?.let(viewModel::cancelSignIn)
        }
    }
    val contract = remember(manager, callbacks) { manager.createLogInActivityResultContract(callbacks) }
    val launcher = rememberLauncherForActivityResult(contract) { }
    SignInProviderButton(
        text = "Đăng nhập với Facebook",
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().testTag("login_facebook_button"),
        onClick = {
            val id = viewModel.beginSignIn(AuthProvider.FACEBOOK) ?: return@SignInProviderButton
            attempt = id
            try {
                launcher.launch(listOf("public_profile", "email"))
            } catch (_: Exception) {
                viewModel.failSignIn(id, "Không mở được đăng nhập Facebook. Vui lòng thử lại.")
                attempt = null
            }
        },
    )
}
