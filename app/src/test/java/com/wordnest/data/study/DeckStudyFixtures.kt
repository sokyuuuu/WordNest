package com.wordnest.data.study

import com.wordnest.data.local.entity.Deck
import com.wordnest.data.local.entity.User
import com.wordnest.data.local.entity.Word
import com.wordnest.util.WordStatus
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Fixture dùng chung cho gói 007 (T003):
 * - Dữ liệu giả hoàn toàn (không chứa thông tin tài khoản thật).
 * - Hai tài khoản ([USER_A], [USER_B]) với nhiều Tổ để kiểm ranh giới quyền/Tổ:
 *   - [DECK_A_SINGLE]: Tổ có đúng 1 từ (Flashcard/Điền từ bật, Trắc nghiệm tắt).
 *   - [DECK_A_ONE_DUE_FOUR_MEANINGS]: Tổ có 1 từ đến hạn + 3 từ hẹn tương lai với 4 nghĩa phân biệt.
 *   - [DECK_A_DUPLICATE_MEANINGS]: Tổ có 4 từ nhưng nghĩa bị trùng sau chuẩn hóa hoa/thường/khoảng trắng.
 *   - [DECK_A_VIETNAMESE_DIACRITICS]: Tổ kiểm cặp dấu tiếng Việt ("ma" vs "má" không được gộp).
 *   - [DECK_A_45_WORDS]: Tổ 45 từ (25 reviewedDue + 10 new + 10 future) cho SRS 20/5 và ALL 20/20/5.
 *   - [DECK_A_EMPTY]: Tổ rỗng (0 từ).
 *   - [DECK_A_DELETED]: Tổ đã xóa mềm (vẫn có từ con active trong bảng Word).
 *   - [DECK_A_INVALID]: Tổ có từ thiếu term/meaning để kiểm cổng InvalidVocabulary.
 *   - [DECK_A_OTHER]: Tổ khác của [USER_A] chứa nghĩa trùng/khác để kiểm không mượn đáp án nhiễu.
 *   - [DECK_B_SAME_CONTENT]: Tổ của [USER_B] chứa nội dung giống hệt [USER_A] để kiểm cô lập tài khoản.
 */
object DeckStudyFixtures {
    const val USER_A = "user-007-alpha"
    const val USER_B = "user-007-beta"

    const val DECK_A_SINGLE = "deck-007-a-single"
    const val DECK_A_ONE_DUE_FOUR_MEANINGS = "deck-007-a-1due-4meanings"
    const val DECK_A_DUPLICATE_MEANINGS = "deck-007-a-dup-meanings"
    const val DECK_A_VIETNAMESE_DIACRITICS = "deck-007-a-vi-diacritics"
    const val DECK_A_45_WORDS = "deck-007-a-45words"
    const val DECK_A_EMPTY = "deck-007-a-empty"
    const val DECK_A_DELETED = "deck-007-a-deleted"
    const val DECK_A_INVALID = "deck-007-a-invalid"
    const val DECK_A_OTHER = "deck-007-a-other"
    const val DECK_B_SAME_CONTENT = "deck-007-b-same"

    val TODAY: LocalDate = LocalDate.of(2026, 5, 20)
    val ZONE_UTC: ZoneId = ZoneOffset.UTC
    val NOW_INSTANT: Instant = Instant.parse("2026-05-20T09:00:00Z")

    fun users(): List<User> = listOf(
        User(
            userId = USER_A,
            email = "alpha@fixture.invalid",
            displayName = "Alpha Tester",
            createAt = "2026-05-01T00:00:00Z",
        ),
        User(
            userId = USER_B,
            email = "beta@fixture.invalid",
            displayName = "Beta Tester",
            createAt = "2026-05-01T00:00:00Z",
        ),
    )

