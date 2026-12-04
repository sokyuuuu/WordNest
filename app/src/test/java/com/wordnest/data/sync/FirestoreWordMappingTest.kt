package com.wordnest.data.sync

import com.google.firebase.Timestamp
import com.wordnest.data.local.entity.StudyHistory
import com.wordnest.data.local.entity.Word
import com.wordnest.util.WordStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/**
 * Kiểm thử T037 (FR-013, FR-016, SC-004):
 * - Payload thiếu EF, EF sai kiểu / NaN / Infinity / ngoài [1.3, 2.5].
 * - ISO string vs Firestore Timestamp ở lastReviewedAt/updatedAt/createAt.
 * - nextReviewAt sai định dạng -> null để xếp cần ôn; counter âm -> 0.
 * - ID mismatch hoặc thiếu deckId bị từ chối; chẩn đoán không chứa nội dung từ cá nhân.
 */
class FirestoreWordMappingTest {

    @Test
    fun legacyPayloadMissingEaseFactor_defaultsTo25AndPreservesProgress() {
        val diagnostics = mutableListOf<String>()
        val data = mapOf<String, Any?>(
            "wordId" to "w-legacy",
            "deckId" to "d-1",
            "term" to "nest",
            "meaning" to "tổ chim",
            "status" to "CHICK",
            "correctStreak" to 3L,
            "wrongCount" to 1L,
            "intervalDays" to 6L,
            "nextReviewAt" to "2026-05-16",
            "lastReviewedAt" to "2026-05-10T10:00:00Z",
            "createAt" to "2026-05-01T08:00:00Z",
            "updatedAt" to "2026-05-10T10:00:00Z",
            "deleted" to false,
        )

        val decoded = FirestoreSrsMapper.decodeWord("w-legacy", data, diagnostics::add)
        assertNotNull(decoded)
        assertEquals("w-legacy", decoded!!.wordId)
        assertEquals("d-1", decoded.deckId)
        assertEquals(WordStatus.CHICK.storage, decoded.status)
        assertEquals(3, decoded.correctStreak)
        assertEquals(1, decoded.wrongCount)
        assertEquals(6, decoded.intervalDays)
        assertEquals("2026-05-16", decoded.nextReviewAt)
        assertEquals("2026-05-10T10:00:00Z", decoded.lastReviewedAt)
        assertEquals(2.5, decoded.easeFactor, 0.0001)
        assertTrue(diagnostics.isEmpty())
    }

    @Test
    fun easeFactorBoundsAndInvalidTypes_clampOrFallbackTo25WithoutLoggingPersonalContent() {
        val base = mapOf<String, Any?>(
            "wordId" to "w-ef",
            "deckId" to "d-1",
            "term" to "secret-personal-term",
            "meaning" to "secret-personal-meaning",
            "updatedAt" to "2026-05-10T10:00:00Z",
        )

        val diagnostics = mutableListOf<String>()
        assertEquals(1.3, FirestoreSrsMapper.decodeWord("w-ef", base + ("easeFactor" to 0.5), diagnostics::add)!!.easeFactor, 0.0001)
        assertEquals(2.5, FirestoreSrsMapper.decodeWord("w-ef", base + ("easeFactor" to 4.2), diagnostics::add)!!.easeFactor, 0.0001)
        assertEquals(2.0, FirestoreSrsMapper.decodeWord("w-ef", base + ("easeFactor" to 2L), diagnostics::add)!!.easeFactor, 0.0001)
        assertEquals(2.5, FirestoreSrsMapper.decodeWord("w-ef", base + ("easeFactor" to Double.NaN), diagnostics::add)!!.easeFactor, 0.0001)
        assertEquals(2.5, FirestoreSrsMapper.decodeWord("w-ef", base + ("easeFactor" to Double.POSITIVE_INFINITY), diagnostics::add)!!.easeFactor, 0.0001)
        assertEquals(2.5, FirestoreSrsMapper.decodeWord("w-ef", base + ("easeFactor" to "invalid-ef"), diagnostics::add)!!.easeFactor, 0.0001)

        assertTrue(diagnostics.isNotEmpty())
        assertTrue(
            "Diagnostics must never contain personal vocabulary terms or meanings",
            diagnostics.none { it.contains("secret-personal-term") || it.contains("secret-personal-meaning") },
        )
    }

