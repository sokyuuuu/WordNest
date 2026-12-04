package com.wordnest.data.study

import app.cash.turbine.test
import com.wordnest.BaseDbTest
import com.wordnest.data.local.entity.Deck
import com.wordnest.data.local.entity.Word
import com.wordnest.util.WordStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
class RoomStudyWordSourceTest : BaseDbTest() {

    private var fakeNow = "2026-04-20T12:00:00Z"
    private lateinit var source: RoomStudyWordSource

    @Before
    fun initSource() = runTest {
        fakeNow = "2026-04-20T12:00:00Z"
        source = RoomStudyWordSource(
            wordDao = db.wordDao(),
            currentUserId = MutableStateFlow(testUserId),
            nowProvider = { fakeNow },
            zoneId = ZoneOffset.UTC
        )
        db.deckDao().insertAll(
            listOf(
                Deck("d1", testUserId, "Cơ bản", createAt = "2026-04-20T08:00:00Z"),
                Deck("d2-deleted", testUserId, "Đã xoá", createAt = "2026-04-20T08:01:00Z", deleted = true)
            )
        )
    }

    @Test
    fun wordsFlow_mapsAllFieldsAndExcludesSoftDeletedWordsAndDecks() = runTest {
        db.wordDao().insertAll(
            listOf(
                Word(
                    wordId = "w1",
                    deckId = "d1",
                    term = "airport",
                    meaning = "Sân bay",
                    phonetic = "/ˈeəpɔːt/",
                    example = "I go to the airport by bus.",
                    status = WordStatus.CHICK.storage,
                    correctStreak = 3,
                    wrongCount = 1,
                    intervalDays = 15,
                    nextReviewAt = "2026-05-04",
                    lastReviewedAt = "2026-04-19T10:15:30Z",
                    createAt = "2026-04-20T08:00:00Z",
                    updatedAt = "2026-04-20T08:05:00Z",
                    easeFactor = 1.96,
                ),
                Word(
                    wordId = "w2-deleted",
                    deckId = "d1",
                    term = "apple",
                    meaning = "Quả táo",
                    createAt = "2026-04-20T08:01:00Z",
                    deleted = true
                ),
                Word(
                    wordId = "w3-in-deleted-deck",
                    deckId = "d2-deleted",
                    term = "book",
                    meaning = "Cuốn sách",
                    createAt = "2026-04-20T08:02:00Z"
                )
            )
        )

        source.words().test {
            val items = awaitItem()
            assertEquals(1, items.size)
            val w = items.first()
            assertEquals("w1", w.id)
            assertEquals("airport", w.term)
            assertEquals("Sân bay", w.meaning)
            assertEquals("/ˈeəpɔːt/", w.phonetic)
            assertEquals("I go to the airport by bus.", w.example)
            assertEquals("d1", w.deckId)
            assertEquals("2026-04-20T08:05:00Z", w.updatedAt)
            assertEquals(WordStatus.CHICK, w.status)
            assertEquals(3, w.correctStreak)
            assertEquals(1, w.wrongCount)
            assertEquals(15, w.intervalDays)
            assertEquals(LocalDate.of(2026, 5, 4), w.nextReviewAt)
            assertEquals(Instant.parse("2026-04-19T10:15:30Z"), w.lastReviewedInstant)
            assertEquals(LocalDate.of(2026, 4, 19), w.lastReviewedAt)
            assertEquals(1.96, w.easeFactor, 0.0001)
            assertEquals("2026-04-20T08:00:00Z", w.createAt)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun wordsFlow_isPurelyReadOnly_andPreservesDatabaseTimestamps() = runTest {
        db.wordDao().insert(
            Word(
                wordId = "w-ro",
                deckId = "d1",
                term = "eagle",
                meaning = "đại bàng",
                status = WordStatus.BIRD.storage,
                correctStreak = 4,
                intervalDays = 21,
                nextReviewAt = "2026-04-01",
                lastReviewedAt = "2026-03-01T08:00:00Z",
                createAt = "2026-03-01T08:00:00Z",
                updatedAt = "2026-03-01T08:00:00Z",
                easeFactor = 2.5,
            ),
        )

        source.words().test {
            val loaded = awaitItem().single()
            assertEquals(WordStatus.BIRD, loaded.status)
            assertEquals(Instant.parse("2026-03-01T08:00:00Z"), loaded.lastReviewedInstant)
            cancelAndIgnoreRemainingEvents()
        }

        // Đọc qua Flow không bao giờ được gây side effect sửa status/updatedAt trong Room
        val stored = db.wordDao().getById("w-ro")!!
        assertEquals(WordStatus.BIRD.storage, stored.status)
        assertEquals("2026-03-01T08:00:00Z", stored.updatedAt)
    }

    @Test
    fun wordsFlow_emitsUpdatesWhenWordIsAddedOrSoftDeleted() = runTest {
        source.words().test {
            assertTrue(awaitItem().isEmpty())

            db.wordDao().insert(
                Word("w1", "d1", "clock", "Đồng hồ", createAt = "2026-04-20T08:00:00Z")
            )
            assertEquals(listOf("w1"), awaitItem().map { it.id })

            db.wordDao().softDelete("w1", "2026-04-20T09:00:00Z")
            assertTrue(awaitItem().isEmpty())

            cancelAndIgnoreRemainingEvents()
        }
    }
}
