package com.wordnest.data.local.dao

import app.cash.turbine.test
import com.wordnest.BaseDbTest
import com.wordnest.data.local.entity.Deck
import com.wordnest.data.local.entity.Word
import com.wordnest.util.WordStatus
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DeckDaoTest : BaseDbTest() {

    private lateinit var deckDao: DeckDao
    private lateinit var wordDao: WordDao

    @Before
    fun initDaos() {
        deckDao = db.deckDao()
        wordDao = db.wordDao()
    }

    private fun newDeck(
        id: String = "deck-1",
        name: String = "IELTS",
        desc: String? = "Academic words",
        createdAt: String = "2026-04-20T10:00:00Z",
        updatedAt: String = createdAt,
        deleted: Boolean = false,
        icon: String = "globe",
        color: String = "yellow"
    ) = Deck(
        deckId = id,
        userId = testUserId,
        nameDeck = name,
        description = desc,
        createAt = createdAt,
        icon = icon,
        color = color,
        updatedAt = updatedAt,
        deleted = deleted
    )

    @Test
    fun insertAndGetById_returnsInsertedDeckWithIconColorAndV3Fields() = runTest {
        val deck = newDeck(icon = "bulb", color = "teal")
        deckDao.insert(deck)

        val loaded = deckDao.getById("deck-1")
        assertNotNull(loaded)
        assertEquals("IELTS", loaded?.nameDeck)
        assertEquals("Academic words", loaded?.description)
        assertEquals("bulb", loaded?.icon)
        assertEquals("teal", loaded?.color)
        assertEquals("2026-04-20T10:00:00Z", loaded?.updatedAt)
        assertFalse(loaded!!.deleted)
    }

    @Test
    fun updateInfo_changesNameDescriptionIconColorAndUpdatedAt() = runTest {
        deckDao.insert(newDeck())
        deckDao.updateInfo(
            deckId = "deck-1",
            name = "IELTS Advanced",
            description = "Updated desc",
            icon = "book",
            color = "pink",
            updatedAt = "2026-04-21T08:00:00Z"
        )

        val loaded = deckDao.getById("deck-1")
        assertEquals("IELTS Advanced", loaded?.nameDeck)
        assertEquals("Updated desc", loaded?.description)
        assertEquals("book", loaded?.icon)
        assertEquals("pink", loaded?.color)
        assertEquals("2026-04-21T08:00:00Z", loaded?.updatedAt)
    }

    @Test
    fun hardDeleteDeck_cascadesDeleteWords() = runTest {
        val deck = newDeck()
        deckDao.insert(deck)
        wordDao.insert(
            Word(
                wordId = "w-1",
                deckId = deck.deckId,
                term = "ubiquitous",
                meaning = "phổ biến",
                status = WordStatus.EGG.storage,
                createAt = "2026-04-20T10:00:00Z"
            )
        )
        assertEquals(1, wordDao.countByDeck(deck.deckId))

        deckDao.delete(deck)

        assertNull(deckDao.getByIdIncludingDeleted(deck.deckId))
        assertNull(wordDao.getByIdIncludingDeleted("w-1"))
        assertEquals(0, wordDao.countByDeck(deck.deckId))
    }

    @Test
    fun softDeleteWithWords_hidesDeckAndChildWordsFromDefaultQueries_butKeepsTombstones() = runTest {
        val deck = newDeck(id = "deck-soft", name = "Du lịch")
        deckDao.insert(deck)
        wordDao.insert(
            Word(
                wordId = "w-soft",
                deckId = deck.deckId,
                term = "luggage",
                meaning = "hành lý",
                status = WordStatus.CHICK.storage,
                nextReviewAt = "2026-04-20",
                createAt = "2026-04-20T10:00:00Z"
            )
        )

        val deletedAt = "2026-04-22T09:30:00Z"
        val affected = deckDao.softDeleteWithWords(deck.deckId, deletedAt)
        assertEquals(1, affected)

        // Mọi truy vấn mặc định đều không trả về bản ghi đã xoá mềm
        assertNull(deckDao.getById(deck.deckId))
        assertEquals(0, deckDao.getDecksByUser(testUserId).size)
        assertEquals(0, deckDao.countByUser(testUserId))
        assertEquals(0, deckDao.count())
        assertFalse(deckDao.existsByName(testUserId, "Du lịch"))
        assertNull(deckDao.getDeckWithStatsById(deck.deckId, "2026-04-20"))
        assertNull(deckDao.getDeckWithWords(deck.deckId))
        assertNull(wordDao.getById("w-soft"))
        assertEquals(0, wordDao.countByDeck(deck.deckId))

        deckDao.observeDecksWithStats(testUserId, "2026-04-20").test {
            assertTrue(awaitItem().isEmpty())
            cancelAndIgnoreRemainingEvents()
        }
        deckDao.observeSearchDecks(testUserId, "Du lịch", "2026-04-20").test {
            assertTrue(awaitItem().isEmpty())
            cancelAndIgnoreRemainingEvents()
        }
        wordDao.observeTotalWordCountByUser(testUserId).test {
            assertEquals(0, awaitItem())
            cancelAndIgnoreRemainingEvents()
        }

        // Bản ghi tombstone vẫn nằm trong SQLite phục vụ đồng bộ FB3
        val rawDeck = deckDao.getByIdIncludingDeleted(deck.deckId)
        assertNotNull(rawDeck)
        assertTrue(rawDeck!!.deleted)
        assertEquals(deletedAt, rawDeck.updatedAt)

        val rawWord = wordDao.getByIdIncludingDeleted("w-soft")
        assertNotNull(rawWord)
        assertTrue(rawWord!!.deleted)
        assertEquals(deletedAt, rawWord.updatedAt)
    }

    @Test
    fun observeDecksWithStats_computesWordCountLearnedCountAndDueCount_andExcludesSoftDeletedWords() = runTest {
        val deck = newDeck()
        val emptyAfterSoftDelete = newDeck(id = "deck-empty", name = "Trống sau xoá từ")
        deckDao.insertAll(listOf(deck, emptyAfterSoftDelete))
        val today = "2026-04-20"
        val future = "2026-04-25"

        wordDao.insertAll(
            listOf(
                Word(
                    wordId = "w1", deckId = deck.deckId, term = "a", meaning = "1",
                    status = WordStatus.EGG.storage, nextReviewAt = today, createAt = today
                ),
                Word(
                    wordId = "w2", deckId = deck.deckId, term = "b", meaning = "2",
                    status = WordStatus.CHICK.storage, nextReviewAt = "2026-04-19", createAt = today
                ),
                Word(
                    wordId = "w3", deckId = deck.deckId, term = "c", meaning = "3",
                    status = WordStatus.BIRD.storage, nextReviewAt = future, lastReviewedAt = "2026-04-20T08:00:00Z", createAt = today
                ),
                Word(
                    wordId = "w4-deleted", deckId = deck.deckId, term = "d", meaning = "4",
                    status = WordStatus.BIRD.storage, nextReviewAt = today, createAt = today,
                    deleted = true
                ),
                Word(
                    wordId = "w5-deleted", deckId = emptyAfterSoftDelete.deckId, term = "e", meaning = "5",
                    status = WordStatus.CHICK.storage, nextReviewAt = today, createAt = today,
                    deleted = true
                )
            )
        )

        deckDao.observeDecksWithStats(testUserId, today).test {
            val list = awaitItem()
            assertEquals(2, list.size)

            val stats = list.first { it.deck.deckId == deck.deckId }
            assertEquals(3, stats.wordCount)
            assertEquals(2, stats.learnedCount) // CHICK + BIRD (bỏ qua w4-deleted)
            assertEquals(2, stats.dueCount)     // today + past (bỏ qua w4-deleted)
            assertEquals(2f / 3f, stats.progressPercent, 0.001f)

            // Tổ chỉ còn từ đã xoá mềm vẫn phải hiển thị với wordCount = 0
            val emptyStats = list.first { it.deck.deckId == emptyAfterSoftDelete.deckId }
            assertEquals(0, emptyStats.wordCount)
            assertEquals(0, emptyStats.learnedCount)
            assertEquals(0, emptyStats.dueCount)
            assertEquals(0f, emptyStats.progressPercent, 0.001f)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun getDeckWithWords_excludesSoftDeletedWords() = runTest {
        val deck = newDeck()
        deckDao.insert(deck)
        wordDao.insertAll(
            listOf(
                Word(wordId = "w1", deckId = deck.deckId, term = "active", meaning = "hoạt động", createAt = "2026-04-20T10:00:00Z"),
                Word(wordId = "w2", deckId = deck.deckId, term = "removed", meaning = "đã xoá", createAt = "2026-04-20T10:00:00Z", deleted = true)
            )
        )

        val result = deckDao.getDeckWithWords(deck.deckId)
        assertNotNull(result)
        assertEquals(1, result!!.words.size)
        assertEquals("active", result.words.first().term)
    }

    @Test
    fun existsByName_isCaseAndWhitespaceInsensitive_andRespectsExcludeId() = runTest {
        deckDao.insert(newDeck(id = "deck-1", name = "Du lịch"))

        assertTrue(deckDao.existsByName(testUserId, "  du LỊCH "))
        assertFalse(deckDao.existsByName(testUserId, "du lịch", excludeId = "deck-1"))
        assertFalse(deckDao.existsByName(testUserId, "Công nghệ"))
    }

    @Test
    fun observeSearchDecks_matchesNameOrDescription() = runTest {
        deckDao.insertAll(
            listOf(
                newDeck(id = "d1", name = "Du lịch", desc = "Sân bay & khách sạn"),
                newDeck(id = "d2", name = "IELTS", desc = "Academic reading"),
                newDeck(id = "d3", name = "CNTT", desc = "Phần mềm")
            )
        )

        deckDao.observeSearchDecks(testUserId, "khách sạn", "2026-04-20").test {
            val result = awaitItem()
            assertEquals(1, result.size)
            assertEquals("d1", result.first().deck.deckId)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun migrateUserIdFromTo_changesUserIdCorrectly() = runTest {
        val oldUserId = "user_default"
        val newUserId = "google_user_123"
        
        // Cần tạo user trước để thỏa mãn khóa ngoại
        val userDao = db.userDao()
        userDao.insert(com.wordnest.data.local.entity.User(userId = oldUserId, email = "guest@nest.com", createAt = "2026-01-01T00:00:00Z"))
        userDao.insert(com.wordnest.data.local.entity.User(userId = newUserId, email = "google@nest.com", createAt = "2026-01-01T00:00:00Z"))
        
        // 1. Insert decks với user id khác nhau
        deckDao.insert(newDeck(id = "d1").copy(userId = oldUserId))
        deckDao.insert(newDeck(id = "d2").copy(userId = oldUserId))
        
        // 2. Chạy migration
        val affected = deckDao.migrateUserIdFromTo(oldUserId, newUserId)
        assertEquals(2, affected)
        
        // 3. Kiểm tra kết quả
        assertEquals(0, deckDao.getDecksByUser(oldUserId).size)
        val migratedDecks = deckDao.getDecksByUser(newUserId)
        assertEquals(2, migratedDecks.size)
        assertTrue(migratedDecks.all { it.userId == newUserId })
    }

    @Test
    fun insertNewDeck_abortsOnPrimaryKeyConflict_withoutOverwritingOrCascadingExistingWords() = runTest {
        val existing = newDeck(id = "deck-abort", name = "Tổ gốc")
        deckDao.insertNewDeck(existing)
        wordDao.insert(
            Word(
                wordId = "w-keep-1",
                deckId = existing.deckId,
                term = "nest",
                meaning = "tổ chim",
                createAt = "2026-04-20T10:00:00Z",
            ),
        )

        var threwConstraint = false
        try {
            deckDao.insertNewDeck(newDeck(id = "deck-abort", name = "Tổ ghi đè"))
        } catch (_: android.database.sqlite.SQLiteConstraintException) {
            threwConstraint = true
        }

        assertTrue("Expected SQLiteConstraintException on duplicate deck PK", threwConstraint)
        val after = deckDao.getById("deck-abort")
        assertNotNull(after)
        assertEquals("Tổ gốc", after!!.nameDeck)
        assertNotNull("Existing child word must not be cascaded on ABORT", wordDao.getById("w-keep-1"))
    }

    @Test
    fun insertNewDeck_abortsOnMissingUserForeignKey() = runTest {
        var threwConstraint = false
        try {
            deckDao.insertNewDeck(
                Deck(
                    deckId = "deck-orphan-fk",
                    userId = "non-existent-user",
                    nameDeck = "Tổ lỗi FK",
                    createAt = "2026-04-20T10:00:00Z",
                ),
            )
        } catch (_: android.database.sqlite.SQLiteConstraintException) {
            threwConstraint = true
        }

        assertTrue("Expected FK constraint failure for missing User", threwConstraint)
        assertNull(deckDao.getByIdIncludingDeleted("deck-orphan-fk"))
    }

    @Test
    fun srsDueTruthTable_allFourDeckProjectionsMatchWordDaoAndPlannerAcrossUsersAndSoftDelete() = runTest {
        db.userDao().insert(
            com.wordnest.data.local.entity.User(
                userId = com.wordnest.data.study.SrsFixtures.USER_A,
                email = "a-parity@wordnest.local",
                createAt = "2026-05-01T00:00:00Z",
            ),
        )
        db.userDao().insert(
            com.wordnest.data.local.entity.User(
                userId = com.wordnest.data.study.SrsFixtures.USER_B,
                email = "b-parity@wordnest.local",
                createAt = "2026-05-01T00:00:00Z",
            ),
        )
        deckDao.insertAll(com.wordnest.data.study.SrsFixtures.truthTableDecks())
        wordDao.insertAll(com.wordnest.data.study.SrsFixtures.truthTableValidWords())

        val todayStr = com.wordnest.data.study.SrsFixtures.TODAY.toString()
        val userA = com.wordnest.data.study.SrsFixtures.USER_A

        // 1. observeDecksWithStats
        var sumDeckDue = 0
        deckDao.observeDecksWithStats(userA, todayStr).test {
            val decks = awaitItem()
            assertEquals(2, decks.size)
            val a1 = decks.first { it.deck.deckId == com.wordnest.data.study.SrsFixtures.DECK_A1 }
            val a2 = decks.first { it.deck.deckId == com.wordnest.data.study.SrsFixtures.DECK_A2 }
            assertEquals(5, a1.dueCount)
            assertEquals(2, a2.dueCount)
            sumDeckDue = decks.sumOf { it.dueCount }
            cancelAndIgnoreRemainingEvents()
        }

        // 2. observeDeckWithStatsById
        deckDao.observeDeckWithStatsById(com.wordnest.data.study.SrsFixtures.DECK_A1, todayStr).test {
            assertEquals(5, awaitItem()?.dueCount)
            cancelAndIgnoreRemainingEvents()
        }

        // 3. getDeckWithStatsById
        assertEquals(5, deckDao.getDeckWithStatsById(com.wordnest.data.study.SrsFixtures.DECK_A1, todayStr)?.dueCount)
        assertEquals(2, deckDao.getDeckWithStatsById(com.wordnest.data.study.SrsFixtures.DECK_A2, todayStr)?.dueCount)

        // 4. observeSearchDecks
        deckDao.observeSearchDecks(userA, "Tổ A", todayStr).test {
            assertEquals(7, awaitItem().sumOf { it.dueCount })
            cancelAndIgnoreRemainingEvents()
        }

        // Đối chiếu bằng nhau tuyệt đối với WordDao & SrsSessionPlanner (SC-003)
        wordDao.observeDueCountByUser(userA, todayStr).test {
            assertEquals(7, awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
        assertEquals(7, wordDao.countDueByUser(userA, todayStr))
        assertEquals(5, wordDao.countDueByDeckForUser(userA, com.wordnest.data.study.SrsFixtures.DECK_A1, todayStr))
        assertEquals(2, wordDao.countDueByDeckForUser(userA, com.wordnest.data.study.SrsFixtures.DECK_A2, todayStr))
        assertEquals(sumDeckDue, wordDao.countDueByUser(userA, todayStr))

        val activeStudyWords = wordDao.getActiveWordsForUser(userA).map {
            with(com.wordnest.data.study.RoomStudyWordSource.Companion) {
                it.toStudyWord(com.wordnest.data.study.SrsFixtures.ZONE_UTC)
            }
        }
        val planned = com.wordnest.data.study.SrsSessionPlanner().plan(
            activeWords = activeStudyWords,
            request = com.wordnest.data.study.StudyRequest.globalDefault(userA),
            today = com.wordnest.data.study.SrsFixtures.TODAY,
        )
        assertEquals(sumDeckDue, planned.totalDueCount)
        assertEquals(7, planned.totalDueCount)
    }

    @Test
    fun updateDeckOwnership_preservesChildWordsEaseFactorTombstonesAndHistoryWithoutCascade() = runTest {
        val targetUserId = "owner-target"
        db.userDao().insertIfAbsent(
            com.wordnest.data.local.entity.User(
                userId = targetUserId,
                email = "target@wordnest.local",
                createAt = "2026-12-03T00:00:00Z",
            ),
        )
        val sourceDeck = newDeck(
            id = "deck-transfer",
            name = "IELTS",
            createdAt = "2026-11-01T00:00:00Z",
            updatedAt = "2026-11-01T00:00:00Z",
        )
        deckDao.insert(sourceDeck)
        val activeWord = Word(
            wordId = "w-keep-srs",
            deckId = sourceDeck.deckId,
            term = "sparrow",
            meaning = "chim sẻ",
            status = WordStatus.BIRD.storage,
            correctStreak = 4,
            wrongCount = 1,
            intervalDays = 21,
            nextReviewAt = "2026-12-24",
            lastReviewedAt = "2026-12-03T08:00:00Z",
            createAt = "2026-11-01T00:00:00Z",
            updatedAt = "2026-12-03T08:00:00Z",
            easeFactor = 2.6,
        )
        val deletedWord = Word(
            wordId = "w-keep-tombstone",
            deckId = sourceDeck.deckId,
            term = "owl",
            meaning = "chim cú",
            createAt = "2026-11-01T00:00:00Z",
            updatedAt = "2026-11-05T00:00:00Z",
            deleted = true,
            easeFactor = 2.5,
        )
        wordDao.insertAll(listOf(activeWord, deletedWord))
        db.studyHistoryDao().record(
            com.wordnest.data.local.entity.StudyHistory(
                entryId = "hist-transfer",
                wordId = activeWord.wordId,
                result = "correct",
                mode = "quiz",
                createdAt = "2026-12-03T08:00:00Z",
            ),
        )

        // UPDATE (không REPLACE) chuyển chủ sở hữu + đổi tên trùng mà không kích hoạt FK CASCADE.
        deckDao.update(
            sourceDeck.copy(
                userId = targetUserId,
                nameDeck = "IELTS (từ thiết bị)",
                updatedAt = "2026-12-03T10:00:00Z",
            ),
        )

        val transferred = deckDao.getById(sourceDeck.deckId)!!
        assertEquals(targetUserId, transferred.userId)
        assertEquals("IELTS (từ thiết bị)", transferred.nameDeck)
        assertEquals("2026-12-03T10:00:00Z", transferred.updatedAt)
        assertEquals(activeWord, wordDao.getByIdIncludingDeleted(activeWord.wordId))
        assertEquals(deletedWord, wordDao.getByIdIncludingDeleted(deletedWord.wordId))
        assertEquals(
            listOf("hist-transfer"),
            db.studyHistoryDao().getAllHistoryByUser(targetUserId).map { it.entryId },
        )
        assertTrue(db.studyHistoryDao().getAllHistoryByUser(testUserId).isEmpty())
    }
}
