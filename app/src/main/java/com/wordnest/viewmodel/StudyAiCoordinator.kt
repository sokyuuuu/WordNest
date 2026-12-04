package com.wordnest.viewmodel

import com.wordnest.data.remote.AiAssistantRepository
import com.wordnest.data.remote.AiChatRole
import com.wordnest.data.remote.AiChatTurn
import com.wordnest.data.remote.AiError
import com.wordnest.data.remote.AiErrorKind
import com.wordnest.data.remote.AiResult
import com.wordnest.data.remote.ClozeExample
import com.wordnest.data.remote.ClozeExampleParser
import com.wordnest.data.repository.ExampleSaveResult
import com.wordnest.data.repository.WordExampleSaver
import com.wordnest.data.study.StudyWord
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Trạng thái hội thoại AI hỗ trợ từ đang học trên Flashcard (009 — T016, T017). */
data class FlashcardAiUiState(
    val wordId: String? = null,
    val term: String = "",
    val meaning: String = "",
    val turns: List<AiChatTurn> = emptyList(),
    val isLoading: Boolean = false,
    val error: AiError? = null,
    val pendingQuestion: String? = null,
) {
    val canRetry: Boolean
        get() = !isLoading && error?.retryable == true && !pendingQuestion.isNullOrBlank()
}

/** Trạng thái sinh & lưu ví dụ điền từ bằng AI trên màn Điền từ (009 — T016–T020). */
data class TypeInAiUiState(
    val wordId: String? = null,
    val clozeExample: ClozeExample? = null,
    val isLoading: Boolean = false,
    val error: AiError? = null,
    val savedToRoom: Boolean = false,
) {
    val canRetry: Boolean
        get() = !isLoading && error?.retryable == true
}

/** Ảnh chụp ngữ cảnh hợp lệ tại thời điểm phát request AI trong luồng học. */
data class StudyAiRequestContext(
    val userId: String,
    val sessionGeneration: Long?,
    val sessionId: String?,
    val word: StudyWord,
)

/**
 * Bộ điều phối trợ lý AI cho màn Flashcard và Điền từ (009 — T016–T020):
 * - Tách hoàn toàn việc dựng prompt, gọi [AiAssistantRepository], kiểm tra ngữ cảnh và lưu ví dụ khỏi Composable.
 * - Gắn mọi request với `(userId, sessionGeneration, sessionId, wordId, term, meaning, example, updatedAt)`.
 * - Hủy hoặc bỏ kết quả cũ khi đổi từ, đổi tài khoản, tắt feature flag AI, rời màn hoặc từ bị sửa/xóa.
 * - Không bao giờ làm thay đổi SRS hoặc chặn làm bài khi AI lỗi/tắt/ngoại tuyến.
 */
