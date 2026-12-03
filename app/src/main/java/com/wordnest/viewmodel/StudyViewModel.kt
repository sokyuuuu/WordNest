package com.wordnest.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.wordnest.data.StudyDayRecorder
import com.wordnest.data.analytics.AnalyticsLogger
import com.wordnest.data.auth.ReadySession
import com.wordnest.data.remote.AiAssistantRepository
import com.wordnest.data.repository.ActiveBankCheckResult
import com.wordnest.data.repository.HistoryMode
import com.wordnest.data.repository.StudyReviewRecorder
import com.wordnest.data.repository.StudySessionProvider
import com.wordnest.data.repository.WordExampleSaver
import com.wordnest.data.study.AnswerOutcome
import com.wordnest.data.study.MixedReviewState
import com.wordnest.data.study.MixedStudyProgressStore
import com.wordnest.data.study.RemainingStudyCounts
import com.wordnest.data.study.ReviewAnswer
import com.wordnest.data.study.ReviewCommitResult
import com.wordnest.data.study.SavedMixedItem
import com.wordnest.data.study.SavedMixedSession
import com.wordnest.data.study.SrsDuePolicy
import com.wordnest.data.study.SrsEngine
import com.wordnest.data.study.SrsSessionPlanner
import com.wordnest.data.study.StudyClock
import com.wordnest.data.study.StudyRequest
import com.wordnest.data.study.StudyScope
import com.wordnest.data.study.StudySessionMode
import com.wordnest.data.study.StudySessionPlanResult
import com.wordnest.data.study.StudyUiPhase
import com.wordnest.data.study.StudyWord
import com.wordnest.data.study.StudyWordSource
import com.wordnest.data.study.SystemStudyClock
import com.wordnest.di.appContainer
import com.wordnest.ui.navigation.StudyOrigin
import com.wordnest.ui.navigation.StudyRouteParseResult
import com.wordnest.util.Constants
import com.wordnest.util.ExampleHole
import com.wordnest.util.QuizQuestion
import com.wordnest.util.SpeakStatus
import com.wordnest.util.Speaker
import com.wordnest.util.TypedAnswer
import com.wordnest.util.buildQuizQuestion
import com.wordnest.util.buildQuizQuestions
import com.wordnest.util.countDistinctNormalizedMeanings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

/** Ngữ cảnh hiển thị và điều hướng của phiên học (007 — FR-010, FR-012, data-model.md). */
data class StudyContext(
    val deckId: String? = null,
    val deckName: String? = null,
    val mode: StudySessionMode = StudySessionMode.FLASHCARD,
    val scope: StudyScope = StudyScope.DUE,
    val origin: StudyOrigin = StudyOrigin.HOME,
    val isRetryWrongOnly: Boolean = false,
) {
    val isDeckScoped: Boolean get() = deckId != null
}

/** Đích thoát sau khi rời phiên học (hoặc sau khi giao dịch đang lưu hoàn tất). */
enum class StudyExitTarget {
    ORIGIN,
    DECK_LIST,
}

enum class StudyMode {
    FLASHCARD,
    FLASHCARD_RESULT,
    QUIZ,
    QUIZ_RESULT,
    TYPE_IN,
    STATISTICS,
}

data class StudyResult(
    val title: String,
    val correctCount: Int,
    val totalCount: Int,
    val wrongWords: List<StudyWord>,
    val skippedCount: Int = 0,
    val sessionScope: StudyScope = StudyScope.DUE,
    val sessionMode: StudySessionMode = StudySessionMode.FLASHCARD,
    val passedThreshold: Boolean = true,
    val accuracyPercent: Int = if (totalCount > 0) (correctCount * 100) / totalCount else 0,
    val isRetryWrongOnly: Boolean = false,
)

private object NoOpSpeaker : Speaker {
    override fun speak(text: String) = Unit
    override fun shutdown() = Unit
}

private class InMemoryFallbackSessionProvider(
    private val source: StudyWordSource,
    private val clock: StudyClock,
    private val planner: SrsSessionPlanner = SrsSessionPlanner(),
) : StudySessionProvider {
    override suspend fun prepareSession(
        request: StudyRequest,
        excludedWordIds: Set<String>,
        expectedGeneration: Long?,
        priorityWordIds: List<String>,
    ): StudySessionPlanResult {
        val today = clock.refresh()
        val all = source.words().first()
        if (all.isEmpty()) return StudySessionPlanResult.EmptyVocabulary(request, today)
        val rawDue = all.count { SrsDuePolicy.isDueCandidate(it, today) }
        val candidates = when {
            request.mode == StudySessionMode.MIXED -> all
            request.scope == StudyScope.DUE -> all.filter { SrsDuePolicy.isDueCandidate(it, today) }
            else -> all.filter { it.id !in excludedWordIds }
        }
        val toValidate = if (request.mode == StudySessionMode.QUIZ || request.mode == StudySessionMode.MIXED) {
            (candidates + all).distinctBy { it.id }
        } else {
            candidates
        }
        val invalid = toValidate.filter { !SrsDuePolicy.isVocabularyContentValid(it) }
        if (invalid.isNotEmpty()) {
            return StudySessionPlanResult.InvalidVocabulary(request, invalid.size, invalid.map { it.id }, rawDue)
        }
        val planned = planner.plan(all, request, today, excludedWordIds, priorityWordIds)
        if (planned.targets.isEmpty()) {
            return StudySessionPlanResult.EmptyDue(request, today, all.size)
        }
        if (request.mode == StudySessionMode.QUIZ) {
            val distinct = countDistinctNormalizedMeanings(all)
            if (distinct < 4) {
                return StudySessionPlanResult.NotEnoughDistinctMeanings(request, distinct, 4, planned.targets.size)
            }
        }
        return StudySessionPlanResult.Ready(
            sessionId = UUID.randomUUID().toString(),
            request = request,
            capturedDate = today,
            targets = planned.targets,
            answerBank = all,
            deckName = null,
            totalDueAtStart = planned.totalDueCount,
            reviewedDueAtStart = planned.totalReviewedDueCount,
            newAtStart = planned.totalNewCount,
            totalVocabularyCount = planned.totalActiveCount,
        )
    }

    override suspend fun queryRemainingCounts(
        request: StudyRequest,
        excludedAllWordIds: Set<String>,
        expectedGeneration: Long?,
    ): RemainingStudyCounts {
        val today = clock.refresh()
        val all = source.words().first()
        val reviewedDue = all.count { SrsDuePolicy.isReviewDue(it.lastReviewedInstant, it.nextReviewAt, today) }
        val newCount = all.count { SrsDuePolicy.isNew(it.lastReviewedInstant) }
        return RemainingStudyCounts(
            dueCount = reviewedDue + newCount,
            reviewedDueCount = reviewedDue,
            newCount = newCount,
            totalActiveCount = all.size,
            remainingAllCount = all.count { it.id !in excludedAllWordIds },
        )
    }

    override suspend fun getLatestActiveWord(
        wordId: String,
        userId: String,
        deckId: String?,
        expectedGeneration: Long?,
    ): StudyWord? = source.words().first().firstOrNull { it.id == wordId }

    override suspend fun checkActiveScopeBank(
        request: StudyRequest,
        expectedGeneration: Long?,
    ): ActiveBankCheckResult = ActiveBankCheckResult.Active(
        words = source.words().first(),
        deckName = null,
    )
}

private class InMemoryNoOpReviewRecorder(
    private val engine: SrsEngine = SrsEngine(),
) : StudyReviewRecorder {
    override suspend fun recordAnswer(answer: ReviewAnswer): ReviewCommitResult {
        val output = engine.review(
            progress = com.wordnest.data.study.SrsProgress(),
            result = answer.result,
            reviewedAt = answer.reviewedAt,
            today = answer.today,
            zone = answer.zoneId,
        )
        val iso = answer.reviewedAt.toString()
        return ReviewCommitResult.Committed(
            entryId = answer.entryId,
            updatedProgress = output.progress,
            schedulingApplied = output.schedulingApplied,
            reviewedAtIso = iso,
            updatedAtIso = iso,
        )
    }
}

private data class MixedStudyItem(
    val word: StudyWord,
    val mode: StudySessionMode,
    val quizQuestion: QuizQuestion? = null,
)

private sealed interface PendingSubmission {
    val answer: ReviewAnswer

    data class Flashcard(override val answer: ReviewAnswer, val known: Boolean) : PendingSubmission
    data class Quiz(override val answer: ReviewAnswer, val optionIndex: Int) : PendingSubmission
    data class TypeIn(override val answer: ReviewAnswer, val typedCorrect: Boolean) : PendingSubmission
}

