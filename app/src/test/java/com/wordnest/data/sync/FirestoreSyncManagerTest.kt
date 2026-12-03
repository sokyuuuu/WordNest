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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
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
    fun `typed guest import moves decks and settings without cloud upload before Ready`() = runTest {
        val guestId = "user_default"
        val newUserId = "new-user-123"
        val sessions = kotlinx.coroutines.flow.MutableStateFlow<com.wordnest.data.auth.ReadySession?>(null)
        val gatedSync = FirestoreSyncManager(
            appContext = ApplicationProvider.getApplicationContext(),
            database = db,
            remote = mockRemote,
            activeSession = sessions,
            authenticatedUid = { newUserId },
        )
        val decisions = com.wordnest.data.auth.InMemoryGuestImportDecisionStore()
        val importer = com.wordnest.data.repository.GuestDataImportRepository(db, decisions) { "2026-12-03T10:00:00Z" }

        runBlocking {
            db.userDao().insertIfAbsent(User(userId = guestId, email = "guest@wordnest.app", displayName = "Guest", createAt = Instant.now().toString()))
            importer.ensureAccount(newUserId, displayName = "User", email = "user@wordnest.app")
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

        // Trước consent & Ready: Cloud sync bị chặn hoàn toàn.
        assertFalse(gatedSync.syncWithCloud(newUserId))
        Mockito.verify(mockRemote, Mockito.never()).uploadDecks(Mockito.anyString(), Mockito.anyList())

        // Gộp cục bộ qua GuestDataImportRepository sau khi lưu consent.
        val plan = importer.prepare(newUserId, setOf(guestId))!!
        decisions.saveIntent(plan.intent)
        assertEquals(com.wordnest.data.repository.ImportResult.Committed, importer.apply(plan) { true })

        val deck1 = db.deckDao().getByIdIncludingDeleted("deck-g1")
        val deck2 = db.deckDao().getByIdIncludingDeleted("deck-g2")
        assertNotNull(deck1)
        assertNotNull(deck2)
        assertEquals(newUserId, deck1!!.userId)
        assertEquals(newUserId, deck2!!.userId)

        val setting = db.settingDao().getByUserId(newUserId)
        assertNotNull(setting)
        assertTrue(setting!!.darkMode)
        assertTrue(setting.reminderEnable)
        assertEquals("08:00", setting.reminderTime)
        assertNull(db.settingDao().getByUserId(guestId))
    }

    @Test
    fun `typed guest import keeps newer account setting via LWW`() = runTest {
        val guestId = "user_default"
        val newUserId = "new-user-123"
        val decisions = com.wordnest.data.auth.InMemoryGuestImportDecisionStore()
        val importer = com.wordnest.data.repository.GuestDataImportRepository(db, decisions) { "2026-12-03T10:00:00Z" }

        runBlocking {
            db.userDao().insertIfAbsent(User(userId = guestId, email = "guest@wordnest.app", displayName = "Guest", createAt = Instant.now().toString()))
            db.userDao().insertIfAbsent(User(userId = newUserId, email = "user@wordnest.app", displayName = "User", createAt = Instant.now().toString()))
        }

        val guestTime = "2026-06-01T00:00:00Z"
        val accountTime = "2026-12-31T23:59:59Z"

        runBlocking {
            db.settingDao().upsert(Setting(userId = guestId, darkMode = true, reminderEnable = true, reminderTime = "07:00", updatedAt = guestTime))
            db.settingDao().upsert(Setting(userId = newUserId, darkMode = false, reminderEnable = false, reminderTime = "22:00", updatedAt = accountTime))
        }

        val plan = importer.prepare(newUserId, setOf(guestId))!!
        decisions.saveIntent(plan.intent)
        assertEquals(com.wordnest.data.repository.ImportResult.Committed, importer.apply(plan) { true })

        val setting = db.settingDao().getByUserId(newUserId)
        assertNotNull(setting)
        assertFalse(setting!!.darkMode)
        assertFalse(setting.reminderEnable)
        assertEquals("22:00", setting.reminderTime)
        assertEquals(accountTime, setting.updatedAt)
    }

    @Test
    fun `typed guest import uses guest setting when guest timestamp is newer`() = runTest {
        val guestId = "user_default"
        val newUserId = "new-user-123"
        val decisions = com.wordnest.data.auth.InMemoryGuestImportDecisionStore()
        val importer = com.wordnest.data.repository.GuestDataImportRepository(db, decisions) { "2026-12-03T10:00:00Z" }

        runBlocking {
            db.userDao().insertIfAbsent(User(userId = guestId, email = "guest@wordnest.app", displayName = "Guest", createAt = Instant.now().toString()))
            db.userDao().insertIfAbsent(User(userId = newUserId, email = "user@wordnest.app", displayName = "User", createAt = Instant.now().toString()))
        }

        val guestTime = "2026-12-31T23:59:59Z"
        val accountTime = "2026-01-01T00:00:00Z"

        runBlocking {
            db.settingDao().upsert(Setting(userId = guestId, darkMode = true, reminderEnable = true, reminderTime = "07:00", updatedAt = guestTime))
            db.settingDao().upsert(Setting(userId = newUserId, darkMode = false, reminderEnable = false, reminderTime = "22:00", updatedAt = accountTime))
        }

        val plan = importer.prepare(newUserId, setOf(guestId))!!
        decisions.saveIntent(plan.intent)
        assertEquals(com.wordnest.data.repository.ImportResult.Committed, importer.apply(plan) { true })

        val setting = db.settingDao().getByUserId(newUserId)
        assertNotNull(setting)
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

    @Test
    fun `cloned preset deck triggers auto sync push of deck and all words without history, and survives upload error on reconnect`() = runBlocking {
        val userId = uniqueTestUserId
        val sessions = kotlinx.coroutines.flow.MutableStateFlow<com.wordnest.data.auth.ReadySession?>(
            com.wordnest.data.auth.ReadySession(userId, 1L),
        )
        val connectivity = kotlinx.coroutines.flow.MutableStateFlow(false)

        val uploadedDecks = mutableMapOf<String, Deck>()
        val uploadedWords = mutableMapOf<String, Word>()
        val uploadedHistory = mutableListOf<StudyHistory>()
        var failNextUpload = true

        val fakeRemote = object : SyncRemoteDataSource {
            override suspend fun fetchDecks(userId: String): List<Deck> = uploadedDecks.values.toList()
            override suspend fun fetchWords(userId: String): List<Word> = uploadedWords.values.toList()
            override suspend fun fetchStudyHistory(userId: String): List<StudyHistory> = uploadedHistory.toList()
            override suspend fun fetchSetting(userId: String): Setting? = null
            override fun observeRemoteChanges(userId: String) = kotlinx.coroutines.flow.emptyFlow<Unit>()
            override suspend fun uploadDecks(userId: String, decks: List<Deck>) {
                if (failNextUpload) throw RuntimeException("Simulated upload failure")
                decks.forEach { uploadedDecks[it.deckId] = it }
            }
            override suspend fun uploadWords(userId: String, words: List<Word>) {
                if (failNextUpload) throw RuntimeException("Simulated upload failure")
                words.forEach { uploadedWords[it.wordId] = it }
            }
            override suspend fun uploadStudyHistory(userId: String, entries: List<StudyHistory>) {
                uploadedHistory.addAll(entries)
            }
            override suspend fun uploadSetting(userId: String, setting: Setting) = Unit
        }

        val appContext = ApplicationProvider.getApplicationContext<android.content.Context>()
        val autoSyncManager = FirestoreSyncManager(
            appContext = appContext,
            database = db,
            remote = fakeRemote,
            pushDebounceMs = 50L,
            pullDebounceMs = 50L,
            activeSession = sessions,
            authenticatedUid = { userId },
        )

        val cloner = com.wordnest.data.repository.PresetDeckCloneRepository(
            database = db,
            sessionValidator = com.wordnest.data.repository.CloneSessionValidator { uid, epoch ->
                sessions.value?.uid == uid && sessions.value?.generation == epoch
            },
        )
        val travelPreset = com.wordnest.data.seed.BundledOfficialDeckCatalog.catalogDecks().first { it.name == "Du lịch" }
        val req = cloner.buildRequest(
            snapshot = travelPreset,
            requestedName = "Du lịch",
            userId = userId,
            authEpoch = 1L,
            confirmedAt = Instant.parse("2026-12-03T10:00:00Z"),
            zoneId = java.time.ZoneOffset.UTC,
        )

        val autoSyncJob = launch(Dispatchers.Default) {
            autoSyncManager.runAutoSync(sessions, connectivity)
        }
        try {
            // 1. Clone khi đang offline -> lưu local đủ 10 từ ngay lập tức
            val createdId = (cloner.clone(req) as com.wordnest.data.repository.CloneResult.Created).deckId
            assertNotNull(db.deckDao().getById(createdId))
            assertEquals(10, db.wordDao().getWordsByDeck(createdId).size)
            assertTrue(uploadedDecks.isEmpty())

            // 2. Mạng mở lại nhưng upload lỗi -> dữ liệu local vẫn còn đủ 10 từ
            connectivity.value = true
            awaitCondition { autoSyncManager.syncError.value }
            assertNotNull(db.deckDao().getById(createdId))
            assertEquals(10, db.wordDao().getWordsByDeck(createdId).size)
            assertTrue(uploadedDecks.isEmpty())

            // 3. Mạng ổn định và reconnect -> đẩy đủ Tổ + 10 từ lên users/{uid}/decks & words, 0 history
            failNextUpload = false
            connectivity.value = false
            awaitCondition { autoSyncManager.isOffline.value }
            connectivity.value = true
            awaitCondition { uploadedDecks.containsKey(createdId) && uploadedWords.size == 10 }

            assertEquals("Du lịch", uploadedDecks[createdId]?.nameDeck)
            assertEquals(userId, uploadedDecks[createdId]?.userId)
            assertTrue(uploadedWords.values.all { it.deckId == createdId && it.status == "egg" })
            assertTrue(uploadedHistory.isEmpty())
        } finally {
            autoSyncJob.cancel()
        }
    }

    @Test
    fun `guest cloned preset deck never uploads when admission gate is closed`() = runBlocking {
        val sessions = kotlinx.coroutines.flow.MutableStateFlow<com.wordnest.data.auth.ReadySession?>(null)
        val appContext = ApplicationProvider.getApplicationContext<android.content.Context>()
        val gatedManager = FirestoreSyncManager(
            appContext = appContext,
            database = db,
            remote = mockRemote,
            activeSession = sessions,
            authenticatedUid = { null },
        )
        val cloner = com.wordnest.data.repository.PresetDeckCloneRepository(
            database = db,
            sessionValidator = com.wordnest.data.repository.CloneSessionValidator { uid, _ ->
                uid == com.wordnest.util.Constants.DEFAULT_USER_ID
            },
        )
        val travelPreset = com.wordnest.data.seed.BundledOfficialDeckCatalog.catalogDecks().first { it.name == "Du lịch" }
        val req = cloner.buildRequest(
            snapshot = travelPreset,
            requestedName = "Du lịch khách",
            userId = com.wordnest.util.Constants.DEFAULT_USER_ID,
            authEpoch = 1L,
            confirmedAt = Instant.parse("2026-12-03T10:00:00Z"),
            zoneId = java.time.ZoneOffset.UTC,
        )

        val createdId = (cloner.clone(req) as com.wordnest.data.repository.CloneResult.Created).deckId
        assertEquals(10, db.wordDao().getWordsByDeck(createdId).size)
        assertFalse(gatedManager.syncWithCloud(com.wordnest.util.Constants.DEFAULT_USER_ID))
        Mockito.verify(mockRemote, Mockito.never()).uploadDecks(ArgumentMatchers.anyString(), ArgumentMatchers.anyList())
        Mockito.verify(mockRemote, Mockito.never()).uploadWords(ArgumentMatchers.anyString(), ArgumentMatchers.anyList())
    }

    @Test
    fun `srs offline review syncs easeFactor and deterministic entryId on reconnect and preserves LWW`() = runBlocking {
        val userId = uniqueTestUserId
        val uploadedWords = mutableMapOf<String, Word>()
        val uploadedHistory = mutableMapOf<String, StudyHistory>()

        val fakeRemote = object : SyncRemoteDataSource {
            var remoteWords: List<Word> = emptyList()
            var remoteHistory: List<StudyHistory> = emptyList()
            override suspend fun fetchDecks(userId: String): List<Deck> = emptyList()
            override suspend fun fetchWords(userId: String): List<Word> = remoteWords
            override suspend fun fetchStudyHistory(userId: String): List<StudyHistory> = remoteHistory
            override suspend fun fetchSetting(userId: String): Setting? = null
            override fun observeRemoteChanges(userId: String): kotlinx.coroutines.flow.Flow<Unit> = kotlinx.coroutines.flow.emptyFlow()
            override suspend fun uploadDecks(userId: String, decks: List<Deck>) = Unit
            override suspend fun uploadWords(userId: String, words: List<Word>) {
                words.forEach { uploadedWords[it.wordId] = it }
            }
            override suspend fun uploadStudyHistory(userId: String, entries: List<StudyHistory>) {
                entries.forEach { uploadedHistory[it.entryId] = it }
            }
            override suspend fun uploadSetting(userId: String, setting: Setting) = Unit
        }

        val appContext = ApplicationProvider.getApplicationContext<android.content.Context>()
        val manager = FirestoreSyncManager(appContext = appContext, database = db, remote = fakeRemote)

        insertDeck(userId, "d-srs", "Tổ SRS", "2026-05-01T08:00:00Z")
        db.wordDao().insert(
            Word(
                wordId = "w-srs-1",
                deckId = "d-srs",
                term = "eagle",
                meaning = "đại bàng",
                status = "bird",
                correctStreak = 4,
                wrongCount = 1,
                intervalDays = 21,
                nextReviewAt = "2026-05-10",
                lastReviewedAt = "2026-04-19T08:00:00Z",
                createAt = "2026-04-01T08:00:00Z",
                updatedAt = "2026-04-19T08:00:00Z",
                easeFactor = 2.5,
            ),
        )

        // 1. Chấm câu sai ngoại tuyến qua StudyReviewRepository -> lưu cục bộ EF 1.96 + entryId xác định
        val reviewRepo = com.wordnest.data.repository.StudyReviewRepository(db)
        val answer = com.wordnest.data.study.ReviewAnswer(
            sessionId = "offline-sess-1",
            wordId = "w-srs-1",
            mode = com.wordnest.data.study.StudySessionMode.FLASHCARD,
            result = com.wordnest.data.study.AnswerOutcome.WRONG,
            reviewedAt = Instant.parse("2026-05-10T10:00:00Z"),
            today = java.time.LocalDate.of(2026, 5, 10),
            zoneId = java.time.ZoneOffset.UTC,
            userId = userId,
        )
        val commit = reviewRepo.recordAnswer(answer)
        assertTrue(commit is com.wordnest.data.study.ReviewCommitResult.Committed)

        // 2. Online trở lại -> sync đẩy đủ tiến độ SRS + easeFactor 1.96 + đúng entryId xác định
        assertTrue(manager.syncWithCloud(userId))
        val pushedWord = uploadedWords["w-srs-1"]
        assertNotNull(pushedWord)
        assertEquals("chick", pushedWord!!.status)
        assertEquals(0, pushedWord.correctStreak)
        assertEquals(2, pushedWord.wrongCount)
        assertEquals(1, pushedWord.intervalDays)
        assertEquals("2026-05-11", pushedWord.nextReviewAt)
        assertEquals(1.96, pushedWord.easeFactor, 0.0001)
        assertTrue(uploadedHistory.containsKey(answer.entryId))

        // 3. Pull lại cùng entryId từ Cloud không sinh trùng lịch sử
        fakeRemote.remoteHistory = listOf(uploadedHistory[answer.entryId]!!)
        assertTrue(manager.pullChangesFromCloud(userId))
        assertEquals(1, db.studyHistoryDao().getAllHistoryByUser(userId).size)

        // 4. Client cũ (thiếu easeFactor) ghi bản mới hơn lên Cloud -> decoder chuẩn hóa EF = 2.5 và LWW áp vào Room
        val legacyDecoded = FirestoreSrsMapper.decodeWord(
            docId = "w-srs-1",
            data = mapOf(
                "wordId" to "w-srs-1",
                "deckId" to "d-srs",
                "term" to "eagle",
                "meaning" to "đại bàng",
                "status" to "chick",
                "correctStreak" to 1L,
                "wrongCount" to 2L,
                "intervalDays" to 1L,
                "nextReviewAt" to "2026-05-12",
                "lastReviewedAt" to "2026-05-11T09:00:00Z",
                "createAt" to "2026-04-01T08:00:00Z",
                "updatedAt" to "2026-05-11T09:00:00Z",
                "deleted" to false,
            ),
        )!!
        assertEquals(2.5, legacyDecoded.easeFactor, 0.0001)
        fakeRemote.remoteWords = listOf(legacyDecoded)
        assertTrue(manager.pullChangesFromCloud(userId))

        val merged = db.wordDao().getById("w-srs-1")!!
        assertEquals("2026-05-12", merged.nextReviewAt)
        assertEquals(1, merged.correctStreak)
        assertEquals(2.5, merged.easeFactor, 0.0001)
    }

    @Test
    fun `runInBackground cancels active work on A to null and offline pauses sync without error`() = runBlocking {
        val uidA = uniqueTestUserId
        val uidB = "user-b-sync-switch"
        db.userDao().insertIfAbsent(User(userId = uidB, email = "b-sync@example.com", createAt = Instant.now().toString()))
        val sessions = kotlinx.coroutines.flow.MutableStateFlow<com.wordnest.data.auth.ReadySession?>(
            com.wordnest.data.auth.ReadySession(uidA, 1L),
        )
        val sdkUid = java.util.concurrent.atomic.AtomicReference(uidA)
        val online = kotlinx.coroutines.flow.MutableStateFlow(false)
        val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
        val started = java.util.concurrent.atomic.AtomicBoolean(false)
        val fetchesByUser = java.util.concurrent.ConcurrentHashMap<String, Int>()
        val remote = object : SyncRemoteDataSource {
            override suspend fun fetchDecks(userId: String): List<Deck> {
                fetchesByUser.merge(userId, 1, Int::plus)
                return emptyList()
            }
            override suspend fun fetchWords(userId: String) = emptyList<Word>()
            override suspend fun fetchStudyHistory(userId: String) = emptyList<StudyHistory>()
            override suspend fun fetchSetting(userId: String): Setting? = null
            override fun observeRemoteChanges(userId: String) = kotlinx.coroutines.flow.emptyFlow<Unit>()
            override suspend fun uploadDecks(userId: String, decks: List<Deck>) = Unit
            override suspend fun uploadWords(userId: String, words: List<Word>) = Unit
            override suspend fun uploadStudyHistory(userId: String, entries: List<StudyHistory>) = Unit
            override suspend fun uploadSetting(userId: String, setting: Setting) = Unit
        }
        val manager = FirestoreSyncManager(
            appContext = ApplicationProvider.getApplicationContext(),
            database = db,
            remote = remote,
            pushDebounceMs = 0L,
            pullDebounceMs = 0L,
            activeSession = sessions,
            authenticatedUid = { sdkUid.get() },
        )

        val autoSyncJob = launch(Dispatchers.Default) { manager.runAutoSync(sessions, online) }
        try {
            // Ngoại tuyến: đánh dấu isOffline=true, không đẩy/kéo Cloud và không báo lỗi sync.
            awaitCondition { manager.isOffline.value }
            assertEquals(0, fetchesByUser[uidA] ?: 0)
            assertFalse(manager.syncError.value)

            // Tác vụ chủ động qua runInBackground bị hủy ngay khi A -> null.
            manager.runInBackground {
                started.set(true)
                try {
                    kotlinx.coroutines.awaitCancellation()
                } finally {
                    cancelled.set(true)
                }
            }
            awaitCondition { started.get() }
            sessions.value = null
            awaitCondition { cancelled.get() }

            // Online trở lại với tài khoản B (generation mới): đồng bộ chỉ chạy cho B.
            sdkUid.set(uidB)
            online.value = true
            sessions.value = com.wordnest.data.auth.ReadySession(uidB, 2L)
            awaitCondition { (fetchesByUser[uidB] ?: 0) >= 1 }
            assertEquals(0, fetchesByUser[uidA] ?: 0)
        } finally {
            autoSyncJob.cancel()
        }
    }
}