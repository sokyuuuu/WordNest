package com.wordnest.data.study

import com.wordnest.util.WordStatus
import java.time.Instant
import java.time.LocalDate

/**
 * Một từ dùng cho luồng học (Flashcard, Trắc nghiệm, Điền từ), Trang chủ và Thống kê.
 * Mang đầy đủ trường tiến độ SRS và thời điểm thực [lastReviewedInstant];
 * [lastReviewedAt] chỉ là ngày suy ra cho hiển thị/thống kê, không dùng làm timestamp nguồn.
 */
data class StudyWord(
    val id: String,
    val term: String,
    val meaning: String,
    val phonetic: String? = null,
    val status: WordStatus = WordStatus.EGG,
    val lastReviewedAt: LocalDate? = null,
    val example: String? = null,
    val deckId: String = "",
    val updatedAt: String = "",
    val correctStreak: Int = 0,
    val wrongCount: Int = 0,
    val intervalDays: Int = 0,
    val nextReviewAt: LocalDate? = null,
    val lastReviewedInstant: Instant? = null,
    val easeFactor: Double = SrsEngine.DEFAULT_EASE_FACTOR,
    val createAt: String = "",
) {
    fun toSrsProgress(): SrsProgress = SrsProgress(
        status = status,
        correctStreak = correctStreak.coerceAtLeast(0),
        wrongCount = wrongCount.coerceAtLeast(0),
        intervalDays = intervalDays.coerceAtLeast(0),
        nextReviewAt = nextReviewAt,
        lastReviewedInstant = lastReviewedInstant,
        easeFactor = SrsEngine.normalizeEaseFactor(easeFactor),
    )
}
