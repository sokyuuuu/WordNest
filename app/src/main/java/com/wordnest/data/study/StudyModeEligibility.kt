package com.wordnest.data.study

import com.wordnest.util.countDistinctNormalizedMeanings
import java.time.LocalDate

/** Trạng thái tổng quan của bộ chọn cách học trong Chi tiết Tổ (contracts/study-eligibility.md). */
enum class StudyEligibilityStatus {
    LOADING,
    ERROR,
    MISSING_OR_FORBIDDEN,
    EMPTY_VOCABULARY,
    EMPTY_DUE,
    INVALID_VOCABULARY,
    READY,
}

/** Lý do có kiểu khiến một cách học chưa thể bắt đầu. */
sealed interface StudyModeUnavailableReason {
    data object Loading : StudyModeUnavailableReason
    data class LoadError(val message: String) : StudyModeUnavailableReason
    data object MissingOrForbidden : StudyModeUnavailableReason
    data object EmptyVocabulary : StudyModeUnavailableReason
    data object EmptyDue : StudyModeUnavailableReason
    data class InvalidVocabulary(val invalidCount: Int) : StudyModeUnavailableReason
    data class NotEnoughDistinctMeanings(
        val distinctMeaningCount: Int,
        val requiredCount: Int = StudyModeEligibility.REQUIRED_QUIZ_DISTINCT_MEANINGS,
    ) : StudyModeUnavailableReason
}

/** Khả năng bắt đầu của một cách học cụ thể trong phạm vi đang chọn. */
data class StudyModeAvailability(
    val mode: StudySessionMode,
    val enabled: Boolean,
    val reason: StudyModeUnavailableReason? = null,
    val reasonMessage: String? = null,
    val targetCount: Int = 0,
    val distinctMeaningCount: Int = 0,
)

/** Kết quả đánh giá thuần cho cả ba cách học của một Tổ trong phạm vi [scope]. */
data class DeckStudyEligibility(
    val scope: StudyScope,
    val status: StudyEligibilityStatus,
    val vocabularyCount: Int,
    val dueTargetCount: Int,
    val reviewedDueCount: Int,
    val newCount: Int,
    val distinctMeaningCount: Int,
    val invalidVocabularyCount: Int,
    val modes: Map<StudySessionMode, StudyModeAvailability>,
) {
    fun availabilityFor(mode: StudySessionMode): StudyModeAvailability =
        modes.getValue(mode)

    val flashcard: StudyModeAvailability get() = availabilityFor(StudySessionMode.FLASHCARD)
    val quiz: StudyModeAvailability get() = availabilityFor(StudySessionMode.QUIZ)
    val typeIn: StudyModeAvailability get() = availabilityFor(StudySessionMode.TYPE_IN)
}

/**
 * Hàm thuần đánh giá khả năng bắt đầu cho Flashcard, Trắc nghiệm và Điền từ (T009, FR-002–004, FR-015).
 *
 * Bảo đảm đồng nhất 100% với [com.wordnest.data.repository.StudySessionRepository] 006:
 * - Không đọc DAO hay đồng hồ hệ thống; nhận danh sách từ active đã kiểm quyền và ngày `today`.
 * - Flashcard và Điền từ chỉ yêu cầu `targets >= 1` hợp lệ; Điền từ hoàn toàn độc lập Trắc nghiệm.
 * - Trắc nghiệm yêu cầu `targets >= 1` và toàn bộ ngân hàng đáp án của Tổ có `>= 4` nghĩa phân biệt
 *   sau chuẩn hóa [SrsDuePolicy.normalizeMeaningKey] (giữ dấu tiếng Việt).
 * - Từ thiếu `term`/`meaning` trả [StudyModeUnavailableReason.InvalidVocabulary] kèm số từ cần sửa,
 *   tuyệt đối không lọc ngầm rồi báo [StudyModeUnavailableReason.EmptyDue].
 */
object StudyModeEligibility {
    const val REQUIRED_QUIZ_DISTINCT_MEANINGS = 4

