package com.wordnest.data.remote

import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.APINotConfiguredException
import com.google.firebase.ai.type.ContentBlockedException
import com.google.firebase.ai.type.GenerativeBackend
import com.google.firebase.ai.type.InvalidAPIKeyException
import com.google.firebase.ai.type.InvalidLocationException
import com.google.firebase.ai.type.PermissionMissingException
import com.google.firebase.ai.type.PromptBlockedException
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.ResponseStoppedException
import com.google.firebase.ai.type.SerializationException
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ServiceConnectionHandshakeFailedException
import com.google.firebase.ai.type.ServiceDisabledException
import com.google.firebase.ai.type.UnsupportedUserLocationException
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.wordnest.data.analytics.AnalyticsLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap

/**
 * Triển khai transport thực tế kết nối Firebase AI Logic (Gemini).
 * Tạo và tái sử dụng [GenerativeModel] theo `systemInstruction` để mỗi tác vụ (trò chuyện,
 * hỗ trợ từ vựng, tạo cloze) giữ chỉ dẫn hệ thống riêng và hỗ trợ hội thoại nhiều lượt theo vai trò `user`/`model`.
 */
class FirebaseAiModelTransport(
    private val modelName: String = DEFAULT_MODEL_NAME,
) : AiModelTransport {

    private val modelCache = ConcurrentHashMap<String, GenerativeModel>()

    override suspend fun generateContent(
        systemInstruction: String,
        turns: List<AiChatTurn>,
    ): String? {
        val model = modelCache.computeIfAbsent(systemInstruction) { instruction ->
            Firebase.ai(backend = GenerativeBackend.googleAI()).generativeModel(
                modelName = modelName,
                systemInstruction = content { text(instruction) },
                generationConfig = generationConfig {
                    maxOutputTokens = MAX_OUTPUT_TOKENS
                },
            )
        }
        val payload = turns.map { turn ->
            content(role = turn.role.wireRole) {
                text(turn.text)
            }
        }
        return model.generateContent(payload).text
    }

    companion object {
        const val DEFAULT_MODEL_NAME = "gemini-3.5-flash-lite"
        private const val MAX_OUTPUT_TOKENS = 2048
    }
}

/** Tập hợp prompt chuẩn hóa theo ba tác vụ trợ lý AI WordNest (009 — T015, T016, T018). */
internal object AiPrompts {
    val CHAT_SYSTEM_INSTRUCTION = """
        Bạn là WordNest AI, trợ lý học tiếng Anh.
        Giải thích từ vựng và ngữ pháp, dịch nghĩa, sửa lỗi và tạo bài luyện tập.
        Trả lời ngắn gọn, thân thiện bằng tiếng Việt hoặc tiếng Anh theo yêu cầu.
        Khi giải thích một từ, nêu nghĩa, loại từ và một câu ví dụ.
        Dựa vào ngữ cảnh các lượt trò chuyện trước khi người học hỏi tiếp.
    """.trimIndent()

    fun studyWordSystemInstruction(word: String, meaning: String): String = """
        Bạn là trợ lý học từ vựng WordNest.
        Từ đang học: $word
        Nghĩa tiếng Việt: $meaning

        Chỉ tập trung hỗ trợ người học hiểu và nhớ từ đang học ở trên.
        Dựa vào ngữ cảnh câu hỏi trước trong cùng cuộc hội thoại nếu người học hỏi tiếp.
        Trả lời ngắn gọn, dễ hiểu, tối đa 100 từ.
        Không cần chào hỏi, không sử dụng Markdown.
        Nếu có câu ví dụ tiếng Anh thì luôn kèm bản dịch tiếng Việt.
    """.trimIndent()

    val CLOZE_SYSTEM_INSTRUCTION = """
        Bạn là trợ lý tạo câu ví dụ điền từ tiếng Anh cho WordNest.
        Luôn chỉ trả về duy nhất một JSON hợp lệ gồm hai trường chuỗi "example" và "translation".
        Không chào hỏi, không giải thích, không dùng Markdown.
    """.trimIndent()

    fun clozeUserPrompt(word: String, meaning: String, retryHint: Boolean): String {
        val base = """
            Tạo một bài tập điền từ tiếng Anh.

            Từ cần điền: $word
            Nghĩa tiếng Việt: $meaning

            Yêu cầu:
            - Chỉ tạo một câu tiếng Anh đơn giản, độ dài hợp lý (dưới 200 ký tự).
            - Thay từ cần điền bằng đúng một chỗ trống ___ (có khoảng trắng hoặc dấu câu hợp lệ xung quanh).
            - Khi điền từ gốc vào, câu phải đúng ngữ pháp.
            - Không tiết lộ đáp án trong câu tiếng Anh.
            - Cung cấp bản dịch tiếng Việt đầy đủ, không chứa ___.
            - Chỉ trả về JSON hợp lệ với hai trường chuỗi:
            {
                "example": "Câu tiếng Anh có ___",
                "translation": "Bản dịch tiếng Việt"
            }
        """.trimIndent()
        return if (retryHint) {
            "$base\nHãy kiểm tra kỹ định dạng JSON hợp lệ, đúng 1 chỗ trống ___ và không lộ đáp án."
        } else {
            base
        }
    }
}

