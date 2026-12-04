package com.wordnest.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.wordnest.data.auth.ReadySession
import com.wordnest.data.remote.AiAssistantRepository
import com.wordnest.di.AppContainer
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map

/** Factory thủ công tạo [GeminiViewModel] tiêm [AiAssistantRepository], phiên người dùng và cờ AI từ [AppContainer]. */
class GeminiViewModelFactory(
    private val aiRepository: AiAssistantRepository,
    private val activeSession: StateFlow<ReadySession?>? = null,
    private val aiEnabledFlow: Flow<Boolean>? = null,
) : ViewModelProvider.Factory {

    constructor(container: AppContainer) : this(
        aiRepository = container.aiAssistantRepository,
        activeSession = container.activeSession,
        aiEnabledFlow = container.appConfig.values.map { it.aiEnabled },
    )

    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(GeminiViewModel::class.java)) {
            return GeminiViewModel(
                repository = aiRepository,
                activeSession = activeSession,
                aiEnabledFlow = aiEnabledFlow,
            ) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
    }
}
