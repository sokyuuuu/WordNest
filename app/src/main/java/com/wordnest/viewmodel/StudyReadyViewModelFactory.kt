package com.wordnest.viewmodel

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.CreationExtras
import com.wordnest.data.auth.ReadySession
import com.wordnest.data.repository.DeckRepository
import com.wordnest.data.repository.StudySessionProvider
import com.wordnest.data.repository.WordRepository
import com.wordnest.data.study.SrsSessionPlanner
import com.wordnest.data.study.StudyClock
import com.wordnest.data.study.SystemStudyClock
import com.wordnest.di.AppContainer
import com.wordnest.ui.navigation.StudyRouteParseResult
import kotlinx.coroutines.flow.StateFlow

/**
 * Factory thủ công tạo [StudyReadyViewModel] gắn với `NavBackStackEntry` của route `study_ready` (009).
 */
class StudyReadyViewModelFactory(
    private val routeResult: StudyRouteParseResult,
    private val deckRepository: DeckRepository,
    private val wordRepository: WordRepository,
    private val studySessionProvider: StudySessionProvider,
    private val studyClock: StudyClock = SystemStudyClock(),
    private val currentUserId: StateFlow<String>? = null,
    private val activeSession: StateFlow<ReadySession?>? = null,
    private val planner: SrsSessionPlanner = SrsSessionPlanner(),
) : ViewModelProvider.Factory {

    constructor(
        container: AppContainer,
        routeResult: StudyRouteParseResult,
    ) : this(
        routeResult = routeResult,
        deckRepository = container.deckRepository,
        wordRepository = container.wordRepository,
        studySessionProvider = container.studySessionRepository,
        studyClock = container.studyClock,
        currentUserId = container.appCurrentUserId,
        activeSession = container.activeSession,
        planner = container.srsSessionPlanner,
    )

    override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
        val handle = runCatching { extras.createSavedStateHandle() }.getOrElse { SavedStateHandle() }
        return createWithHandle(modelClass, handle)
    }

    override fun <T : ViewModel> create(modelClass: Class<T>): T =
        createWithHandle(modelClass, SavedStateHandle())

    @Suppress("UNCHECKED_CAST")
    private fun <T : ViewModel> createWithHandle(
        modelClass: Class<T>,
        savedStateHandle: SavedStateHandle,
    ): T {
        if (modelClass.isAssignableFrom(StudyReadyViewModel::class.java)) {
            return StudyReadyViewModel(
                routeResult = routeResult,
                deckRepository = deckRepository,
                wordRepository = wordRepository,
                studySessionProvider = studySessionProvider,
                studyClock = studyClock,
                currentUserId = currentUserId,
                activeSession = activeSession,
                planner = planner,
                savedStateHandle = savedStateHandle,
            ) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
    }
}
