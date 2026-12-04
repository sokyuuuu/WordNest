package com.wordnest.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.wordnest.data.auth.ReadySession
import com.wordnest.data.remote.AiAssistantRepository
import com.wordnest.data.remote.AiChatRole
import com.wordnest.data.remote.AiChatTurn
import com.wordnest.data.remote.AiError
import com.wordnest.data.remote.AiResult
import com.wordnest.data.remote.GeminiRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

data class AiChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val text: String,
    val isUser: Boolean,
    val isGreeting: Boolean = false,
    val isCommitted: Boolean = true,
)

data class GeminiUiState(
    val messages: List<AiChatMessage> = listOf(INITIAL_GREETING),
    val input: String = "",
    val isLoading: Boolean = false,
    val error: AiError? = null,
    val failedUserMessage: String? = null,
) {
    val canRetry: Boolean
        get() = !isLoading && error?.retryable == true && !failedUserMessage.isNullOrBlank()

    companion object {
        val INITIAL_GREETING = AiChatMessage(
            id = "wordnest-ai-greeting",
            text = "Xin chào! 👋 Mình là WordNest AI.\nHôm nay bạn muốn học gì nào?",
            isUser = false,
            isGreeting = true,
            isCommitted = false,
        )
    }
}

/**
 * ViewModel cho màn trò chuyện WordNest AI (009 — T015, T017):
 * - Truyền hội thoại nhiều lượt hợp lệ theo vai trò `user`/`model` sang [AiAssistantRepository].
 * - Không đưa lời chào UI hay thông báo lỗi vào lịch sử mô hình.
 * - Tách riêng lỗi có kiểu ([AiError]) khỏi tin nhắn câu trả lời; hỗ trợ Thử lại, Hủy, chặn gửi trùng.
 * - Cuộc trò chuyện mới (`clearChat`), đổi tài khoản hoặc tắt feature flag AI sẽ hủy request đang chạy và xóa ngữ cảnh cũ.
 */
