package com.wordnest.util

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

/**
 * Kiểm tra quy tắc bậc chim 006 (FR-004, FR-005):
 * - Nâng hạng dựa trên chuỗi đúng và khoảng ôn của chính từ đó (`SrsEngine`), không theo streak toàn app.
 * - Sai giảm tối đa 1 bậc.
 * - Mở màn hình / bỏ học lâu không tự hạ hạng (không idle demotion).
 */
class StudyProgressionTest {

    private val today = LocalDate.of(2026, 11, 7)

    @Test
    fun statusForEligibleCorrect_requiresBothStreakAndIntervalThresholds() {
        assertEquals(
            WordStatus.EGG,
            StudyProgression.statusForEligibleCorrect(WordStatus.EGG, newCorrectStreak = 1, newIntervalDays = 1),
        )
        assertEquals(
            WordStatus.EGG,
            StudyProgression.statusForEligibleCorrect(WordStatus.EGG, newCorrectStreak = 2, newIntervalDays = 5),
        )
        assertEquals(
            WordStatus.CHICK,
            StudyProgression.statusForEligibleCorrect(WordStatus.EGG, newCorrectStreak = 2, newIntervalDays = 6),
        )
        assertEquals(
            WordStatus.CHICK,
            StudyProgression.statusForEligibleCorrect(WordStatus.CHICK, newCorrectStreak = 4, newIntervalDays = 10),
        )
        assertEquals(
            WordStatus.BIRD,
            StudyProgression.statusForEligibleCorrect(WordStatus.CHICK, newCorrectStreak = 4, newIntervalDays = 21),
        )
        // Không bao giờ hạ bậc của từ đang ở mức cao hơn khi trả lời đúng
        assertEquals(
            WordStatus.BIRD,
            StudyProgression.statusForEligibleCorrect(WordStatus.BIRD, newCorrectStreak = 1, newIntervalDays = 1),
        )
    }

    @Test
    fun demoteOnWrong_stepsDownAtMostOneLevel() {
        assertEquals(WordStatus.CHICK, StudyProgression.demoteOnWrong(WordStatus.BIRD))
        assertEquals(WordStatus.EGG, StudyProgression.demoteOnWrong(WordStatus.CHICK))
        assertEquals(WordStatus.EGG, StudyProgression.demoteOnWrong(WordStatus.EGG))
    }

    @Suppress("DEPRECATION")
    @Test
    fun demoteIfIdle_neverMutatesStatusOnReadUnderSrsPolicy() {
        assertEquals(
            WordStatus.BIRD,
            StudyProgression.demoteIfIdle(WordStatus.BIRD, today.minusDays(90), today),
        )
        assertEquals(
            WordStatus.CHICK,
            StudyProgression.demoteIfIdle(WordStatus.CHICK, today.minusDays(30), today),
        )
        assertEquals(
            WordStatus.EGG,
            StudyProgression.demoteIfIdle(WordStatus.EGG, null, today),
        )
    }
}
