package com.wordnest.data.sync

import com.wordnest.BaseDbTest
import com.wordnest.data.local.dao.DeckDao
import com.wordnest.data.local.dao.SettingDao
import com.wordnest.data.local.dao.StudyHistoryDao
import com.wordnest.data.local.dao.UserDao
import com.wordnest.data.local.dao.WordDao
import com.wordnest.data.local.entity.Deck
import com.wordnest.data.local.entity.Setting
import com.wordnest.data.local.entity.StudyHistory
import com.wordnest.data.local.entity.User
import com.wordnest.data.local.entity.Word
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers
import org.mockito.Mockito
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import androidx.test.core.app.ApplicationProvider
import java.time.Instant

/**
 * Unit test cho [FirestoreSyncManager] dùng Robolectric + Mock.
 * Chạy trên JVM, không cần emulator.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FirestoreSyncManagerTest : BaseDbTest() {

    private lateinit var syncManager: FirestoreSyncManager
    private lateinit var uniqueTestUserId: String
    private lateinit var mockRemote: SyncRemoteDataSource

    @Before
    fun setUpSyncManager() {
        // Create mock manually to avoid Robolectric + Mockito annotation issues
        mockRemote = Mockito.mock(SyncRemoteDataSource::class.java)

        // Generate unique test user ID per test
        uniqueTestUserId = "test-user-${System.currentTimeMillis()}"

        // Re-insert with the unique testUserId to satisfy foreign key constraint
        runBlocking {
            db.userDao().insert(User(
                userId = uniqueTestUserId,
                email = "test@example.com",
                displayName = "Test User",
                createAt = Instant.now().toString()
            ))
        }

        val appContext = ApplicationProvider.getApplicationContext<android.content.Context>()

        syncManager = FirestoreSyncManager(
            appContext = appContext,
            database = db,
            remote = mockRemote,
        )
    }

    private suspend fun insertDeck(userId: String, id: String, name: String, updatedAt: String = Instant.now().toString(), deleted: Boolean = false) {
        db.deckDao().insert(Deck(
            deckId = id,
            userId = userId,
            nameDeck = name,
            updatedAt = updatedAt,
            createAt = updatedAt,
            deleted = deleted
        ))
    }

    private suspend fun insertWord(userId: String, id: String, deckId: String, term: String, updatedAt: String = Instant.now().toString()) {
        db.wordDao().insert(Word(
            wordId = id,
            deckId = deckId,
            term = term,
            meaning = "meaning of $term",
            updatedAt = updatedAt,
            createAt = updatedAt
        ))
    }

    private suspend fun insertHistory(userId: String, entryId: String, wordId: String, result: String = "correct") {
        db.studyHistoryDao().insertAll(listOf(StudyHistory(
            entryId = entryId,
            wordId = wordId,
            result = result,
            mode = "flashcard",
            createdAt = Instant.now().toString()
        )))
    }

    private suspend fun mockRemoteDefaults(userId: String) {
        Mockito.doReturn(emptyList<Deck>()).`when`(mockRemote).fetchDecks(userId)
        Mockito.doReturn(emptyList<Word>()).`when`(mockRemote).fetchWords(userId)
        Mockito.doReturn(emptyList<StudyHistory>()).`when`(mockRemote).fetchStudyHistory(userId)
        Mockito.doReturn(null).`when`(mockRemote).fetchSetting(userId)
    }

    @Test
    fun `pushChangesToCloud pushes only changed decks`() = runTest {
        val userId = uniqueTestUserId
        // Setup: local has 2 decks
        insertDeck(userId, "deck-1", "Tổ 1")
        insertDeck(userId, "deck-2", "Tổ 2")

        // Mock remote returns empty (simulate first sync)
        mockRemoteDefaults(userId)

        // First pull to populate cloud versions
        assertTrue(syncManager.pullChangesFromCloud(userId))

        // Now push - should push both decks (not in cloud versions yet)
        assertTrue(syncManager.pushChangesToCloud(userId))

        Mockito.verify(mockRemote, Mockito.times(1)).uploadDecks(ArgumentMatchers.anyString(), ArgumentMatchers.anyList())
        // No words or history to push, so those should not be called
        Mockito.verify(mockRemote, Mockito.never()).uploadWords(ArgumentMatchers.anyString(), ArgumentMatchers.anyList())
        Mockito.verify(mockRemote, Mockito.never()).uploadStudyHistory(ArgumentMatchers.anyString(), ArgumentMatchers.anyList())
    }

    @Test
    fun `pushChangesToCloud does not push unchanged decks`() = runTest {
        val userId = uniqueTestUserId
        insertDeck(userId, "deck-1", "Tổ 1")

        mockRemoteDefaults(userId)

        // Pull first
        assertTrue(syncManager.pullChangesFromCloud(userId))

        // Push - should push deck-1
        assertTrue(syncManager.pushChangesToCloud(userId))

        // Push again without changes - should NOT call upload
        Mockito.clearInvocations(mockRemote)
        assertTrue(syncManager.pushChangesToCloud(userId))

        Mockito.verify(mockRemote, Mockito.never()).uploadDecks(ArgumentMatchers.anyString(), ArgumentMatchers.anyList())
        Mockito.verify(mockRemote, Mockito.never()).uploadWords(ArgumentMatchers.anyString(), ArgumentMatchers.anyList())
    }

    @Test
    fun `pullChangesFromCloud applies Last-Write-Wins remote newer`() = runTest {
        val userId = uniqueTestUserId
        // Local has old version
        val oldTime = "2026-01-01T00:00:00Z"
        insertDeck(userId, "deck-lww", "Local cũ", oldTime)

        // Remote has newer version
        val newTime = "2026-12-31T23:59:59Z"
        val remoteDeck = Deck(
            deckId = "deck-lww",
            userId = userId,
            nameDeck = "Remote mới",
            updatedAt = newTime,
            createAt = oldTime
        )
        Mockito.doReturn(listOf(remoteDeck)).`when`(mockRemote).fetchDecks(userId)
        Mockito.doReturn(emptyList<Word>()).`when`(mockRemote).fetchWords(userId)
        Mockito.doReturn(emptyList<StudyHistory>()).`when`(mockRemote).fetchStudyHistory(userId)
        Mockito.doReturn(null).`when`(mockRemote).fetchSetting(userId)

        assertTrue(syncManager.pullChangesFromCloud(userId))

        val local = db.deckDao().getByIdIncludingDeleted("deck-lww")
        assertNotNull(local)
        assertEquals("Remote mới", local!!.nameDeck)
        assertEquals(newTime, local.updatedAt)
    }

    @Test
    fun `pullChangesFromCloud keeps local when local newer`() = runTest {
        val userId = uniqueTestUserId
        // Local has newer version
        val newTime = "2026-12-31T23:59:59Z"
        insertDeck(userId, "deck-lww", "Local mới", newTime)

        // Remote has old version
        val oldTime = "2026-01-01T00:00:00Z"
        val remoteDeck = Deck(
            deckId = "deck-lww",
            userId = userId,
            nameDeck = "Remote cũ",
            updatedAt = oldTime,
            createAt = oldTime
        )
        Mockito.doReturn(listOf(remoteDeck)).`when`(mockRemote).fetchDecks(userId)
        Mockito.doReturn(emptyList<Word>()).`when`(mockRemote).fetchWords(userId)
        Mockito.doReturn(emptyList<StudyHistory>()).`when`(mockRemote).fetchStudyHistory(userId)
        Mockito.doReturn(null).`when`(mockRemote).fetchSetting(userId)

        assertTrue(syncManager.pullChangesFromCloud(userId))

        val local = db.deckDao().getByIdIncludingDeleted("deck-lww")
        assertNotNull(local)
        assertEquals("Local mới", local!!.nameDeck)
        assertEquals(newTime, local.updatedAt)
    }

    @Test
    fun `pullChangesFromCloud skips history with missing wordId`() = runTest {
        val userId = uniqueTestUserId
        insertDeck(userId, "deck-1", "Tổ 1")
        insertWord(userId, "word-1", "deck-1", "hello")

        // Remote has history for word-1 (exists) and word-999 (missing)
        val history1 = StudyHistory("hist-1", "word-1", "correct", "flashcard", Instant.now().toString())
        val history2 = StudyHistory("hist-2", "word-999", "wrong", "flashcard", Instant.now().toString())

        Mockito.doReturn(emptyList<Deck>()).`when`(mockRemote).fetchDecks(userId)
        Mockito.doReturn(emptyList<Word>()).`when`(mockRemote).fetchWords(userId)
        Mockito.doReturn(listOf(history1, history2)).`when`(mockRemote).fetchStudyHistory(userId)
        Mockito.doReturn(null).`when`(mockRemote).fetchSetting(userId)

        assertTrue(syncManager.pullChangesFromCloud(userId))

        val allHistory = db.studyHistoryDao().getAllHistoryByUser(userId)
        assertEquals(1, allHistory.size)
        assertEquals("hist-1", allHistory[0].entryId)
    }

    @Test
    fun `pushChangesToCloud pushes soft deleted decks`() = runTest {
        val userId = uniqueTestUserId
        insertDeck(userId, "deck-del", "Sẽ xóa")
        val deletedTime = Instant.now().toString()
        db.deckDao().insert(Deck(
            deckId = "deck-del",
            userId = userId,
            nameDeck = "Sẽ xóa",
            updatedAt = deletedTime,
            createAt = "2026-01-01T00:00:00Z",
            deleted = true
        ))

        mockRemoteDefaults(userId)

        assertTrue(syncManager.pullChangesFromCloud(userId))
        assertTrue(syncManager.pushChangesToCloud(userId))

        Mockito.verify(mockRemote).uploadDecks(
            ArgumentMatchers.anyString(),
            ArgumentMatchers.anyList()
        )
    }

    @Test
    fun `remote edits preserve unsynced words and study history`() = runTest {
        val userId = uniqueTestUserId
        val oldVersion = "2026-01-01T00:00:00Z"
        val newVersion = "2026-01-02T00:00:00Z"
        insertDeck(userId, "deck", "Original", oldVersion)
        insertWord(userId, "word", "deck", "nest", oldVersion)
        insertWord(userId, "local-word", "deck", "bird", oldVersion)
        insertHistory(userId, "local-history", "word")
        val deck = requireNotNull(db.deckDao().getById("deck"))
        val word = requireNotNull(db.wordDao().getById("word"))

        mockRemoteDefaults(userId)
        Mockito.doReturn(listOf(deck.copy(nameDeck = "Renamed", updatedAt = newVersion)))
            .`when`(mockRemote).fetchDecks(userId)
        Mockito.doReturn(listOf(word.copy(meaning = "Edited", updatedAt = newVersion)))
            .`when`(mockRemote).fetchWords(userId)

        assertTrue(syncManager.pullChangesFromCloud(userId))
        assertEquals("Renamed", db.deckDao().getById("deck")?.nameDeck)
        assertEquals("Edited", db.wordDao().getById("word")?.meaning)
        assertNotNull(db.wordDao().getById("local-word"))
        assertEquals(listOf("local-history"), db.studyHistoryDao().getAllHistoryByUser(userId).map { it.entryId })
    }

    @Test
    fun `sync does not push stale local data when remote pull fails`() = runTest {
        val userId = uniqueTestUserId
        insertDeck(userId, "deck-offline", "Local edit")
        `when`(mockRemote.fetchDecks(userId)).thenThrow(IllegalStateException("Offline"))

        assertFalse(syncManager.syncWithCloud(userId))
        Mockito.verify(mockRemote, Mockito.never()).uploadDecks(ArgumentMatchers.anyString(), ArgumentMatchers.anyList())
    }

    @Test
    fun `syncWithCloud returns false when push fails`() = runTest {
        val userId = uniqueTestUserId
        insertDeck(userId, "deck-1", "Tổ 1")

        mockRemoteDefaults(userId)
        // Use unchecked exception to avoid Mockito checked exception issue
        Mockito.doThrow(RuntimeException("Network error")).`when`(mockRemote).uploadDecks(ArgumentMatchers.anyString(), ArgumentMatchers.anyList())

        assertTrue(syncManager.pullChangesFromCloud(userId))
        assertFalse(syncManager.pushChangesToCloud(userId))
        assertFalse(syncManager.syncWithCloud(userId))
    }

    @Test
    fun `failed guest migration propagates error and rolls back deck transfer`() = runTest {
        val oldUserId = uniqueTestUserId
        val newUserId = "migration-failure-user"
        db.deckDao().insert(Deck("guest-deck", oldUserId, "Tổ khách"))
        db.settingDao().upsert(Setting(userId = oldUserId, darkMode = true))
        db.openHelper.writableDatabase.execSQL(
            """
            CREATE TRIGGER reject_guest_setting_transfer BEFORE INSERT ON setting
            WHEN NEW.user_id = '$newUserId'
            BEGIN
                SELECT RAISE(ABORT, 'forced migration failure');
            END
            """.trimIndent()
        )

        val failure = runCatching {
            syncManager.migrateFromGuestToUserAccount(oldUserId, newUserId)
        }.exceptionOrNull()

        assertTrue(failure is android.database.sqlite.SQLiteConstraintException)
        assertEquals(oldUserId, db.deckDao().getByIdIncludingDeleted("guest-deck")?.userId)
        assertEquals(true, db.settingDao().getByUserId(oldUserId)?.darkMode)
        assertNull(db.settingDao().getByUserId(newUserId))
        assertNull(db.userDao().getById(newUserId))
    }

    @Test
    fun `migrateFromGuestToUserAccount moves decks`() = runTest {
        val guestId = "user_default"
        val newUserId = "new-user-123"

        // Insert guest user first to satisfy FK
        runBlocking {
            db.userDao().insert(User(
                userId = guestId,
                email = "guest@wordnest.app",
                displayName = "Guest",
                createAt = Instant.now().toString()
            ))
        }

        // Insert guest data
        runBlocking {
            db.deckDao().insert(Deck("deck-g1", guestId, "Tổ khách", updatedAt = Instant.now().toString(), createAt = Instant.now().toString()))
            db.deckDao().insert(Deck("deck-g2", guestId, "Tổ khách 2", updatedAt = Instant.now().toString(), createAt = Instant.now().toString()))
            db.settingDao().upsert(Setting(
                userId = guestId,
                darkMode = true,
                reminderEnable = true,
                reminderTime = "08:00",
                updatedAt = Instant.now().toString()
            ))
        }

        // Migration
        syncManager.migrateFromGuestToUserAccount(guestId, newUserId)

        // Verify decks moved
        val deck1 = db.deckDao().getByIdIncludingDeleted("deck-g1")
        val deck2 = db.deckDao().getByIdIncludingDeleted("deck-g2")
        assertNotNull(deck1)
        assertNotNull(deck2)
        assertEquals(newUserId, deck1!!.userId)
        assertEquals(newUserId, deck2!!.userId)

        // Verify setting migrated
        val setting = db.settingDao().getByUserId(newUserId)
        assertNotNull(setting)
        assertTrue(setting!!.darkMode)
        assertTrue(setting.reminderEnable)
        assertEquals("08:00", setting.reminderTime)

        // Guest setting deleted
        assertNull(db.settingDao().getByUserId(guestId))
    }

    @Test
    fun `migrateSetting keeps newer account setting`() = runTest {
        val guestId = "user_default"
        val newUserId = "new-user-123"

        // Insert both users first to satisfy FK
        runBlocking {
            db.userDao().insert(User(
                userId = guestId,
                email = "guest@wordnest.app",
                displayName = "Guest",
                createAt = Instant.now().toString()
            ))
            db.userDao().insert(User(
                userId = newUserId,
                email = "user@wordnest.app",
                displayName = "User",
                createAt = Instant.now().toString()
            ))
        }

        val guestTime = "2026-01-01T00:00:00Z"
        val accountTime = "2026-12-31T23:59:59Z" // newer

        // Use runBlocking for suspend DAO calls
        runBlocking {
            db.settingDao().upsert(Setting(
                userId = guestId,
                darkMode = true,
                reminderEnable = true,
                reminderTime = "07:00",
                updatedAt = guestTime
            ))
            db.settingDao().upsert(Setting(
                userId = newUserId,
                darkMode = false,
                reminderEnable = false,
                reminderTime = "22:00",
                updatedAt = accountTime
            ))
        }

        syncManager.migrateFromGuestToUserAccount(guestId, newUserId)

        val setting = db.settingDao().getByUserId(newUserId)
        assertNotNull(setting)
        // Account setting newer, should keep account values
        assertFalse(setting!!.darkMode)
        assertFalse(setting.reminderEnable)
        assertEquals("22:00", setting.reminderTime)
        assertEquals(accountTime, setting.updatedAt)
    }

    @Test
    fun `migrateSetting uses guest when guest newer`() = runTest {
        val guestId = "user_default"
        val newUserId = "new-user-123"

        // Insert both users first to satisfy FK
        runBlocking {
            db.userDao().insert(User(
                userId = guestId,
                email = "guest@wordnest.app",
                displayName = "Guest",
                createAt = Instant.now().toString()
            ))
            db.userDao().insert(User(
                userId = newUserId,
                email = "user@wordnest.app",
                displayName = "User",
                createAt = Instant.now().toString()
            ))
        }

        val guestTime = "2026-12-31T23:59:59Z" // newer
        val accountTime = "2026-01-01T00:00:00Z"

        // Use runBlocking for suspend DAO calls
        runBlocking {
            db.settingDao().upsert(Setting(
                userId = guestId,
                darkMode = true,
                reminderEnable = true,
                reminderTime = "07:00",
                updatedAt = guestTime
            ))
            db.settingDao().upsert(Setting(
                userId = newUserId,
                darkMode = false,
                reminderEnable = false,
                reminderTime = "22:00",
                updatedAt = accountTime
            ))
        }

        syncManager.migrateFromGuestToUserAccount(guestId, newUserId)

        val setting = db.settingDao().getByUserId(newUserId)
        assertNotNull(setting)
        // Guest newer, should use guest values
        assertTrue(setting!!.darkMode)
        assertTrue(setting.reminderEnable)
        assertEquals("07:00", setting.reminderTime)
        assertEquals(guestTime, setting.updatedAt)
    }

    @Test
    fun `isRemoteNewer compares timestamps correctly`() = runTest {
        val remote = "2026-12-31T23:59:59Z"
        val local = "2026-01-01T00:00:00Z"
        assertTrue(isRemoteNewer(remote, local))

        assertFalse(isRemoteNewer(local, remote))
        assertFalse(isRemoteNewer(remote, remote))
    }

    @Test
    fun `isRemoteNewer falls back to string comparison`() = runTest {
        val remote = "invalid-timestamp-z"
        val local = "invalid-timestamp-a"
        assertTrue(isRemoteNewer(remote, local))
        assertFalse(isRemoteNewer(local, remote))
    }

    @Test
    fun `pushChangesToCloud only pushes new history entries`() = runTest {
        val userId = uniqueTestUserId
        insertDeck(userId, "deck-1", "Tổ 1")
        insertWord(userId, "word-1", "deck-1", "test")

        // Insert 2 history entries
        insertHistory(userId, "hist-1", "word-1")
        insertHistory(userId, "hist-2", "word-1")

        mockRemoteDefaults(userId)

        // Pull first
        assertTrue(syncManager.pullChangesFromCloud(userId))

        // First push - should push both
        assertTrue(syncManager.pushChangesToCloud(userId))
        Mockito.verify(mockRemote).uploadStudyHistory(
            ArgumentMatchers.anyString(),
            ArgumentMatchers.anyList()
        )

        // Second push - should push nothing
        Mockito.clearInvocations(mockRemote)
        assertTrue(syncManager.pushChangesToCloud(userId))
        Mockito.verify(mockRemote, Mockito.never()).uploadStudyHistory(ArgumentMatchers.anyString(), ArgumentMatchers.anyList())

        // Add new history
        insertHistory(userId, "hist-3", "word-1")

        // Third push - should push only new one
        Mockito.clearInvocations(mockRemote)
        assertTrue(syncManager.pushChangesToCloud(userId))
        Mockito.verify(mockRemote).uploadStudyHistory(
            ArgumentMatchers.anyString(),
            ArgumentMatchers.anyList()
        )
    }
}