package com.wordnest.data.remote

import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.APINotConfiguredException
import com.google.firebase.ai.type.GenerativeBackend
import com.google.firebase.ai.type.InvalidAPIKeyException
import com.google.firebase.ai.type.PermissionMissingException
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ServiceDisabledException
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.wordnest.data.analytics.AnalyticsLogger
import kotlinx.coroutines.CancellationException

class GeminiRepository {
    private val model by lazy {
        Firebase.ai(backend = GenerativeBackend.googleAI()).generativeModel(
            modelName = "gemini-3.5-flash-lite",
            systemInstruction = content {
                text(
                    """
                    Bạn là WordNest AI, trợ lý học tiếng Anh.
                    Giải thích từ vựng và ngữ pháp, dịch nghĩa, sửa lỗi và tạo bài luyện tập.
                    Trả lời ngắn gọn, thân thiện bằng tiếng Việt hoặc tiếng Anh theo yêu cầu.
                    Khi giải thích một từ, nêu nghĩa, loại từ và một câu ví dụ.
                    """.trimIndent(),
                )
            },
            generationConfig = generationConfig {
                maxOutputTokens = 2048
            },
        )
    }

    suspend fun sendMessage(message: String): String = requestMessage(message)

    private suspend fun generateText(message: String): String =
        model.generateContent(message).text.orEmpty()

    private suspend fun requestMessage(message: String, isExampleRequest: Boolean = false): String {
        return try {
            val answer = generateText(message)
            if (isExampleRequest && answer.isNotBlank()) AnalyticsLogger.aiExampleGenerated()
            answer.ifBlank { "AI chưa tạo được câu trả lời. Bạn thử lại nhé!" }
        } catch (error: CancellationException) {
            throw error
        } catch (_: QuotaExceededException) {
            "Đã vượt giới hạn sử dụng Gemini. Vui lòng thử lại sau."
        } catch (_: RequestTimeoutException) {
            "Gemini phản hồi quá lâu. Vui lòng thử lại."
        } catch (_: APINotConfiguredException) {
            "WordNest chưa được cấu hình Firebase AI."
        } catch (_: ServiceDisabledException) {
            "Dịch vụ Gemini của WordNest chưa được bật."
        } catch (_: PermissionMissingException) {
            "Thiết bị hoặc bản cài đặt này chưa được phép dùng WordNest AI."
        } catch (_: InvalidAPIKeyException) {
            "Cấu hình Firebase AI của WordNest chưa hợp lệ."
        } catch (_: ServerException) {
            "Máy chủ Gemini đang gặp sự cố. Vui lòng thử lại sau."
        } catch (_: Exception) {
            "Không thể kết nối Gemini. Vui lòng kiểm tra Internet và thử lại."
        }
    }

    suspend fun generateExample(word: String): String {
        return requestMessage(
            "Hãy tạo 3 câu ví dụ tiếng Anh với từ '$word', " +
                    "kèm bản dịch tiếng Việt.",
            isExampleRequest = true,
        )
    }

    suspend fun generateCloze(word: String): String {
        return requestMessage(
            "Hãy tạo 3 bài tập điền từ với từ '$word'. " +
                    "Thay từ cần điền bằng ___ và đặt đáp án ở cuối.",
            isExampleRequest = true,
        )
    }

    suspend fun generateClozeExample(
        word: String,
        meaning: String
    ): ClozeExample? {

        if (word.isBlank()) {
            return null
        }

        val prompt = """
            Tạo một bài tập điền từ tiếng Anh.

            Từ cần điền: $word
            Nghĩa tiếng Việt: $meaning

            Yêu cầu:
            - Chỉ tạo một câu tiếng Anh đơn giản.
            - Thay từ cần điền bằng đúng một chỗ trống ___.
            - Khi điền từ gốc vào, câu phải đúng ngữ pháp.
            - Không tiết lộ đáp án trong câu tiếng Anh.
            - Cung cấp bản dịch tiếng Việt đầy đủ.
            - Chỉ trả về JSON hợp lệ.
            - Không chào hỏi, không giải thích.
            - Không sử dụng Markdown.

            Định dạng JSON:
            {
                "example": "Câu tiếng Anh có ___",
                "translation": "Bản dịch tiếng Việt"
            }
        """.trimIndent()

        repeat(2) { attempt ->

            val request = if (attempt == 0) {
                prompt
            } else {
                "$prompt\nHãy kiểm tra kỹ định dạng JSON."
            }

            val response = try {
                generateText(request)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                return null
            }

            val result = ClozeExampleParser.parse(
                raw = response,
                word = word
            )

            if (result != null) {
                AnalyticsLogger.aiExampleGenerated()
                return result
            }

        }

        return null
    }

}