    fun decks(): List<Deck> = listOf(
        deck(DECK_A_SINGLE, USER_A, "Tổ Một Từ"),
        deck(DECK_A_ONE_DUE_FOUR_MEANINGS, USER_A, "Tổ 1 Hạn / 4 Nghĩa"),
        deck(DECK_A_DUPLICATE_MEANINGS, USER_A, "Tổ Trùng Nghĩa"),
        deck(DECK_A_VIETNAMESE_DIACRITICS, USER_A, "Tổ Dấu Tiếng Việt"),
        deck(DECK_A_45_WORDS, USER_A, "Tổ 45 Từ (SRS & Toàn bộ)"),
        deck(DECK_A_EMPTY, USER_A, "Tổ Rỗng"),
        deck(DECK_A_DELETED, USER_A, "Tổ Đã Xóa", deleted = true),
        deck(DECK_A_INVALID, USER_A, "Tổ Thiếu Nội Dung"),
        deck(DECK_A_OTHER, USER_A, "Tổ Khác Cùng Tài Khoản"),
        deck(DECK_B_SAME_CONTENT, USER_B, "Tổ Cùng Nội Dung Của B"),
    )

    fun deck(
        id: String,
        userId: String,
        name: String,
        deleted: Boolean = false,
    ): Deck = Deck(
        deckId = id,
        userId = userId,
        nameDeck = name,
        createAt = "2026-05-01T08:00:00Z",
        updatedAt = "2026-05-01T08:00:00Z",
        deleted = deleted,
    )

    /** Tổ có đúng 1 từ mới (due). */
    fun singleWordDeckWords(deckId: String = DECK_A_SINGLE): List<Word> = listOf(
        Word(
            wordId = "${deckId}-w1",
            deckId = deckId,
            term = "anchor",
            meaning = "mỏ neo",
            example = "Drop the anchor near the bay.",
            status = WordStatus.EGG.storage,
            nextReviewAt = null,
            lastReviewedAt = null,
            createAt = "2026-05-01T08:00:01Z",
            updatedAt = "2026-05-01T08:00:01Z",
        ),
    )

    /** Tổ có 1 từ đã học đến hạn hôm nay + 3 từ đã hẹn tương lai -> 4 nghĩa phân biệt. */
    fun oneDueFourDistinctMeaningsWords(
        deckId: String = DECK_A_ONE_DUE_FOUR_MEANINGS,
        today: LocalDate = TODAY,
    ): List<Word> = listOf(
        Word(
            wordId = "${deckId}-due1",
            deckId = deckId,
            term = "harbor",
            meaning = "bến cảng",
            status = WordStatus.CHICK.storage,
            correctStreak = 2,
            intervalDays = 6,
            nextReviewAt = today.toString(),
            lastReviewedAt = "2026-05-14T08:00:00Z",
            createAt = "2026-05-01T08:00:01Z",
            updatedAt = "2026-05-14T08:00:00Z",
        ),
        Word(
            wordId = "${deckId}-fut1",
            deckId = deckId,
            term = "lighthouse",
            meaning = "ngọn hải đăng",
            status = WordStatus.BIRD.storage,
            correctStreak = 4,
            intervalDays = 21,
            nextReviewAt = today.plusDays(10).toString(),
            lastReviewedAt = "2026-05-10T08:00:00Z",
            createAt = "2026-05-01T08:00:02Z",
            updatedAt = "2026-05-10T08:00:00Z",
        ),
        Word(
            wordId = "${deckId}-fut2",
            deckId = deckId,
            term = "compass",
            meaning = "la bàn",
            status = WordStatus.BIRD.storage,
            correctStreak = 4,
            intervalDays = 21,
            nextReviewAt = today.plusDays(12).toString(),
            lastReviewedAt = "2026-05-11T08:00:00Z",
            createAt = "2026-05-01T08:00:03Z",
            updatedAt = "2026-05-11T08:00:00Z",
        ),
        Word(
            wordId = "${deckId}-fut3",
            deckId = deckId,
            term = "voyage",
            meaning = "hải trình",
            status = WordStatus.CHICK.storage,
            correctStreak = 2,
            intervalDays = 6,
            nextReviewAt = today.plusDays(4).toString(),
            lastReviewedAt = "2026-05-18T08:00:00Z",
            createAt = "2026-05-01T08:00:04Z",
            updatedAt = "2026-05-18T08:00:00Z",
        ),
    )

