package com.wordnest.viewmodel

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.wordnest.data.auth.ReadySession
import com.wordnest.data.repository.DeckRepository
import com.wordnest.data.repository.StudySessionProvider
import com.wordnest.data.repository.WordRepository
import com.wordnest.data.study.SrsSessionPlanner
import com.wordnest.data.study.StudyClock
import com.wordnest.data.study.StudyEligibilityStatus
import com.wordnest.data.study.StudyModeEligibility
import com.wordnest.data.study.StudyModeUnavailableReason
import com.wordnest.data.study.StudyRequest
import com.wordnest.data.study.StudyScope
import com.wordnest.data.study.StudySessionMode
import com.wordnest.data.study.SystemStudyClock
import com.wordnest.ui.navigation.StudyRouteParseResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Trạng thái trang chuẩn bị học của Tổ (009 — T005–T007).
 * Tách biệt hoàn toàn với `StudyUiPhase.Ready` (trạng thái đang làm bài trong `StudyViewModel`).
 */
sealed interface StudyReadyPhase {
    data object Loading : StudyReadyPhase

    data class ReadyPreview(
        val deckId: String,
        val deckName: String,
        val mode: StudySessionMode,
        val scope: StudyScope,
        val expectedSessionCount: Int,
        val totalScopeCount: Int,
        val reviewedDueCount: Int,
        val newWordCount: Int,
        val totalVocabularyCount: Int,
    ) : StudyReadyPhase

    data class EmptyDue(
        val deckId: String,
        val deckName: String,
        val mode: StudySessionMode,
        val totalVocabularyCount: Int,
    ) : StudyReadyPhase

    data class EmptyVocabulary(
        val deckId: String,
        val deckName: String,
        val mode: StudySessionMode,
    ) : StudyReadyPhase

    data class NotEnoughDistinctMeanings(
        val deckId: String,
        val deckName: String,
        val mode: StudySessionMode,
        val scope: StudyScope,
        val distinctMeaningCount: Int,
        val requiredCount: Int = StudyModeEligibility.REQUIRED_QUIZ_DISTINCT_MEANINGS,
    ) : StudyReadyPhase

    data class InvalidVocabulary(
        val deckId: String,
        val deckName: String,
        val mode: StudySessionMode,
        val invalidCount: Int,
    ) : StudyReadyPhase

    data class MissingOrForbiddenDeck(val message: String) : StudyReadyPhase

    data class InvalidRequest(val message: String) : StudyReadyPhase

    data object CancelledUserChanged : StudyReadyPhase

    data class Error(
        val message: String,
        val deckName: String? = null,
    ) : StudyReadyPhase
}

data class StudyReadyUiState(
    val mode: StudySessionMode = StudySessionMode.FLASHCARD,
    val scope: StudyScope = StudyScope.DUE,
    val phase: StudyReadyPhase = StudyReadyPhase.Loading,
    val isStarting: Boolean = false,
) {
    val canStart: Boolean
        get() = phase is StudyReadyPhase.ReadyPreview && !isStarting
}

sealed interface StudyReadyEvent {
    data class LaunchStudy(val request: StudyRequest) : StudyReadyEvent
}

private data class ReadySessionIdentity(
    val uid: String?,
    val generation: Long?,
    val enforced: Boolean,
)

/**
 * ViewModel cho màn hình chuẩn bị học của một Tổ (`StudyReadyScreen`, 009):
 * - Chỉ đọc dữ liệu để xem trước (`loadDeckSnapshot` + `StudyModeEligibility` + `SrsSessionPlanner`),
 *   tuyệt đối không tạo phiên làm bài, không sửa Room, không ghi lịch sử hay SRS trước khi bấm "Bắt đầu".
 * - Khi người học bấm "Bắt đầu": xác minh lại phiên tài khoản, quyền Tổ, dữ liệu mới nhất và điều kiện cách học;
 *   chặn nhấn đúp và chỉ phát [StudyReadyEvent.LaunchStudy] đúng một lần khi hợp lệ.
 * - Giữ lựa chọn phạm vi qua `SavedStateHandle` khi xoay máy/recomposition.
 */