/**
 * Repository trợ lý AI của WordNest (009 — T014, T015, T017, T018):
 * - Triển khai [AiAssistantRepository] và trả kết quả có kiểu [AiResult] tách biệt hoàn toàn lỗi khỏi nội dung học.
 * - Hỗ trợ hội thoại nhiều lượt có vai trò `user`/`model` và giới hạn cửa sổ ngữ cảnh.
 * - Giữ nguyên việc truyền tiếp [CancellationException].
 */
class GeminiRepository(
    private val transport: AiModelTransport = FirebaseAiModelTransport(),
    private val onExampleGenerated: () -> Unit = { AnalyticsLogger.aiExampleGenerated() },
) : AiAssistantRepository {

    override suspend fun chat(
        history: List<AiChatTurn>,
        userMessage: String,
    ): AiResult<String> {
        val cleanMessage = userMessage.trim()
        if (cleanMessage.isEmpty()) {
            return AiResult.Failure(
                AiError(
                    kind = AiErrorKind.INVALID_RESPONSE,
                    message = "Nội dung câu hỏi đang trống. Hãy nhập câu hỏi rồi thử lại.",
                    retryable = false,
                ),
            )
        }
        val turns = buildBoundedTurns(history, cleanMessage)
        return executeTextRequest(
            systemInstruction = AiPrompts.CHAT_SYSTEM_INSTRUCTION,
            turns = turns,
        )
    }

    override suspend fun assistStudyWord(
        word: String,
        meaning: String,
        history: List<AiChatTurn>,
        userRequest: String,
    ): AiResult<String> {
        val cleanWord = word.trim()
        val cleanMeaning = meaning.trim()
        val cleanRequest = userRequest.trim()
        if (cleanWord.isEmpty() || cleanRequest.isEmpty()) {
            return AiResult.Failure(
                AiError(
                    kind = AiErrorKind.INVALID_RESPONSE,
                    message = "Chưa đủ thông tin từ vựng để hỏi AI. Hãy thử lại.",
                    retryable = false,
                ),
            )
        }
        val turns = buildBoundedTurns(history, cleanRequest)
        return when (
            val result = executeTextRequest(
                systemInstruction = AiPrompts.studyWordSystemInstruction(cleanWord, cleanMeaning),
                turns = turns,
            )
        ) {
            is AiResult.Success -> AiResult.Success(sanitizePlainAssistantText(result.value))
            is AiResult.Failure -> result
        }
    }

    override suspend fun generateClozeExample(
        word: String,
        meaning: String,
    ): AiResult<ClozeExample> {
        val cleanWord = word.trim()
        val cleanMeaning = meaning.trim()
        if (cleanWord.isEmpty()) {
            return AiResult.Failure(
                AiError(
                    kind = AiErrorKind.INVALID_RESPONSE,
                    message = "Từ vựng đang trống nên chưa thể tạo câu ví dụ.",
                    retryable = false,
                ),
            )
        }

        repeat(MAX_CLOZE_PARSE_ATTEMPTS) { attempt ->
            val prompt = AiPrompts.clozeUserPrompt(
                word = cleanWord,
                meaning = cleanMeaning,
                retryHint = attempt > 0,
            )
            when (
                val rawResult = executeTextRequest(
                    systemInstruction = AiPrompts.CLOZE_SYSTEM_INSTRUCTION,
                    turns = listOf(AiChatTurn(AiChatRole.USER, prompt)),
                )
            ) {
                is AiResult.Failure -> {
                    // Không tự lặp lại khi gặp lỗi mạng, timeout, quota hoặc cấu hình.
                    if (rawResult.error.kind != AiErrorKind.INVALID_RESPONSE) {
                        return rawResult
                    }
                }

                is AiResult.Success -> {
                    val parsed = ClozeExampleParser.parse(
                        raw = rawResult.value,
                        word = cleanWord,
                    )
                    if (parsed != null) {
                        onExampleGenerated()
                        return AiResult.Success(parsed)
                    }
                }
            }
        }

        return AiResult.Failure(
            AiError(
                kind = AiErrorKind.INVALID_RESPONSE,
                message = "AI trả về câu ví dụ chưa đúng định dạng. Bạn có thể thử lại hoặc tiếp tục làm bài.",
                retryable = true,
            ),
        )
    }

    private suspend fun executeTextRequest(
        systemInstruction: String,
        turns: List<AiChatTurn>,
    ): AiResult<String> {
        return try {
            val raw = transport.generateContent(systemInstruction, turns)?.trim().orEmpty()
            if (raw.isBlank()) {
                AiResult.Failure(
                    AiError(
                        kind = AiErrorKind.INVALID_RESPONSE,
                        message = "AI chưa tạo được câu trả lời. Hãy thử lại.",
                        retryable = true,
                    ),
                )
            } else {
                AiResult.Success(raw)
            }
        } catch (timeout: TimeoutCancellationException) {
            AiResult.Failure(mapExceptionToError(timeout))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            AiResult.Failure(mapExceptionToError(error))
        }
    }

    companion object {
        const val MAX_HISTORY_TURNS = 12
        const val MAX_HISTORY_CHARS = 6_000
        const val MAX_SINGLE_TURN_CHARS = 1_500
        private const val MAX_CLOZE_PARSE_ATTEMPTS = 2

        /**
         * Xây danh sách lượt hội thoại hợp lệ gửi tới mô hình:
         * - Bỏ lượt trống, cắt độ dài mỗi lượt quá dài.
         * - Giới hạn tối đa [MAX_HISTORY_TURNS] lượt và [MAX_HISTORY_CHARS] ký tự lịch sử gần nhất.
         * - Bảo đảm ngữ cảnh không bắt đầu bằng một lượt `model` mồ côi khi bị cắt bớt.
         */
        internal fun buildBoundedTurns(
            history: List<AiChatTurn>,
            currentUserMessage: String,
        ): List<AiChatTurn> {
            val cleanedHistory = history.mapNotNull { turn ->
                val text = turn.text.trim()
                if (text.isEmpty()) {
                    null
                } else {
                    turn.copy(text = text.take(MAX_SINGLE_TURN_CHARS))
                }
            }

            val selectedReversed = ArrayList<AiChatTurn>()
            var totalChars = 0
            for (i in cleanedHistory.indices.reversed()) {
                if (selectedReversed.size >= MAX_HISTORY_TURNS) break
                val candidate = cleanedHistory[i]
                if (totalChars + candidate.text.length > MAX_HISTORY_CHARS && selectedReversed.isNotEmpty()) {
                    break
                }
                selectedReversed.add(candidate)
                totalChars += candidate.text.length
            }

            val bounded = selectedReversed.asReversed().toMutableList()
            while (bounded.isNotEmpty() && bounded.first().role != AiChatRole.USER) {
                bounded.removeAt(0)
            }

            bounded.add(AiChatTurn(AiChatRole.USER, currentUserMessage.trim().take(MAX_SINGLE_TURN_CHARS)))
            return bounded
        }

        internal fun sanitizePlainAssistantText(raw: String): String =
            raw.replace("**", "")
                .replace("###", "")
                .replace("```", "")
                .trim()

        internal fun mapExceptionToError(error: Throwable): AiError = when (error) {
            is QuotaExceededException -> AiError(
                kind = AiErrorKind.QUOTA_EXCEEDED,
                message = "Đã vượt giới hạn sử dụng WordNest AI. Hãy thử lại sau.",
                retryable = true,
            )

            is RequestTimeoutException,
            is SocketTimeoutException,
            is TimeoutCancellationException,
            -> AiError(
                kind = AiErrorKind.TIMEOUT,
                message = "WordNest AI phản hồi quá lâu. Hãy thử lại.",
                retryable = true,
            )

            is APINotConfiguredException -> AiError(
                kind = AiErrorKind.CONFIG_OR_PERMISSION,
                message = "WordNest chưa được cấu hình Firebase AI. Hãy liên hệ nhóm phát triển để kiểm tra.",
                retryable = false,
            )

            is InvalidAPIKeyException -> AiError(
                kind = AiErrorKind.CONFIG_OR_PERMISSION,
                message = "Cấu hình Firebase AI của WordNest chưa hợp lệ. Hãy thử lại sau hoặc liên hệ nhóm phát triển.",
                retryable = false,
            )

            is PermissionMissingException -> AiError(
                kind = AiErrorKind.CONFIG_OR_PERMISSION,
                message = "Thiết bị hoặc bản cài đặt này chưa được phép dùng WordNest AI. Hãy cập nhật bản cài đặt mới nhất.",
                retryable = false,
            )

            is ServiceDisabledException,
            is UnsupportedUserLocationException,
            is InvalidLocationException,
            -> AiError(
                kind = AiErrorKind.SERVICE_UNAVAILABLE,
                message = "Dịch vụ WordNest AI hiện chưa khả dụng. Hãy thử lại sau.",
                retryable = false,
            )

            is ServerException,
            is ServiceConnectionHandshakeFailedException,
            -> AiError(
                kind = AiErrorKind.SERVICE_UNAVAILABLE,
                message = "Máy chủ WordNest AI đang gặp sự cố. Hãy thử lại sau.",
                retryable = true,
            )

            is ContentBlockedException,
            is PromptBlockedException,
            is ResponseStoppedException,
            is SerializationException,
            -> AiError(
                kind = AiErrorKind.INVALID_RESPONSE,
                message = "AI chưa thể tạo phản hồi phù hợp cho yêu cầu này. Hãy thử diễn đạt lại.",
                retryable = true,
            )

            is IOException -> AiError(
                kind = AiErrorKind.OFFLINE,
                message = "Không thể kết nối mạng. Hãy kiểm tra Internet rồi thử lại.",
                retryable = true,
            )

            else -> AiError(
                kind = AiErrorKind.OFFLINE,
                message = "Không thể kết nối WordNest AI. Hãy kiểm tra Internet rồi thử lại.",
                retryable = true,
            )
        }
    }
}
