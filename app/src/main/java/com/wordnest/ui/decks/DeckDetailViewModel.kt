package com.wordnest.ui.decks

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.wordnest.data.auth.ReadySession
import com.wordnest.data.local.dao.DeckWithWords
import com.wordnest.data.local.entity.Deck
import com.wordnest.data.local.entity.Word
import com.wordnest.data.repository.DeckRepository
import com.wordnest.data.repository.StudySessionProvider
import com.wordnest.data.repository.WordRepository
import com.wordnest.data.study.DeckStudyEligibility
import com.wordnest.data.study.RoomStudyWordSource.Companion.toStudyWord
import com.wordnest.data.study.StudyClock
import com.wordnest.data.study.StudyModeAvailability
import com.wordnest.data.study.StudyModeEligibility
import com.wordnest.data.study.StudyScope
import com.wordnest.data.study.StudySessionMode
import com.wordnest.data.study.SystemStudyClock
import com.wordnest.util.WordStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class DeckDetailUiState(
    val isLoading: Boolean = true,
    val isMissing: Boolean = false,
    val isForbidden: Boolean = false,
    val loadError: String? = null,
    val deck: Deck? = null,
    val deckWithWords: DeckWithWords? = null,
    val words: List<Word> = emptyList(),
    val eggCount: Int = 0,
    val chickCount: Int = 0,
    val birdCount: Int = 0,
    val studyScope: StudyScope = StudyScope.ALL,
    val studyEligibility: DeckStudyEligibility = StudyModeEligibility.loading(StudyScope.ALL),
) {
    val totalWords: Int get() = words.size

    /** Tỷ lệ đã thuộc = chim non + chim bay trên tổng số từ (khớp US2 AC 2 và DeckDao). */
    val learnedWords: Int get() = chickCount + birdCount

    val progressPercent: Float
        get() = if (totalWords <= 0) 0f else (learnedWords.toFloat() / totalWords.toFloat()).coerceIn(0f, 1f)

    val dueTargetCount: Int get() = studyEligibility.dueTargetCount
    val reviewedDueCount: Int get() = studyEligibility.reviewedDueCount
    val newWordCount: Int get() = studyEligibility.newCount
    val distinctMeaningCount: Int get() = studyEligibility.distinctMeaningCount

    fun availabilityFor(mode: StudySessionMode): StudyModeAvailability =
        studyEligibility.availabilityFor(mode)

    fun canOpenStudyMode(mode: StudySessionMode): Boolean =
        !isLoading &&
            !isMissing &&
            !isForbidden &&
            loadError == null &&
            deck != null &&
            studyEligibility.availabilityFor(mode).enabled
}

sealed interface DeckDetailEvent {
    data class ShowMessage(val message: String, val isError: Boolean = false) : DeckDetailEvent
    data object WordDeleted : DeckDetailEvent
}

private data class SessionIdentity(
    val uid: String?,
    val generation: Long?,
    val enforced: Boolean,
)

/**
 * ViewModel cho màn chi tiết Tổ từ vựng (F06 + 009):
 * - Quan sát [deckWithWords] và danh sách [words] (sắp xếp mới nhất lên đầu) trực tiếp qua Room Flow.
 * - Tính tổng từ, số từ theo 3 trạng thái chim (🥚/🐣/🕊️) và tỷ lệ tiến độ %.
 * - Học theo Tổ luôn dùng toàn bộ từ đang hoạt động trong Tổ ([StudyScope.ALL]) qua 3 nút cách học
 *   (Flashcard, Trắc nghiệm, Điền từ); không áp bộ lọc/chọn phạm vi SRS trên Chi tiết Tổ.
 * - Hỗ trợ nhận biết Tổ bị xóa/không có quyền ([DeckDetailUiState.isMissing]) và xóa mềm từ ([deleteWord]).
 */
