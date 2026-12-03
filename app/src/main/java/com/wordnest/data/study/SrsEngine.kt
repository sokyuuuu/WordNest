package com.wordnest.data.study

import com.wordnest.util.WordStatus
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.max

/** Ngoại lệ có kiểu khi đầu vào tiến độ vi phạm bất biến của [SrsEngine]. */
class InvalidSrsInputException(message: String) : IllegalArgumentException(message)

/** Ảnh chụp tiến độ SRS của một từ dùng làm đầu vào/đầu ra thuần cho [SrsEngine]. */
data class SrsProgress(
    val status: WordStatus = WordStatus.EGG,
    val correctStreak: Int = 0,
    val wrongCount: Int = 0,
    val intervalDays: Int = 0,
    val nextReviewAt: LocalDate? = null,
    val lastReviewedInstant: Instant? = null,
    val easeFactor: Double = SrsEngine.DEFAULT_EASE_FACTOR,
)

/** Kết quả đầu ra của [SrsEngine.review]: tiến độ mới và cờ cho biết lịch có được cập nhật hay chỉ là practice. */
data class SrsReviewOutput(
    val progress: SrsProgress,
    val schedulingApplied: Boolean,
)

/**
 * Thuật toán SRS biến thể SM-2 hai kết quả (q=4 cho Đúng, q=1 cho Sai) — nguồn chuẩn chung cho 006 và 007.
 *
 * Hàm thuần, không gọi Room/Firebase và không tự đọc đồng hồ hệ thống (contracts/srs-engine.md).
 */
class SrsEngine {

    fun review(
        progress: SrsProgress,
        result: AnswerOutcome,
        reviewedAt: Instant,
        today: LocalDate,
        zone: ZoneId,
    ): SrsReviewOutput {
        validateInput(progress)
        // Tham số zone được giữ theo chữ ký hợp đồng cho các đối chiếu ngày/múi giờ nếu mở rộng về sau.
        val effectiveZone = zone
        checkNotNull(effectiveZone)

        val currentEf = clampEaseFactor(progress.easeFactor)

        return when (result) {
            AnswerOutcome.WRONG -> computeWrong(progress, currentEf, reviewedAt, today)
            AnswerOutcome.CORRECT -> computeCorrect(progress, currentEf, reviewedAt, today)
        }
    }

    private fun computeCorrect(
        progress: SrsProgress,
        currentEf: Double,
        reviewedAt: Instant,
        today: LocalDate,
    ): SrsReviewOutput {
        val isNeverReviewed = progress.lastReviewedInstant == null
        val isDueOrNull = progress.nextReviewAt == null || !progress.nextReviewAt.isAfter(today)
        val isEligibleForScheduling = isNeverReviewed || isDueOrNull

        if (!isEligibleForScheduling) {
            // Ôn sớm / ôn tự do / đúng lặp khi lịch đã ở tương lai -> chỉ ghi practice, giữ nguyên lịch & bậc.
            return SrsReviewOutput(
                progress = progress.copy(
                    easeFactor = currentEf,
                    lastReviewedInstant = reviewedAt,
                ),
                schedulingApplied = false,
            )
        }

        // Từ chưa từng học dùng streak và interval hiệu lực = 0 kể cả khi dữ liệu cũ chứa counter khác 0.
        val effectiveStreak = if (isNeverReviewed) 0 else progress.correctStreak
        val effectiveInterval = if (isNeverReviewed) 0 else progress.intervalDays

        val newStreak = effectiveStreak + 1
        val newInterval = when (newStreak) {
            1 -> FIRST_INTERVAL_DAYS
            2 -> SECOND_INTERVAL_DAYS
            else -> {
                val baseInterval = max(MIN_INTERVAL_DAYS, effectiveInterval)
                BigDecimal.valueOf(baseInterval.toLong())
                    .multiply(BigDecimal.valueOf(currentEf))
                    .setScale(0, RoundingMode.HALF_UP)
                    .min(MAX_INTERVAL_DECIMAL)
                    .max(MIN_INTERVAL_DECIMAL)
                    .toInt()
            }
        }
        val newEf = nextEaseFactor(currentEf, QUALITY_CORRECT)
        val targetStatus = targetStatusFor(newStreak, newInterval)
        val newStatus = if (targetStatus.ordinal > progress.status.ordinal) targetStatus else progress.status

        return SrsReviewOutput(
            progress = SrsProgress(
                status = newStatus,
                correctStreak = newStreak,
                wrongCount = progress.wrongCount,
                intervalDays = newInterval,
                nextReviewAt = today.plusDays(newInterval.toLong()),
                lastReviewedInstant = reviewedAt,
                easeFactor = newEf,
            ),
            schedulingApplied = true,
        )
    }

