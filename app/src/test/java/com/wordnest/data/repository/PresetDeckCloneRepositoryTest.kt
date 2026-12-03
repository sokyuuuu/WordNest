package com.wordnest.data.repository

import android.database.sqlite.SQLiteConstraintException
import com.wordnest.BaseDbTest
import com.wordnest.data.catalog.OfficialDeckCatalogContract
import com.wordnest.data.catalog.OfficialDeckDto
import com.wordnest.data.local.entity.Deck
import com.wordnest.data.local.entity.Setting
import com.wordnest.data.local.entity.User
import com.wordnest.data.seed.BundledOfficialDeckCatalog
import com.wordnest.util.Constants
import com.wordnest.util.WordStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
class PresetDeckCloneRepositoryTest : BaseDbTest() {

    private val travelPreset: OfficialDeckDto =
        BundledOfficialDeckCatalog.catalogDecks().first { it.name == "Du lịch" }

    private val basicPreset: OfficialDeckDto =
        BundledOfficialDeckCatalog.catalogDecks().first { it.name == "Từ vựng cơ bản" }

    @Test
    fun clone_copiesFullMetadataAndAllWords_resetsProgressToEggToday_freshUuids_andNoHistory() = runTest {
        val cloner = PresetDeckCloneRepository(
            database = db,
            sessionValidator = CloneSessionValidator { uid, epoch -> uid == testUserId && epoch == 1L },
        )
        val confirmedAt = Instant.parse("2026-12-03T10:15:30Z")
        val request = cloner.buildRequest(
            snapshot = travelPreset,
            requestedName = "  Du lịch mùa hè  ",
            userId = testUserId,
            authEpoch = 1L,
            confirmedAt = confirmedAt,
            zoneId = ZoneId.of("Asia/Ho_Chi_Minh"),
        )

        val result = cloner.clone(request)

        assertTrue(result is CloneResult.Created)
        val createdDeckId = (result as CloneResult.Created).deckId
        assertEquals(request.plannedDeckId, createdDeckId)
        assertFalse(createdDeckId.startsWith(OfficialDeckCatalogContract.BUNDLED_ID_PREFIX))
        assertFalse(createdDeckId in OfficialDeckCatalogContract.SEED_DECK_IDS)

        val storedDeck = db.deckDao().getById(createdDeckId)
        assertNotNull(storedDeck)
        assertEquals(testUserId, storedDeck!!.userId)
        assertEquals("Du lịch mùa hè", storedDeck.nameDeck)
        assertEquals(travelPreset.description, storedDeck.description)
        assertEquals(travelPreset.icon, storedDeck.icon)
        assertEquals(travelPreset.color, storedDeck.color)
        assertEquals("2026-12-03T10:15:30Z", storedDeck.createAt)
        assertEquals("2026-12-03T10:15:30Z", storedDeck.updatedAt)
        assertFalse(storedDeck.deleted)

        val storedWords = db.wordDao().getWordsByDeck(createdDeckId)
        assertEquals(10, storedWords.size)
        assertEquals(10, storedWords.map { it.wordId }.toSet().size)
        assertEquals(
            travelPreset.words.map { it.term }.toSet(),
            storedWords.map { it.term }.toSet(),
        )

        storedWords.forEach { word ->
            assertEquals(createdDeckId, word.deckId)
            assertFalse(word.wordId in OfficialDeckCatalogContract.SEED_BASIC_WORD_IDS)
            assertEquals(WordStatus.EGG.storage, word.status)
            assertEquals(0, word.correctStreak)
            assertEquals(0, word.wrongCount)
            assertEquals(0, word.intervalDays)
            assertEquals("2026-12-03", word.nextReviewAt)
            assertNull(word.lastReviewedAt)
            assertEquals("2026-12-03T10:15:30Z", word.createAt)
            assertEquals("2026-12-03T10:15:30Z", word.updatedAt)
            assertFalse(word.deleted)
        }

        val itinerary = storedWords.first { it.term == "itinerary" }
        assertEquals("lịch trình chuyến đi", itinerary.meaning)
        assertEquals("/aɪˈtɪnəreri/", itinerary.phonetic)
        assertEquals("Please check our travel itinerary before departure.", itinerary.example)
        assertEquals("Danh từ đếm được, số nhiều: itineraries", itinerary.note)

        // Không tạo lịch sử học giả
        assertEquals(0, db.studyHistoryDao().getAllHistoryByUser(testUserId).size)
    }

