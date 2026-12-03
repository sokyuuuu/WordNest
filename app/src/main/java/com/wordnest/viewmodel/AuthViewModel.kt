package com.wordnest.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.wordnest.data.auth.ReadySession
import com.wordnest.di.appContainer
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import java.time.Instant

data class SyncUiState(
    val isSyncing: Boolean = false,
    val hasError: Boolean = false,
    val isOffline: Boolean = false,
    val lastSyncedAt: Instant? = null,
)

/** Settings và shell ủy quyền lệnh phiên cho cùng coordinator của cổng khởi động. */
class AuthViewModel(application: Application) : AndroidViewModel(application) {
    private val container = application.appContainer()
    private val sessions = container.appSessionRepository
    private val syncManager = container.syncManager
    val activeSession: StateFlow<ReadySession?> = sessions.activeSession
    val currentUserId: StateFlow<String> = sessions.appCurrentUserId
    val syncState: StateFlow<SyncUiState> = combine(
        syncManager.isSyncing,
        syncManager.syncError,
        syncManager.lastSyncedAt,
        syncManager.isOffline,
    ) { syncing, error, lastSync, offline ->
        SyncUiState(syncing, error, offline, lastSync)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SyncUiState())

    fun signOut(expectedSession: ReadySession) = sessions.signOut(expectedSession)

    fun syncNow() {
        val lease = sessions.activeSession.value ?: return
        syncManager.runInBackground {
            if (sessions.isCurrent(lease)) syncManager.syncWithCloud(lease)
        }
    }
}
