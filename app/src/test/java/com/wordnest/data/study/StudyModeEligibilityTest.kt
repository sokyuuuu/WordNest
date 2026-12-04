package com.wordnest.data.study

import com.wordnest.util.WordStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Kiểm thử hàm thuần [StudyModeEligibility] (T006, FR-002–004, FR-015, contracts/study-eligibility.md):
 * - Loading / Error / MissingOrForbidden / EmptyVocabulary / EmptyDue -> tắt toàn bộ mode kèm lý do.
 * - Tổ 1–3 từ: Flashcard & Điền từ bật; Trắc nghiệm tắt kèm thông báo chuẩn.
 * - 1 từ đến hạn + 3 từ tương lai với 4 nghĩa phân biệt -> cả 3 mode bật ở scope DUE (1 target, bank 4 nghĩa).
 * - 4 từ nhưng trùng nghĩa sau chuẩn hóa hoa/thường/khoảng trắng -> Trắc nghiệm tắt; dấu tiếng Việt không gộp.
 * - Từ có term hoặc meaning rỗng -> trả InvalidVocabulary kèm số từ cần sửa, KHÔNG trả EmptyDue hay lọc ngầm.
 */
class StudyModeEligibilityTest {

    private val today = DeckStudyFixtures.TODAY

    @Test
    fun loadingAndErrorAndMissing_disableAllThreeModesWithReasons() {
        val loading = StudyModeEligibility.loading(StudyScope.DUE)
        assertEquals(StudyEligibilityStatus.LOADING, loading.status)
        StudySessionMode.entries.forEach { mode ->
            assertFalse(loading.availabilityFor(mode).enabled)
            assertEquals(StudyModeUnavailableReason.Loading, loading.availabilityFor(mode).reason)
        }

        val error = StudyModeEligibility.error(StudyScope.DUE, "Lỗi đọc dữ liệu")
        assertEquals(StudyEligibilityStatus.ERROR, error.status)
        StudySessionMode.entries.forEach { mode ->
            assertFalse(error.availabilityFor(mode).enabled)
            assertTrue(error.availabilityFor(mode).reason is StudyModeUnavailableReason.LoadError)
            assertEquals("Lỗi đọc dữ liệu", error.availabilityFor(mode).reasonMessage)
        }

        val missing = StudyModeEligibility.missingOrForbidden(StudyScope.ALL)
        assertEquals(StudyEligibilityStatus.MISSING_OR_FORBIDDEN, missing.status)
        StudySessionMode.entries.forEach { mode ->
            assertFalse(missing.availabilityFor(mode).enabled)
            assertEquals(StudyModeUnavailableReason.MissingOrForbidden, missing.availabilityFor(mode).reason)
        }
    }

    @Test
    fun emptyDeck_disablesAllModesWithEmptyVocabularyReason() {
        val result = StudyModeEligibility.evaluate(
            activeWords = emptyList(),
            scope = StudyScope.DUE,
            today = today,
        )
        assertEquals(StudyEligibilityStatus.EMPTY_VOCABULARY, result.status)
        assertEquals(0, result.vocabularyCount)
        assertEquals(0, result.dueTargetCount)
        StudySessionMode.entries.forEach { mode ->
            val avail = result.availabilityFor(mode)
            assertFalse(avail.enabled)
            assertEquals(StudyModeUnavailableReason.EmptyVocabulary, avail.reason)
            assertNotNull(avail.reasonMessage)
        }
    }

    @Test
    fun singleWordDeck_enablesFlashcardAndTypeIn_disablesQuizWithClearReason() {
        val words = DeckStudyFixtures.toStudyWords(DeckStudyFixtures.singleWordDeckWords())
        for (scope in StudyScope.entries) {
            val result = StudyModeEligibility.evaluate(activeWords = words, scope = scope, today = today)
            assertEquals(StudyEligibilityStatus.READY, result.status)
            assertTrue("Flashcard must be enabled for 1 word ($scope)", result.flashcard.enabled)
            assertNull(result.flashcard.reason)
            assertTrue("Type-in must be enabled for 1 word ($scope)", result.typeIn.enabled)
            assertNull(result.typeIn.reason)
            assertFalse("Quiz must be disabled for 1 word ($scope)", result.quiz.enabled)
            assertEquals(
                StudyModeUnavailableReason.NotEnoughDistinctMeanings(distinctMeaningCount = 1, requiredCount = 4),
                result.quiz.reason,
            )
            assertEquals(StudyModeEligibility.QUIZ_MIN_MEANINGS_REASON, result.quiz.reasonMessage)
        }
    }

    @Test
    fun oneDueTargetWithFourDistinctBankMeanings_enablesAllModesInDueScope() {
        val words = DeckStudyFixtures.toStudyWords(DeckStudyFixtures.oneDueFourDistinctMeaningsWords())
        val result = StudyModeEligibility.evaluate(
            activeWords = words,
            scope = StudyScope.DUE,
            today = today,
        )

        assertEquals(StudyEligibilityStatus.READY, result.status)
        assertEquals(4, result.vocabularyCount)
        assertEquals(1, result.dueTargetCount)
        assertEquals(4, result.distinctMeaningCount)
        assertTrue(result.flashcard.enabled)
        assertEquals(1, result.flashcard.targetCount)
        assertTrue(result.typeIn.enabled)
        assertEquals(1, result.typeIn.targetCount)
        assertTrue(result.quiz.enabled)
        assertEquals(1, result.quiz.targetCount)
        assertEquals(4, result.quiz.distinctMeaningCount)
    }