class DeckDetailViewModel(
    val deckId: String,
    private val deckRepository: DeckRepository,
    private val wordRepository: WordRepository,
    private val studySessionProvider: StudySessionProvider? = null,
    private val studyClock: StudyClock = SystemStudyClock(),
    private val currentUserId: StateFlow<String>? = null,
    private val activeSession: StateFlow<ReadySession?>? = null,
    @Suppress("UNUSED_PARAMETER")
    private val savedStateHandle: SavedStateHandle? = null,
) : ViewModel() {

    private val _retryTick = MutableStateFlow(0)

    private val sessionIdentityFlow: Flow<SessionIdentity> = when {
        activeSession != null -> activeSession.map { session ->
            SessionIdentity(uid = session?.uid, generation = session?.generation, enforced = true)
        }
        currentUserId != null -> currentUserId.map { uid ->
            SessionIdentity(uid = uid.takeIf { it.isNotBlank() }, generation = null, enforced = true)
        }
        else -> flowOf(SessionIdentity(uid = null, generation = null, enforced = false))
    }

    private val studyContextInputs = combine(
        studyClock.currentDay,
        sessionIdentityFlow,
        _retryTick,
    ) { today, session, _ ->
        StudyContextInput(today = today, session = session)
    }

    val uiState: StateFlow<DeckDetailUiState> = combine(
        deckRepository.observeDeckWithWords(deckId),
        wordRepository.observeWordsByDeck(deckId),
        studyContextInputs,
    ) { rawDeckWithWords, orderedWords, input ->
        val scope = StudyScope.ALL
        val session = input.session

        if (session.enforced && session.uid == null) {
            return@combine DeckDetailUiState(
                isLoading = false,
                isMissing = true,
                isForbidden = true,
                studyScope = scope,
                studyEligibility = StudyModeEligibility.missingOrForbidden(scope),
            )
        }

        if (rawDeckWithWords == null) {
            return@combine DeckDetailUiState(
                isLoading = false,
                isMissing = true,
                studyScope = scope,
                studyEligibility = StudyModeEligibility.missingOrForbidden(scope),
            )
        }

        val ownerUid = rawDeckWithWords.deck.userId
        if (session.enforced && session.uid != ownerUid) {
            return@combine DeckDetailUiState(
                isLoading = false,
                isMissing = true,
                isForbidden = true,
                studyScope = scope,
                studyEligibility = StudyModeEligibility.missingOrForbidden(scope),
            )
        }

        var eggCount = 0
        var chickCount = 0
        var birdCount = 0
        for (word in orderedWords) {
            when (WordStatus.fromStorage(word.status)) {
                WordStatus.EGG -> eggCount++
                WordStatus.CHICK -> chickCount++
                WordStatus.BIRD -> birdCount++
            }
        }

        val resolvedUidForRepo = session.uid ?: ownerUid
        val eligibilityOutcome = evaluateStudyEligibility(
            uid = resolvedUidForRepo,
            generation = session.generation,
            orderedWords = orderedWords,
            today = input.today,
            scope = scope,
        )

        when (eligibilityOutcome) {
            EligibilityLoadResult.MissingOrForbidden -> DeckDetailUiState(
                isLoading = false,
                isMissing = true,
                isForbidden = true,
                studyScope = scope,
                studyEligibility = StudyModeEligibility.missingOrForbidden(scope),
            )
            is EligibilityLoadResult.Error -> DeckDetailUiState(
                isLoading = false,
                isMissing = false,
                loadError = eligibilityOutcome.message,
                deck = rawDeckWithWords.deck,
                deckWithWords = rawDeckWithWords.copy(words = orderedWords),
                words = orderedWords,
                eggCount = eggCount,
                chickCount = chickCount,
                birdCount = birdCount,
                studyScope = scope,
                studyEligibility = StudyModeEligibility.error(scope, eligibilityOutcome.message),
            )
            is EligibilityLoadResult.Ready -> DeckDetailUiState(
                isLoading = false,
                isMissing = false,
                deck = rawDeckWithWords.deck,
                deckWithWords = rawDeckWithWords.copy(words = orderedWords),
                words = orderedWords,
                eggCount = eggCount,
                chickCount = chickCount,
                birdCount = birdCount,
                studyScope = scope,
                studyEligibility = eligibilityOutcome.eligibility,
            )
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = DeckDetailUiState(
            isLoading = true,
            studyScope = StudyScope.ALL,
            studyEligibility = StudyModeEligibility.loading(StudyScope.ALL),
        ),
    )

    val deckWithWords: StateFlow<DeckWithWords?> = uiState
        .map { it.deckWithWords }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = null,
        )

    val words: StateFlow<List<Word>> = uiState
        .map { it.words }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList(),
        )

    private val _events = MutableSharedFlow<DeckDetailEvent>(extraBufferCapacity = 4)
    val events: SharedFlow<DeckDetailEvent> = _events.asSharedFlow()

    /** Làm mới ngày địa phương khi trở lại Chi tiết Tổ. */
    fun refreshDay() {
        studyClock.refresh()
    }

    /** Thử tải lại dữ liệu điều kiện học sau khi gặp lỗi đọc cục bộ (FR-015). */
    fun retryStudyLoad() {
        _retryTick.value++
    }

    /** F05: Xóa mềm từ qua Room (tuân thủ hợp đồng Firestore FB3). */
    fun deleteWord(
        wordId: String,
        onSuccess: () -> Unit = {},
    ) {
        viewModelScope.launch {
            wordRepository.deleteWord(wordId)
                .onSuccess {
                    _events.tryEmit(DeckDetailEvent.WordDeleted)
                    _events.tryEmit(DeckDetailEvent.ShowMessage("Đã xóa từ."))
                    onSuccess()
                }
                .onFailure { err ->
                    _events.tryEmit(
                        DeckDetailEvent.ShowMessage(err.message ?: "Không xóa được từ. Hãy thử lại sau.", isError = true),
                    )
                }
        }
    }

    private suspend fun evaluateStudyEligibility(
        uid: String,
        generation: Long?,
        orderedWords: List<Word>,
        today: java.time.LocalDate,
        scope: StudyScope,
    ): EligibilityLoadResult {
        val provider = studySessionProvider
        if (provider != null) {
            return try {
                val snapshot = provider.loadDeckSnapshot(
                    userId = uid,
                    deckId = deckId,
                    expectedGeneration = generation,
                ) ?: return EligibilityLoadResult.MissingOrForbidden
                EligibilityLoadResult.Ready(
                    StudyModeEligibility.evaluate(
                        activeWords = snapshot.activeWords,
                        scope = scope,
                        today = snapshot.capturedDate,
                    ),
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                EligibilityLoadResult.Error("Chưa tải được dữ liệu học của Tổ. Hãy thử lại.")
            }
        }

        val zone = studyClock.zoneId()
        val studyWords = orderedWords.map { it.toStudyWord(zone) }
        return EligibilityLoadResult.Ready(
            StudyModeEligibility.evaluate(
                activeWords = studyWords,
                scope = scope,
                today = today,
            ),
        )
    }

    private data class StudyContextInput(
        val today: java.time.LocalDate,
        val session: SessionIdentity,
    )

    private sealed interface EligibilityLoadResult {
        data class Ready(val eligibility: DeckStudyEligibility) : EligibilityLoadResult
        data class Error(val message: String) : EligibilityLoadResult
        data object MissingOrForbidden : EligibilityLoadResult
    }
}
