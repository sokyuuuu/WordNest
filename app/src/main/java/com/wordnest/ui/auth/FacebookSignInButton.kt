package com.wordnest.ui.auth

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import com.facebook.CallbackManager
import com.facebook.FacebookCallback
import com.facebook.FacebookException
import com.facebook.FacebookSdk
import com.facebook.login.LoginManager
import com.facebook.login.LoginResult
import com.wordnest.ui.components.WnGhostButton
import com.wordnest.viewmodel.AuthViewModel

@Composable
internal fun FacebookSignInButton(enabled: Boolean, viewModel: AuthViewModel) {
    val loginManager = remember {
        if (FacebookSdk.isInitialized()) LoginManager.getInstance() else null
    }
    if (loginManager == null) {
        WnGhostButton(
            text = "Đăng nhập với Facebook",
            enabled = false,
            onClick = {},
        )
        return
    }

    val callbackManager = remember { CallbackManager.Factory.create() }
    DisposableEffect(loginManager, callbackManager, viewModel) {
        loginManager.registerCallback(callbackManager, object : FacebookCallback<LoginResult> {
            override fun onSuccess(result: LoginResult) {
                viewModel.signInWithFacebookAccessToken(result.accessToken.token)
            }

            override fun onCancel() = viewModel.onFacebookLoginCancelled()

            override fun onError(error: FacebookException) = viewModel.onFacebookLoginFailed()
        })
        onDispose { loginManager.unregisterCallback(callbackManager) }
    }

    val contract = remember(loginManager, callbackManager) {
        loginManager.createLogInActivityResultContract(callbackManager)
    }
    val launcher = rememberLauncherForActivityResult(contract) { /* SDK delivers the callback. */ }

    WnGhostButton(
        text = "Đăng nhập với Facebook",
        enabled = enabled,
        onClick = {
            if (viewModel.beginSignIn()) {
                try {
                    launcher.launch(listOf("public_profile", "email"))
                } catch (_: Exception) {
                    viewModel.onFacebookLoginFailed()
                }
            }
        },
    )
}