class StudyViewModel internal constructor(
    application: Application,
    private val source: StudyWordSource,
    private val sessionProvider: StudySessionProvider,
    private val reviewRecorder: StudyReviewRecorder,
    private val studyDayRecorder: StudyDayRecorder?,
    private val studyClock: StudyClock,
    private val currentUserId: StateFlow<String>,
    private val activeSession: StateFlow<ReadySession?>? = null,
    private val speaker: Speaker = NoOpSpeaker,
    private val quizSeedProvider: () -> Long = System::nanoTime,
    private val sessionIdGenerator: () -> String = { UUID.randomUUID().toString() },
    private val initialRouteResult: StudyRouteParseResult? = null,
    private val savedStateHandle: SavedStateHandle = SavedStateHandle(),
    private val aiRepository: AiAssistantRepository? = null,
    private val wordExampleSaver: WordExampleSaver? = null,
    private val aiEnabledFlow: Flow<Boolean>? = null,
    private val mixedProgressStore: MixedStudyProgressStore? = null,
) : AndroidViewModel(application) {

    constructor(application: Application) : this(
        application = application,
        source = application.appContainer().roomStudyWordSource,
        sessionProvider = application.appContainer().studySessionRepository,
        reviewRecorder = application.appContainer().studyReviewRepository,
        studyDayRecorder = application.appContainer().studyDayRepository,
        studyClock = application.appContainer().studyClock,
        currentUserId = application.appContainer().appCurrentUserId,
        activeSession = application.appContainer().activeSession,
        speaker = application.appContainer().speaker,
        aiRepository = application.appContainer().aiAssistantRepository,
        wordExampleSaver = application.appContainer().wordRepository,
        aiEnabledFlow = application.appContainer().appConfig.values.map { it.aiEnabled },
        mixedProgressStore = application.appContainer().mixedStudyProgressStore,
    )

    /** Constructor hỗ trợ các bài kiểm thử thuần loa/TTS không cần DB Room. */
    internal constructor(
        application: Application,
        source: StudyWordSource,
        today: LocalDate,
        clock: () -> Instant,
        speaker: Speaker = NoOpSpeaker,
        userId: String = Constants.DEFAULT_USER_ID,
    ) : this(
        application = application,
        source = source,
        sessionProvider = InMemoryFallbackSessionProvider(
            source = source,
            clock = SystemStudyClock(
                instantProvider = clock,
                zoneProvider = { ZoneOffset.UTC },
            ).also { it.refresh() },
        ),
        reviewRecorder = InMemoryNoOpReviewRecorder(),
        studyDayRecorder = null,
        studyClock = SystemStudyClock(
            instantProvider = {
                val instant = clock()
                if (instant.atZone(ZoneOffset.UTC).toLocalDate() == today) {
                    instant
                } else {
                    today.atTime(10, 0).toInstant(ZoneOffset.UTC)
                }
            },
            zoneProvider = { ZoneOffset.UTC },
        ),
        currentUserId = MutableStateFlow(userId),
        activeSession = null,
        speaker = speaker,
    )

    companion object {
        const val SPEAKER_UNAVAILABLE_MESSAGE =
            "Chưa cài dữ liệu phát âm tiếng Anh. Bật giọng đọc trong Cài đặt máy để nghe được."
        private const val SAVE_ERROR_MESSAGE =
            "Chưa lưu được câu trả lời. Hãy thử lại."
        private const val MISSING_DECK_MESSAGE =
            "Không tìm thấy Tổ hoặc Tổ đã bị xóa."
        const val MIXED_PASS_THRESHOLD_PERCENT = 70

        fun isMixedPassAccuracy(correctCount: Int, totalCount: Int): Boolean =
            totalCount > 0 && correctCount * 100 > totalCount * MIXED_PASS_THRESHOLD_PERCENT

        private const val KEY_PENDING_ENTRY_ID = "study_pending_entry_id"
        private const val KEY_PENDING_SESSION_ID = "study_pending_session_id"
        private const val KEY_PENDING_WORD_ID = "study_pending_word_id"
    }

    private val _words = MutableStateFlow<List<StudyWord>>(emptyList())
    val words: StateFlow<List<StudyWord>> = _words.asStateFlow()

    private val _speakerErrorEvents = Channel<String>(
        capacity = 8,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    /** Sự kiện thông báo lỗi phát âm (MissingData / Unsupported) để UI hiện Toast một lần. */
    val speakerErrorEvents: Flow<String> = _speakerErrorEvents.receiveAsFlow()
    private var hasSpoken = false

    private val _exitEvents = Channel<StudyExitTarget>(
        capacity = 4,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    /** Sự kiện thoát phiên an toàn (đã đợi giao dịch đang lưu hoàn tất nếu Back lúc AnswerSaving). */
    val exitEvents: Flow<StudyExitTarget> = _exitEvents.receiveAsFlow()

    private val _mode = MutableStateFlow(StudyMode.FLASHCARD)
    val mode: StateFlow<StudyMode> = _mode.asStateFlow()

    private val _uiPhase = MutableStateFlow<StudyUiPhase>(StudyUiPhase.Idle)
    val uiPhase: StateFlow<StudyUiPhase> = _uiPhase.asStateFlow()

    private val _saveError = MutableStateFlow<String?>(null)
    val saveError: StateFlow<String?> = _saveError.asStateFlow()

    private val _noticeMessage = MutableStateFlow<String?>(null)
    val noticeMessage: StateFlow<String?> = _noticeMessage.asStateFlow()

    private val _result = MutableStateFlow<StudyResult?>(null)
    val result: StateFlow<StudyResult?> = _result.asStateFlow()

    private val _remainingCounts = MutableStateFlow<RemainingStudyCounts?>(null)
    val remainingCounts: StateFlow<RemainingStudyCounts?> = _remainingCounts.asStateFlow()

    private val _activeRequest = MutableStateFlow<StudyRequest?>(null)
    val activeRequest: StateFlow<StudyRequest?> = _activeRequest.asStateFlow()

    private val _studyContext = MutableStateFlow(
        when (initialRouteResult) {
            is StudyRouteParseResult.Valid -> StudyContext(
                deckId = initialRouteResult.request.deckId,
                deckName = null,
                mode = initialRouteResult.request.mode,
                scope = initialRouteResult.request.scope,
                origin = initialRouteResult.origin,
            )
            else -> StudyContext()
        },
    )
    /** Ngữ cảnh hiển thị (tên Tổ đã xác minh quyền, cách học, phạm vi và điểm vào để thoát). */
    val studyContext: StateFlow<StudyContext> = _studyContext.asStateFlow()

    private var modeBeforeStatistics: StudyMode = StudyMode.FLASHCARD

    // --- Ngữ cảnh phiên học hiện hành (snapshot cố định theo hợp đồng 006) ---
    private var activeSessionId: String? = null
    private var activeSessionUserId: String? = null
    private var activeSessionGeneration: Long? = null
    private var deckNameObserverJob: Job? = null
    private var isReviewUnknownSubsession: Boolean = false
    private var answerBankSnapshot: List<StudyWord> = emptyList()
    private val targetSnapshots = ConcurrentHashMap<String, StudyWord>()
    private val typeExampleLock = Any()
    private val committedOutcomes = LinkedHashMap<String, AnswerOutcome>()
    private val skippedWordIds = linkedSetOf<String>()
    private val chainedAllAnsweredIds = linkedSetOf<String>()
    private var pendingSubmission: PendingSubmission? = null
    private var pendingExitRequested: Boolean = false
    private var isAdvancingQuestion: Boolean = false

    val isSavingAnswer: Boolean
        get() = _uiPhase.value == StudyUiPhase.AnswerSaving

    val isExitPending: Boolean
        get() = pendingExitRequested

    val hasPendingRetry: Boolean
        get() = pendingSubmission != null && _saveError.value != null

    // --- Phiên học trộn 2 chế độ (Trắc nghiệm & Điền từ) theo SRS (Trang chủ "Bắt đầu học") ---
    private var mixedItems: MutableList<MixedStudyItem> = mutableListOf()
    private val _mixedIndex = MutableStateFlow(0)
    val mixedIndex: StateFlow<Int> = _mixedIndex.asStateFlow()
    private var isMixedRetryWrongOnly: Boolean = false
    private var inMemoryRetryWrongWordIds: List<String> = emptyList()
    private var inMemoryPriorityWrongWordIds: List<String> = emptyList()
    val isMixedSession: Boolean
        get() = _activeRequest.value?.mode == StudySessionMode.MIXED && mixedItems.isNotEmpty()
    val isMixedRetryWrongSession: Boolean
        get() = isMixedSession && isMixedRetryWrongOnly
    val committedCorrectCount: Int
        get() = committedOutcomes.values.count { it == AnswerOutcome.CORRECT }

    // --- Flashcard (F08, F09) ---
    private var sessionIds: List<String> = emptyList()
    private val _cardIndex = MutableStateFlow(0)
    val cardIndex: StateFlow<Int> = _cardIndex.asStateFlow()
    private val _isFlipped = MutableStateFlow(false)
    val isFlipped: StateFlow<Boolean> = _isFlipped.asStateFlow()
    private var knownIds: MutableSet<String> = mutableSetOf()
    val knownCount: Int get() = knownIds.size

    /** Thẻ đang hiện trong phiên học (đọc dữ liệu mới nhất hoặc snapshot cố định). */
    val currentCard: StudyWord? get() = currentCardInSession()

    /** Tổng số thẻ mục tiêu trong phiên học hiện tại. */
    val sessionSize: Int get() = if (isMixedSession) mixedItems.size else sessionIds.size

    /** Danh sách từ chưa thuộc đã commit trong phiên vừa kết thúc (US10). */
    private var unmasteredIds: MutableSet<String> = mutableSetOf()

    // --- Trắc nghiệm (F12) ---
    private var questions: MutableList<QuizQuestion> = mutableListOf()
    private val _quizIndex = MutableStateFlow(0)
    val quizIndex: StateFlow<Int> = _quizIndex.asStateFlow()
    val quizTotal: Int get() = if (isMixedSession) mixedItems.size else questions.size
    val currentQuestion: QuizQuestion?
        get() = if (isMixedSession) {
            mixedItems.getOrNull(_mixedIndex.value)?.quizQuestion
        } else {
            questions.getOrNull(_quizIndex.value)
        }
    private val _selected = MutableStateFlow<Int?>(null)
    val selected: StateFlow<Int?> = _selected.asStateFlow()
    private var quizCorrect = 0

    val canStartQuiz: Boolean
        get() {
            val bank = if (_activeRequest.value?.deckId != null) answerBankSnapshot else _words.value
            return countDistinctNormalizedMeanings(bank) >= 4
        }

    // --- Điền từ (F14) ---
    private var typeQueue: List<StudyWord> = emptyList()
    private val _typeIndex = MutableStateFlow(0)
    val typeIndex: StateFlow<Int> = _typeIndex.asStateFlow()
    val typeTotal: Int get() = if (isMixedSession) mixedItems.size else typeQueue.size
    val currentTypeWord: StudyWord? get() = latestTypeWordAt(if (isMixedSession) _mixedIndex.value else _typeIndex.value)
    private val _currentTypeExample = MutableStateFlow<String?>(null)
    /** Câu ví dụ đã thay từ bằng `___` cho câu Điền từ hiện tại (null nếu không có ví dụ khớp). */
    val currentTypeExample: StateFlow<String?> = _currentTypeExample.asStateFlow()
    private val _typedCorrect = MutableStateFlow<Boolean?>(null)
    val typedCorrect: StateFlow<Boolean?> = _typedCorrect.asStateFlow()
    private var typeCorrect = 0

    /** Danh sách id các từ làm sai đã commit trong phiên hiện tại (F13). */
    private val wrongIds = linkedSetOf<String>()

    // --- Trợ lý AI trong luồng học (009 — T016–T020) ---
    private val aiCoordinator = StudyAiCoordinator(
        scope = viewModelScope,
        aiRepository = aiRepository,
        wordExampleSaver = wordExampleSaver,
    )
    val flashcardAiState: StateFlow<FlashcardAiUiState> = aiCoordinator.flashcardState
    val typeInAiState: StateFlow<TypeInAiUiState> = aiCoordinator.typeInState

    init {
        if (aiEnabledFlow != null) {
            viewModelScope.launch {
                aiEnabledFlow.collect { enabled ->
                    aiCoordinator.setAiEnabled(enabled)
                }
            }
        }
        viewModelScope.launch {
            speaker.status.collect { status ->
                if (status is SpeakStatus.MissingData || status is SpeakStatus.Unsupported) {
                    _speakerErrorEvents.trySend(SPEAKER_UNAVAILABLE_MESSAGE)
                }
            }
        }
        // Chỉ đọc read-only (không tự tạo phiên, không ghi tiến độ, không idle demotion).
        // Tab Thống kê dùng cùng StudyViewModel sẽ hoàn toàn không gây side effect.
        viewModelScope.launch {
            source.words().collect { incoming ->
                synchronized(typeExampleLock) {
                    _words.value = incoming
                    refreshCurrentTypeExampleLocked()
                }
                if (_mode.value == StudyMode.FLASHCARD) {
                    aiCoordinator.bindFlashcardWord(currentCardInSession())
                }
            }
        }
        // Theo dõi đổi tài khoản / hủy phiên admission để hủy ngay ngữ cảnh học cũ (FR-014).
        if (activeSession != null) {
            viewModelScope.launch {
                activeSession.collect { session ->
                    val boundUid = activeSessionUserId ?: return@collect
                    val boundGen = activeSessionGeneration
                    val invalidated = session == null ||
                        session.uid != boundUid ||
                        (boundGen != null && session.generation != boundGen)
                    if (invalidated && hasActiveOrPendingSession()) {
                        cancelSessionForUserChange()
                    }
                }
            }
        } else {
            viewModelScope.launch {
                currentUserId.collect { uid ->
                    val boundUid = activeSessionUserId ?: return@collect
                    if (uid != boundUid && hasActiveOrPendingSession()) {
                        cancelSessionForUserChange()
                    }
                }
            }
        }
    }

    // ================= Khởi tạo & điều phối phiên SRS =================

    /**
     * Khởi tạo phiên học đúng một lần khi vào màn học:
     * - Nếu có [initialRouteResult] từ [StudyViewModelFactory]: chạy đúng yêu cầu Tổ/mode/scope hoặc báo [StudyUiPhase.InvalidRequest].
     * - Nếu không có [initialRouteResult]: giữ mặc định toàn cục (Flashcard, DUE) của 006.
     * Recomposition hoặc xoay máy sẽ không khởi động lại phiên đang chạy hay đang xem kết quả.
     */
    fun ensureSessionStarted() {
        if (_uiPhase.value != StudyUiPhase.Idle) return
        // Xóa mọi khóa retry sót lại từ tiến trình đã chết (không tự replay câu cũ).
        clearPendingRetryState()
        when (val route = initialRouteResult) {
            null -> startDefaultGlobalSession()
            is StudyRouteParseResult.InvalidStudyRequest -> {
                _studyContext.value = StudyContext(origin = StudyOrigin.HOME)
                _uiPhase.value = StudyUiPhase.InvalidRequest(route.reason)
            }
            is StudyRouteParseResult.Valid -> {
                _studyContext.value = StudyContext(
                    deckId = route.request.deckId,
                    deckName = null,
                    mode = route.request.mode,
                    scope = route.request.scope,
                    origin = route.origin,
                )
                startSession(request = route.request, resetAllChain = true)
            }
        }
    }

    /**
     * Điều phối thoát phiên dùng chung cho Header Back, Back hệ thống và nút rời màn kết quả (FR-012, T031):
     * - Nếu đang ở `AnswerSaving`: hoãn việc thoát tới khi giao dịch Room kết thúc; không hủy giao dịch đang chạy
     *   và không ghi thêm câu mới.
     * - Nếu không đang lưu: thoát ngay về điểm vào gốc (`ORIGIN`) hoặc danh sách Tổ (`DECK_LIST`) nếu Tổ đã mất.
     */
    fun requestExit() {
        if (_uiPhase.value == StudyUiPhase.AnswerSaving) {
            pendingExitRequested = true
            return
        }
        pendingExitRequested = false
        pendingSubmission = null
        clearPendingRetryState()
        _saveError.value = null
        deckNameObserverJob?.cancel()
        aiCoordinator.cancelAndClearAll()
        val target = if (_uiPhase.value is StudyUiPhase.MissingOrForbiddenDeck) {
            StudyExitTarget.DECK_LIST
        } else {
            StudyExitTarget.ORIGIN
        }
        _exitEvents.trySend(target)
    }

    fun startDefaultGlobalSession(
        mode: StudySessionMode = StudySessionMode.FLASHCARD,
        scope: StudyScope = StudyScope.DUE,
    ) {
        val uid = resolveCurrentUserId()
        if (uid == null) {
            cancelSessionForUserChange()
            return
        }
        startSession(
            request = StudyRequest.globalDefault(userId = uid, mode = mode, scope = scope),
            resetAllChain = true,
        )
    }

    /**
     * Lập và mở phiên học mới từ Room theo [request] (hợp đồng chung cho 006 và 007).
     * Chụp snapshot mục tiêu cố định cho phiên; luồng thay đổi từ không âm thầm chèn từ vào phiên đang học.
     */
    fun startSession(
        request: StudyRequest,
        resetAllChain: Boolean = true,
    ) {
        if (_uiPhase.value == StudyUiPhase.AnswerSaving) return
        val generation = activeSession?.value?.generation
        val currentUid = resolveCurrentUserId()
        if (currentUid == null || currentUid != request.userId) {
            cancelSessionForUserChange()
            return
        }

        if (resetAllChain) {
            chainedAllAnsweredIds.clear()
        }
        mixedItems.clear()
        _mixedIndex.value = 0
        isMixedRetryWrongOnly = false
        isReviewUnknownSubsession = false
        pendingExitRequested = false
        pendingSubmission = null
        clearPendingRetryState()
        deckNameObserverJob?.cancel()
        aiCoordinator.cancelAndClearAll()
        _saveError.value = null
        _noticeMessage.value = null
        _result.value = null
        _remainingCounts.value = null
        _activeRequest.value = request
        val resolvedOrigin = if (request.deckId != null) StudyOrigin.DECK_DETAIL else StudyOrigin.HOME
        _studyContext.value = StudyContext(
            deckId = request.deckId,
            deckName = _studyContext.value.deckName.takeIf { _studyContext.value.deckId == request.deckId },
            mode = request.mode,
            scope = request.scope,
            origin = resolvedOrigin,
            isRetryWrongOnly = false,
        )
        activeSessionUserId = request.userId
        activeSessionGeneration = generation
        _uiPhase.value = StudyUiPhase.Loading

        viewModelScope.launch {
            try {
                if (request.mode == StudySessionMode.MIXED) {
                    val savedState = mixedProgressStore?.loadState(request.userId)
                        ?: MixedReviewState(
                            retryRequiredWordIds = inMemoryRetryWrongWordIds,
                            priorityWrongWordIds = inMemoryPriorityWrongWordIds,
                        )
                    if (!isCurrentSessionContext(request.userId, generation)) {
                        cancelSessionForUserChange()
                        return@launch
                    }

                    // 1. Khôi phục phiên đang học dở nếu người dùng thoát giữa chừng trước đó.
                    val inProgress = savedState.inProgress
                    if (inProgress != null) {
                        when (val bankCheck = sessionProvider.checkActiveScopeBank(request, generation)) {
                            ActiveBankCheckResult.UserChanged -> {
                                cancelSessionForUserChange()
                                return@launch
                            }
                            ActiveBankCheckResult.MissingOrForbiddenDeck -> {
                                stopForMissingOrForbiddenDeck()
                                return@launch
                            }
                            is ActiveBankCheckResult.Active -> {
                                if (!isCurrentSessionContext(request.userId, generation)) {
                                    cancelSessionForUserChange()
                                    return@launch
                                }
                                if (bankCheck.words.isEmpty()) {
                                    mixedProgressStore?.clearInProgress(request.userId)
                                    _uiPhase.value = StudyUiPhase.EmptyVocabulary
                                    return@launch
                                }
                                val restored = restoreSavedMixedSession(
                                    request = request,
                                    saved = inProgress,
                                    liveBank = bankCheck.words,
                                    generation = generation,
                                )
                                if (restored) return@launch
                                mixedProgressStore?.clearInProgress(request.userId)
                            }
                            null -> Unit
                        }
                    }

                    // 2. Nếu phiên trước <= 70% -> bắt buộc ôn lại ngay các từ làm sai trước khi mở phiên từ mới.
                    val retryIds = savedState.retryRequiredWordIds.ifEmpty { inMemoryRetryWrongWordIds }
                    if (retryIds.isNotEmpty()) {
                        when (val bankCheck = sessionProvider.checkActiveScopeBank(request, generation)) {
                            ActiveBankCheckResult.UserChanged -> {
                                cancelSessionForUserChange()
                                return@launch
                            }
                            ActiveBankCheckResult.MissingOrForbiddenDeck -> {
                                stopForMissingOrForbiddenDeck()
                                return@launch
                            }
                            is ActiveBankCheckResult.Active -> {
                                if (!isCurrentSessionContext(request.userId, generation)) {
                                    cancelSessionForUserChange()
                                    return@launch
                                }
                                val liveBank = bankCheck.words
                                if (liveBank.isEmpty()) {
                                    inMemoryRetryWrongWordIds = emptyList()
                                    mixedProgressStore?.clearRetryRequirement(request.userId)
                                    _uiPhase.value = StudyUiPhase.EmptyVocabulary
                                    return@launch
                                }
                                val liveById = liveBank.associateBy { it.id }
                                val retryWords = retryIds.distinct().mapNotNull { liveById[it] }
                                if (retryWords.isNotEmpty()) {
                                    val invalidWords = liveBank.filter { !SrsDuePolicy.isVocabularyContentValid(it) }
                                    if (invalidWords.isNotEmpty()) {
                                        val today = studyClock.refresh()
                                        val rawDue = liveBank.count { SrsDuePolicy.isDueCandidate(it, today) }
                                        _uiPhase.value = StudyUiPhase.InvalidVocabulary(
                                            invalidCount = invalidWords.size,
                                            ownedWordIds = invalidWords.map { it.id },
                                            rawDueCount = rawDue,
                                        )
                                        return@launch
                                    }
                                    startMixedReadySession(
                                        sessionId = sessionIdGenerator(),
                                        request = request,
                                        targets = retryWords,
                                        answerBank = liveBank,
                                        generation = generation,
                                        isRetryWrongOnly = true,
                                    )
                                    return@launch
                                } else {
                                    // Các từ sai trước đó đã bị xóa -> gỡ khóa để học phiên SRS mới bình thường.
                                    inMemoryRetryWrongWordIds = emptyList()
                                    mixedProgressStore?.clearRetryRequirement(request.userId)
                                }
                            }
                            null -> Unit
                        }
                    }

                    // 3. Phiên SRS mới: ưu tiên chèn từ sai của phiên đạt > 70% trước đó lên đầu phiên.
                    val priorityIds = savedState.priorityWrongWordIds.ifEmpty { inMemoryPriorityWrongWordIds }
                    val excluded = chainedAllAnsweredIds.toSet()
                    val planResult = sessionProvider.prepareSession(
                        request = request,
                        excludedWordIds = excluded,
                        expectedGeneration = generation,
                        priorityWordIds = priorityIds,
                    )
                    if (!isCurrentSessionContext(request.userId, generation)) {
                        cancelSessionForUserChange()
                        return@launch
                    }
                    applyPlanResult(planResult, generation)
                    return@launch
                }

                val excluded = if (request.scope == StudyScope.ALL) {
                    chainedAllAnsweredIds.toSet()
                } else {
                    emptySet()
                }
                val planResult = sessionProvider.prepareSession(
                    request = request,
                    excludedWordIds = excluded,
                    expectedGeneration = generation,
                )
                if (!isCurrentSessionContext(request.userId, generation)) {
                    cancelSessionForUserChange()
                    return@launch
                }
                applyPlanResult(planResult, generation)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                _uiPhase.value = StudyUiPhase.Error("Chưa tải được phiên học. Hãy thử lại.")
            }
        }
    }

    /**
     * US3 (FR-011): Chỉ thao tác tường minh của người dùng mới mở phiên tiếp theo trên dữ liệu Room mới nhất.
     * Giữ nguyên `(userId, deckId, mode, scope)` và tạo `sessionId` mới.
     */
    fun continueSession() {
        val prev = _activeRequest.value ?: return
        if (_uiPhase.value == StudyUiPhase.AnswerSaving) return
        val uid = resolveCurrentUserId()
        if (uid == null || uid != prev.userId) {
            cancelSessionForUserChange()
            return
        }
        val nextRequest = prev.copy(userId = uid)
        // Với scope ALL hoặc phiên trộn MIXED: giữ tập loại trừ chuỗi hiện tại để không lặp lại ngay các từ vừa học.
        val keepChain = nextRequest.scope == StudyScope.ALL || nextRequest.mode == StudySessionMode.MIXED
        startSession(
            request = nextRequest,
            resetAllChain = !keepChain,
        )
    }

    /**
     * US3 (FR-011, FR-012): "Ôn thêm tự do" tạo yêu cầu tường minh `scope = StudyScope.ALL`,
     * bắt đầu chuỗi ôn mới (reset tập loại trừ của lượt trước).
     */
    fun startFreeReview(modeOverride: StudySessionMode? = null) {
        if (_uiPhase.value == StudyUiPhase.AnswerSaving) return
        val uid = resolveCurrentUserId()
        if (uid == null) {
            cancelSessionForUserChange()
            return
        }
        val base = _activeRequest.value
        val resolvedMode = modeOverride ?: base?.mode ?: StudySessionMode.FLASHCARD
        val request = StudyRequest(
            userId = uid,
            deckId = base?.deckId,
            mode = resolvedMode,
            scope = StudyScope.ALL,
        )
        startSession(request = request, resetAllChain = true)
    }

    /** Thử tải lại phiên sau lỗi dữ liệu hoặc lỗi lưu trữ. */
    fun retryLoadSession() {
        val current = _activeRequest.value
        if (current != null) {
            val keepChain = current.scope == StudyScope.ALL || current.mode == StudySessionMode.MIXED
            startSession(current, resetAllChain = !keepChain)
        } else {
            startDefaultGlobalSession()
        }
    }

    fun clearNotice() {
        _noticeMessage.value = null
    }

    /** Thử lưu lại đúng câu trả lời đang lỗi với cùng khóa `entryId` xác định (FR-006, SC-005). */
    fun retryPendingAnswer() {
        val pending = pendingSubmission ?: return
        if (_uiPhase.value != StudyUiPhase.Ready) return
        commitSubmission(pending)
    }

    // ================= Flashcard =================

    fun flipCard() {
        if (_uiPhase.value != StudyUiPhase.Ready) return
        _isFlipped.value = !_isFlipped.value
    }

    fun markCard(known: Boolean) {
        if (_mode.value != StudyMode.FLASHCARD || _uiPhase.value != StudyUiPhase.Ready) return
        val word = currentCardInSession() ?: return
        val outcome = if (known) AnswerOutcome.CORRECT else AnswerOutcome.WRONG

        val existing = pendingSubmission as? PendingSubmission.Flashcard
        val submission = if (
            existing != null &&
            existing.answer.wordId == word.id &&
            existing.answer.sessionId == activeSessionId &&
            existing.answer.result == outcome
        ) {
            existing
        } else {
            val answer = buildReviewAnswer(
                wordId = word.id,
                mode = StudySessionMode.FLASHCARD,
                result = outcome,
            ) ?: return
            PendingSubmission.Flashcard(answer = answer, known = known)
        }
        commitSubmission(submission)
    }

    private fun currentCardInSession(): StudyWord? {
        if (isMixedSession) {
            val item = mixedItems.getOrNull(_mixedIndex.value) ?: return null
            return _words.value.firstOrNull { it.id == item.word.id }
                ?: targetSnapshots[item.word.id]
                ?: item.word
        }
        val id = sessionIds.getOrNull(_cardIndex.value) ?: return null
        return _words.value.firstOrNull { it.id == id } ?: targetSnapshots[id]
    }

    /** Đang có từ chưa thuộc trong phiên vừa học để ôn lại nhanh (US10). */
    val hasUnknownWordsToReview: Boolean
        get() = unmasteredIds.isNotEmpty()

    /**
     * Học lại chỉ các từ chưa thuộc của phiên vừa kết thúc (tạo sessionId mới;
     * vì các từ sai đã được hẹn ngày mai nên lần đúng lại ngay là practice, không tăng lịch — FR-012).
     */
    fun reviewUnknown() {
        if (_uiPhase.value == StudyUiPhase.AnswerSaving) return
        val uid = resolveCurrentUserId()
        if (uid == null) {
            cancelSessionForUserChange()
            return
        }
        val unknownWords = sessionIds
            .filter { it in unmasteredIds }
            .mapNotNull { id -> _words.value.firstOrNull { it.id == id } ?: targetSnapshots[id] }
        if (unknownWords.isEmpty()) return

        val generation = activeSession?.value?.generation
        val base = _activeRequest.value
        val request = StudyRequest(
            userId = uid,
            deckId = base?.deckId,
            mode = StudySessionMode.FLASHCARD,
            scope = StudyScope.ALL,
        )
        isReviewUnknownSubsession = true
        mixedItems.clear()
        _mixedIndex.value = 0
        activeSessionId = sessionIdGenerator()
        activeSessionUserId = uid
        activeSessionGeneration = generation
        _activeRequest.value = request
        pendingSubmission = null
        _saveError.value = null
        _noticeMessage.value = null
        _result.value = null
        _remainingCounts.value = null
        committedOutcomes.clear()
        skippedWordIds.clear()
        targetSnapshots.clear()
        unknownWords.forEach { targetSnapshots[it.id] = it }

        sessionIds = unknownWords.map { it.id }
        _cardIndex.value = 0
        _isFlipped.value = false
        knownIds = mutableSetOf()
        unmasteredIds = mutableSetOf()
        aiCoordinator.resetFlashcardConversation(unknownWords.firstOrNull())
        _mode.value = StudyMode.FLASHCARD
        _uiPhase.value = StudyUiPhase.Ready
    }

    // ================= Trắc nghiệm =================

    fun startQuiz(scopeOverride: StudyScope? = null) {
        if (_uiPhase.value == StudyUiPhase.AnswerSaving) return
        val uid = resolveCurrentUserId()
        if (uid == null) {
            cancelSessionForUserChange()
            return
        }
        val base = _activeRequest.value
        val resolvedScope = scopeOverride ?: base?.scope ?: StudyScope.DUE
        startSession(
            request = StudyRequest(
                userId = uid,
                deckId = base?.deckId,
                mode = StudySessionMode.QUIZ,
                scope = resolvedScope,
            ),
            resetAllChain = true,
        )
    }

    /** Chọn đáp án; lưu nguyên tử vào Room trước khi xác nhận kết quả (FR-002, FR-006). */
    fun answerQuestion(optionIndex: Int) {
        if (_mode.value != StudyMode.QUIZ || _uiPhase.value != StudyUiPhase.Ready) return
        if (_selected.value != null) return
        val question = currentQuestion ?: return
        if (optionIndex !in question.options.indices) return

        val isCorrect = optionIndex == question.correctIndex
        val outcome = if (isCorrect) AnswerOutcome.CORRECT else AnswerOutcome.WRONG
        val existing = pendingSubmission as? PendingSubmission.Quiz
        val submission = if (
            existing != null &&
            existing.answer.wordId == question.word.id &&
            existing.answer.sessionId == activeSessionId &&
            existing.answer.result == outcome
        ) {
            existing.copy(optionIndex = optionIndex)
        } else {
            val answer = buildReviewAnswer(
                wordId = question.word.id,
                mode = StudySessionMode.QUIZ,
                result = outcome,
            ) ?: return
            PendingSubmission.Quiz(answer = answer, optionIndex = optionIndex)
        }
        commitSubmission(submission)
    }

    fun nextQuizQuestion() {
        if (_mode.value != StudyMode.QUIZ || _uiPhase.value != StudyUiPhase.Ready || _selected.value == null || isAdvancingQuestion) return
        isAdvancingQuestion = true
        viewModelScope.launch {
            try {
                if (isMixedSession) {
                    advanceMixedFrom(_mixedIndex.value + 1)
                } else {
                    advanceQuizFrom(_quizIndex.value + 1)
                }
            } finally {
                isAdvancingQuestion = false
            }
        }
    }

    // ================= Điền từ =================

    fun startTypeIn(scopeOverride: StudyScope? = null) {
        if (_uiPhase.value == StudyUiPhase.AnswerSaving) return
        val uid = resolveCurrentUserId()
        if (uid == null) {
            cancelSessionForUserChange()
            return
        }
        val base = _activeRequest.value
        val resolvedScope = scopeOverride ?: base?.scope ?: StudyScope.DUE
        startSession(
            request = StudyRequest(
                userId = uid,
                deckId = base?.deckId,
                mode = StudySessionMode.TYPE_IN,
                scope = resolvedScope,
            ),
            resetAllChain = true,
        )
    }

    /** Chấm ngay sau khi gửi và lưu nguyên tử vào Room trước khi xác nhận (FR-002, FR-006). */
    fun submitTyped(userInput: String) {
        if (_mode.value != StudyMode.TYPE_IN || _uiPhase.value != StudyUiPhase.Ready) return
        if (_typedCorrect.value != null) return
        val word = currentTypeWord ?: return
        val correct = TypedAnswer.isCorrect(userInput, word.term)
        val outcome = if (correct) AnswerOutcome.CORRECT else AnswerOutcome.WRONG

        val existing = pendingSubmission as? PendingSubmission.TypeIn
        val submission = if (
            existing != null &&
            existing.answer.wordId == word.id &&
            existing.answer.sessionId == activeSessionId &&
            existing.answer.result == outcome
        ) {
            existing
        } else {
            val answer = buildReviewAnswer(
                wordId = word.id,
                mode = StudySessionMode.TYPE_IN,
                result = outcome,
            ) ?: return
            PendingSubmission.TypeIn(answer = answer, typedCorrect = correct)
        }
        commitSubmission(submission)
    }

    fun nextTypeWord() {
        if (_mode.value != StudyMode.TYPE_IN || _uiPhase.value != StudyUiPhase.Ready || _typedCorrect.value == null || isAdvancingQuestion) return
        isAdvancingQuestion = true
        viewModelScope.launch {
            try {
                if (isMixedSession) {
                    advanceMixedFrom(_mixedIndex.value + 1)
                } else {
                    advanceTypeInFrom(_typeIndex.value + 1)
                }
            } finally {
                isAdvancingQuestion = false
            }
        }
    }

    private fun latestTypeWordAt(index: Int): StudyWord? {
        val snapshot = if (isMixedSession) {
            mixedItems.getOrNull(index)?.word
        } else {
            typeQueue.getOrNull(index)
        } ?: return null
        return _words.value.firstOrNull { it.id == snapshot.id } ?: targetSnapshots[snapshot.id] ?: snapshot
    }

    private fun refreshCurrentTypeExampleLocked() {
        val word = latestTypeWordAt(_typeIndex.value)
        _currentTypeExample.value = word?.let { ExampleHole.replace(it.example, it.term) }
    }

    // ================= Trợ lý AI trong luồng học (009 — T016–T020) =================

    fun setAiEnabled(enabled: Boolean) {
        aiCoordinator.setAiEnabled(enabled)
    }

    fun askFlashcardAi(question: String) {
        if (_mode.value != StudyMode.FLASHCARD) return
        val word = currentCardInSession() ?: return
        val req = _activeRequest.value ?: return
        val boundSessionId = activeSessionId
        val boundUid = req.userId
        val boundGen = activeSessionGeneration
        if (!isCurrentSessionContext(boundUid, boundGen)) return

        aiCoordinator.askFlashcard(
            context = StudyAiRequestContext(
                userId = boundUid,
                sessionGeneration = boundGen,
                sessionId = boundSessionId,
                word = word,
            ),
            question = question,
            isContextStillValid = {
                activeSessionId == boundSessionId &&
                    _mode.value == StudyMode.FLASHCARD &&
                    isCurrentSessionContext(boundUid, boundGen) &&
                    currentCardInSession()?.let {
                        it.id == word.id && it.term == word.term && it.meaning == word.meaning
                    } == true
            },
        )
    }

    fun retryFlashcardAi() {
        if (_mode.value != StudyMode.FLASHCARD) return
        val word = currentCardInSession() ?: return
        val req = _activeRequest.value ?: return
        val boundSessionId = activeSessionId
        val boundUid = req.userId
        val boundGen = activeSessionGeneration
        if (!isCurrentSessionContext(boundUid, boundGen)) return

        aiCoordinator.retryFlashcard(
            context = StudyAiRequestContext(
                userId = boundUid,
                sessionGeneration = boundGen,
                sessionId = boundSessionId,
                word = word,
            ),
            isContextStillValid = {
                activeSessionId == boundSessionId &&
                    _mode.value == StudyMode.FLASHCARD &&
                    isCurrentSessionContext(boundUid, boundGen) &&
                    currentCardInSession()?.let {
                        it.id == word.id && it.term == word.term && it.meaning == word.meaning
                    } == true
            },
        )
    }

    fun cancelFlashcardAi() {
        aiCoordinator.cancelFlashcardRequest()
    }

    fun resetFlashcardAi() {
        aiCoordinator.resetFlashcardConversation(currentCardInSession())
    }

    fun generateTypeInClozeExample() {
        // Trong phần "Bắt đầu học" ôn tập tổng hợp không sinh ví dụ bằng AI.
        if (isMixedSession) return
        if (_mode.value != StudyMode.TYPE_IN || _typedCorrect.value != null) return
        if (_currentTypeExample.value != null) return
        val word = currentTypeWord ?: return
        val req = _activeRequest.value ?: return
        val boundSessionId = activeSessionId
        val boundUid = req.userId
        val boundGen = activeSessionGeneration
        if (!isCurrentSessionContext(boundUid, boundGen)) return

        aiCoordinator.generateTypeInCloze(
            context = StudyAiRequestContext(
                userId = boundUid,
                sessionGeneration = boundGen,
                sessionId = boundSessionId,
                word = word,
            ),
            isBeforeSaveContextValid = {
                activeSessionId == boundSessionId &&
                    _mode.value == StudyMode.TYPE_IN &&
                    _typedCorrect.value == null &&
                    isCurrentSessionContext(boundUid, boundGen) &&
                    currentTypeWord?.let {
                        it.id == word.id &&
                            it.term == word.term &&
                            it.meaning == word.meaning &&
                            it.updatedAt == word.updatedAt &&
                            ExampleHole.replace(it.example, it.term) == null
                    } == true
            },
            isAfterSaveContextValid = {
                activeSessionId == boundSessionId &&
                    _mode.value == StudyMode.TYPE_IN &&
                    isCurrentSessionContext(boundUid, boundGen) &&
                    currentTypeWord?.id == word.id
            },
            onExamplePersisted = { wordId, completedExample, updatedAt ->
                synchronized(typeExampleLock) {
                    targetSnapshots[wordId]?.let { snap ->
                        targetSnapshots[wordId] = snap.copy(
                            example = completedExample,
                            updatedAt = updatedAt,
                        )
                    }
                    refreshCurrentTypeExampleLocked()
                }
            },
        )
    }

    fun cancelTypeInClozeExample() {
        aiCoordinator.cancelTypeInRequest()
    }

    // ================= Thống kê (chỉ đọc) =================

    fun showStatistics() {
        if (_mode.value != StudyMode.STATISTICS) {
            modeBeforeStatistics = _mode.value
        }
        _mode.value = StudyMode.STATISTICS
    }

    /** Rời thống kê, trở về màn hình trước khi xem. */
    fun backFromStatistics() {
        _mode.value = modeBeforeStatistics
    }

    // ================= Phát âm (F19) =================

    fun speakCurrentWord() {
        val term = when (_mode.value) {
            StudyMode.FLASHCARD -> currentCard?.term
            StudyMode.QUIZ -> currentQuestion?.word?.term
            StudyMode.TYPE_IN -> currentTypeWord?.term
            else -> null
        } ?: return
        speak(term)
    }

    fun speak(term: String) {
        if (term.isBlank()) return
        hasSpoken = true
        speaker.speak(term)
    }

    fun shutdownSpeaker() {
        hasSpoken = false
        speaker.shutdown()
    }

    override fun onCleared() {
        deckNameObserverJob?.cancel()
        aiCoordinator.cancelAndClearAll()
        if (hasSpoken) {
            speaker.shutdown()
            hasSpoken = false
        }
        super.onCleared()
    }

    // ================= Nội bộ: commit, skip, kết phiên =================

    private fun applyPlanResult(planResult: StudySessionPlanResult, generation: Long?) {
        when (planResult) {
            is StudySessionPlanResult.Ready -> {
                activeSessionId = planResult.sessionId
                activeSessionUserId = planResult.request.userId
                activeSessionGeneration = generation
                _activeRequest.value = planResult.request
                updateStudyContextFromRequest(planResult.request, verifiedDeckName = planResult.deckName)
                observeDeckNameIfNeeded(planResult.request, generation)
                answerBankSnapshot = planResult.answerBank
                committedOutcomes.clear()
                skippedWordIds.clear()
                targetSnapshots.clear()
                planResult.targets.forEach { targetSnapshots[it.id] = it }

                when (planResult.request.mode) {
                    StudySessionMode.FLASHCARD -> {
                        mixedItems.clear()
                        _mixedIndex.value = 0
                        sessionIds = planResult.targets.map { it.id }
                        _cardIndex.value = 0
                        _isFlipped.value = false
                        knownIds = mutableSetOf()
                        unmasteredIds = mutableSetOf()
                        aiCoordinator.resetFlashcardConversation(currentCardInSession())
                        _mode.value = StudyMode.FLASHCARD
                        _uiPhase.value = StudyUiPhase.Ready
                    }

                    StudySessionMode.QUIZ -> {
                        mixedItems.clear()
                        _mixedIndex.value = 0
                        val built = buildQuizQuestions(
                            targets = planResult.targets,
                            answerBank = planResult.answerBank,
                            seed = quizSeedProvider(),
                            shuffleTargets = false,
                        )
                        if (built.isEmpty()) {
                            val distinct = countDistinctNormalizedMeanings(planResult.answerBank)
                            _uiPhase.value = StudyUiPhase.NotEnoughDistinctMeanings(distinct, 4)
                        } else {
                            questions = built.toMutableList()
                            wrongIds.clear()
                            quizCorrect = 0
                            _quizIndex.value = 0
                            _selected.value = null
                            _mode.value = StudyMode.QUIZ
                            _uiPhase.value = StudyUiPhase.Ready
                        }
                    }

                    StudySessionMode.TYPE_IN -> {
                        mixedItems.clear()
                        _mixedIndex.value = 0
                        synchronized(typeExampleLock) {
                            typeQueue = planResult.targets
                            _typeIndex.value = 0
                            refreshCurrentTypeExampleLocked()
                        }
                        aiCoordinator.bindTypeInWord(currentTypeWord)
                        wrongIds.clear()
                        typeCorrect = 0
                        _typedCorrect.value = null
                        _mode.value = StudyMode.TYPE_IN
                        _uiPhase.value = StudyUiPhase.Ready
                    }

                    StudySessionMode.MIXED -> {
                        if (planResult.targets.all { it.id in chainedAllAnsweredIds }) {
                            chainedAllAnsweredIds.clear()
                        }
                        startMixedReadySession(
                            sessionId = planResult.sessionId,
                            request = planResult.request,
                            targets = planResult.targets,
                            answerBank = planResult.answerBank,
                            generation = generation,
                            isRetryWrongOnly = false,
                        )
                    }
                }
            }

            is StudySessionPlanResult.EmptyDue -> {
                activeSessionId = null
                _activeRequest.value = planResult.request
                updateStudyContextFromRequest(planResult.request, verifiedDeckName = planResult.deckName)
                observeDeckNameIfNeeded(planResult.request, generation)
                _uiPhase.value = StudyUiPhase.EmptyDue(planResult.totalVocabularyCount)
            }

            is StudySessionPlanResult.EmptyVocabulary -> {
                activeSessionId = null
                _activeRequest.value = planResult.request
                updateStudyContextFromRequest(planResult.request, verifiedDeckName = planResult.deckName)
                observeDeckNameIfNeeded(planResult.request, generation)
                _uiPhase.value = StudyUiPhase.EmptyVocabulary
            }

            is StudySessionPlanResult.InvalidVocabulary -> {
                activeSessionId = null
                _activeRequest.value = planResult.request
                updateStudyContextFromRequest(planResult.request, verifiedDeckName = _studyContext.value.deckName)
                _uiPhase.value = StudyUiPhase.InvalidVocabulary(
                    invalidCount = planResult.invalidCount,
                    ownedWordIds = planResult.ownedWordIds,
                    rawDueCount = planResult.rawDueCount,
                )
            }

            is StudySessionPlanResult.NotEnoughDistinctMeanings -> {
                activeSessionId = null
                _activeRequest.value = planResult.request
                updateStudyContextFromRequest(planResult.request, verifiedDeckName = _studyContext.value.deckName)
                _uiPhase.value = StudyUiPhase.NotEnoughDistinctMeanings(
                    distinctMeaningCount = planResult.distinctMeaningCount,
                    requiredCount = planResult.requiredCount,
                )
            }

            is StudySessionPlanResult.MissingOrForbiddenDeck -> {
                activeSessionId = null
                _activeRequest.value = planResult.request
                // Tuyệt đối không tiết lộ tên Tổ không thuộc quyền hoặc đã bị xóa (FR-013).
                updateStudyContextFromRequest(planResult.request, verifiedDeckName = null)
                _uiPhase.value = StudyUiPhase.MissingOrForbiddenDeck(MISSING_DECK_MESSAGE)
            }

            StudySessionPlanResult.UserChanged -> cancelSessionForUserChange()
        }
    }

    private fun updateStudyContextFromRequest(
        request: StudyRequest,
        verifiedDeckName: String?,
        isRetryWrongOnly: Boolean = false,
    ) {
        val origin = if (request.deckId != null) StudyOrigin.DECK_DETAIL else StudyOrigin.HOME
        _studyContext.value = StudyContext(
            deckId = request.deckId,
            deckName = if (request.deckId != null) verifiedDeckName else null,
            mode = request.mode,
            scope = request.scope,
            origin = origin,
            isRetryWrongOnly = isRetryWrongOnly,
        )
    }

    private fun observeDeckNameIfNeeded(request: StudyRequest, generation: Long?) {
        deckNameObserverJob?.cancel()
        val deckId = request.deckId ?: return
        deckNameObserverJob = viewModelScope.launch {
            sessionProvider.observeOwnedDeckName(request.userId, deckId, generation).collect { name ->
                // Chỉ cập nhật tên hiển thị sau kiểm quyền; đổi tên không bao giờ khởi động lại phiên (data-model.md).
                if (name != null && _studyContext.value.deckId == deckId) {
                    _studyContext.value = _studyContext.value.copy(deckName = name)
                }
            }
        }
    }

    private fun buildReviewAnswer(
        wordId: String,
        mode: StudySessionMode,
        result: AnswerOutcome,
    ): ReviewAnswer? {
        val sessionId = activeSessionId ?: return null
        val req = _activeRequest.value ?: return null
        val uid = resolveCurrentUserId()
        if (uid == null || uid != req.userId) {
            cancelSessionForUserChange()
            return null
        }
        val today = studyClock.refresh()
        val now = studyClock.now()
        val zone = studyClock.zoneId()
        return ReviewAnswer(
            sessionId = sessionId,
            wordId = wordId,
            mode = mode,
            occurrence = 0,
            result = result,
            reviewedAt = now,
            today = today,
            zoneId = zone,
            userId = req.userId,
            deckId = req.deckId,
            sessionGeneration = activeSessionGeneration,
        )
    }

    private fun commitSubmission(submission: PendingSubmission) {
        val answer = submission.answer
        val boundSessionId = activeSessionId
        pendingSubmission = submission
        savePendingRetryState(answer)
        _saveError.value = null
        _uiPhase.value = StudyUiPhase.AnswerSaving

        viewModelScope.launch {
            try {
                val commitResult = reviewRecorder.recordAnswer(answer)
                if (activeSessionId != boundSessionId || !isCurrentSessionContext(answer.userId, answer.sessionGeneration)) {
                    val shouldExitAfterAbort = pendingExitRequested
                    pendingExitRequested = false
                    cancelSessionForUserChange()
                    if (shouldExitAfterAbort) {
                        _exitEvents.trySend(StudyExitTarget.ORIGIN)
                    }
                    return@launch
                }

                when (commitResult) {
                    is ReviewCommitResult.Committed,
                    is ReviewCommitResult.Duplicate,
                    -> {
                        pendingSubmission = null
                        clearPendingRetryState()
                        _saveError.value = null

                        val activeReq = _activeRequest.value
                        // Với phiên đơn lẻ ngoài "Bắt đầu học": giữ ghi nhận study_days (không ảnh hưởng chuỗi ngày ấp).
                        // Với "Bắt đầu học" (MIXED): chuỗi ngày ấp chỉ tăng khi hoàn thành phiên (không cần xét tỷ lệ đúng).
                        if (activeReq?.mode != StudySessionMode.MIXED) {
                            studyDayRecorder?.recordStudyDayForUser(
                                userId = answer.userId,
                                date = answer.today,
                                sessionGeneration = answer.sessionGeneration,
                            )
                        }

                        committedOutcomes[answer.wordId] = answer.result
                        if ((activeReq?.scope == StudyScope.ALL || activeReq?.mode == StudySessionMode.MIXED) && !isReviewUnknownSubsession) {
                            chainedAllAnsweredIds.add(answer.wordId)
                        }

                        // Lưu ngay tiến trình phiên trộn (câu kế tiếp = mixedIndex + 1) để thoát ra vẫn tiếp tục đúng vị trí.
                        if (isMixedSession) {
                            persistMixedInProgress(nextIndex = (_mixedIndex.value + 1).coerceAtMost(mixedItems.size))
                        }

                        if (pendingExitRequested) {
                            // Người dùng bấm Back lúc AnswerSaving: giữ commit thành công, không ghi thêm câu mới, thoát sạch.
                            pendingExitRequested = false
                            deckNameObserverJob?.cancel()
                            _uiPhase.value = StudyUiPhase.Ready
                            _exitEvents.trySend(StudyExitTarget.ORIGIN)
                            return@launch
                        }

                        when (submission) {
                            is PendingSubmission.Flashcard -> {
                                if (submission.known) {
                                    knownIds.add(answer.wordId)
                                    unmasteredIds.remove(answer.wordId)
                                } else {
                                    unmasteredIds.add(answer.wordId)
                                }
                                if (isMixedSession) {
                                    advanceMixedFrom(_mixedIndex.value + 1)
                                } else {
                                    advanceFlashcardFrom(_cardIndex.value + 1)
                                }
                            }

                            is PendingSubmission.Quiz -> {
                                _selected.value = submission.optionIndex
                                if (answer.result == AnswerOutcome.CORRECT) {
                                    quizCorrect++
                                } else {
                                    wrongIds.add(answer.wordId)
                                }
                                _uiPhase.value = StudyUiPhase.Ready
                            }

                            is PendingSubmission.TypeIn -> {
                                _typedCorrect.value = submission.typedCorrect
                                if (submission.typedCorrect) {
                                    typeCorrect++
                                } else {
                                    wrongIds.add(answer.wordId)
                                }
                                _uiPhase.value = StudyUiPhase.Ready
                            }
                        }
                    }

                    is ReviewCommitResult.Removed -> {
                        pendingSubmission = null
                        clearPendingRetryState()
                        _saveError.value = null
                        if (pendingExitRequested) {
                            pendingExitRequested = false
                            deckNameObserverJob?.cancel()
                            val req = _activeRequest.value
                            val deckMissing = req != null &&
                                sessionProvider.checkActiveScopeBank(req, activeSessionGeneration) == ActiveBankCheckResult.MissingOrForbiddenDeck
                            _uiPhase.value = StudyUiPhase.Ready
                            _exitEvents.trySend(if (deckMissing) StudyExitTarget.DECK_LIST else StudyExitTarget.ORIGIN)
                            return@launch
                        }
                        skippedWordIds.add(answer.wordId)
                        _noticeMessage.value = "Từ này đã bị xóa nên được bỏ qua."
                        if (isMixedSession) {
                            persistMixedInProgress(nextIndex = (_mixedIndex.value + 1).coerceAtMost(mixedItems.size))
                            advanceMixedFrom(_mixedIndex.value + 1)
                        } else {
                            when (submission) {
                                is PendingSubmission.Flashcard -> advanceFlashcardFrom(_cardIndex.value + 1)
                                is PendingSubmission.Quiz -> advanceQuizFrom(_quizIndex.value + 1)
                                is PendingSubmission.TypeIn -> advanceTypeInFrom(_typeIndex.value + 1)
                            }
                        }
                    }

                    is ReviewCommitResult.Conflict -> {
                        pendingSubmission = null
                        clearPendingRetryState()
                        if (pendingExitRequested) {
                            pendingExitRequested = false
                            deckNameObserverJob?.cancel()
                            _uiPhase.value = StudyUiPhase.Ready
                            _exitEvents.trySend(StudyExitTarget.ORIGIN)
                            return@launch
                        }
                        _saveError.value = commitResult.reason
                        _uiPhase.value = StudyUiPhase.Ready
                    }

                    ReviewCommitResult.UserChanged -> {
                        val shouldExitAfterAbort = pendingExitRequested
                        pendingExitRequested = false
                        cancelSessionForUserChange()
                        if (shouldExitAfterAbort) {
                            _exitEvents.trySend(StudyExitTarget.ORIGIN)
                        }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                if (activeSessionId == boundSessionId) {
                    if (pendingExitRequested) {
                        // Người dùng chủ động rời phiên sau rollback: thoát sạch, không replay lỗi (contracts/navigation.md).
                        pendingExitRequested = false
                        pendingSubmission = null
                        clearPendingRetryState()
                        _saveError.value = null
                        deckNameObserverJob?.cancel()
                        _uiPhase.value = StudyUiPhase.Ready
                        _exitEvents.trySend(StudyExitTarget.ORIGIN)
                    } else {
                        // Chưa yêu cầu thoát: giữ nguyên câu hiện tại và giữ nguyên pendingSubmission (cùng entryId) để thử lại.
                        _saveError.value = SAVE_ERROR_MESSAGE
                        _uiPhase.value = StudyUiPhase.Ready
                    }
                }
            }
        }
    }

    private suspend fun advanceFlashcardFrom(startIndex: Int) {
        val req = _activeRequest.value
        if (req != null) {
            when (val bankCheck = sessionProvider.checkActiveScopeBank(req, activeSessionGeneration)) {
                ActiveBankCheckResult.UserChanged -> {
                    cancelSessionForUserChange()
                    return
                }
                ActiveBankCheckResult.MissingOrForbiddenDeck -> {
                    stopForMissingOrForbiddenDeck()
                    return
                }
                is ActiveBankCheckResult.Active -> {
                    answerBankSnapshot = bankCheck.words
                    if (bankCheck.deckName != null && _studyContext.value.deckId == req.deckId) {
                        _studyContext.value = _studyContext.value.copy(deckName = bankCheck.deckName)
                    }
                }
                null -> Unit
            }
        }

        var idx = startIndex
        while (idx < sessionIds.size) {
            val nextId = sessionIds[idx]
            val activeWord = if (req != null) {
                sessionProvider.getLatestActiveWord(nextId, req.userId, req.deckId, activeSessionGeneration)
            } else {
                null
            }
            if (activeWord != null) {
                targetSnapshots[nextId] = activeWord
                _isFlipped.value = false
                aiCoordinator.bindFlashcardWord(activeWord)
                _uiPhase.value = StudyUiPhase.Ready
                _cardIndex.value = idx
                return
            }
            skippedWordIds.add(nextId)
            _noticeMessage.value = "Một từ đã bị xóa khỏi Tổ và được bỏ qua."
            idx++
        }
        aiCoordinator.resetFlashcard()
        finishCurrentSession(
            title = "Kết quả buổi học",
            resultScreenMode = StudyMode.FLASHCARD_RESULT,
            historyMode = HistoryMode.FLASHCARD,
        )
    }

    private suspend fun advanceQuizFrom(startIndex: Int) {
        val req = _activeRequest.value
        var liveBank: List<StudyWord>? = null
        if (req != null) {
            when (val bankCheck = sessionProvider.checkActiveScopeBank(req, activeSessionGeneration)) {
                ActiveBankCheckResult.UserChanged -> {
                    cancelSessionForUserChange()
                    return
                }
                ActiveBankCheckResult.MissingOrForbiddenDeck -> {
                    stopForMissingOrForbiddenDeck()
                    return
                }
                is ActiveBankCheckResult.Active -> {
                    liveBank = bankCheck.words
                    answerBankSnapshot = bankCheck.words
                    if (bankCheck.deckName != null && _studyContext.value.deckId == req.deckId) {
                        _studyContext.value = _studyContext.value.copy(deckName = bankCheck.deckName)
                    }
                }
                null -> Unit
            }
        }

        var idx = startIndex
        while (idx < questions.size) {
            val nextId = questions[idx].word.id
            val activeWord = if (req != null) {
                sessionProvider.getLatestActiveWord(nextId, req.userId, req.deckId, activeSessionGeneration)
            } else {
                null
            }
            if (activeWord != null) {
                // Trước khi hiện câu Trắc nghiệm tiếp theo: kiểm lại ngân hàng sống thuộc đúng Tổ/phạm vi (FR-005, FR-013).
                if (liveBank != null) {
                    val distinctCount = countDistinctNormalizedMeanings(liveBank)
                    if (distinctCount < 4) {
                        activeSessionId = null
                        _selected.value = null
                        _uiPhase.value = StudyUiPhase.NotEnoughDistinctMeanings(distinctCount, 4)
                        return
                    }
                    val currentQ = questions[idx]
                    val activeMeaningKeys = liveBank
                        .asSequence()
                        .map { SrsDuePolicy.normalizeMeaningKey(it.meaning) }
                        .filter { it.isNotEmpty() }
                        .toSet()
                    val currentKeysValid = currentQ.options.size == 4 &&
                        SrsDuePolicy.normalizeMeaningKey(currentQ.word.meaning) == SrsDuePolicy.normalizeMeaningKey(activeWord.meaning) &&
                        currentQ.options.all { SrsDuePolicy.normalizeMeaningKey(it) in activeMeaningKeys } &&
                        currentQ.options.map { SrsDuePolicy.normalizeMeaningKey(it) }.toSet().size == 4
                    if (!currentKeysValid) {
                        val rebuilt = buildQuizQuestion(
                            target = activeWord,
                            answerBank = liveBank,
                            random = Random(quizSeedProvider()),
                        )
                        if (rebuilt == null) {
                            activeSessionId = null
                            _selected.value = null
                            _uiPhase.value = StudyUiPhase.NotEnoughDistinctMeanings(distinctCount, 4)
                            return
                        }
                        questions[idx] = rebuilt
                    } else if (currentQ.word != activeWord) {
                        questions[idx] = currentQ.copy(word = activeWord)
                    }
                }

                targetSnapshots[nextId] = activeWord
                _selected.value = null
                _uiPhase.value = StudyUiPhase.Ready
                _quizIndex.value = idx
                return
            }
            skippedWordIds.add(nextId)
            _noticeMessage.value = "Một từ đã bị xóa khỏi Tổ và được bỏ qua."
            idx++
        }
        finishCurrentSession(
            title = "Kết quả kiểm tra",
            resultScreenMode = StudyMode.QUIZ_RESULT,
            historyMode = HistoryMode.QUIZ,
        )
    }

    private suspend fun advanceTypeInFrom(startIndex: Int) {
        val req = _activeRequest.value
        if (req != null) {
            when (val bankCheck = sessionProvider.checkActiveScopeBank(req, activeSessionGeneration)) {
                ActiveBankCheckResult.UserChanged -> {
                    cancelSessionForUserChange()
                    return
                }
                ActiveBankCheckResult.MissingOrForbiddenDeck -> {
                    stopForMissingOrForbiddenDeck()
                    return
                }
                is ActiveBankCheckResult.Active -> {
                    answerBankSnapshot = bankCheck.words
                    if (bankCheck.deckName != null && _studyContext.value.deckId == req.deckId) {
                        _studyContext.value = _studyContext.value.copy(deckName = bankCheck.deckName)
                    }
                }
                null -> Unit
            }
        }

        var idx = startIndex
        while (idx < typeQueue.size) {
            val nextId = typeQueue[idx].id
            val activeWord = if (req != null) {
                sessionProvider.getLatestActiveWord(nextId, req.userId, req.deckId, activeSessionGeneration)
            } else {
                null
            }
            if (activeWord != null) {
                synchronized(typeExampleLock) {
                    targetSnapshots[nextId] = activeWord
                    _typeIndex.value = idx
                    refreshCurrentTypeExampleLocked()
                }
                aiCoordinator.bindTypeInWord(activeWord)
                _typedCorrect.value = null
                _uiPhase.value = StudyUiPhase.Ready
                return
            }
            skippedWordIds.add(nextId)
            _noticeMessage.value = "Một từ đã bị xóa khỏi Tổ và được bỏ qua."
            idx++
        }
        aiCoordinator.resetTypeIn()
        finishCurrentSession(
            title = "Kết quả điền từ",
            resultScreenMode = StudyMode.QUIZ_RESULT,
            historyMode = HistoryMode.TYPE_IN,
        )
    }

    private fun startMixedReadySession(
        sessionId: String,
        request: StudyRequest,
        targets: List<StudyWord>,
        answerBank: List<StudyWord>,
        generation: Long?,
        isRetryWrongOnly: Boolean,
    ) {
        activeSessionId = sessionId
        activeSessionUserId = request.userId
        activeSessionGeneration = generation
        _activeRequest.value = request
        isMixedRetryWrongOnly = isRetryWrongOnly
        updateStudyContextFromRequest(
            request = request,
            verifiedDeckName = null,
            isRetryWrongOnly = isRetryWrongOnly,
        )
        answerBankSnapshot = answerBank
        committedOutcomes.clear()
        skippedWordIds.clear()
        targetSnapshots.clear()
        targets.forEach { targetSnapshots[it.id] = it }

        val builtMixed = buildMixedItems(
            targets = targets,
            answerBank = answerBank,
            seed = quizSeedProvider(),
        )
        mixedItems = builtMixed.toMutableList()
        sessionIds = builtMixed.map { it.word.id }
        questions = mutableListOf()
        _isFlipped.value = false
        _selected.value = null
        _typedCorrect.value = null
        knownIds = mutableSetOf()
        unmasteredIds = mutableSetOf()
        wrongIds.clear()
        quizCorrect = 0
        typeCorrect = 0
        synchronized(typeExampleLock) {
            typeQueue = builtMixed.map { it.word }
            _typeIndex.value = 0
            refreshCurrentTypeExampleLocked()
        }
        _cardIndex.value = 0
        _quizIndex.value = 0

        val first = builtMixed.firstOrNull()
        if (first == null) {
            _mixedIndex.value = 0
            _uiPhase.value = StudyUiPhase.EmptyVocabulary
        } else {
            bindMixedItemUi(first)
            _uiPhase.value = StudyUiPhase.Ready
            _mixedIndex.value = 0
        }
    }

    private suspend fun restoreSavedMixedSession(
        request: StudyRequest,
        saved: SavedMixedSession,
        liveBank: List<StudyWord>,
        generation: Long?,
    ): Boolean {
        val liveById = liveBank.associateBy { it.id }
        val rng = Random(quizSeedProvider())
        val canQuiz = countDistinctNormalizedMeanings(liveBank) >= 4

        activeSessionId = saved.sessionId
        activeSessionUserId = request.userId
        activeSessionGeneration = generation
        _activeRequest.value = request
        isMixedRetryWrongOnly = saved.isRetryWrongOnly
        updateStudyContextFromRequest(
            request = request,
            verifiedDeckName = null,
            isRetryWrongOnly = saved.isRetryWrongOnly,
        )
        answerBankSnapshot = liveBank
        committedOutcomes.clear()
        committedOutcomes.putAll(saved.committedOutcomes)
        skippedWordIds.clear()
        skippedWordIds.addAll(saved.skippedWordIds)
        targetSnapshots.clear()
        wrongIds.clear()
        saved.committedOutcomes
            .filterValues { it == AnswerOutcome.WRONG }
            .keys
            .forEach { wrongIds.add(it) }

        val rebuilt = ArrayList<MixedStudyItem>(saved.items.size)
        for (idx in saved.items.indices) {
            val savedItem = saved.items[idx]
            val liveWord = liveById[savedItem.wordId]
            if (liveWord != null) {
                targetSnapshots[liveWord.id] = liveWord
            }
            val wordForSlot = liveWord ?: StudyWord(id = savedItem.wordId, term = "", meaning = "")
            val sanitizedMode = if (savedItem.mode == StudySessionMode.QUIZ && canQuiz && liveWord != null) {
                StudySessionMode.QUIZ
            } else {
                StudySessionMode.TYPE_IN
            }
            if (idx >= saved.currentIndex && sanitizedMode == StudySessionMode.QUIZ && liveWord != null) {
                val question = buildQuizQuestion(
                    target = liveWord,
                    answerBank = liveBank,
                    random = rng,
                )
                if (question != null) {
                    rebuilt.add(MixedStudyItem(word = liveWord, mode = StudySessionMode.QUIZ, quizQuestion = question))
                } else {
                    rebuilt.add(MixedStudyItem(word = liveWord, mode = StudySessionMode.TYPE_IN))
                }
            } else {
                rebuilt.add(MixedStudyItem(word = wordForSlot, mode = sanitizedMode))
            }
        }

        mixedItems = rebuilt.toMutableList()
        sessionIds = rebuilt.map { it.word.id }
        questions = mutableListOf()
        knownIds = mutableSetOf()
        unmasteredIds = mutableSetOf()
        quizCorrect = 0
        typeCorrect = 0

        var resumeIdx = saved.currentIndex.coerceIn(0, rebuilt.size)
        while (resumeIdx < rebuilt.size && rebuilt[resumeIdx].word.id !in liveById) {
            skippedWordIds.add(rebuilt[resumeIdx].word.id)
            resumeIdx++
        }

        if (resumeIdx < rebuilt.size) {
            _isFlipped.value = false
            _selected.value = null
            _typedCorrect.value = null
            synchronized(typeExampleLock) {
                typeQueue = rebuilt.map { it.word }
                _cardIndex.value = resumeIdx
                _quizIndex.value = resumeIdx
                _typeIndex.value = resumeIdx
                refreshCurrentTypeExampleLocked()
            }
            bindMixedItemUi(rebuilt[resumeIdx])
            _uiPhase.value = StudyUiPhase.Ready
            _mixedIndex.value = resumeIdx
            if (resumeIdx != saved.currentIndex) {
                persistMixedInProgress(nextIndex = resumeIdx)
            }
            return true
        }

        if (committedOutcomes.isNotEmpty()) {
            aiCoordinator.cancelAndClearAll()
            finishCurrentSession(
                title = "Kết quả phiên học",
                resultScreenMode = StudyMode.QUIZ_RESULT,
                historyMode = HistoryMode.QUIZ,
            )
            return true
        }
        return false
    }

    private suspend fun persistMixedInProgress(nextIndex: Int) {
        val store = mixedProgressStore ?: return
        val req = _activeRequest.value ?: return
        val sessionId = activeSessionId ?: return
        if (req.mode != StudySessionMode.MIXED || mixedItems.isEmpty()) return
        if (!isCurrentSessionContext(req.userId, activeSessionGeneration)) return

        store.saveInProgress(
            SavedMixedSession(
                userId = req.userId,
                sessionId = sessionId,
                items = mixedItems.map { item ->
                    val mode = if (item.mode == StudySessionMode.QUIZ) {
                        StudySessionMode.QUIZ
                    } else {
                        StudySessionMode.TYPE_IN
                    }
                    SavedMixedItem(wordId = item.word.id, mode = mode)
                },
                currentIndex = nextIndex.coerceIn(0, mixedItems.size),
                committedOutcomes = LinkedHashMap(committedOutcomes),
                skippedWordIds = skippedWordIds.toSet(),
                isRetryWrongOnly = isMixedRetryWrongOnly,
            ),
        )
    }

    private fun buildMixedItems(
        targets: List<StudyWord>,
        answerBank: List<StudyWord>,
        seed: Long,
    ): List<MixedStudyItem> {
        if (targets.isEmpty()) return emptyList()
        val rng = Random(seed)
        val canQuiz = countDistinctNormalizedMeanings(answerBank) >= 4
        // Phần "Bắt đầu học" ôn tập tổng hợp chỉ trộn 2 cách học: Trắc nghiệm & Điền từ (bỏ Flashcard).
        val availableModes = if (canQuiz) {
            listOf(StudySessionMode.QUIZ, StudySessionMode.TYPE_IN)
        } else {
            listOf(StudySessionMode.TYPE_IN)
        }

        // Bảo đảm phiên đủ câu luôn có đủ các chế độ khả dụng và trộn ngẫu nhiên theo từng câu.
        val assignedModes = ArrayList<StudySessionMode>(targets.size)
        if (targets.size >= availableModes.size) {
            assignedModes.addAll(availableModes)
            repeat(targets.size - availableModes.size) {
                assignedModes.add(availableModes[rng.nextInt(availableModes.size)])
            }
            assignedModes.shuffle(rng)
        } else {
            val shuffledAvailable = availableModes.shuffled(rng)
            repeat(targets.size) { idx ->
                assignedModes.add(shuffledAvailable[idx])
            }
        }

        return targets.mapIndexed { idx, word ->
            val assigned = assignedModes[idx]
            if (assigned == StudySessionMode.QUIZ) {
                val question = buildQuizQuestion(
                    target = word,
                    answerBank = answerBank,
                    random = rng,
                )
                if (question != null) {
                    MixedStudyItem(word = word, mode = StudySessionMode.QUIZ, quizQuestion = question)
                } else {
                    MixedStudyItem(word = word, mode = StudySessionMode.TYPE_IN)
                }
            } else {
                MixedStudyItem(word = word, mode = StudySessionMode.TYPE_IN)
            }
        }
    }

    private fun bindMixedItemUi(item: MixedStudyItem) {
        aiCoordinator.resetFlashcard()
        aiCoordinator.resetTypeIn()
        _mode.value = when (item.mode) {
            StudySessionMode.QUIZ -> StudyMode.QUIZ
            else -> StudyMode.TYPE_IN
        }
    }

    private suspend fun advanceMixedFrom(startIndex: Int) {
        val req = _activeRequest.value
        var liveBank: List<StudyWord>? = null
        if (req != null) {
            when (val bankCheck = sessionProvider.checkActiveScopeBank(req, activeSessionGeneration)) {
                ActiveBankCheckResult.UserChanged -> {
                    cancelSessionForUserChange()
                    return
                }
                ActiveBankCheckResult.MissingOrForbiddenDeck -> {
                    stopForMissingOrForbiddenDeck()
                    return
                }
                is ActiveBankCheckResult.Active -> {
                    liveBank = bankCheck.words
                    answerBankSnapshot = bankCheck.words
                    if (bankCheck.deckName != null && _studyContext.value.deckId == req.deckId) {
                        _studyContext.value = _studyContext.value.copy(deckName = bankCheck.deckName)
                    }
                }
                null -> Unit
            }
        }

        var idx = startIndex
        while (idx < mixedItems.size) {
            val rawItem = mixedItems[idx]
            val nextId = rawItem.word.id
            val activeWord = if (req != null) {
                sessionProvider.getLatestActiveWord(nextId, req.userId, req.deckId, activeSessionGeneration)
            } else {
                null
            }
            if (activeWord != null) {
                var resolvedItem = rawItem.copy(word = activeWord)
                if (resolvedItem.mode == StudySessionMode.QUIZ && liveBank != null) {
                    val distinctCount = countDistinctNormalizedMeanings(liveBank)
                    if (distinctCount < 4) {
                        resolvedItem = resolvedItem.copy(
                            mode = StudySessionMode.TYPE_IN,
                            quizQuestion = null,
                        )
                    } else {
                        val currentQ = resolvedItem.quizQuestion
                        val activeMeaningKeys = liveBank
                            .asSequence()
                            .map { SrsDuePolicy.normalizeMeaningKey(it.meaning) }
                            .filter { it.isNotEmpty() }
                            .toSet()
                        val currentKeysValid = currentQ != null &&
                            currentQ.options.size == 4 &&
                            SrsDuePolicy.normalizeMeaningKey(currentQ.word.meaning) == SrsDuePolicy.normalizeMeaningKey(activeWord.meaning) &&
                            currentQ.options.all { SrsDuePolicy.normalizeMeaningKey(it) in activeMeaningKeys } &&
                            currentQ.options.map { SrsDuePolicy.normalizeMeaningKey(it) }.toSet().size == 4
                        if (!currentKeysValid) {
                            val rebuilt = buildQuizQuestion(
                                target = activeWord,
                                answerBank = liveBank,
                                random = Random(quizSeedProvider()),
                            )
                            resolvedItem = if (rebuilt != null) {
                                resolvedItem.copy(quizQuestion = rebuilt)
                            } else {
                                resolvedItem.copy(
                                    mode = StudySessionMode.TYPE_IN,
                                    quizQuestion = null,
                                )
                            }
                        } else if (currentQ.word != activeWord) {
                            resolvedItem = resolvedItem.copy(quizQuestion = currentQ.copy(word = activeWord))
                        }
                    }
                }
                mixedItems[idx] = resolvedItem
                _isFlipped.value = false
                _selected.value = null
                _typedCorrect.value = null
                synchronized(typeExampleLock) {
                    targetSnapshots[nextId] = activeWord
                    _cardIndex.value = idx
                    _quizIndex.value = idx
                    _typeIndex.value = idx
                    refreshCurrentTypeExampleLocked()
                }
                bindMixedItemUi(resolvedItem)
                _uiPhase.value = StudyUiPhase.Ready
                _mixedIndex.value = idx
                if (idx > startIndex && (committedOutcomes.isNotEmpty() || skippedWordIds.isNotEmpty())) {
                    persistMixedInProgress(nextIndex = idx)
                }
                return
            }
            skippedWordIds.add(nextId)
            _noticeMessage.value = "Một từ đã bị xóa khỏi Tổ và được bỏ qua."
            idx++
        }

        aiCoordinator.cancelAndClearAll()
        finishCurrentSession(
            title = "Kết quả phiên học",
            resultScreenMode = StudyMode.QUIZ_RESULT,
            historyMode = HistoryMode.QUIZ,
        )
    }

    /**
     * Kết thúc phiên: chỉ tổng hợp các câu target đã commit (tuyệt đối không chạy UPDATE bổ sung
     * lên toàn kho) và truy vấn mới số từ còn lại từ Room theo đúng phạm vi.
     */
    private suspend fun finishCurrentSession(
        title: String,
        resultScreenMode: StudyMode,
        historyMode: HistoryMode,
    ) {
        val req = _activeRequest.value
        if (req == null || !isCurrentSessionContext(req.userId, activeSessionGeneration)) {
            cancelSessionForUserChange()
            return
        }

        val committedIds = committedOutcomes.keys.toList()
        val correctCount = committedOutcomes.values.count { it == AnswerOutcome.CORRECT }
        val wrongWordIds = committedIds.filter { committedOutcomes[it] == AnswerOutcome.WRONG }
        val wrongWords = wrongWordIds
            .mapNotNull { id -> _words.value.firstOrNull { it.id == id } ?: targetSnapshots[id] }
        val accuracyPercent = if (committedIds.isNotEmpty()) (correctCount * 100) / committedIds.size else 0
        val passedThreshold = if (req.mode == StudySessionMode.MIXED) {
            isMixedPassAccuracy(correctCount, committedIds.size)
        } else {
            true
        }

        if (req.mode == StudySessionMode.MIXED) {
            // Từ làm sai luôn được gỡ khỏi tập loại trừ chuỗi để ưu tiên ôn lại ngay ở phiên tới.
            chainedAllAnsweredIds.removeAll(wrongWordIds.toSet())
            // Chuỗi ngày ấp tăng ngay khi hoàn thành phiên "Bắt đầu học" (không phụ thuộc tỷ lệ đúng/sai).
            if (committedIds.isNotEmpty()) {
                studyDayRecorder?.recordCompletedGlobalReviewDay(
                    userId = req.userId,
                    date = studyClock.refresh(),
                    sessionGeneration = activeSessionGeneration,
                )
            }
            if (passedThreshold) {
                inMemoryRetryWrongWordIds = emptyList()
                inMemoryPriorityWrongWordIds = wrongWordIds
                mixedProgressStore?.updateAfterCompletion(
                    userId = req.userId,
                    retryRequiredWordIds = emptyList(),
                    priorityWrongWordIds = wrongWordIds,
                )
            } else {
                // Đạt <= 70%: khóa phiên từ mới, lưu danh sách từ sai để ôn lại ngay ở phiên sau.
                inMemoryRetryWrongWordIds = wrongWordIds
                inMemoryPriorityWrongWordIds = wrongWordIds
                mixedProgressStore?.updateAfterCompletion(
                    userId = req.userId,
                    retryRequiredWordIds = wrongWordIds,
                    priorityWrongWordIds = wrongWordIds,
                )
            }
        }

        val remaining = sessionProvider.queryRemainingCounts(
            request = req,
            excludedAllWordIds = chainedAllAnsweredIds.toSet(),
            expectedGeneration = activeSessionGeneration,
        )
        if (!isCurrentSessionContext(req.userId, activeSessionGeneration)) {
            cancelSessionForUserChange()
            return
        }
        if (remaining == null && req.deckId != null) {
            stopForMissingOrForbiddenDeck()
            return
        }

        _remainingCounts.value = remaining
        _result.value = StudyResult(
            title = title,
            correctCount = correctCount,
            totalCount = committedIds.size,
            wrongWords = wrongWords,
            skippedCount = skippedWordIds.size,
            sessionScope = req.scope,
            sessionMode = req.mode,
            passedThreshold = passedThreshold,
            accuracyPercent = accuracyPercent,
            isRetryWrongOnly = isMixedRetryWrongOnly,
        )
        AnalyticsLogger.studyCompleted(historyMode, committedIds.size, correctCount)
        _mode.value = resultScreenMode
        _uiPhase.value = StudyUiPhase.Result
    }

    private fun resolveCurrentUserId(): String? {
        if (activeSession != null) {
            return activeSession.value?.uid
        }
        return currentUserId.value.takeIf { it.isNotBlank() }
    }

    private fun isCurrentSessionContext(userId: String, generation: Long?): Boolean {
        if (activeSession != null) {
            val current = activeSession.value ?: return false
            if (current.uid != userId) return false
            if (generation != null && current.generation != generation) return false
            return true
        }
        return currentUserId.value == userId
    }

    private fun hasActiveOrPendingSession(): Boolean =
        _uiPhase.value != StudyUiPhase.Idle && _uiPhase.value != StudyUiPhase.CancelledUserChanged

    private fun stopForMissingOrForbiddenDeck() {
        deckNameObserverJob?.cancel()
        aiCoordinator.cancelAndClearAll()
        activeSessionId = null
        pendingSubmission = null
        clearPendingRetryState()
        _saveError.value = null
        _noticeMessage.value = null
        sessionIds = emptyList()
        mixedItems.clear()
        _mixedIndex.value = 0
        isMixedRetryWrongOnly = false
        inMemoryRetryWrongWordIds = emptyList()
        inMemoryPriorityWrongWordIds = emptyList()
        questions.clear()
        synchronized(typeExampleLock) {
            typeQueue = emptyList()
            _typeIndex.value = 0
            _currentTypeExample.value = null
        }
        _studyContext.value = _studyContext.value.copy(deckName = null)
        _uiPhase.value = StudyUiPhase.MissingOrForbiddenDeck(MISSING_DECK_MESSAGE)
    }

    private fun cancelSessionForUserChange() {
        deckNameObserverJob?.cancel()
        aiCoordinator.cancelAndClearAll()
        activeSessionId = null
        activeSessionUserId = null
        activeSessionGeneration = null
        pendingSubmission = null
        clearPendingRetryState()
        _saveError.value = null
        _noticeMessage.value = null
        sessionIds = emptyList()
        mixedItems.clear()
        _mixedIndex.value = 0
        isMixedRetryWrongOnly = false
        inMemoryRetryWrongWordIds = emptyList()
        inMemoryPriorityWrongWordIds = emptyList()
        questions.clear()
        synchronized(typeExampleLock) {
            typeQueue = emptyList()
            _typeIndex.value = 0
            _currentTypeExample.value = null
        }
        committedOutcomes.clear()
        skippedWordIds.clear()
        chainedAllAnsweredIds.clear()
        _remainingCounts.value = null
        _result.value = null
        _uiPhase.value = StudyUiPhase.CancelledUserChanged
    }

    private fun savePendingRetryState(answer: ReviewAnswer) {
        savedStateHandle[KEY_PENDING_ENTRY_ID] = answer.entryId
        savedStateHandle[KEY_PENDING_SESSION_ID] = answer.sessionId
        savedStateHandle[KEY_PENDING_WORD_ID] = answer.wordId
    }

    private fun clearPendingRetryState() {
        savedStateHandle.remove<String>(KEY_PENDING_ENTRY_ID)
        savedStateHandle.remove<String>(KEY_PENDING_SESSION_ID)
        savedStateHandle.remove<String>(KEY_PENDING_WORD_ID)
    }
}