    @Test
    fun clone_midWordFailure_rollsBackDeckAndAllPartialWordsAtomically() = runTest {
        val cloner = PresetDeckCloneRepository(
            database = db,
            sessionValidator = CloneSessionValidator { _, _ -> true },
            wordInsertOverride = { words ->
                // Giả lập đã chèn 3 từ rồi gặp lỗi ở từ thứ 4
                db.wordDao().insertNewWords(words.take(3))
                throw SQLiteConstraintException("Simulated mid-batch failure")
            },
        )
        val request = cloner.buildRequest(
            snapshot = travelPreset,
            requestedName = "Du lịch",
            userId = testUserId,
            authEpoch = 1L,
            confirmedAt = Instant.parse("2026-12-03T10:00:00Z"),
            zoneId = ZoneOffset.UTC,
        )

        val result = cloner.clone(request)

        assertTrue(result is CloneResult.StorageFailure)
        assertEquals("SQLITE_CONSTRAINT", (result as CloneResult.StorageFailure).code)
        assertEquals(0, db.deckDao().countAllIncludingDeleted())
        assertEquals(0, db.wordDao().getAllWordsByUser(testUserId).size)
    }

    @Test
    fun clone_ensuresMissingUserRowWithInsertIfAbsent_andDoesNotOverwriteExistingUserOrSettings() = runTest {
        val freshUid = "brand-new-firebase-uid"
        assertNull(db.userDao().getById(freshUid))

        val cloner = PresetDeckCloneRepository(
            database = db,
            sessionValidator = CloneSessionValidator { uid, epoch -> uid == freshUid && epoch == 2L },
            userProfileProvider = { CloneUserProfile(email = "fresh@wordnest.app", displayName = "Fresh Learner") },
        )
        val req1 = cloner.buildRequest(
            snapshot = basicPreset,
            requestedName = "Từ vựng cơ bản",
            userId = freshUid,
            authEpoch = 2L,
            confirmedAt = Instant.parse("2026-12-03T08:00:00Z"),
            zoneId = ZoneOffset.UTC,
        )

        val res1 = cloner.clone(req1)
        assertTrue(res1 is CloneResult.Created)
        val createdUser = db.userDao().getById(freshUid)
        assertNotNull(createdUser)
        assertEquals("fresh@wordnest.app", createdUser!!.email)
        assertEquals("Fresh Learner", createdUser.displayName)
        assertEquals(8, db.wordDao().getWordsByDeck((res1 as CloneResult.Created).deckId).size)

        // Thêm setting cho user rồi clone thêm Tổ thứ 2 — User và Setting cũ KHÔNG bị REPLACE/CASCADE
        db.settingDao().upsert(Setting(userId = freshUid, darkMode = true, reminderTime = "21:30"))
        val req2 = cloner.buildRequest(
            snapshot = travelPreset,
            requestedName = "Du lịch",
            userId = freshUid,
            authEpoch = 2L,
            confirmedAt = Instant.parse("2026-12-03T08:05:00Z"),
            zoneId = ZoneOffset.UTC,
        )
        assertTrue(cloner.clone(req2) is CloneResult.Created)

        assertEquals(2, db.deckDao().countByUser(freshUid))
        val settingAfter = db.settingDao().getByUserId(freshUid)
        assertNotNull(settingAfter)
        assertTrue(settingAfter!!.darkMode)
        assertEquals("21:30", settingAfter.reminderTime)
    }

    @Test
    fun clone_guestDefaultUser_createsDeckUnderGuestUidOffline() = runTest {
        val cloner = PresetDeckCloneRepository(
            database = db,
            sessionValidator = CloneSessionValidator { uid, _ -> uid == Constants.DEFAULT_USER_ID },
        )
        val req = cloner.buildRequest(
            snapshot = travelPreset,
            requestedName = "Du lịch",
            userId = Constants.DEFAULT_USER_ID,
            authEpoch = 1L,
            confirmedAt = Instant.parse("2026-12-03T09:00:00Z"),
            zoneId = ZoneOffset.UTC,
        )

        val res = cloner.clone(req)
        assertTrue(res is CloneResult.Created)
        val deck = db.deckDao().getById((res as CloneResult.Created).deckId)
        assertEquals(Constants.DEFAULT_USER_ID, deck?.userId)
        assertEquals(10, db.wordDao().countByDeck(deck!!.deckId))
    }