class StudyAiCoordinator(
    private val scope: CoroutineScope,
    private val aiRepository: AiAssistantRepository?,
    private val wordExampleSaver: WordExampleSaver?,
) {
    private val _flashcardState = MutableStateFlow(FlashcardAiUiState())
    val flashcardState: StateFlow<FlashcardAiUiState> = _flashcardState.asStateFlow()

    private val _typeInState = MutableStateFlow(TypeInAiUiState())
    val typeInState: StateFlow<TypeInAiUiState> = _typeInState.asStateFlow()

    private var aiEnabled: Boolean = true
    private var flashcardToken: Long = 0L
    private var typeInToken: Long = 0L
    private var flashcardJob: Job? = null
    private var typeInJob: Job? = null

    fun setAiEnabled(enabled: Boolean) {
        aiEnabled = enabled
        if (!enabled) {
            cancelAndClearAll()
        }
    }

    /** Gọi khi thẻ Flashcard đổi sang từ khác hoặc đổi nội dung từ/nghĩa. */
    fun bindFlashcardWord(word: StudyWord?) {
        val current = _flashcardState.value
        if (word == null) {
            resetFlashcard()
            return
        }
        if (current.wordId != word.id || current.term != word.term || current.meaning != word.meaning) {
            flashcardToken++
            flashcardJob?.cancel()
            flashcardJob = null
            _flashcardState.value = FlashcardAiUiState(
                wordId = word.id,
                term = word.term,
                meaning = word.meaning,
            )
        }
    }

    /** Tạo hội thoại mới cho chính từ hiện tại trên Flashcard (xóa lịch sử mô hình cũ). */
    fun resetFlashcardConversation(word: StudyWord?) {
        flashcardToken++
        flashcardJob?.cancel()
        flashcardJob = null
        _flashcardState.value = if (word != null) {
            FlashcardAiUiState(
                wordId = word.id,
                term = word.term,
                meaning = word.meaning,
            )
        } else {
            FlashcardAiUiState()
        }
    }

    fun cancelFlashcardRequest() {
        flashcardToken++
        flashcardJob?.cancel()
        flashcardJob = null
        _flashcardState.value = _flashcardState.value.copy(isLoading = false)
    }

    fun askFlashcard(
        context: StudyAiRequestContext,
        question: String,
        isContextStillValid: () -> Boolean,
    ) {
        val repo = aiRepository ?: return
        val cleanQuestion = question.trim()
        if (!aiEnabled || cleanQuestion.isEmpty()) return

        bindFlashcardWord(context.word)
        if (_flashcardState.value.isLoading) return

        val priorTurns = _flashcardState.value.turns
        val token = ++flashcardToken
        _flashcardState.value = _flashcardState.value.copy(
            wordId = context.word.id,
            term = context.word.term,
            meaning = context.word.meaning,
            isLoading = true,
            error = null,
            pendingQuestion = cleanQuestion,
        )

        flashcardJob?.cancel()
        flashcardJob = scope.launch {
            try {
                val result = repo.assistStudyWord(
                    word = context.word.term,
                    meaning = context.word.meaning,
                    history = priorTurns,
                    userRequest = cleanQuestion,
                )
                if (!aiEnabled || token != flashcardToken || !isContextStillValid()) {
                    return@launch
                }
                when (result) {
                    is AiResult.Success -> {
                        val updatedTurns = _flashcardState.value.turns + listOf(
                            AiChatTurn(AiChatRole.USER, cleanQuestion),
                            AiChatTurn(AiChatRole.MODEL, result.value),
                        )
                        _flashcardState.value = _flashcardState.value.copy(
                            turns = updatedTurns,
                            isLoading = false,
                            error = null,
                            pendingQuestion = null,
                        )
                    }

                    is AiResult.Failure -> {
                        _flashcardState.value = _flashcardState.value.copy(
                            isLoading = false,
                            error = result.error,
                            pendingQuestion = cleanQuestion,
                        )
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            }
        }
    }

    fun retryFlashcard(
        context: StudyAiRequestContext,
        isContextStillValid: () -> Boolean,
    ) {
        val state = _flashcardState.value
        val pending = state.pendingQuestion ?: return
        if (!state.canRetry || state.wordId != context.word.id) return
        askFlashcard(context = context, question = pending, isContextStillValid = isContextStillValid)
    }

    /** Gọi khi câu Điền từ đổi sang từ khác. */
    fun bindTypeInWord(word: StudyWord?) {
        if (word == null) {
            resetTypeIn()
            return
        }
        val current = _typeInState.value
        if (current.wordId != word.id) {
            typeInToken++
            typeInJob?.cancel()
            typeInJob = null
            _typeInState.value = TypeInAiUiState(wordId = word.id)
        }
    }

    fun cancelTypeInRequest() {
        typeInToken++
        typeInJob?.cancel()
        typeInJob = null
        _typeInState.value = _typeInState.value.copy(isLoading = false)
    }

    /**
     * Sinh câu ví dụ điền từ qua [AiAssistantRepository], xác minh lại bằng [ClozeExampleParser.toCompletedSentence]
     * và lưu câu tiếng Anh hoàn chỉnh vào Room qua [WordExampleSaver] có kiểm tra phiên bản/nội dung.
     */
    fun generateTypeInCloze(
        context: StudyAiRequestContext,
        isBeforeSaveContextValid: () -> Boolean,
        isAfterSaveContextValid: () -> Boolean = isBeforeSaveContextValid,
        onExamplePersisted: (wordId: String, completedExample: String, updatedAt: String) -> Unit,
    ) {
        val repo = aiRepository ?: return
        if (!aiEnabled) return

        bindTypeInWord(context.word)
        if (_typeInState.value.isLoading) return

        val word = context.word
        val token = ++typeInToken
        _typeInState.value = TypeInAiUiState(
            wordId = word.id,
            clozeExample = null,
            isLoading = true,
            error = null,
            savedToRoom = false,
        )

        typeInJob?.cancel()
        typeInJob = scope.launch {
            try {
                val result = repo.generateClozeExample(
                    word = word.term,
                    meaning = word.meaning,
                )
                if (!aiEnabled || token != typeInToken || !isBeforeSaveContextValid()) {
                    return@launch
                }

                when (result) {
                    is AiResult.Failure -> {
                        _typeInState.value = TypeInAiUiState(
                            wordId = word.id,
                            clozeExample = null,
                            isLoading = false,
                            error = result.error,
                            savedToRoom = false,
                        )
                    }

                    is AiResult.Success -> {
                        val cloze = result.value
                        val completedSentence = ClozeExampleParser.toCompletedSentence(cloze, word.term)
                        if (completedSentence == null) {
                            _typeInState.value = TypeInAiUiState(
                                wordId = word.id,
                                clozeExample = null,
                                isLoading = false,
                                error = AiError(
                                    kind = AiErrorKind.INVALID_RESPONSE,
                                    message = "AI trả về câu ví dụ chưa đúng định dạng. Bạn có thể thử lại hoặc tiếp tục làm bài.",
                                    retryable = true,
                                ),
                                savedToRoom = false,
                            )
                            return@launch
                        }

                        val saver = wordExampleSaver
                        if (saver == null) {
                            _typeInState.value = TypeInAiUiState(
                                wordId = word.id,
                                clozeExample = cloze,
                                isLoading = false,
                                error = null,
                                savedToRoom = false,
                            )
                            return@launch
                        }

                        val saveResult = saver.saveGeneratedExampleIfUnchanged(
                            wordId = word.id,
                            expectedUserId = context.userId,
                            expectedSessionGeneration = context.sessionGeneration,
                            expectedTerm = word.term,
                            expectedMeaning = word.meaning,
                            expectedExample = word.example,
                            expectedUpdatedAt = word.updatedAt,
                            newExample = completedSentence,
                        )

                        if (!aiEnabled || token != typeInToken || !isAfterSaveContextValid()) {
                            return@launch
                        }

                        when (saveResult) {
                            is ExampleSaveResult.Saved -> {
                                onExamplePersisted(word.id, saveResult.example, saveResult.updatedAt)
                                _typeInState.value = TypeInAiUiState(
                                    wordId = word.id,
                                    clozeExample = cloze,
                                    isLoading = false,
                                    error = null,
                                    savedToRoom = true,
                                )
                            }

                            ExampleSaveResult.StaleOrModified,
                            ExampleSaveResult.RemovedOrForbidden,
                            ExampleSaveResult.SessionChanged,
                            -> {
                                // Từ vừa được sửa, xóa hoặc phiên đã đổi -> bỏ kết quả AI cũ, không ghi đè dữ liệu mới.
                                _typeInState.value = TypeInAiUiState(
                                    wordId = word.id,
                                    clozeExample = null,
                                    isLoading = false,
                                    error = null,
                                    savedToRoom = false,
                                )
                            }

                            is ExampleSaveResult.InvalidInput -> {
                                _typeInState.value = TypeInAiUiState(
                                    wordId = word.id,
                                    clozeExample = null,
                                    isLoading = false,
                                    error = AiError(
                                        kind = AiErrorKind.INVALID_RESPONSE,
                                        message = saveResult.message,
                                        retryable = true,
                                    ),
                                    savedToRoom = false,
                                )
                            }
                        }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            }
        }
    }

    fun resetFlashcard() {
        flashcardToken++
        flashcardJob?.cancel()
        flashcardJob = null
        _flashcardState.value = FlashcardAiUiState()
    }

    fun resetTypeIn() {
        typeInToken++
        typeInJob?.cancel()
        typeInJob = null
        _typeInState.value = TypeInAiUiState()
    }

    fun cancelAndClearAll() {
        resetFlashcard()
        resetTypeIn()
    }
}
