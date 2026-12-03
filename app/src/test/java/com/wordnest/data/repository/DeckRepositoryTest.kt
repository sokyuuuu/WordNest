package com.wordnest.data.repository

import app.cash.turbine.test
import com.wordnest.BaseDbTest
import com.wordnest.data.local.entity.User
import com.wordnest.data.local.entity.Word
import com.wordnest.data.seed.BundledOfficialDeckCatalog
import com.wordnest.util.ValidationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import java.time.Instant
import java.time.ZoneOffset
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
class DeckRepositoryTest : BaseDbTest() {

    private var fakeNow = "2026-04-20T12:00:00Z"
    private lateinit var repo: DeckRepository

    @Before
    fun initRepo() {
        fakeNow = "2026-04-20T12:00:00Z"
        repo = DeckRepository(
            deckDao = db.deckDao(),
            database = db,
            nowProvider = { fakeNow },
            todayProvider = { "2026-04-20" }
        )
    }

    @Test
    fun createDeck_success_trimsInputAndPersistsWithIconColorAndUpdatedAt() = runTest {
        val result = repo.createDeck(
            userId = testUserId,
            name = "  Du lịch  ",
            description = "  Từ đi phượt ",
            icon = "plane",
            color = "mint"
        )
        assertTrue(result.isSuccess)
        val deck = result.getOrThrow()
        assertEquals("Du lịch", deck.nameDeck)
        assertEquals("Từ đi phượt", deck.description)
        assertEquals("plane", deck.icon)
        assertEquals("mint", deck.color)
        assertEquals(fakeNow, deck.createAt)
        assertEquals(fakeNow, deck.updatedAt)
        assertFalse(deck.deleted)

        val stored = repo.getDeckById(deck.deckId)
        assertEquals("Du lịch", stored?.nameDeck)
        assertEquals("plane", stored?.icon)
        assertEquals("mint", stored?.color)
        assertEquals(fakeNow, stored?.updatedAt)
    }

