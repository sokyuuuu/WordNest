package com.wordnest.util

import com.wordnest.data.study.SrsEngine
import java.time.LocalDate

/**
 * Quy tắc chuyển trạng thái bậc chim theo SRS của từng từ (FR-004, FR-005).
 *
 * Từ gói 006 trở đi:
 * - Không nâng hạng theo chuỗi ngày toàn tài khoản (eggDay) và không tự hạ hạng khi mở màn hình (idle demotion).
 * - Mọi chuyển bậc trong luồng học đều đi qua [SrsEngine.review]:
 *   - Đúng đủ điều kiện: Chim non khi `correctStreak >= 2` và `intervalDays >= 6`;
 *     Chim bay khi `correctStreak >= 4` và `intervalDays >= 21`.
 *   - Sai: giảm tối đa 1 bậc (`BIRD -> CHICK -> EGG -> EGG`).
 */
object StudyProgression {

    const val CHICK_MIN_STREAK = SrsEngine.CHICK_MIN_STREAK
    const val CHICK_MIN_INTERVAL_DAYS = SrsEngine.CHICK_MIN_INTERVAL_DAYS
    const val BIRD_MIN_STREAK = SrsEngine.BIRD_MIN_STREAK
    const val BIRD_MIN_INTERVAL_DAYS = SrsEngine.BIRD_MIN_INTERVAL_DAYS

    /** Tính trạng thái mới cho câu đúng đủ điều kiện theo ngưỡng [SrsEngine]. Không bao giờ hạ bậc. */
    fun statusForEligibleCorrect(
        current: WordStatus,
        newCorrectStreak: Int,
        newIntervalDays: Int,
    ): WordStatus {
        val target = SrsEngine.targetStatusFor(newCorrectStreak, newIntervalDays)
        return if (target.ordinal > current.ordinal) target else current
    }

    /** Giảm tối đa một bậc khi trả lời sai (FR-004). */
    fun demoteOnWrong(current: WordStatus): WordStatus =
        SrsEngine.demoteOneLevel(current)

    /**
     * Chính sách 006 (FR-005): mở màn hình hoặc bỏ học lâu KHÔNG tự sửa trạng thái bậc chim;
     * hàm này giữ nguyên [current] để mọi caller cũ không gây side effect khi đọc.
     */
    @Deprecated(
        message = "006 loại bỏ idle demotion khi đọc; dùng SrsEngine.review khi chấm câu.",
    )
    fun demoteIfIdle(current: WordStatus, lastStudied: LocalDate?, today: LocalDate): WordStatus =
        current
}
