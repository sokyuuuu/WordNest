package com.wordnest.data.remote

/** Vai trò chuẩn trong hội thoại gửi tới mô hình AI (user / model). */
enum class AiChatRole(val wireRole: String) {
    USER("user"),
    MODEL("model"),
}

/** Một lượt hội thoại hợp lệ được đưa vào ngữ cảnh mô hình (không chứa lời chào UI hay thông báo lỗi). */
data class AiChatTurn(
    val role: AiChatRole,
    val text: String,
)

/** Phân loại lỗi có kiểu của trợ lý AI (009 — T014, T017). */
enum class AiErrorKind(val defaultRetryable: Boolean) {
    OFFLINE(defaultRetryable = true),
    TIMEOUT(defaultRetryable = true),
    QUOTA_EXCEEDED(defaultRetryable = true),
    SERVICE_UNAVAILABLE(defaultRetryable = true),
    CONFIG_OR_PERMISSION(defaultRetryable = false),
    INVALID_RESPONSE(defaultRetryable = true),
}

/** Thông tin lỗi có kiểu để UI hiển thị tách biệt khỏi nội dung học và nút Thử lại phù hợp. */
data class AiError(
    val kind: AiErrorKind,
    val message: String,
    val retryable: Boolean = kind.defaultRetryable,
)

/** Kết quả có kiểu cho mọi thao tác gọi trợ lý AI. */
sealed interface AiResult<out T> {
    data class Success<T>(val value: T) : AiResult<T>
    data class Failure(val error: AiError) : AiResult<Nothing>
}

/** Lớp truyền tải trừu tượng tới mô hình để có thể thay thế bằng fake trong unit test (không gọi Gemini thật). */
interface AiModelTransport {
    suspend fun generateContent(
        systemInstruction: String,
        turns: List<AiChatTurn>,
    ): String?
}

/** Hợp đồng trợ lý AI WordNest cho trò chuyện, hỗ trợ từ đang học và sinh ví dụ điền từ (009 — T014). */
interface AiAssistantRepository {
    suspend fun chat(
        history: List<AiChatTurn>,
        userMessage: String,
    ): AiResult<String>

    suspend fun assistStudyWord(
        word: String,
        meaning: String,
        history: List<AiChatTurn>,
        userRequest: String,
    ): AiResult<String>

    suspend fun generateClozeExample(
        word: String,
        meaning: String,
    ): AiResult<ClozeExample>
}
