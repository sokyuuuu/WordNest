package com.wordnest.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.wordnest.data.local.dao.DeckWithStats
import com.wordnest.data.repository.DeckRepository
import com.wordnest.data.study.MixedReviewState
import com.wordnest.data.study.MixedStudyProgressStore
import com.wordnest.data.study.SrsDuePolicy
import com.wordnest.data.study.SrsSessionPlanner
import com.wordnest.data.study.StudyClock
import com.wordnest.data.study.StudyRequest
import com.wordnest.data.study.StudyWord
import com.wordnest.data.study.StudyWordSource
import com.wordnest.data.study.SystemStudyClock
import com.wordnest.di.appContainer
import com.wordnest.util.Constants
import com.wordnest.util.WordStatus
import com.wordnest.util.calculateEggDay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import java.time.LocalDate

/** Tóm tắt trạng thái phiên "Bắt đầu học" ôn tập tổng hợp hiển thị trên Trang chủ. */
data class HomeMixedReviewSummary(
    val inProgressAnsweredCount: Int = 0,
    val inProgressTotalCount: Int = 0,
    val inProgressRemainingCount: Int = 0,
    val pendingRetryCount: Int = 0,
    val nextSessionWordCount: Int = 0,
) {
    val hasInProgress: Boolean get() = inProgressRemainingCount > 0 && inProgressTotalCount > 0
    val hasPendingRetry: Boolean get() = !hasInProgress && pendingRetryCount > 0
}