    const val LOADING_REASON = "Đang tải dữ liệu Tổ từ vựng."
    const val MISSING_REASON = "Không tìm thấy Tổ hoặc bạn không có quyền học Tổ này."
    const val EMPTY_VOCABULARY_REASON = "Tổ chưa có từ nào. Hãy thêm từ để bắt đầu học."
    const val EMPTY_DUE_REASON =
        "Đã hoàn thành từ cần học hôm nay. Bạn có thể chọn “Ôn toàn bộ Tổ” để luyện thêm."
    const val QUIZ_MIN_MEANINGS_REASON =
        "Cần ít nhất 4 từ có nghĩa khác nhau để học Trắc nghiệm."

    fun invalidVocabularyMessage(invalidCount: Int): String =
        "Có $invalidCount từ bị thiếu nội dung. Hãy chỉnh sửa từ trong Tổ trước khi bắt đầu học."

    fun loading(scope: StudyScope): DeckStudyEligibility = allDisabled(
        scope = scope,
        status = StudyEligibilityStatus.LOADING,
        reason = StudyModeUnavailableReason.Loading,
        reasonMessage = LOADING_REASON,
    )

    fun error(scope: StudyScope, message: String): DeckStudyEligibility = allDisabled(
        scope = scope,
        status = StudyEligibilityStatus.ERROR,
        reason = StudyModeUnavailableReason.LoadError(message),
        reasonMessage = message,
    )

    fun missingOrForbidden(scope: StudyScope): DeckStudyEligibility = allDisabled(
        scope = scope,
        status = StudyEligibilityStatus.MISSING_OR_FORBIDDEN,
        reason = StudyModeUnavailableReason.MissingOrForbidden,
        reasonMessage = MISSING_REASON,
    )