class GeminiViewModel(
    private val repository: AiAssistantRepository = GeminiRepository(),
    private val activeSession: StateFlow<ReadySession?>? = null,
    private val aiEnabledFlow: Flow<Boolean>? = null,
) : ViewModel() {

    private val _uiState = MutableStateFlow(GeminiUiState())
    val uiState: StateFlow<GeminiUiState> = _uiState.asStateFlow()

    private var boundSession: ReadySession? = activeSession?.value
    private var aiEnabled: Boolean = true
    private var requestToken: Long = 0L
    private var activeRequestJob: Job? = null

    init {
        if (activeSession != null) {
            viewModelScope.launch {
                activeSession.collect { session ->
                    if (session != boundSession) {
                        boundSession = session
                        resetContextInternal()
                    }
                }
            }
        }
        if (aiEnabledFlow != null) {
            viewModelScope.launch {
                aiEnabledFlow.collect { enabled ->
                    aiEnabled = enabled
                    if (!enabled) {
                        cancelCurrentRequest()
                    }
                }
            }
        }
    }

    fun updateInput(text: String) {
        _uiState.update { it.copy(input = text) }
    }

    fun sendMessage() {
        if (!aiEnabled) return
        val message = _uiState.value.input.trim()
        if (message.isBlank() || _uiState.value.isLoading) return
        dispatchChatMessage(message = message, isRetry = false)
    }

    fun retryLastMessage() {
        if (!aiEnabled) return
        val state = _uiState.value
        val pending = state.failedUserMessage?.trim()
        if (state.isLoading || pending.isNullOrBlank() || state.error?.retryable != true) return
        dispatchChatMessage(message = pending, isRetry = true)
    }

    fun generateExample(word: String) {
        if (!aiEnabled) return
        val cleanWord = word.trim()
        if (cleanWord.isBlank() || _uiState.value.isLoading) return
        dispatchChatMessage(
            message = "Hãy tạo 3 câu ví dụ tiếng Anh với từ '$cleanWord', kèm bản dịch tiếng Việt.",
            isRetry = false,
        )
    }

    fun generateCloze(word: String) {
        if (!aiEnabled) return
        val cleanWord = word.trim()
        if (cleanWord.isBlank() || _uiState.value.isLoading) return
        dispatchChatMessage(
            message = "Hãy tạo 3 bài tập điền từ với từ '$cleanWord'. Thay từ cần điền bằng ___ và đặt đáp án ở cuối.",
            isRetry = false,
        )
    }

    fun cancelCurrentRequest() {
        requestToken++
        activeRequestJob?.cancel()
        activeRequestJob = null
        _uiState.update { state ->
            val cleanedMessages = state.messages.filter { it.isCommitted || it.isGreeting }
            state.copy(
                messages = cleanedMessages.ifEmpty { listOf(GeminiUiState.INITIAL_GREETING) },
                isLoading = false,
            )
        }
    }

    fun clearChat() {
        resetContextInternal()
    }

    private fun resetContextInternal() {
        requestToken++
        activeRequestJob?.cancel()
        activeRequestJob = null
        _uiState.value = GeminiUiState()
    }

    private fun dispatchChatMessage(
        message: String,
        isRetry: Boolean,
    ) {
        if (_uiState.value.isLoading || !aiEnabled) return

        val snapshotSession = activeSession?.value
        if (activeSession != null && snapshotSession == null) return

        val committedHistory = buildCommittedModelHistory(_uiState.value.messages)
        val pendingMessageId = UUID.randomUUID().toString()
        val token = ++requestToken

        _uiState.update { state ->
            val baseMessages = state.messages.filter { it.isCommitted || it.isGreeting }
            val nextMessages = baseMessages + AiChatMessage(
                id = pendingMessageId,
                text = message,
                isUser = true,
                isGreeting = false,
                isCommitted = false,
            )
            state.copy(
                messages = nextMessages,
                input = if (isRetry) state.input else "",
                isLoading = true,
                error = null,
                failedUserMessage = null,
            )
        }

        activeRequestJob?.cancel()
        activeRequestJob = viewModelScope.launch {
            try {
                val result = repository.chat(
                    history = committedHistory,
                    userMessage = message,
                )
                if (!isRequestStillValid(token, snapshotSession)) {
                    return@launch
                }
                when (result) {
                    is AiResult.Success -> {
                        _uiState.update { state ->
                            val committed = state.messages.map { msg ->
                                if (msg.id == pendingMessageId) msg.copy(isCommitted = true) else msg
                            } + AiChatMessage(
                                text = result.value,
                                isUser = false,
                                isGreeting = false,
                                isCommitted = true,
                            )
                            state.copy(
                                messages = committed,
                                isLoading = false,
                                error = null,
                                failedUserMessage = null,
                            )
                        }
                    }

                    is AiResult.Failure -> {
                        _uiState.update { state ->
                            state.copy(
                                isLoading = false,
                                error = result.error,
                                failedUserMessage = message,
                            )
                        }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            }
        }
    }

    private fun isRequestStillValid(token: Long, expectedSession: ReadySession?): Boolean {
        if (token != requestToken || !aiEnabled) return false
        if (activeSession != null && activeSession.value != expectedSession) return false
        return true
    }

    private fun buildCommittedModelHistory(messages: List<AiChatMessage>): List<AiChatTurn> =
        messages
            .asSequence()
            .filter { !it.isGreeting && it.isCommitted && it.text.isNotBlank() }
            .map { msg ->
                AiChatTurn(
                    role = if (msg.isUser) AiChatRole.USER else AiChatRole.MODEL,
                    text = msg.text,
                )
            }
            .toList()

    override fun onCleared() {
        requestToken++
        activeRequestJob?.cancel()
        super.onCleared()
    }
}