    /** 4 từ nhưng chỉ có 2 nghĩa phân biệt sau chuẩn hóa ("quả táo" và "sân bay"). */
    fun duplicateNormalizedMeaningWords(deckId: String = DECK_A_DUPLICATE_MEANINGS): List<Word> = listOf(
        Word("${deckId}-w1", deckId, "apple", "Quả táo", createAt = "2026-05-01T08:00:01Z", updatedAt = "2026-05-01T08:00:01Z"),
        Word("${deckId}-w2", deckId, "green apple", " quả   táo ", createAt = "2026-05-01T08:00:02Z", updatedAt = "2026-05-01T08:00:02Z"),
        Word("${deckId}-w3", deckId, "red apple", "QUẢ TÁO", createAt = "2026-05-01T08:00:03Z", updatedAt = "2026-05-01T08:00:03Z"),
        Word("${deckId}-w4", deckId, "airport", "Sân bay", createAt = "2026-05-01T08:00:04Z", updatedAt = "2026-05-01T08:00:04Z"),
    )

    /** 4 từ với dấu tiếng Việt phân biệt: "ma", "má", "mà", "mả" -> đủ 4 nghĩa phân biệt. */
    fun vietnameseDiacriticWords(deckId: String = DECK_A_VIETNAMESE_DIACRITICS): List<Word> = listOf(
        Word("${deckId}-w1", deckId, "ghost", "ma", createAt = "2026-05-01T08:00:01Z", updatedAt = "2026-05-01T08:00:01Z"),
        Word("${deckId}-w2", deckId, "cheek", "má", createAt = "2026-05-01T08:00:02Z", updatedAt = "2026-05-01T08:00:02Z"),
        Word("${deckId}-w3", deckId, "but", "mà", createAt = "2026-05-01T08:00:03Z", updatedAt = "2026-05-01T08:00:03Z"),
        Word("${deckId}-w4", deckId, "tomb", "mả", createAt = "2026-05-01T08:00:04Z", updatedAt = "2026-05-01T08:00:04Z"),
    )

    /**
     * Tổ 45 từ chuẩn theo spec 007 (US2 AC2 & AC3, SC-004):
     * - 25 từ đã học đến hạn (reviewedDue: index 1..25)
     * - 10 từ mới (new: index 26..35)
     * - 10 từ đã học hẹn tương lai (future: index 36..45)
     * -> Tổng 45 từ hoạt động, 45 nghĩa phân biệt.
     * -> Scope SRS (DUE): phiên 1 lấy 20 reviewedDue + 0 new; phiên 2 lấy 5 reviewedDue + 5 new = 10; phiên 3 lấy 5 new.
     * -> Scope ALL: 45 từ chia các phiên 20 / 20 / 5.
     */
    fun fortyFiveWordsDeck(
        deckId: String = DECK_A_45_WORDS,
        today: LocalDate = TODAY,
    ): List<Word> {
        val result = ArrayList<Word>(45)
        for (i in 1..25) {
            val id = "%s-rev-%02d".format(deckId, i)
            result.add(
                Word(
                    wordId = id,
                    deckId = deckId,
                    term = "reviewedTerm%02d".format(i),
                    meaning = "nghĩa đã học %02d".format(i),
                    status = WordStatus.CHICK.storage,
                    correctStreak = 2,
                    intervalDays = 6,
                    nextReviewAt = today.minusDays((26 - i).toLong()).toString(),
                    lastReviewedAt = "2026-04-20T08:%02d:00Z".format(i),
                    createAt = "2026-04-01T08:%02d:00Z".format(i),
                    updatedAt = "2026-04-20T08:%02d:00Z".format(i),
                ),
            )
        }
        for (i in 1..10) {
            val id = "%s-new-%02d".format(deckId, i)
            result.add(
                Word(
                    wordId = id,
                    deckId = deckId,
                    term = "newTerm%02d".format(i),
                    meaning = "nghĩa từ mới %02d".format(i),
                    status = WordStatus.EGG.storage,
                    correctStreak = 0,
                    intervalDays = 0,
                    nextReviewAt = null,
                    lastReviewedAt = null,
                    createAt = "2026-05-01T09:%02d:00Z".format(i),
                    updatedAt = "2026-05-01T09:%02d:00Z".format(i),
                ),
            )
        }
        for (i in 1..10) {
            val id = "%s-fut-%02d".format(deckId, i)
            result.add(
                Word(
                    wordId = id,
                    deckId = deckId,
                    term = "futureTerm%02d".format(i),
                    meaning = "nghĩa tương lai %02d".format(i),
                    status = WordStatus.BIRD.storage,
                    correctStreak = 4,
                    intervalDays = 21,
                    nextReviewAt = today.plusDays(i.toLong() + 5L).toString(),
                    lastReviewedAt = "2026-05-15T08:%02d:00Z".format(i),
                    createAt = "2026-05-02T10:%02d:00Z".format(i),
                    updatedAt = "2026-05-15T08:%02d:00Z".format(i),
                ),
            )
        }
        return result
    }