    private fun computeWrong(
        progress: SrsProgress,
        currentEf: Double,
        reviewedAt: Instant,
        today: LocalDate,
    ): SrsReviewOutput {
        val newEf = nextEaseFactor(currentEf, QUALITY_WRONG)
        val demotedStatus = demoteOneLevel(progress.status)
        return SrsReviewOutput(
            progress = SrsProgress(
                status = demotedStatus,
                correctStreak = 0,
                wrongCount = progress.wrongCount + 1,
                intervalDays = FIRST_INTERVAL_DAYS,
                nextReviewAt = today.plusDays(FIRST_INTERVAL_DAYS.toLong()),
                lastReviewedInstant = reviewedAt,
                easeFactor = newEf,
            ),
            schedulingApplied = true,
        )
    }

    private fun validateInput(progress: SrsProgress) {
        if (progress.correctStreak < 0) {
            throw InvalidSrsInputException("correctStreak must be >= 0, got ${progress.correctStreak}")
        }
        if (progress.wrongCount < 0) {
            throw InvalidSrsInputException("wrongCount must be >= 0, got ${progress.wrongCount}")
        }
        if (progress.intervalDays < 0) {
            throw InvalidSrsInputException("intervalDays must be >= 0, got ${progress.intervalDays}")
        }
        if (!progress.easeFactor.isFinite()) {
            throw InvalidSrsInputException("easeFactor must be finite, got ${progress.easeFactor}")
        }
    }

    companion object {
        const val DEFAULT_EASE_FACTOR = 2.5
        const val MIN_EASE_FACTOR = 1.3
        const val MAX_EASE_FACTOR = 2.5

        const val MIN_INTERVAL_DAYS = 1
        const val MAX_INTERVAL_DAYS = 365
        const val FIRST_INTERVAL_DAYS = 1
        const val SECOND_INTERVAL_DAYS = 6

        const val CHICK_MIN_STREAK = 2
        const val CHICK_MIN_INTERVAL_DAYS = 6
        const val BIRD_MIN_STREAK = 4
        const val BIRD_MIN_INTERVAL_DAYS = 21

        const val QUALITY_CORRECT = 4
        const val QUALITY_WRONG = 1

        private val MIN_EF_DECIMAL = BigDecimal("1.3")
        private val MAX_EF_DECIMAL = BigDecimal("2.5")
        private val MIN_INTERVAL_DECIMAL = BigDecimal.valueOf(MIN_INTERVAL_DAYS.toLong())
        private val MAX_INTERVAL_DECIMAL = BigDecimal.valueOf(MAX_INTERVAL_DAYS.toLong())

        fun normalizeEaseFactor(raw: Double?): Double {
            if (raw == null || !raw.isFinite()) return DEFAULT_EASE_FACTOR
            return clampEaseFactor(raw)
        }

        fun clampEaseFactor(value: Double): Double =
            value.coerceIn(MIN_EASE_FACTOR, MAX_EASE_FACTOR)

        /**
         * Biến thể SM-2: `EF' = clamp(EF + 0.1 - (5 - q) * (0.08 + (5 - q) * 0.02), 1.3, 2.5)`.
         * Tính bằng [BigDecimal] để tránh sai số nhị phân (ví dụ `2.5 - 0.54 == 1.96` chính xác).
         */
        fun nextEaseFactor(currentEf: Double, quality: Int): Double {
            val clamped = clampEaseFactor(currentEf)
            val d = BigDecimal.valueOf((5 - quality).toLong())
            val penalty = d.multiply(BigDecimal("0.08").add(d.multiply(BigDecimal("0.02"))))
            val updated = BigDecimal.valueOf(clamped)
                .add(BigDecimal("0.1"))
                .subtract(penalty)
                .min(MAX_EF_DECIMAL)
                .max(MIN_EF_DECIMAL)
            return updated.toDouble()
        }

        fun targetStatusFor(correctStreak: Int, intervalDays: Int): WordStatus = when {
            correctStreak >= BIRD_MIN_STREAK && intervalDays >= BIRD_MIN_INTERVAL_DAYS -> WordStatus.BIRD
            correctStreak >= CHICK_MIN_STREAK && intervalDays >= CHICK_MIN_INTERVAL_DAYS -> WordStatus.CHICK
            else -> WordStatus.EGG
        }

        fun demoteOneLevel(status: WordStatus): WordStatus = when (status) {
            WordStatus.BIRD -> WordStatus.CHICK
            WordStatus.CHICK -> WordStatus.EGG
            WordStatus.EGG -> WordStatus.EGG
        }
    }
}
