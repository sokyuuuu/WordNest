package com.wordnest.data.sync

import com.google.firebase.Timestamp
import com.wordnest.data.local.DbMigrations
import com.wordnest.data.local.entity.StudyHistory
import com.wordnest.data.local.entity.Word
import com.wordnest.data.study.SrsDuePolicy
import com.wordnest.data.study.SrsEngine
import com.wordnest.util.WordStatus
import java.time.Instant

/**
 * Bộ giải mã / mã hóa tường minh cho `users/{uid}/words/{wordId}` và `users/{uid}/history/{entryId}`
 * theo hợp đồng `contracts/room-firestore-srs.md` (T038, FR-013, FR-016).
 *
 * Nguyên tắc:
 * - Không dùng `DocumentSnapshot.toObject()` để đoán các trường hợp lỗi.
 * - Từ chối ID/path mismatch hoặc thiếu `deckId`, không nhận chủ sở hữu (`userId`) từ payload.
 * - `easeFactor` thiếu/null → 2.5; số hữu hạn clamp [1.3, 2.5]; sai kiểu/NaN/infinite → 2.5 + chẩn đoán không chứa PII.
 * - `nextReviewAt` sai định dạng → `null` để xếp cần ôn; `lastReviewedAt`/`updatedAt`/`createAt` chấp nhận ISO hoặc Timestamp.
 * - Counter âm chuẩn hóa về 0.
 */
internal object FirestoreSrsMapper {

    private val VALID_HISTORY_RESULTS = setOf("correct", "wrong")
    private val VALID_HISTORY_MODES = setOf("flashcard", "quiz", "type_in")

    fun decodeWord(
        docId: String,
        data: Map<String, Any?>,
        onDiagnostic: ((String) -> Unit)? = null,
    ): Word? {
        if (docId.isBlank()) {
            onDiagnostic?.invoke("word_doc_id_blank")
            return null
        }

        // Kiểm khớp docId với trường wordId nếu payload có cung cấp.
        val payloadWordId = data["wordId"]
        if (payloadWordId != null) {
            if (payloadWordId !is String || payloadWordId.trim() != docId) {
                onDiagnostic?.invoke("word_id_mismatch:$docId")
                return null
            }
        }

        val deckId = (data["deckId"] as? String)?.trim().orEmpty()
        if (deckId.isEmpty()) {
            onDiagnostic?.invoke("word_deck_id_missing:$docId")
            return null
        }

        val term = (data["term"] as? String) ?: ""
        val meaning = (data["meaning"] as? String) ?: ""
        val phonetic = (data["phonetic"] as? String)?.takeIf { it.isNotEmpty() }
        val example = (data["example"] as? String)?.takeIf { it.isNotEmpty() }
        val note = (data["note"] as? String)?.takeIf { it.isNotEmpty() }

        val status = WordStatus.fromStorage(data["status"] as? String).storage
        val correctStreak = decodeNonNegativeInt(data["correctStreak"], "correctStreak", docId, onDiagnostic)
        val wrongCount = decodeNonNegativeInt(data["wrongCount"], "wrongCount", docId, onDiagnostic)
        val intervalDays = decodeNonNegativeInt(data["intervalDays"], "intervalDays", docId, onDiagnostic)
        val easeFactor = decodeEaseFactor(data["easeFactor"], docId, onDiagnostic)
        val nextReviewAt = decodeNextReviewAt(data["nextReviewAt"], docId, onDiagnostic)
        val lastReviewedAt = decodeIsoInstantNullable(data["lastReviewedAt"], "lastReviewedAt", docId, onDiagnostic)
        val createAt = decodeIsoInstantNullable(
            data["createAt"] ?: data["createdAt"],
            "createAt",
            docId,
            onDiagnostic,
        ) ?: ""
        val updatedAt = decodeIsoInstantNullable(
            data["updatedAt"],
            "updatedAt",
            docId,
            onDiagnostic,
        ) ?: createAt.takeIf { it.isNotBlank() } ?: DbMigrations.DEFAULT_MIGRATED_UPDATED_AT
        val deleted = (data["deleted"] as? Boolean) ?: false

        return Word(
            wordId = docId,
            deckId = deckId,
            term = term,
            meaning = meaning,
            phonetic = phonetic,
            example = example,
            note = note,
            status = status,
            correctStreak = correctStreak,
            wrongCount = wrongCount,
            intervalDays = intervalDays,
            nextReviewAt = nextReviewAt,
            lastReviewedAt = lastReviewedAt,
            createAt = createAt,
            updatedAt = updatedAt,
            deleted = deleted,
            easeFactor = easeFactor,
        )
    }

    fun encodeWord(word: Word): Map<String, Any?> = linkedMapOf(
        "wordId" to word.wordId,
        "deckId" to word.deckId,
        "term" to word.term,
        "meaning" to word.meaning,
        "phonetic" to word.phonetic,
        "example" to word.example,
        "note" to word.note,
        "status" to WordStatus.fromStorage(word.status).storage,
        "correctStreak" to word.correctStreak.coerceAtLeast(0),
        "wrongCount" to word.wrongCount.coerceAtLeast(0),
        "intervalDays" to word.intervalDays.coerceAtLeast(0),
        "nextReviewAt" to word.nextReviewAt,
        "lastReviewedAt" to word.lastReviewedAt,
        "easeFactor" to SrsEngine.normalizeEaseFactor(word.easeFactor),
        "createAt" to word.createAt,
        "updatedAt" to word.updatedAt,
        "deleted" to word.deleted,
    )

