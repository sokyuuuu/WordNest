package com.wordnest.data.remote

import com.wordnest.util.Constants
import com.wordnest.util.ExampleHole
import org.json.JSONObject

/**
 * Phân tích và kiểm định nghiêm ngặt JSON câu ví dụ điền từ do AI sinh (009 — T018):
 * - Chỉ nhận JSON có hai trường chuỗi hợp lệ (`example`, `translation`) — từ chối số, boolean, mảng, object, null.
 * - Giới hạn độ dài hợp lệ cho cả `example`, `translation` và câu hoàn chỉnh sau khi điền từ (≤ 500 ký tự).
 * - Đúng một chỗ trống `___` (không có `____`, `__` hoặc nhiều chỗ trống), không lộ đáp án trong câu hỏi.
 * - Câu tiếng Anh hoàn chỉnh sau khi thay `___` bằng từ gốc phải vượt qua [ExampleHole.replace] để tái sử dụng từ Room.
 * - Không lưu JSON vào `Word.example`; dùng [toCompletedSentence] để kiểm định lại ngay trước khi lưu.
 */
object ClozeExampleParser {

    const val MIN_EXAMPLE_LENGTH = 5
    const val MIN_TRANSLATION_LENGTH = 2
    const val MAX_EXAMPLE_LENGTH = Constants.MAX_WORD_EXAMPLE_LENGTH
    const val MAX_TRANSLATION_LENGTH = Constants.MAX_WORD_EXAMPLE_LENGTH

    private val UNDERSCORE_RUN_REGEX = Regex("_{2,}")
    private val GLUED_BLANK_REGEX = Regex("[A-Za-z0-9]___+|___+[A-Za-z0-9]")

    fun parse(
        raw: String,
        word: String,
    ): ClozeExample? {
        return runCatching {
            val cleanWord = word.trim()
            if (cleanWord.isEmpty() || raw.isBlank()) {
                return null
            }

            val clean = stripCodeFences(raw)
            if (!clean.startsWith("{") || !clean.endsWith("}")) {
                return null
            }

            val json = JSONObject(clean)
            if (!json.has("example") || !json.has("translation")) {
                return null
            }

            // Kiểm đúng kiểu String; không dùng optString vì org.json tự ép số/boolean/null thành chuỗi.
            val rawExample = json.opt("example") as? String ?: return null
            val rawTranslation = json.opt("translation") as? String ?: return null

            val example = rawExample.trim()
            val translation = rawTranslation.trim()

            if (!isValidClozeText(example, cleanWord)) {
                return null
            }
            if (!isValidTranslationText(translation)) {
                return null
            }

            val cloze = ClozeExample(
                example = example,
                translation = translation,
            )

            // Xác minh câu hoàn chỉnh hợp lệ để bảo đảm tái sử dụng được qua ExampleHole khi lưu Room.
            if (toCompletedSentence(cloze, cleanWord) == null) {
                return null
            }

            cloze
        }.getOrNull()
    }

    /**
     * Dựng câu tiếng Anh hoàn chỉnh để lưu vào `Word.example` bằng cách thay chỗ trống `___` bằng từ gốc,
     * đồng thời xác minh lại toàn bộ điều kiện (độ dài, không còn `___`, không phải JSON, khớp [ExampleHole.replace]).
     */
    fun toCompletedSentence(
        cloze: ClozeExample,
        word: String,
    ): String? {
        val cleanWord = word.trim()
        val cleanExample = cloze.example.trim()
        if (cleanWord.isEmpty() || !isValidClozeText(cleanExample, cleanWord)) {
            return null
        }

        val completed = cleanExample.replaceFirst(ExampleHole.HOLE, cleanWord).trim()
        if (completed.isEmpty() || completed.length > MAX_EXAMPLE_LENGTH) {
            return null
        }
        if (completed.contains(ExampleHole.HOLE) || looksLikeJson(completed)) {
            return null
        }
        // Đảm bảo khi đọc lại từ Room, ExampleHole.replace khôi phục được đề điền từ chứa ___.
        val roundTripped = ExampleHole.replace(completed, cleanWord) ?: return null
        if (UNDERSCORE_RUN_REGEX.findAll(roundTripped).count() != 1) {
            return null
        }
        return completed
    }

    private fun isValidClozeText(example: String, cleanWord: String): Boolean {
        if (example.length !in MIN_EXAMPLE_LENGTH..MAX_EXAMPLE_LENGTH) return false
        if (example.contains('\n') || example.contains('\r') || looksLikeJson(example)) return false

        val underscoreRuns = UNDERSCORE_RUN_REGEX.findAll(example).map { it.value }.toList()
        if (underscoreRuns.size != 1 || underscoreRuns.single() != ExampleHole.HOLE) {
            return false
        }
        if (GLUED_BLANK_REGEX.containsMatchIn(example)) {
            return false
        }
        if (containsExposedAnswer(example, cleanWord)) {
            return false
        }
        return true
    }

    private fun isValidTranslationText(translation: String): Boolean {
        if (translation.length !in MIN_TRANSLATION_LENGTH..MAX_TRANSLATION_LENGTH) return false
        if (translation.contains('\n') || translation.contains('\r') || looksLikeJson(translation)) return false
        if (translation.contains(ExampleHole.HOLE)) return false
        return true
    }

    private fun containsExposedAnswer(example: String, cleanWord: String): Boolean {
        val escaped = Regex.escape(cleanWord)
        val wordBoundaryRegex = Regex("\\b$escaped\\b", RegexOption.IGNORE_CASE)
        if (wordBoundaryRegex.containsMatchIn(example)) return true

        // Bổ sung kiểm ranh giới không phải chữ/số cho từ chứa ký tự đặc biệt (ví dụ check-in, C++).
        val nonWordBoundaryRegex = Regex("(^|[^A-Za-z0-9_])$escaped($|[^A-Za-z0-9_])", RegexOption.IGNORE_CASE)
        return nonWordBoundaryRegex.containsMatchIn(example)
    }

    private fun looksLikeJson(text: String): Boolean {
        val t = text.trim()
        return (t.startsWith("{") && t.endsWith("}")) || (t.startsWith("[") && t.endsWith("]"))
    }

    private fun stripCodeFences(raw: String): String {
        var text = raw.trim()
        if (text.startsWith("```json", ignoreCase = true)) {
            text = text.substring(7).trim()
        } else if (text.startsWith("```")) {
            text = text.substring(3).trim()
        }
        if (text.endsWith("```")) {
            text = text.dropLast(3).trim()
        }
        return text
    }
}
