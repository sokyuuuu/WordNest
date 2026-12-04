package com.wordnest.data.study

import com.wordnest.data.local.entity.Word
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale

/**
 * Định nghĩa miền chuẩn hóa dùng chung giữa `WordDao`, `DeckDao`, `HomeViewModel`,
 * `StudySessionRepository` và `SrsSessionPlanner` (contracts/study-session.md).
 *
 * Bảng chân trị SQL tương ứng trên các hàng đã lọc `d.user_id = :userId AND d.deleted = 0 AND w.deleted = 0`:
 * `(w.last_reviewed_at IS NULL OR TRIM(w.last_reviewed_at) = '' OR w.next_review_at IS NULL OR TRIM(w.next_review_at) = '' OR w.next_review_at <= :today)`
 */
object SrsDuePolicy {

    private val STRICT_ISO_DATE_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("uuuu-MM-dd", Locale.ROOT)
            .withResolverStyle(ResolverStyle.STRICT)

    private val WHITESPACE_REGEX = Regex("\\s+")

    /** Kiểm tra chuỗi ngày `yyyy-MM-dd` hợp lệ nghiêm ngặt (từ chối ngày không tồn tại như 2026-02-30). */
    fun parseStrictLocalDate(raw: String?): LocalDate? {
        if (raw.isNullOrBlank()) return null
        val trimmed = raw.trim()
        if (trimmed.length != 10) return null
        return runCatching { LocalDate.parse(trimmed, STRICT_ISO_DATE_FORMATTER) }.getOrNull()
    }

    fun isMalformedNextReviewAt(raw: String?): Boolean =
        !raw.isNullOrBlank() && parseStrictLocalDate(raw) == null

    fun formatLocalDate(date: LocalDate): String =
        date.format(DateTimeFormatter.ISO_LOCAL_DATE)

    /** Chuẩn hóa nghĩa dùng cho ngân hàng đáp án Trắc nghiệm (006 & 007): trim, gom khoảng trắng, lowercase ROOT. */
    fun normalizeMeaningKey(meaning: String): String =
        meaning.trim().replace(WHITESPACE_REGEX, " ").lowercase(Locale.ROOT)

    fun isVocabularyContentValid(term: String?, meaning: String?): Boolean =
        !term.isNullOrBlank() && !meaning.isNullOrBlank()

    fun isVocabularyContentValid(word: Word): Boolean =
        isVocabularyContentValid(word.term, word.meaning)

    fun isVocabularyContentValid(word: StudyWord): Boolean =
        isVocabularyContentValid(word.term, word.meaning)

    fun isNew(lastReviewedAtRaw: String?): Boolean =
        lastReviewedAtRaw.isNullOrBlank()

    fun isNew(lastReviewedInstant: Instant?): Boolean =
        lastReviewedInstant == null

    fun isReviewDue(
        lastReviewedInstant: Instant?,
        nextReviewAt: LocalDate?,
        today: LocalDate,
    ): Boolean {
        if (isNew(lastReviewedInstant)) return false
        return nextReviewAt == null || !nextReviewAt.isAfter(today)
    }

    fun isReviewDue(word: Word, today: LocalDate): Boolean {
        if (isNew(word.lastReviewedAt)) return false
        val parsedNext = parseStrictLocalDate(word.nextReviewAt)
        return parsedNext == null || !parsedNext.isAfter(today)
    }

    fun isDueCandidate(
        lastReviewedInstant: Instant?,
        nextReviewAt: LocalDate?,
        today: LocalDate,
    ): Boolean = isNew(lastReviewedInstant) || isReviewDue(lastReviewedInstant, nextReviewAt, today)

    fun isDueCandidate(word: Word, today: LocalDate): Boolean =
        isNew(word.lastReviewedAt) || isReviewDue(word, today)

    fun isDueCandidate(word: StudyWord, today: LocalDate): Boolean =
        isDueCandidate(word.lastReviewedInstant, word.nextReviewAt, today)

    fun parseLastReviewedInstant(raw: String?, zoneId: ZoneId): Instant? {
        if (raw.isNullOrBlank()) return null
        val trimmed = raw.trim()
        return runCatching { Instant.parse(trimmed) }
            .recoverCatching {
                LocalDate.parse(trimmed, STRICT_ISO_DATE_FORMATTER)
                    .atStartOfDay(zoneId)
                    .toInstant()
            }
            .getOrNull()
    }
}
