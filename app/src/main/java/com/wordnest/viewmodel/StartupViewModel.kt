package com.wordnest.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.wordnest.data.auth.AppSessionRepository
import com.wordnest.data.auth.AuthProvider
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Activity-level intents only. All admission and pending work belongs to the app coordinator. */
class StartupViewModel(private val sessions: AppSessionRepository) : ViewModel() {
    val admission = sessions.admission
    val activeSession = sessions.activeSession
    private val _showSplash = MutableStateFlow(true)
    val showSplash = _showSplash.asStateFlow()
    private var splashTimer: Job? = null

    /** Starts at first display and survives Activity recreation; auth restores in parallel. */
    fun onSplashShown() {
        if (!_showSplash.value || splashTimer != null) return
        splashTimer = viewModelScope.launch {
            delay(SPLASH_DURATION_MILLIS)
            _showSplash.value = false
        }
    }

    fun beginSignIn(provider: AuthProvider) = sessions.beginSignIn(provider)
    fun submitGoogleIdToken(attemptId: Long, token: String) = sessions.submitGoogleIdToken(attemptId, token)
    fun submitFacebookAccessToken(attemptId: Long, token: String) = sessions.submitFacebookAccessToken(attemptId, token)
    fun cancelSignIn(attemptId: Long? = null) = sessions.cancelSignIn(attemptId)
    fun failSignIn(attemptId: Long, message: String) = sessions.failSignIn(attemptId, message)
    fun retry() = sessions.retry()
    fun mergeGuestData() = sessions.mergeGuestData()
    fun keepGuestSeparate() = sessions.keepGuestSeparate()
    fun reviewGuestData() = sessions.reviewGuestData()
    fun signOut() = sessions.signOut()

    companion object {
        const val SPLASH_DURATION_MILLIS = 1_000L
    }
}