    @Test
    fun clone_doubleTapSameRequestConcurrently_createsExactlyOneDeck() = runBlocking {
        val enteredInsert = CompletableDeferred<Unit>()
        val releaseInsert = CompletableDeferred<Unit>()
        val cloner = PresetDeckCloneRepository(
            database = db,
            sessionValidator = CloneSessionValidator { _, _ -> true },
            beforeInsertWordsHook = {
                enteredInsert.complete(Unit)
                releaseInsert.await()
            },
        )
        val request = cloner.buildRequest(
            snapshot = travelPreset,
            requestedName = "Du lịch",
            userId = testUserId,
            authEpoch = 1L,
            confirmedAt = Instant.parse("2026-12-03T10:00:00Z"),
            zoneId = ZoneOffset.UTC,
        )

        val first = async(Dispatchers.IO) { cloner.clone(request) }
        enteredInsert.await()
        val second = async(Dispatchers.IO) { cloner.clone(request) }
        releaseInsert.complete(Unit)

        val res1 = first.await()
        val res2 = second.await()

        assertTrue(res1 is CloneResult.Created)
        assertTrue(res2 is CloneResult.AlreadyCreated)
        assertEquals((res1 as CloneResult.Created).deckId, (res2 as CloneResult.AlreadyCreated).deckId)
        assertEquals(1, db.deckDao().countByUser(testUserId))
        assertEquals(10, db.wordDao().getWordsByUser(testUserId).size)
    }

    @Test
    fun clone_pkCollisionWithUnrelatedDeck_abortsWithoutTouchingExistingData() = runTest {
        db.deckDao().insert(
            Deck(
                deckId = "existing-uuid-deck",
                userId = testUserId,
                nameDeck = "Tổ hiện hữu",
                createAt = "2026-01-01T00:00:00Z",
            ),
        )
        val cloner = PresetDeckCloneRepository(
            database = db,
            sessionValidator = CloneSessionValidator { _, _ -> true },
        )
        val collidingRequest = cloner.buildRequest(
            snapshot = travelPreset,
            requestedName = "Du lịch mới",
            userId = testUserId,
            authEpoch = 1L,
            confirmedAt = Instant.parse("2026-12-03T10:00:00Z"),
            zoneId = ZoneOffset.UTC,
        ).copy(plannedDeckId = "existing-uuid-deck")

        val res = cloner.clone(collidingRequest)

        assertTrue(res is CloneResult.StorageFailure)
        assertEquals("PK_CONFLICT", (res as CloneResult.StorageFailure).code)
        assertEquals("Tổ hiện hữu", db.deckDao().getById("existing-uuid-deck")?.nameDeck)
        assertEquals(0, db.wordDao().countByDeck("existing-uuid-deck"))
    }

    @Test
    fun clone_epochChangesBeforeCommit_rollsBackEverythingAndReturnsAccountChanged() = runBlocking {
        val currentUid = AtomicReference(testUserId)
        val currentEpoch = AtomicLong(1L)
        val reachedBeforeCommit = CompletableDeferred<Unit>()
        val allowContinue = CompletableDeferred<Unit>()

        val cloner = PresetDeckCloneRepository(
            database = db,
            sessionValidator = CloneSessionValidator { uid, epoch ->
                currentUid.get() == uid && currentEpoch.get() == epoch
            },
            beforeCommitHook = {
                reachedBeforeCommit.complete(Unit)
                allowContinue.await()
            },
        )
        val request = cloner.buildRequest(
            snapshot = travelPreset,
            requestedName = "Du lịch",
            userId = testUserId,
            authEpoch = 1L,
            confirmedAt = Instant.parse("2026-12-03T10:00:00Z"),
            zoneId = ZoneOffset.UTC,
        )

        val job = async(Dispatchers.IO) { cloner.clone(request) }
        reachedBeforeCommit.await()
        // Đổi tài khoản ngay trước commit
        currentUid.set("account-b")
        currentEpoch.set(2L)
        allowContinue.complete(Unit)

        val res = job.await()
        assertEquals(CloneResult.AccountChanged, res)
        assertEquals(0, db.deckDao().countAllIncludingDeleted())
        assertEquals(0, db.wordDao().getAllWordsByUser(testUserId).size)
        assertEquals(0, db.wordDao().getAllWordsByUser("account-b").size)
    }

    @Test
    fun clone_epochChangesAfterCommit_preservesOriginalOwnerUid() = runTest {
        val currentUid = AtomicReference(testUserId)
        val currentEpoch = AtomicLong(1L)
        val cloner = PresetDeckCloneRepository(
            database = db,
            sessionValidator = CloneSessionValidator { uid, epoch ->
                currentUid.get() == uid && currentEpoch.get() == epoch
            },
        )
        val request = cloner.buildRequest(
            snapshot = travelPreset,
            requestedName = "Du lịch",
            userId = testUserId,
            authEpoch = 1L,
            confirmedAt = Instant.parse("2026-12-03T10:00:00Z"),
            zoneId = ZoneOffset.UTC,
        )

        val res = cloner.clone(request)
        // Đổi tài khoản ngay sau khi commit xong
        currentUid.set("account-b")
        currentEpoch.set(2L)

        assertTrue(res is CloneResult.Created)
        val committed = db.deckDao().getById((res as CloneResult.Created).deckId)
        assertEquals(testUserId, committed?.userId)
        assertEquals(0, db.deckDao().countByUser("account-b"))
    }