    @Test
    fun fourWordsWithDuplicateNormalizedMeanings_disablesQuizOnly() {
        val words = DeckStudyFixtures.toStudyWords(DeckStudyFixtures.duplicateNormalizedMeaningWords())
        val result = StudyModeEligibility.evaluate(activeWords = words, scope = StudyScope.DUE, today = today)

        assertEquals(StudyEligibilityStatus.READY, result.status)
        assertEquals(2, result.distinctMeaningCount)
        assertTrue(result.flashcard.enabled)
        assertTrue(result.typeIn.enabled)
        assertFalse(result.quiz.enabled)
        assertEquals(
            StudyModeUnavailableReason.NotEnoughDistinctMeanings(distinctMeaningCount = 2, requiredCount = 4),
            result.quiz.reason,
        )
    }

    @Test
    fun vietnameseDiacritics_maAndMaAreNotCollapsed() {
        val words = DeckStudyFixtures.toStudyWords(DeckStudyFixtures.vietnameseDiacriticWords())
        val result = StudyModeEligibility.evaluate(activeWords = words, scope = StudyScope.DUE, today = today)

        assertEquals(4, result.distinctMeaningCount)
        assertTrue(result.quiz.enabled)
    }

    @Test
    fun allWordsInFuture_dueScopeReturnsEmptyDue_whileAllScopeEnablesStudy() {
        val futureWords = DeckStudyFixtures.toStudyWords(DeckStudyFixtures.oneDueFourDistinctMeaningsWords())
            .map { it.copy(nextReviewAt = today.plusDays(5), lastReviewedInstant = DeckStudyFixtures.NOW_INSTANT) }

        val dueResult = StudyModeEligibility.evaluate(activeWords = futureWords, scope = StudyScope.DUE, today = today)
        assertEquals(StudyEligibilityStatus.EMPTY_DUE, dueResult.status)
        assertEquals(0, dueResult.dueTargetCount)
        assertEquals(4, dueResult.vocabularyCount)
        StudySessionMode.entries.forEach { mode ->
            assertFalse(dueResult.availabilityFor(mode).enabled)
            assertEquals(StudyModeUnavailableReason.EmptyDue, dueResult.availabilityFor(mode).reason)
        }

        val allResult = StudyModeEligibility.evaluate(activeWords = futureWords, scope = StudyScope.ALL, today = today)
        assertEquals(StudyEligibilityStatus.READY, allResult.status)
        assertTrue(allResult.flashcard.enabled)
        assertTrue(allResult.typeIn.enabled)
        assertTrue(allResult.quiz.enabled)
    }

    @Test
    fun invalidTermOrMeaningInScope_returnsInvalidVocabularyWithCount_notEmptyDue() {
        // Trường hợp biên quan trọng (D07, T006): chỉ có 2 từ due nhưng cả 2 đều lỗi nội dung
        // -> KHÔNG được lọc ngầm rồi báo EmptyDue; phải báo InvalidVocabulary với invalidCount = 2 và rawDueCount = 2.
        val onlyInvalidDue = listOf(
            StudyWord("bad1", "   ", "nghĩa 1", status = WordStatus.EGG, nextReviewAt = today, lastReviewedInstant = null),
            StudyWord("bad2", "cloud", "  ", status = WordStatus.EGG, nextReviewAt = today, lastReviewedInstant = null),
        )
        val result = StudyModeEligibility.evaluate(activeWords = onlyInvalidDue, scope = StudyScope.DUE, today = today)

        assertEquals(StudyEligibilityStatus.INVALID_VOCABULARY, result.status)
        assertEquals(2, result.dueTargetCount)
        assertEquals(2, result.invalidVocabularyCount)
        StudySessionMode.entries.forEach { mode ->
            val avail = result.availabilityFor(mode)
            assertFalse(avail.enabled)
            assertEquals(StudyModeUnavailableReason.InvalidVocabulary(2), avail.reason)
            assertTrue(avail.reasonMessage!!.contains("2"))
        }
    }

    @Test
    fun validDueWordWithInvalidFutureBankWord_blocksQuizWithInvalidCount_allowsFlashcardAndTypeIn() {
        // 1 từ due hợp lệ + 3 từ tương lai có 1 từ rỗng nghĩa -> Flashcard/Type-in DUE vẫn hợp lệ; Quiz DUE phải báo lỗi nội dung ngân hàng.
        val words = listOf(
            StudyWord("due-ok", "harbor", "bến cảng", status = WordStatus.EGG, nextReviewAt = today, lastReviewedInstant = null),
            StudyWord("fut-ok1", "lighthouse", "ngọn hải đăng", status = WordStatus.BIRD, nextReviewAt = today.plusDays(5), lastReviewedInstant = DeckStudyFixtures.NOW_INSTANT),
            StudyWord("fut-ok2", "compass", "la bàn", status = WordStatus.BIRD, nextReviewAt = today.plusDays(5), lastReviewedInstant = DeckStudyFixtures.NOW_INSTANT),
            StudyWord("fut-bad", "voyage", "   ", status = WordStatus.BIRD, nextReviewAt = today.plusDays(5), lastReviewedInstant = DeckStudyFixtures.NOW_INSTANT),
        )

        val dueResult = StudyModeEligibility.evaluate(activeWords = words, scope = StudyScope.DUE, today = today)
        assertTrue(dueResult.flashcard.enabled)
        assertTrue(dueResult.typeIn.enabled)
        assertFalse(dueResult.quiz.enabled)
        assertEquals(StudyModeUnavailableReason.InvalidVocabulary(1), dueResult.quiz.reason)
        assertTrue(dueResult.quiz.reasonMessage!!.contains("1"))
    }
}