    @Test
    fun createDeck_blankName_failsWithValidationException() = runTest {
        val result = repo.createDeck(testUserId, "   ", "desc")
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is ValidationException)
    }

    @Test
    fun createDeck_invalidIconOrColor_failsWithValidationException() = runTest {
        val badIcon = repo.createDeck(testUserId, "Valid Name", "desc", icon = "rocket", color = "mint")
        assertTrue(badIcon.isFailure)
        assertTrue(badIcon.exceptionOrNull() is ValidationException)

        val badColor = repo.createDeck(testUserId, "Valid Name", "desc", icon = "plane", color = "neon")
        assertTrue(badColor.isFailure)
        assertTrue(badColor.exceptionOrNull() is ValidationException)
    }

    @Test
    fun createDeck_duplicateName_fails() = runTest {
        assertTrue(repo.createDeck(testUserId, "IELTS").isSuccess)
        val dup = repo.createDeck(testUserId, "ielts")
        assertTrue(dup.isFailure)
        val err = dup.exceptionOrNull()
        assertTrue(err is ValidationException)
        assertTrue(err!!.message!!.contains("Tên Tổ"))
        assertTrue(err.message!!.contains("đã tồn tại"))
        assertTrue(err.message!!.contains("chọn tên khác"))
    }

    @Test
    fun updateDeck_success_updatesUpdatedAt_andRejectsDuplicateAgainstOtherDeck() = runTest {
        val d1 = repo.createDeck(testUserId, "IELTS").getOrThrow()
        val d2 = repo.createDeck(testUserId, "Du lịch").getOrThrow()

        fakeNow = "2026-04-21T08:00:00Z"
        val ok = repo.updateDeck(
            deckId = d1.deckId,
            userId = testUserId,
            newName = "IELTS Academic",
            newDescription = "Band 7+",
            newIcon = "globe",
            newColor = "yellow"
        )
        assertTrue(ok.isSuccess)
        val updated = repo.getDeckById(d1.deckId)
        assertEquals("IELTS Academic", updated?.nameDeck)
        assertEquals("globe", updated?.icon)
        assertEquals("yellow", updated?.color)
        assertEquals("2026-04-21T08:00:00Z", updated?.updatedAt)

        // Đổi tên d2 trùng với d1 -> lỗi
        val clash = repo.updateDeck(d2.deckId, testUserId, "ielts academic", null)
        assertTrue(clash.isFailure)
    }

    @Test
    fun deleteDeck_softDeletesDeckAndChildWords_andAllowsRecreatingSameName() = runTest {
        val deck = repo.createDeck(testUserId, "CNTT").getOrThrow()
        db.wordDao().insert(
            Word(
                wordId = "w-cntt-1",
                deckId = deck.deckId,
                term = "latency",
                meaning = "độ trễ",
                createAt = fakeNow
            )
        )

        fakeNow = "2026-04-22T10:00:00Z"
        assertTrue(repo.deleteDeck(deck.deckId).isSuccess)
        assertNull(repo.getDeckById(deck.deckId))
        assertNull(db.wordDao().getById("w-cntt-1"))

        val rawDeck = db.deckDao().getByIdIncludingDeleted(deck.deckId)
        assertNotNull(rawDeck)
        assertTrue(rawDeck!!.deleted)
        assertEquals("2026-04-22T10:00:00Z", rawDeck.updatedAt)

        val rawWord = db.wordDao().getByIdIncludingDeleted("w-cntt-1")
        assertNotNull(rawWord)
        assertTrue(rawWord!!.deleted)
        assertEquals("2026-04-22T10:00:00Z", rawWord.updatedAt)

        // Xoá lần nữa -> báo không tìm thấy
        val again = repo.deleteDeck(deck.deckId)
        assertTrue(again.isFailure)

        // Tạo lại Tổ cùng tên sau khi xoá mềm phải thành công
        assertTrue(repo.createDeck(testUserId, "CNTT").isSuccess)
    }

    @Test
    fun observeSearchDecks_emptyKeywordReturnsAll_nonEmptyFilters() = runTest {
        repo.createDeck(testUserId, "Du lịch", "Sân bay")
        repo.createDeck(testUserId, "IELTS", "Academic")

        repo.observeSearchDecks(testUserId, "").test {
            assertEquals(2, awaitItem().size)
            cancelAndIgnoreRemainingEvents()
        }

        repo.observeSearchDecks(testUserId, "Sân bay").test {
            val filtered = awaitItem()
            assertEquals(1, filtered.size)
            assertEquals("Du lịch", filtered.first().deck.nameDeck)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun vietnameseTrimIgnoreCase_differentUserAllowed_andTombstoneDoesNotBlockName() = runTest {
        val otherUserId = "test-user-2"
        db.userDao().insert(
            User(
                userId = otherUserId,
                email = "other@wordnest.app",
                displayName = "Other",
                createAt = fakeNow,
            ),
        )

        val d1 = repo.createDeck(testUserId, "Du lịch").getOrThrow()
        assertTrue(repo.createDeck(testUserId, "  du LỊCH  ").isFailure)
        assertTrue("Different user must be allowed same deck name", repo.createDeck(otherUserId, "Du lịch").isSuccess)

        assertTrue(repo.deleteDeck(d1.deckId).isSuccess)
        assertTrue("Soft-deleted tombstone must not block reusing name", repo.createDeck(testUserId, "  du lịch ").isSuccess)
    }

    @Test
    fun concurrentRace_betweenManualCreateAndPresetClone_persistsExactlyOneDeck() = runBlocking {
        val travelPreset = BundledOfficialDeckCatalog.catalogDecks().first { it.name == "Du lịch" }
        val cloner = PresetDeckCloneRepository(
            database = db,
            sessionValidator = CloneSessionValidator { uid, epoch -> uid == testUserId && epoch == 1L },
        )
        val cloneReq = cloner.buildRequest(
            snapshot = travelPreset,
            requestedName = "  du LỊCH ",
            userId = testUserId,
            authEpoch = 1L,
            confirmedAt = Instant.parse("2026-12-03T10:00:00Z"),
            zoneId = ZoneOffset.UTC,
        )

        val startGate = CompletableDeferred<Unit>()
        val manualJob = async(Dispatchers.IO) {
            startGate.await()
            repo.createDeck(testUserId, "Du lịch")
        }
        val cloneJob = async(Dispatchers.IO) {
            startGate.await()
            cloner.clone(cloneReq)
        }
        startGate.complete(Unit)

        val manualRes = manualJob.await()
        val cloneRes = cloneJob.await()

        val activeDecks = db.deckDao().getDecksByUser(testUserId)
        assertEquals("Exactly one deck must win the race", 1, activeDecks.size)
        if (manualRes.isSuccess) {
            assertTrue("Clone must report NameConflict when manual create wins", cloneRes is CloneResult.NameConflict)
            assertEquals(0, db.wordDao().getWordsByUser(testUserId).size)
        } else {
            assertTrue("Clone must succeed when manual create loses", cloneRes is CloneResult.Created)
            assertTrue(manualRes.exceptionOrNull() is ValidationException)
            assertEquals(10, db.wordDao().getWordsByUser(testUserId).size)
        }
    }

    @Test
    fun concurrentRace_betweenRenameUpdateAndPresetClone_keepsUniqueActiveNames() = runBlocking {
        val existing = repo.createDeck(testUserId, "Bộ cũ").getOrThrow()
        val travelPreset = BundledOfficialDeckCatalog.catalogDecks().first { it.name == "Du lịch" }
        val cloner = PresetDeckCloneRepository(
            database = db,
            sessionValidator = CloneSessionValidator { uid, epoch -> uid == testUserId && epoch == 1L },
        )
        val cloneReq = cloner.buildRequest(
            snapshot = travelPreset,
            requestedName = "Du lịch",
            userId = testUserId,
            authEpoch = 1L,
            confirmedAt = Instant.parse("2026-12-03T10:00:00Z"),
            zoneId = ZoneOffset.UTC,
        )

        val startGate = CompletableDeferred<Unit>()
        val renameJob = async(Dispatchers.IO) {
            startGate.await()
            repo.updateDeck(existing.deckId, testUserId, "  du lịch ", null)
        }
        val cloneJob = async(Dispatchers.IO) {
            startGate.await()
            cloner.clone(cloneReq)
        }
        startGate.complete(Unit)

        val renameRes = renameJob.await()
        val cloneRes = cloneJob.await()

        val activeDecks = db.deckDao().getDecksByUser(testUserId)
        val matchingNameCount = activeDecks.count { it.nameDeck.trim().equals("Du lịch", ignoreCase = true) }
        assertEquals("At most one active deck can have name 'Du lịch'", 1, matchingNameCount)
        assertTrue(renameRes.isSuccess != (cloneRes is CloneResult.Created))
    }
}
