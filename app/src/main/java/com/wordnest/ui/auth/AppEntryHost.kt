package com.wordnest.ui.auth

import android.app.Application
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Surface
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.HasDefaultViewModelProviderFactory
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.wordnest.data.auth.ReadySession
import com.wordnest.data.auth.SessionAdmission
import com.wordnest.di.appContainer
import com.wordnest.ui.WordNestApp
import com.wordnest.ui.navigation.SessionViewModelStoreOwner
import com.wordnest.viewmodel.StartupViewModel
import com.wordnest.viewmodel.StartupViewModelFactory

@Composable
fun AppEntryHost(onExit: () -> Unit) {
    val app = LocalContext.current.applicationContext as Application
    val startup: StartupViewModel = viewModel(factory = remember(app) {
        StartupViewModelFactory(app.appContainer().appSessionRepository)
    })
    AppEntryHostContent(startup = startup, onExit = onExit)
}

@Composable
internal fun AppEntryHostContent(
    startup: StartupViewModel,
    onExit: () -> Unit,
    googleSignInAction: ((Long) -> Unit)? = null,
    webClientIdProvider: (() -> String?)? = null,
    showStartupSplash: Boolean = true,
    content: @Composable () -> Unit = { WordNestApp() },
) {
    val state by startup.admission.collectAsStateWithLifecycle()
    val splashVisible by startup.showSplash.collectAsStateWithLifecycle()
    val showingSplash = showStartupSplash && splashVisible
    val ready = (state as? SessionAdmission.Ready)?.session
    LaunchedEffect(startup, showingSplash) {
        if (showingSplash) startup.onSplashShown()
    }
    BackHandler(enabled = showingSplash || ready == null) {
        if (showingSplash) {
            onExit()
            return@BackHandler
        }
        when (state) {
            is SessionAdmission.NeedsLogin, is SessionAdmission.Error, is SessionAdmission.Restoring -> onExit()
            else -> startup.cancelSignIn()
        }
    }
    if (showingSplash) {
        StartupSplashScreen()
        return
    }
    SessionContentHost(session = ready, gate = {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                when (state) {
                    is SessionAdmission.NeedsLogin, is SessionAdmission.Authenticating ->
                        LoginScreen(
                            viewModel = startup,
                            state = state,
                            googleSignInAction = googleSignInAction,
                            webClientIdProvider = webClientIdProvider,
                        )
                    else -> StartupGateScreen(
                        state = state,
                        onRetry = startup::retry,
                        onMerge = startup::mergeGuestData,
                        onKeepSeparate = startup::keepGuestSeparate,
                        onCancel = { startup.cancelSignIn() },
                        onReview = startup::reviewGuestData,
                    )
                }
            }
        }
    }) { content() }
}

/** Content and its navigation state only exist while a particular lease is admitted. */
@Composable
internal fun SessionContentHost(
    session: ReadySession?,
    gate: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    if (session == null) {
        gate()
        return
    }
    val parent = LocalViewModelStoreOwner.current as HasDefaultViewModelProviderFactory
    key(session.uid, session.generation) {
        val owner = remember { SessionViewModelStoreOwner(parent) }
        DisposableEffect(owner) { onDispose { owner.clear() } }
        // Discard saved navigation state from a previous process/account. A fresh Ready starts Home.
        CompositionLocalProvider(
            LocalViewModelStoreOwner provides owner,
            LocalSaveableStateRegistry provides null,
        ) { content() }
    }
}
