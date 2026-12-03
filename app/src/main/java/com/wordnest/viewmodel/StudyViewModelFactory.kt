package com.wordnest.viewmodel

import android.app.Application
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.CreationExtras
import com.wordnest.data.StudyDayRecorder
import com.wordnest.data.auth.ReadySession
import com.wordnest.data.remote.AiAssistantRepository
import com.wordnest.data.repository.StudyReviewRecorder
import com.wordnest.data.repository.StudySessionProvider
import com.wordnest.data.repository.WordExampleSaver
import com.wordnest.data.study.MixedStudyProgressStore
import com.wordnest.data.study.StudyClock
import com.wordnest.data.study.StudyWordSource
import com.wordnest.di.AppContainer
import com.wordnest.ui.navigation.StudyRouteParseResult
import com.wordnest.util.Speaker
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map

/**
 * Factory thủ công tạo [StudyViewModel] gắn với từng `NavBackStackEntry` (T012, contracts/navigation.md):
 * - Nhận [AppContainer] hiện có, [StudyRouteParseResult] đã kiểm chứng cú pháp và [SavedStateHandle] từ `CreationExtras`.
 * - Không dùng Hilt, không mở database thứ hai và không gọi DAO trong UI.
 * - Tab Thống kê dùng constructor chỉ đọc (`routeResult = null`), không tự khởi động phiên hay ghi tiến độ.
 */
class StudyViewModelFactory private constructor(
    private val application: Application,
    private val routeResult: StudyRouteParseResult?,
    private val sourceFactory: () -> StudyWordSource,
    private val sessionProviderFactory: () -> StudySessionProvider,
    private val reviewRecorderFactory: () -> StudyReviewRecorder,
    private val studyDayRecorderFactory: () -> StudyDayRecorder?,
    private val studyClockFactory: () -> StudyClock,
    private val currentUserIdFactory: () -> StateFlow<String>,
    private val activeSessionFactory: () -> StateFlow<ReadySession?>?,
    private val speakerFactory: () -> Speaker,
    private val quizSeedProvider: () -> Long,
    private val aiRepositoryFactory: () -> AiAssistantRepository?,
    private val wordExampleSaverFactory: () -> WordExampleSaver?,
    private val aiEnabledFlowFactory: () -> Flow<Boolean>?,
    private val mixedProgressStoreFactory: () -> MixedStudyProgressStore?,
) : ViewModelProvider.Factory {

    /** Constructor production cho route học có tham số (từ Trang chủ hoặc Chi tiết Tổ). */
    constructor(
        application: Application,
        container: AppContainer,
        routeResult: StudyRouteParseResult,
    ) : this(
        application = application,
        routeResult = routeResult,
        sourceFactory = { container.roomStudyWordSource },
        sessionProviderFactory = { container.studySessionRepository },
        reviewRecorderFactory = { container.studyReviewRepository },
        studyDayRecorderFactory = { container.studyDayRepository },
        studyClockFactory = { container.studyClock },
        currentUserIdFactory = { container.appCurrentUserId },
        activeSessionFactory = { container.activeSession },
        speakerFactory = { container.speaker },
        quizSeedProvider = System::nanoTime,
        aiRepositoryFactory = { container.aiAssistantRepository },
        wordExampleSaverFactory = { container.wordRepository },
        aiEnabledFlowFactory = { container.appConfig.values.map { it.aiEnabled } },
        mixedProgressStoreFactory = { container.mixedStudyProgressStore },
    )

    /** Constructor production cho tab Thống kê chỉ đọc (không gắn route học). */
    constructor(
        application: Application,
        container: AppContainer,
    ) : this(
        application = application,
        routeResult = null,
        sourceFactory = { container.roomStudyWordSource },
        sessionProviderFactory = { container.studySessionRepository },
        reviewRecorderFactory = { container.studyReviewRepository },
        studyDayRecorderFactory = { container.studyDayRepository },
        studyClockFactory = { container.studyClock },
        currentUserIdFactory = { container.appCurrentUserId },
        activeSessionFactory = { container.activeSession },
        speakerFactory = { container.speaker },
        quizSeedProvider = System::nanoTime,
        aiRepositoryFactory = { null },
        wordExampleSaverFactory = { null },
        aiEnabledFlowFactory = { null },
        mixedProgressStoreFactory = { null },
    )

    /** Constructor nội bộ cho unit test với repository / clock / UID giả lập. */
    internal constructor(
        application: Application,
        routeResult: StudyRouteParseResult?,
        source: StudyWordSource,
        sessionProvider: StudySessionProvider,
        reviewRecorder: StudyReviewRecorder,
        studyDayRecorder: StudyDayRecorder? = null,
        studyClock: StudyClock,
        currentUserId: StateFlow<String>,
        activeSession: StateFlow<ReadySession?>? = null,
        speaker: Speaker = NoOpStudySpeaker,
        quizSeedProvider: () -> Long = System::nanoTime,
        aiRepository: AiAssistantRepository? = null,
        wordExampleSaver: WordExampleSaver? = null,
        aiEnabledFlow: Flow<Boolean>? = null,
        mixedProgressStore: MixedStudyProgressStore? = null,
    ) : this(
        application = application,
        routeResult = routeResult,
        sourceFactory = { source },
        sessionProviderFactory = { sessionProvider },
        reviewRecorderFactory = { reviewRecorder },
        studyDayRecorderFactory = { studyDayRecorder },
        studyClockFactory = { studyClock },
        currentUserIdFactory = { currentUserId },
        activeSessionFactory = { activeSession },
        speakerFactory = { speaker },
        quizSeedProvider = quizSeedProvider,
        aiRepositoryFactory = { aiRepository },
        wordExampleSaverFactory = { wordExampleSaver },
        aiEnabledFlowFactory = { aiEnabledFlow },
        mixedProgressStoreFactory = { mixedProgressStore },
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
        if (modelClass.isAssignableFrom(StudyViewModel::class.java)) {
            return StudyViewModel(
                application = application,
                source = sourceFactory(),
                sessionProvider = sessionProviderFactory(),
                reviewRecorder = reviewRecorderFactory(),
                studyDayRecorder = studyDayRecorderFactory(),
                studyClock = studyClockFactory(),
                currentUserId = currentUserIdFactory(),
                activeSession = activeSessionFactory(),
                speaker = speakerFactory(),
                quizSeedProvider = quizSeedProvider,
                initialRouteResult = routeResult,
                savedStateHandle = savedStateHandle,
                aiRepository = aiRepositoryFactory(),
                wordExampleSaver = wordExampleSaverFactory(),
                aiEnabledFlow = aiEnabledFlowFactory(),
                mixedProgressStore = mixedProgressStoreFactory(),
            ) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
    }
}

private object NoOpStudySpeaker : Speaker {
    override fun speak(text: String) = Unit
    override fun shutdown() = Unit
}