    fun decodeStudyHistory(
        docId: String,
        data: Map<String, Any?>,
        onDiagnostic: ((String) -> Unit)? = null,
    ): StudyHistory? {
        if (docId.isBlank()) {
            onDiagnostic?.invoke("history_doc_id_blank")
            return null
        }

        val payloadEntryId = data["entryId"]
        if (payloadEntryId != null) {
            if (payloadEntryId !is String || payloadEntryId.trim() != docId) {
                onDiagnostic?.invoke("history_id_mismatch:$docId")
                return null
            }
        }

        val wordId = (data["wordId"] as? String)?.trim().orEmpty()
        if (wordId.isEmpty()) {
            onDiagnostic?.invoke("history_word_id_missing:$docId")
            return null
        }

        val result = (data["result"] as? String)?.trim()?.lowercase().orEmpty()
        if (result !in VALID_HISTORY_RESULTS) {
            onDiagnostic?.invoke("history_result_invalid:$docId")
            return null
        }

        val mode = (data["mode"] as? String)?.trim()?.lowercase().orEmpty()
        if (mode !in VALID_HISTORY_MODES) {
            onDiagnostic?.invoke("history_mode_invalid:$docId")
            return null
        }

        val createdAt = decodeIsoInstantNullable(data["createdAt"], "createdAt", docId, onDiagnostic)
        if (createdAt == null) {
            onDiagnostic?.invoke("history_created_at_invalid:$docId")
            return null
        }

        return StudyHistory(
            entryId = docId,
            wordId = wordId,
            result = result,
            mode = mode,
            createdAt = createdAt,
        )
    }

    fun encodeStudyHistory(entry: StudyHistory): Map<String, Any?> = linkedMapOf(
        "entryId" to entry.entryId,
        "wordId" to entry.wordId,
        "result" to entry.result,
        "mode" to entry.mode,
        "createdAt" to entry.createdAt,
    )

    private fun decodeNonNegativeInt(
        raw: Any?,
        field: String,
        docId: String,
        onDiagnostic: ((String) -> Unit)?,
    ): Int {
        if (raw == null) return 0
        val value = when (raw) {
            is Int -> raw
            is Long -> raw.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
            is Double -> if (raw.isFinite()) raw.toInt() else {
                onDiagnostic?.invoke("word_${field}_non_finite:$docId")
                return 0
            }
            is Float -> if (raw.isFinite()) raw.toInt() else {
                onDiagnostic?.invoke("word_${field}_non_finite:$docId")
                return 0
            }
            is Number -> raw.toInt()
            else -> {
                onDiagnostic?.invoke("word_${field}_invalid_type:$docId")
                return 0
            }
        }
        if (value < 0) {
            onDiagnostic?.invoke("word_${field}_negative:$docId")
            return 0
        }
        return value
    }

    private fun decodeEaseFactor(
        raw: Any?,
        docId: String,
        onDiagnostic: ((String) -> Unit)?,
    ): Double {
        if (raw == null) return SrsEngine.DEFAULT_EASE_FACTOR
        if (raw !is Number) {
            onDiagnostic?.invoke("word_easeFactor_invalid_type:$docId")
            return SrsEngine.DEFAULT_EASE_FACTOR
        }
        val d = raw.toDouble()
        if (!d.isFinite()) {
            onDiagnostic?.invoke("word_easeFactor_non_finite:$docId")
            return SrsEngine.DEFAULT_EASE_FACTOR
        }
        val clamped = SrsEngine.clampEaseFactor(d)
        if (clamped != d) {
            onDiagnostic?.invoke("word_easeFactor_clamped:$docId")
        }
        return clamped
    }

    private fun decodeNextReviewAt(
        raw: Any?,
        docId: String,
        onDiagnostic: ((String) -> Unit)?,
    ): String? {
        if (raw == null) return null
        if (raw !is String) {
            onDiagnostic?.invoke("word_nextReviewAt_invalid_type:$docId")
            return null
        }
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val parsed = SrsDuePolicy.parseStrictLocalDate(trimmed)
        if (parsed == null) {
            onDiagnostic?.invoke("word_nextReviewAt_malformed:$docId")
            return null
        }
        return SrsDuePolicy.formatLocalDate(parsed)
    }

    private fun decodeIsoInstantNullable(
        raw: Any?,
        field: String,
        docId: String,
        onDiagnostic: ((String) -> Unit)?,
    ): String? {
        if (raw == null) return null
        return when (raw) {
            is Timestamp -> Instant.ofEpochSecond(raw.seconds, raw.nanoseconds.toLong()).toString()
            is String -> {
                val trimmed = raw.trim()
                if (trimmed.isEmpty()) return null
                val parsed = runCatching { Instant.parse(trimmed) }.getOrNull()
                if (parsed != null) {
                    parsed.toString()
                } else {
                    onDiagnostic?.invoke("word_${field}_malformed:$docId")
                    null
                }
            }
            else -> {
                onDiagnostic?.invoke("word_${field}_invalid_type:$docId")
                null
            }
        }
    }
}