    /**
     * Đánh giá điều kiện học cho danh sách [activeWords] thuộc đúng Tổ và người dùng đã xác minh.
     */
    fun evaluate(
        activeWords: List<StudyWord>,
        scope: StudyScope,
        today: LocalDate,
    ): DeckStudyEligibility {
        val uniqueWords = activeWords.distinctBy { it.id }
        val vocabularyCount = uniqueWords.size

        if (vocabularyCount == 0) {
            return allDisabled(
                scope = scope,
                status = StudyEligibilityStatus.EMPTY_VOCABULARY,
                reason = StudyModeUnavailableReason.EmptyVocabulary,
                reasonMessage = EMPTY_VOCABULARY_REASON,
            )
        }

        val reviewedDueCount = uniqueWords.count {
            SrsDuePolicy.isReviewDue(it.lastReviewedInstant, it.nextReviewAt, today)
        }
        val newCount = uniqueWords.count { SrsDuePolicy.isNew(it.lastReviewedInstant) }
        val dueTargetCount = reviewedDueCount + newCount
        val distinctMeaningCount = countDistinctNormalizedMeanings(uniqueWords)

        val scopeCandidates = when (scope) {
            StudyScope.DUE -> uniqueWords.filter { SrsDuePolicy.isDueCandidate(it, today) }
            StudyScope.ALL -> uniqueWords
        }
        val scopeTargetCount = scopeCandidates.size
        val invalidScopeWordsCount = scopeCandidates.count { !SrsDuePolicy.isVocabularyContentValid(it) }
        val invalidBankWordsCount = uniqueWords.count { !SrsDuePolicy.isVocabularyContentValid(it) }

        // 1. Nếu ứng viên trong phạm vi chọn có từ lỗi term/meaning -> chặn toàn bộ, không báo EmptyDue.
        if (invalidScopeWordsCount > 0) {
            val reason = StudyModeUnavailableReason.InvalidVocabulary(invalidScopeWordsCount)
            val message = invalidVocabularyMessage(invalidScopeWordsCount)
            return DeckStudyEligibility(
                scope = scope,
                status = StudyEligibilityStatus.INVALID_VOCABULARY,
                vocabularyCount = vocabularyCount,
                dueTargetCount = dueTargetCount,
                reviewedDueCount = reviewedDueCount,
                newCount = newCount,
                distinctMeaningCount = distinctMeaningCount,
                invalidVocabularyCount = invalidScopeWordsCount,
                modes = StudySessionMode.entries.associateWith { mode ->
                    StudyModeAvailability(
                        mode = mode,
                        enabled = false,
                        reason = reason,
                        reasonMessage = message,
                        targetCount = scopeTargetCount,
                        distinctMeaningCount = distinctMeaningCount,
                    )
                },
            )
        }

        // 2. Không còn ứng viên nào trong phạm vi DUE (tất cả đều hẹn tương lai) -> EmptyDue.
        if (scopeTargetCount == 0) {
            return DeckStudyEligibility(
                scope = scope,
                status = StudyEligibilityStatus.EMPTY_DUE,
                vocabularyCount = vocabularyCount,
                dueTargetCount = dueTargetCount,
                reviewedDueCount = reviewedDueCount,
                newCount = newCount,
                distinctMeaningCount = distinctMeaningCount,
                invalidVocabularyCount = invalidBankWordsCount,
                modes = StudySessionMode.entries.associateWith { mode ->
                    StudyModeAvailability(
                        mode = mode,
                        enabled = false,
                        reason = StudyModeUnavailableReason.EmptyDue,
                        reasonMessage = EMPTY_DUE_REASON,
                        targetCount = 0,
                        distinctMeaningCount = distinctMeaningCount,
                    )
                },
            )
        }

        // 3. Có ít nhất 1 target hợp lệ -> Flashcard & Điền từ bật; Trắc nghiệm kiểm thêm ngân hàng toàn Tổ.
        val flashcardAvail = StudyModeAvailability(
            mode = StudySessionMode.FLASHCARD,
            enabled = true,
            targetCount = scopeTargetCount,
            distinctMeaningCount = distinctMeaningCount,
        )
        val typeInAvail = StudyModeAvailability(
            mode = StudySessionMode.TYPE_IN,
            enabled = true,
            targetCount = scopeTargetCount,
            distinctMeaningCount = distinctMeaningCount,
        )
        val quizAvail = when {
            invalidBankWordsCount > 0 -> StudyModeAvailability(
                mode = StudySessionMode.QUIZ,
                enabled = false,
                reason = StudyModeUnavailableReason.InvalidVocabulary(invalidBankWordsCount),
                reasonMessage = invalidVocabularyMessage(invalidBankWordsCount),
                targetCount = scopeTargetCount,
                distinctMeaningCount = distinctMeaningCount,
            )
            distinctMeaningCount < REQUIRED_QUIZ_DISTINCT_MEANINGS -> StudyModeAvailability(
                mode = StudySessionMode.QUIZ,
                enabled = false,
                reason = StudyModeUnavailableReason.NotEnoughDistinctMeanings(
                    distinctMeaningCount = distinctMeaningCount,
                    requiredCount = REQUIRED_QUIZ_DISTINCT_MEANINGS,
                ),
                reasonMessage = QUIZ_MIN_MEANINGS_REASON,
                targetCount = scopeTargetCount,
                distinctMeaningCount = distinctMeaningCount,
            )
            else -> StudyModeAvailability(
                mode = StudySessionMode.QUIZ,
                enabled = true,
                targetCount = scopeTargetCount,
                distinctMeaningCount = distinctMeaningCount,
            )
        }

        return DeckStudyEligibility(
            scope = scope,
            status = StudyEligibilityStatus.READY,
            vocabularyCount = vocabularyCount,
            dueTargetCount = dueTargetCount,
            reviewedDueCount = reviewedDueCount,
            newCount = newCount,
            distinctMeaningCount = distinctMeaningCount,
            invalidVocabularyCount = invalidBankWordsCount,
            modes = mapOf(
                StudySessionMode.FLASHCARD to flashcardAvail,
                StudySessionMode.QUIZ to quizAvail,
                StudySessionMode.TYPE_IN to typeInAvail,
                StudySessionMode.MIXED to flashcardAvail.copy(mode = StudySessionMode.MIXED),
            ),
        )
    }

    private fun allDisabled(
        scope: StudyScope,
        status: StudyEligibilityStatus,
        reason: StudyModeUnavailableReason,
        reasonMessage: String,
    ): DeckStudyEligibility = DeckStudyEligibility(
        scope = scope,
        status = status,
        vocabularyCount = 0,
        dueTargetCount = 0,
        reviewedDueCount = 0,
        newCount = 0,
        distinctMeaningCount = 0,
        invalidVocabularyCount = 0,
        modes = StudySessionMode.entries.associateWith { mode ->
            StudyModeAvailability(
                mode = mode,
                enabled = false,
                reason = reason,
                reasonMessage = reasonMessage,
                targetCount = 0,
                distinctMeaningCount = 0,
            )
        },
    )
}