    /** Tổ khác cùng tài khoản (để xác minh Quiz không mượn đáp án nhiễu từ Tổ khác). */
    fun otherDeckWords(deckId: String = DECK_A_OTHER): List<Word> = listOf(
        Word("${deckId}-w1", deckId, "anchor", "mỏ neo", createAt = "2026-05-01T08:00:01Z", updatedAt = "2026-05-01T08:00:01Z"),
        Word("${deckId}-w2", deckId, "mountain", "ngọn núi", createAt = "2026-05-01T08:00:02Z", updatedAt = "2026-05-01T08:00:02Z"),
        Word("${deckId}-w3", deckId, "river", "dòng sông", createAt = "2026-05-01T08:00:03Z", updatedAt = "2026-05-01T08:00:03Z"),
        Word("${deckId}-w4", deckId, "forest", "khu rừng", createAt = "2026-05-01T08:00:04Z", updatedAt = "2026-05-01T08:00:04Z"),
        Word("${deckId}-w5", deckId, "desert", "sa mạc", createAt = "2026-05-01T08:00:05Z", updatedAt = "2026-05-01T08:00:05Z"),
    )

    /** Tổ thuộc USER_B chứa từ trùng nội dung với USER_A để kiểm cô lập tài khoản. */
    fun otherUserSameContentWords(deckId: String = DECK_B_SAME_CONTENT): List<Word> = listOf(
        Word("${deckId}-w1", deckId, "anchor", "mỏ neo", createAt = "2026-05-01T08:00:01Z", updatedAt = "2026-05-01T08:00:01Z"),
        Word("${deckId}-w2", deckId, "harbor", "bến cảng", createAt = "2026-05-01T08:00:02Z", updatedAt = "2026-05-01T08:00:02Z"),
        Word("${deckId}-w3", deckId, "lighthouse", "ngọn hải đăng", createAt = "2026-05-01T08:00:03Z", updatedAt = "2026-05-01T08:00:03Z"),
        Word("${deckId}-w4", deckId, "compass", "la bàn", createAt = "2026-05-01T08:00:04Z", updatedAt = "2026-05-01T08:00:04Z"),
    )

    /** Tổ có từ bị thiếu term/meaning (dữ liệu lỗi). */
    fun invalidContentWords(deckId: String = DECK_A_INVALID): List<Word> = listOf(
        Word("${deckId}-ok1", deckId, "valid", "hợp lệ", createAt = "2026-05-01T08:00:01Z", updatedAt = "2026-05-01T08:00:01Z"),
        Word("${deckId}-bad-term", deckId, "   ", "nghĩa có sẵn", createAt = "2026-05-01T08:00:02Z", updatedAt = "2026-05-01T08:00:02Z"),
        Word("${deckId}-bad-meaning", deckId, "cloud", "   ", createAt = "2026-05-01T08:00:03Z", updatedAt = "2026-05-01T08:00:03Z"),
    )

    /** Chuyển danh sách [Word] entity sang [StudyWord] dùng chung cho unit test thuần. */
    fun toStudyWords(words: List<Word>, zoneId: ZoneId = ZONE_UTC): List<StudyWord> =
        words.map { entity ->
            StudyWord(
                id = entity.wordId,
                term = entity.term,
                meaning = entity.meaning,
                phonetic = entity.phonetic,
                status = WordStatus.fromStorage(entity.status),
                example = entity.example,
                correctStreak = entity.correctStreak,
                wrongCount = entity.wrongCount,
                intervalDays = entity.intervalDays,
                nextReviewAt = SrsDuePolicy.parseStrictLocalDate(entity.nextReviewAt),
                lastReviewedInstant = SrsDuePolicy.parseLastReviewedInstant(entity.lastReviewedAt, zoneId),
                easeFactor = entity.easeFactor,
                createAt = entity.createAt,
            )
        }
}