    @Test
    fun clone_midnightRolloverAndTimezone_usesConfirmationLocalDateAndUtcTimestamps() = runTest {
        val cloner = PresetDeckCloneRepository(
            database = db,
            sessionValidator = CloneSessionValidator { _, _ -> true },
        )
        val saigon = ZoneId.of("Asia/Ho_Chi_Minh")

        // 23:59:59 giờ VN = 16:59:59Z ngày 03/12
        val beforeMidnight = cloner.buildRequest(
            snapshot = basicPreset,
            requestedName = "Trước nửa đêm",
            userId = testUserId,
            authEpoch = 1L,
            confirmedAt = Instant.parse("2026-12-03T16:59:59Z"),
            zoneId = saigon,
        )
        val d1 = (cloner.clone(beforeMidnight) as CloneResult.Created).deckId
        assertTrue(db.wordDao().getWordsByDeck(d1).all { it.nextReviewAt == "2026-12-03" })
        assertEquals("2026-12-03T16:59:59Z", db.deckDao().getById(d1)!!.createAt)

        // 00:00:01 giờ VN = 17:00:01Z ngày 03/12 -> ngày địa phương đã là 04/12
        val afterMidnight = cloner.buildRequest(
            snapshot = travelPreset,
            requestedName = "Sau nửa đêm",
            userId = testUserId,
            authEpoch = 1L,
            confirmedAt = Instant.parse("2026-12-03T17:00:01Z"),
            zoneId = saigon,
        )
        val d2 = (cloner.clone(afterMidnight) as CloneResult.Created).deckId
        assertTrue(db.wordDao().getWordsByDeck(d2).all { it.nextReviewAt == "2026-12-04" })
        assertEquals("2026-12-03T17:00:01Z", db.deckDao().getById(d2)!!.createAt)
        assertNotEquals(d1, d2)
    }

    @Test
    fun lookupCommittedPending_findsActiveCommit_andNeverRevivesSoftDeletedDeck() = runTest {
        val cloner = PresetDeckCloneRepository(
            database = db,
            sessionValidator = CloneSessionValidator { _, _ -> true },
        )
        val req = cloner.buildRequest(
            snapshot = travelPreset,
            requestedName = "Du lịch",
            userId = testUserId,
            authEpoch = 1L,
            confirmedAt = Instant.parse("2026-12-03T10:00:00Z"),
            zoneId = ZoneOffset.UTC,
        )
        val ref = PendingCloneReference(req.plannedDeckId, req.userId, req.createdAtUtc)
        assertNull(cloner.lookupCommittedPending(ref))

        val createdId = (cloner.clone(req) as CloneResult.Created).deckId
        assertEquals(createdId, cloner.lookupCommittedPending(ref))
        assertNull(cloner.lookupCommittedPending(ref.copy(userId = "other-user")))
        assertNull(cloner.lookupCommittedPending(ref.copy(createdAtUtc = "2026-12-04T00:00:00Z")))

        // Xóa mềm sau commit -> pending lookup trả null, không tự phục hồi
        db.deckDao().softDeleteWithWords(createdId, "2026-12-03T10:05:00Z")
        assertNull(cloner.lookupCommittedPending(ref))
        assertTrue(db.deckDao().getByIdIncludingDeleted(createdId)!!.deleted)
    }

    @Test
    fun clone_emptyZeroWordPreset_returnsInvalidCatalogWithoutWritingDb() = runTest {
        val emptyPreset = travelPreset.copy(deckId = "remote-empty", wordCount = 0, words = emptyList())
        val cloner = PresetDeckCloneRepository(
            database = db,
            sessionValidator = CloneSessionValidator { _, _ -> true },
        )
        val req = cloner.buildRequest(
            snapshot = emptyPreset,
            requestedName = "Bộ rỗng",
            userId = testUserId,
            authEpoch = 1L,
            confirmedAt = Instant.parse("2026-12-03T10:00:00Z"),
            zoneId = ZoneOffset.UTC,
        )

        val res = cloner.clone(req)
        assertTrue(res is CloneResult.InvalidCatalog)
        assertEquals(CloneResult.EMPTY_CATALOG_MESSAGE, (res as CloneResult.InvalidCatalog).message)
        assertEquals(0, db.deckDao().countAllIncludingDeleted())
    }
}