class StudyReadyViewModel(
    private val routeResult: StudyRouteParseResult,
    private val deckRepository: DeckRepository,
    private val wordRepository: WordRepository,
    private val studySessionProvider: StudySessionProvider,
    private val studyClock: StudyClock = SystemStudyClock(),
    private val currentUserId: StateFlow<String>? = null,
    private val activeSession: StateFlow<ReadySession?>? = null,
    private val planner: SrsSessionPlanner = SrsSessionPlanner(),
    private val savedStateHandle: SavedStateHandle? = null,
) : ViewModel() {

    private val initialValidRequest: StudyRequest? =
        (routeResult as? StudyRouteParseResult.Valid)?.request?.takeIf { !it.deckId.isNullOrBlank() }

    private val boundUid: String? = initialValidRequest?.userId
    private val boundGeneration: Long? = activeSession?.value?.generation
    private val targetDeckId: String? = initialValidRequest?.deckId
    private val targetMode: StudySessionMode = initialValidRequest?.mode ?: StudySessionMode.FLASHCARD

    private val _selectedScope = MutableStateFlow(restoreScope())
    private val _retryTick = MutableStateFlow(0)
    private val _isStarting = MutableStateFlow(false)
    private val _overridePhase = MutableStateFlow<StudyReadyPhase?>(null)

    private var hasLaunched = false
    private var startVerificationJob: Job? = null

    private val _events = Channel<StudyReadyEvent>(
        capacity = 2,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val events: Flow<StudyReadyEvent> = _events.receiveAsFlow()

    private val sessionIdentityFlow: Flow<ReadySessionIdentity> = when {
        activeSession != null -> activeSession.map { session ->
            ReadySessionIdentity(uid = session?.uid, generation = session?.generation, enforced = true)
        }
        currentUserId != null -> currentUserId.map { uid ->
            ReadySessionIdentity(uid = uid.takeIf { it.isNotBlank() }, generation = null, enforced = true)
        }
        else -> flowOf(ReadySessionIdentity(uid = boundUid, generation = null, enforced = false))
    }

    private val controlInputs = combine(
        studyClock.currentDay,
        sessionIdentityFlow,
        _selectedScope,
        _retryTick,
    ) { _, session, scope, _ ->
        PreviewControlInput(session = session, scope = scope)
    }

    private val statusInputs = combine(
        _isStarting,
        _overridePhase,
    ) { isStarting, overridePhase ->
        isStarting to overridePhase
    }

    val uiState: StateFlow<StudyReadyUiState> = buildUiStateFlow()

    init {
        if (boundUid != null) {
            viewModelScope.launch {
                sessionIdentityFlow.collect { identity ->
                    if (!isBoundSessionValid(identity)) {
                        startVerificationJob?.cancel()
                        _isStarting.value = false
                        _overridePhase.value = StudyReadyPhase.CancelledUserChanged
                    }
                }
            }
        }
    }

    private fun buildUiStateFlow(): StateFlow<StudyReadyUiState> {
        val deckId = targetDeckId
        if (routeResult is StudyRouteParseResult.InvalidStudyRequest || deckId == null) {
            val reason = (routeResult as? StudyRouteParseResult.InvalidStudyRequest)?.reason
                ?: "Thiếu mã Tổ học cho trang chuẩn bị."
            return MutableStateFlow(
                StudyReadyUiState(
                    mode = targetMode,
                    scope = _selectedScope.value,
                    phase = StudyReadyPhase.InvalidRequest(reason),
                    isStarting = false,
                ),
            )
        }

        return combine(
            deckRepository.observeDeckWithWords(deckId),
            wordRepository.observeWordsByDeck(deckId),
            controlInputs,
            statusInputs,
        ) { _, _, control, (isStarting, overridePhase) ->
            if (!isBoundSessionValid(control.session)) {
                return@combine StudyReadyUiState(
                    mode = targetMode,
                    scope = control.scope,
                    phase = StudyReadyPhase.CancelledUserChanged,
                    isStarting = false,
                )
            }
            if (overridePhase != null) {
                return@combine StudyReadyUiState(
                    mode = targetMode,
                    scope = control.scope,
                    phase = overridePhase,
                    isStarting = isStarting,
                )
            }
            val evaluatedPhase = loadPreviewPhase(
                uid = boundUid ?: control.session.uid.orEmpty(),
                generation = boundGeneration ?: control.session.generation,
                deckId = deckId,
                mode = targetMode,
                scope = control.scope,
            )
            StudyReadyUiState(
                mode = targetMode,
                scope = control.scope,
                phase = evaluatedPhase,
                isStarting = isStarting,
            )
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = StudyReadyUiState(
                mode = targetMode,
                scope = _selectedScope.value,
                phase = StudyReadyPhase.Loading,
                isStarting = false,
            ),
        )
    }

    /** Chuyển chủ động sang phạm vi "Ôn toàn bộ Tổ" khi hết từ đến hạn; không tự mở bài. */
    fun switchToAllScope() {
        if (_isStarting.value || hasLaunched) return
        _overridePhase.value = null
        _selectedScope.value = StudyScope.ALL
        savedStateHandle?.set(KEY_READY_SCOPE, StudyScope.ALL.wireValue)
    }

    /** Thử tải lại dữ liệu xem trước sau khi gặp lỗi đọc cục bộ. */
    fun retryLoad() {
        if (_isStarting.value || hasLaunched) return
        _overridePhase.value = null
        _retryTick.value++
    }

    /** Làm mới ngày địa phương khi màn quay lại trạng thái resume (qua nửa đêm / đổi múi giờ). */
    fun refreshDay() {
        studyClock.refresh()
    }

    /**
     * Xác minh lại phiên tài khoản, quyền Tổ, dữ liệu mới nhất và điều kiện cách học trước khi mở `StudyFlow`.
     * Chặn nhấn đúp ngay lập tức; chỉ phát [StudyReadyEvent.LaunchStudy] đúng một lần nếu mọi điều kiện đều đạt.
     */
    fun onStartClicked() {
        val deckId = targetDeckId ?: return
        val uid = boundUid ?: return
        if (hasLaunched || _isStarting.value) return
        if (!isCurrentSessionStillValid()) {
            _overridePhase.value = StudyReadyPhase.CancelledUserChanged
            return
        }

        _isStarting.value = true
        _overridePhase.value = null
        val requestedScope = _selectedScope.value

        startVerificationJob?.cancel()
        startVerificationJob = viewModelScope.launch {
            try {
                val verifiedPhase = loadPreviewPhase(
                    uid = uid,
                    generation = boundGeneration,
                    deckId = deckId,
                    mode = targetMode,
                    scope = requestedScope,
                )
                if (!isCurrentSessionStillValid()) {
                    _isStarting.value = false
                    _overridePhase.value = StudyReadyPhase.CancelledUserChanged
                    return@launch
                }
                if (verifiedPhase is StudyReadyPhase.ReadyPreview) {
                    hasLaunched = true
                    _events.trySend(
                        StudyReadyEvent.LaunchStudy(
                            StudyRequest(
                                userId = uid,
                                deckId = deckId,
                                mode = targetMode,
                                scope = requestedScope,
                            ),
                        ),
                    )
                } else {
                    _overridePhase.value = verifiedPhase
                    _isStarting.value = false
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                _overridePhase.value = StudyReadyPhase.Error(
                    message = "Chưa xác minh được dữ liệu phiên học. Hãy thử lại.",
                )
                _isStarting.value = false
            }
        }
    }

    private suspend fun loadPreviewPhase(
        uid: String,
        generation: Long?,
        deckId: String,
        mode: StudySessionMode,
        scope: StudyScope,
    ): StudyReadyPhase {
        if (uid.isBlank() || !isCurrentSessionStillValid()) {
            return StudyReadyPhase.CancelledUserChanged
        }
        return try {
            val snapshot = studySessionProvider.loadDeckSnapshot(
                userId = uid,
                deckId = deckId,
                expectedGeneration = generation,
            )
            if (!isCurrentSessionStillValid()) {
                return StudyReadyPhase.CancelledUserChanged
            }
            if (snapshot == null) {
                return StudyReadyPhase.MissingOrForbiddenDeck(MISSING_DECK_MESSAGE)
            }

            val eligibility = StudyModeEligibility.evaluate(
                activeWords = snapshot.activeWords,
                scope = scope,
                today = snapshot.capturedDate,
            )
            val modeAvail = eligibility.availabilityFor(mode)

            when {
                eligibility.status == StudyEligibilityStatus.EMPTY_VOCABULARY -> {
                    StudyReadyPhase.EmptyVocabulary(
                        deckId = snapshot.deckId,
                        deckName = snapshot.deckName,
                        mode = mode,
                    )
                }

                modeAvail.reason is StudyModeUnavailableReason.InvalidVocabulary -> {
                    StudyReadyPhase.InvalidVocabulary(
                        deckId = snapshot.deckId,
                        deckName = snapshot.deckName,
                        mode = mode,
                        invalidCount = modeAvail.reason.invalidCount,
                    )
                }

                eligibility.status == StudyEligibilityStatus.EMPTY_DUE -> {
                    StudyReadyPhase.EmptyDue(
                        deckId = snapshot.deckId,
                        deckName = snapshot.deckName,
                        mode = mode,
                        totalVocabularyCount = eligibility.vocabularyCount,
                    )
                }

                modeAvail.reason is StudyModeUnavailableReason.NotEnoughDistinctMeanings -> {
                    StudyReadyPhase.NotEnoughDistinctMeanings(
                        deckId = snapshot.deckId,
                        deckName = snapshot.deckName,
                        mode = mode,
                        scope = scope,
                        distinctMeaningCount = modeAvail.reason.distinctMeaningCount,
                        requiredCount = modeAvail.reason.requiredCount,
                    )
                }

                !modeAvail.enabled -> {
                    StudyReadyPhase.Error(
                        message = modeAvail.reasonMessage ?: "Không thể bắt đầu cách học này lúc này.",
                        deckName = snapshot.deckName,
                    )
                }

                else -> {
                    val previewRequest = StudyRequest(
                        userId = uid,
                        deckId = snapshot.deckId,
                        mode = mode,
                        scope = scope,
                    )
                    val planned = planner.plan(
                        activeWords = snapshot.activeWords,
                        request = previewRequest,
                        today = snapshot.capturedDate,
                    )
                    if (planned.targets.isEmpty()) {
                        StudyReadyPhase.EmptyDue(
                            deckId = snapshot.deckId,
                            deckName = snapshot.deckName,
                            mode = mode,
                            totalVocabularyCount = planned.totalActiveCount,
                        )
                    } else {
                        StudyReadyPhase.ReadyPreview(
                            deckId = snapshot.deckId,
                            deckName = snapshot.deckName,
                            mode = mode,
                            scope = scope,
                            expectedSessionCount = planned.targets.size,
                            totalScopeCount = if (scope == StudyScope.DUE) {
                                planned.totalDueCount
                            } else {
                                planned.totalActiveCount
                            },
                            reviewedDueCount = planned.reviewedDueSelectedCount,
                            newWordCount = planned.newSelectedCount,
                            totalVocabularyCount = planned.totalActiveCount,
                        )
                    }
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            StudyReadyPhase.Error("Chưa tải được dữ liệu chuẩn bị cho Tổ. Hãy thử lại.")
        }
    }

    private fun isBoundSessionValid(identity: ReadySessionIdentity): Boolean {
        if (!identity.enforced) return true
        val expectedUid = boundUid ?: return false
        if (identity.uid == null || identity.uid != expectedUid) return false
        if (boundGeneration != null && identity.generation != null && identity.generation != boundGeneration) {
            return false
        }
        return true
    }

    private fun isCurrentSessionStillValid(): Boolean {
        val expectedUid = boundUid ?: return false
        if (activeSession != null) {
            val current = activeSession.value ?: return false
            if (current.uid != expectedUid) return false
            if (boundGeneration != null && current.generation != boundGeneration) return false
            return true
        }
        if (currentUserId != null) {
            return currentUserId.value == expectedUid
        }
        return true
    }

    private fun restoreScope(): StudyScope {
        val restored = StudyScope.fromWireOrNull(savedStateHandle?.get<String>(KEY_READY_SCOPE))
        return restored ?: initialValidRequest?.scope ?: StudyScope.DUE
    }

    private data class PreviewControlInput(
        val session: ReadySessionIdentity,
        val scope: StudyScope,
    )

    override fun onCleared() {
        startVerificationJob?.cancel()
        super.onCleared()
    }

    companion object {
        private const val KEY_READY_SCOPE = "study_ready_scope"
        private const val MISSING_DECK_MESSAGE = "Không tìm thấy Tổ hoặc Tổ đã bị xóa."
    }
}
