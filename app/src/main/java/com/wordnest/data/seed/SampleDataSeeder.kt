package com.wordnest.data.seed

import androidx.room.withTransaction
import com.wordnest.data.local.AppDatabase
import com.wordnest.data.local.entity.Deck
import com.wordnest.data.local.entity.Setting
import com.wordnest.data.local.entity.User
import com.wordnest.data.local.entity.Word
import com.wordnest.util.Constants
import com.wordnest.util.DateTimeUtil
import com.wordnest.util.WordStatus
import java.time.Instant
import java.util.UUID

/**
 * Nạp dữ liệu mẫu lần đầu mở app (idempotent khi bảng Deck chưa có bản ghi nào).
 * Tái dùng nội dung thuần từ [BundledOfficialDeckCatalog] nhưng giữ nguyên mapper demo v1.0:
 *   1. "Từ vựng cơ bản"     – đúng 8 từ stub v1.0 (`w1..w8`: 3 egg, 3 chick, 2 bird)
 *   2. "Du lịch"            – 10 từ
 *   3. "IELTS"              – 10 từ
 *   4. "Công nghệ thông tin" – 8 từ
 *   5. "Các loài chim"      – 8 từ (chủ đề WordNest)
 */
class SampleDataSeeder(private val db: AppDatabase) {

    companion object {
        const val DEMO_USER_ID = Constants.DEFAULT_USER_ID
        const val DEMO_USER_EMAIL = "demo@wordnest.app"
        const val BASIC_DECK_ID = "deck-basic"
    }

    /** Idempotent: nếu bảng Deck đã từng có ít nhất 1 Tổ (kể cả đã xóa mềm) thì bỏ qua, trả về false. */
    suspend fun seedIfEmpty(): Boolean {
        val deckDao = db.deckDao()
        if (deckDao.countAllIncludingDeleted() > 0) return false

        val baseInstant = Instant.now()
        val now = baseInstant.toString()
        val today = DateTimeUtil.todayDate()
        val future3 = DateTimeUtil.plusDays(today, 3)
        val future7 = DateTimeUtil.plusDays(today, 7)

        db.withTransaction {
            // 1. User + Setting mặc định
            if (db.userDao().getById(DEMO_USER_ID) == null) {
                db.userDao().insert(
                    User(
                        userId = DEMO_USER_ID,
                        email = DEMO_USER_EMAIL,
                        passwordHash = "demo",
                        displayName = "WordNest Learner",
                        isActive = true,
                        createAt = now,
                        lastLoginAt = now,
                    ),
                )
                db.settingDao().upsert(
                    Setting(
                        settingId = "setting-demo-0001",
                        userId = DEMO_USER_ID,
                        reminderEnable = true,
                        reminderTime = "20:00",
                        darkMode = false,
                        ttsEnable = true,
                        autoSuggestEnabled = true,
                    ),
                )
            }

            // 2. Các Tổ mẫu với create_at rõ thứ tự (ORDER BY create_at DESC) và không nằm ở tương lai
            val decks = BundledOfficialDeckCatalog.seedDecks.mapIndexed { index, seedDeck ->
                Deck(
                    deckId = seedDeck.seedId,
                    userId = DEMO_USER_ID,
                    nameDeck = seedDeck.name,
                    description = seedDeck.description,
                    createAt = baseInstant.minusSeconds(index.toLong()).toString(),
                    icon = seedDeck.icon,
                    color = seedDeck.color,
                    updatedAt = now,
                )
            }
            deckDao.insertAll(decks)

            // 3. Từ vựng mẫu (8 từ stub v1.0 đứng trước theo create_at ASC, không ghi timestamp ở tương lai)
            val basicWordCreatedAt = baseInstant.minusSeconds(2).toString()
            val extraWordCreatedAt = baseInstant.minusSeconds(1).toString()
            val words = BundledOfficialDeckCatalog.seedDecks.flatMap { seedDeck ->
                val wordCreatedAt = if (seedDeck.seedId == BASIC_DECK_ID) {
                    basicWordCreatedAt
                } else {
                    extraWordCreatedAt
                }
                seedDeck.words.map { seedWord ->
                    val nextReview = when (seedWord.demoReviewOffsetDays) {
                        3 -> future3
                        7 -> future7
                        else -> today
                    }
                    seedWord(
                        deckId = seedDeck.seedId,
                        term = seedWord.term,
                        meaning = seedWord.meaning,
                        phonetic = seedWord.phonetic,
                        example = seedWord.example,
                        status = seedWord.demoStatus,
                        streak = seedWord.demoStreak,
                        interval = seedWord.demoIntervalDays,
                        nextReviewAt = nextReview,
                        now = wordCreatedAt,
                        note = seedWord.note,
                        wordId = seedWord.demoWordId ?: UUID.randomUUID().toString(),
                    )
                }
            }
            db.wordDao().insertAll(words)
        }
        return true
    }

    private fun seedWord(
        deckId: String,
        term: String,
        meaning: String,
        phonetic: String,
        example: String?,
        status: WordStatus,
        streak: Int,
        interval: Int,
        nextReviewAt: String,
        now: String,
        note: String? = null,
        wordId: String = UUID.randomUUID().toString(),
    ) = Word(
        wordId = wordId,
        deckId = deckId,
        term = term,
        meaning = meaning,
        phonetic = phonetic,
        example = example,
        note = note,
        status = status.storage,
        correctStreak = streak,
        wrongCount = if (status == WordStatus.EGG) 0 else 1,
        intervalDays = interval,
        nextReviewAt = nextReviewAt,
        lastReviewedAt = if (status == WordStatus.EGG) null else now,
        createAt = now,
        updatedAt = now,
    )
}