@OptIn(ExperimentalCoroutinesApi::class)
class HomeViewModel internal constructor(
    application: Application,
    studyDays: Flow<Set<LocalDate>>,
    source: StudyWordSource,
    deckRepository: DeckRepository,
    currentUserId: StateFlow<String> = MutableStateFlow(Constants.DEFAULT_USER_ID),
    private val studyClock: StudyClock = SystemStudyClock(),
    mixedProgressStore: MixedStudyProgressStore? = null,
    private val srsSessionPlanner: SrsSessionPlanner = SrsSessionPlanner(),
) : AndroidViewModel(application) {

    internal constructor(
        application: Application,
        studyDays: Flow<Set<LocalDate>>,
        source: StudyWordSource,
        deckRepository: DeckRepository,
        currentUserId: StateFlow<String> = MutableStateFlow(Constants.DEFAULT_USER_ID),
        todayProvider: () -> LocalDate,
    ) : this(
        application = application,
        studyDays = studyDays,
        source = source,
        deckRepository = deckRepository,
        currentUserId = currentUserId,
        studyClock = StaticOrProviderStudyClock(todayProvider),
        mixedProgressStore = null,
    )

    constructor(application: Application) : this(
        application = application,
        studyDays = application.appContainer().studyDayRepository.completedGlobalReviewDays,
        source = application.appContainer().roomStudyWordSource,
        deckRepository = application.appContainer().deckRepository,
        currentUserId = application.appContainer().appCurrentUserId,
        studyClock = application.appContainer().studyClock,
        mixedProgressStore = application.appContainer().mixedStudyProgressStore,
        srsSessionPlanner = application.appContainer().srsSessionPlanner,
    )

    private val dayFlow: StateFlow<LocalDate> = studyClock.currentDay

    /** Làm mới ngày địa phương khi trở lại Trang chủ (qua nửa đêm / đổi múi giờ — FR-015). */
    fun refreshDay() {
        studyClock.refresh()
    }

    val eggDay: StateFlow<Int> = combine(studyDays, dayFlow) { days, today ->
        calculateEggDay(days, today)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    private val wordsState: Flow<List<StudyWord>> = source.words()

    /**
     * Số từ cần học hôm nay theo cùng bảng chân trị [SrsDuePolicy.isDueCandidate] với WordDao/DeckDao/Planner:
     * từ chưa từng học (`lastReviewedInstant == null`) + từ đã học có lịch null hoặc `nextReviewAt <= today`,
     * không phụ thuộc bậc chim (FR-010, SC-003).
     */
    val dueCount: StateFlow<Int> = combine(wordsState, dayFlow) { words, today ->
        words.count { SrsDuePolicy.isDueCandidate(it, today) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    /** Tổng số từ đang hoạt động của tài khoản (giúp phân biệt "chưa có từ" với "đã hoàn thành hôm nay"). */
    val totalWordCount: StateFlow<Int> = wordsState
        .map { it.size }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    private val mixedStateFlow: Flow<MixedReviewState> = currentUserId.flatMapLatest { uid ->
        if (mixedProgressStore == null || uid.isBlank()) {
            flowOf(MixedReviewState())
        } else {
            mixedProgressStore.observeState(uid)
        }
    }

    /** Số từ của phiên ôn tập tổng hợp hiện tại (đang học dở, cần ôn lại từ sai, hoặc phiên SRS tiếp theo). */
    val mixedReviewSummary: StateFlow<HomeMixedReviewSummary> = combine(
        wordsState,
        dayFlow,
        mixedStateFlow,
        currentUserId,
    ) { words, today, mixedState, uid ->
        if (words.isEmpty()) return@combine HomeMixedReviewSummary()
        val activeIds = words.asSequence().map { it.id }.toSet()

        val inProgress = mixedState.inProgress
        if (inProgress != null) {
            val remainingActive = inProgress.items
                .drop(inProgress.currentIndex.coerceIn(0, inProgress.items.size))
                .count { it.wordId in activeIds }
            if (remainingActive > 0) {
                return@combine HomeMixedReviewSummary(
                    inProgressAnsweredCount = inProgress.answeredCount,
                    inProgressTotalCount = inProgress.totalCount,
                    inProgressRemainingCount = remainingActive,
                    pendingRetryCount = 0,
                    nextSessionWordCount = remainingActive,
                )
            }
        }

        val activeRetryCount = mixedState.retryRequiredWordIds.distinct().count { it in activeIds }
        if (activeRetryCount > 0) {
            return@combine HomeMixedReviewSummary(
                pendingRetryCount = activeRetryCount,
                nextSessionWordCount = activeRetryCount,
            )
        }

        val planned = srsSessionPlanner.plan(
            activeWords = words,
            request = StudyRequest.globalSrsMixed(uid.ifBlank { Constants.DEFAULT_USER_ID }),
            today = today,
            priorityWordIds = mixedState.priorityWrongWordIds,
        )
        HomeMixedReviewSummary(
            nextSessionWordCount = planned.targets.size,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeMixedReviewSummary())

    /** Đếm từng trạng thái của đàn từ (Trứng / Chim non / Chim bay). */
    val flockCounts: StateFlow<Map<WordStatus, Int>> = wordsState
        .map { words -> words.groupingBy { it.status }.eachCount() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    private val decksFlow: Flow<List<DeckWithStats>> =
        currentUserId.flatMapLatest { deckRepository.observeDecksWithStats(it) }

    /** Tối đa 2 Tổ mới nhất (theo create_at DESC) để hiển thị trên Trang chủ (NOI1). */
    val topDecks: StateFlow<List<DeckWithStats>> = decksFlow
        .map { decks -> decks.take(2) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Người dùng có ít nhất 1 Tổ chưa xóa mềm hay không. */
    val hasDecks: StateFlow<Boolean> = decksFlow
        .map { decks -> decks.isNotEmpty() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)
}

private class StaticOrProviderStudyClock(
    private val todayProvider: () -> LocalDate,
) : StudyClock {
    private val _currentDay = MutableStateFlow(todayProvider())
    override val currentDay: StateFlow<LocalDate> = _currentDay
    override fun now(): java.time.Instant = todayProvider().atStartOfDay(zoneId()).toInstant()
    override fun zoneId(): java.time.ZoneId = java.time.ZoneId.systemDefault()
    override fun today(): LocalDate = refresh()
    override fun refresh(): LocalDate {
        val next = todayProvider()
        if (_currentDay.value != next) _currentDay.value = next
        return next
    }
}