    @Test
    fun timestampFieldsAndMalformedDatesAndNegativeCounters_areNormalizedSafely() {
        val ts = Timestamp(Instant.parse("2026-05-10T12:34:56Z").epochSecond, 0)
        val diagnostics = mutableListOf<String>()
        val data = mapOf<String, Any?>(
            "wordId" to "w-ts",
            "deckId" to "d-1",
            "term" to "eagle",
            "meaning" to "đại bàng",
            "correctStreak" to -4,
            "wrongCount" to -1L,
            "intervalDays" to -10,
            "nextReviewAt" to "2026-02-30", // ngày không hợp lệ -> null để cần ôn
            "lastReviewedAt" to ts,
            "createAt" to ts,
            "updatedAt" to ts,
        )

        val decoded = FirestoreSrsMapper.decodeWord("w-ts", data, diagnostics::add)
        assertNotNull(decoded)
        assertEquals(0, decoded!!.correctStreak)
        assertEquals(0, decoded.wrongCount)
        assertEquals(0, decoded.intervalDays)
        assertNull(decoded.nextReviewAt)
        assertEquals("2026-05-10T12:34:56Z", decoded.lastReviewedAt)
        assertEquals("2026-05-10T12:34:56Z", decoded.createAt)
        assertEquals("2026-05-10T12:34:56Z", decoded.updatedAt)
        assertTrue(diagnostics.any { it.contains("nextReviewAt_malformed") })

        // Timestamp hỏng ở lastReviewedAt -> null, không tự bịa ngày tương lai
        val badReviewTs = FirestoreSrsMapper.decodeWord(
            "w-ts",
            data + ("lastReviewedAt" to "not-an-instant"),
        )!!
        assertNull(badReviewTs.lastReviewedAt)
    }

    @Test
    fun idMismatchAndMissingDeckId_areRejectedForWordAndHistory() {
        val mismatchedWord = FirestoreSrsMapper.decodeWord(
            docId = "doc-real-id",
            data = mapOf("wordId" to "doc-other-id", "deckId" to "d-1", "term" to "a", "meaning" to "b"),
        )
        assertNull(mismatchedWord)

        val missingDeck = FirestoreSrsMapper.decodeWord(
            docId = "w-no-deck",
            data = mapOf("wordId" to "w-no-deck", "term" to "a", "meaning" to "b"),
        )
        assertNull(missingDeck)

        val mismatchedHistory = FirestoreSrsMapper.decodeStudyHistory(
            docId = "h-real",
            data = mapOf(
                "entryId" to "h-other",
                "wordId" to "w-1",
                "result" to "correct",
                "mode" to "flashcard",
                "createdAt" to "2026-05-10T10:00:00Z",
            ),
        )
        assertNull(mismatchedHistory)
    }

    @Test
    fun encodeAndDecodeRoundtrip_preservesAllSrsFieldsAndHistoryEntries() {
        val original = Word(
            wordId = "w-rt",
            deckId = "d-1",
            term = "horizon",
            meaning = "chân trời",
            phonetic = "/həˈraɪ.zən/",
            example = "Look at the horizon.",
            note = "Ghi chú",
            status = WordStatus.BIRD.storage,
            correctStreak = 4,
            wrongCount = 1,
            intervalDays = 38,
            nextReviewAt = "2026-06-17",
            lastReviewedAt = "2026-05-10T10:00:00Z",
            createAt = "2026-04-01T08:00:00Z",
            updatedAt = "2026-05-10T10:00:00.001Z",
            deleted = false,
            easeFactor = 1.96,
        )

        val encoded = FirestoreSrsMapper.encodeWord(original)
        assertEquals(1.96, encoded["easeFactor"] as Double, 0.0001)
        assertFalse(encoded.containsKey("userId"))

        val decoded = FirestoreSrsMapper.decodeWord("w-rt", encoded)
        assertEquals(original, decoded)

        val history = StudyHistory(
            entryId = "entry-det-1",
            wordId = "w-rt",
            result = "correct",
            mode = "type_in",
            createdAt = "2026-05-10T10:00:00Z",
        )
        val decodedHistory = FirestoreSrsMapper.decodeStudyHistory(
            docId = "entry-det-1",
            data = FirestoreSrsMapper.encodeStudyHistory(history),
        )
        assertEquals(history, decodedHistory)
    }
}
