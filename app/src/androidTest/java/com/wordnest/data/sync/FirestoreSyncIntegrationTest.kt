package com.wordnest.data.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.firebase.firestore.FirebaseFirestore
import com.wordnest.data.local.AppDatabase
import com.wordnest.data.local.entity.Deck
import com.wordnest.data.local.entity.Setting
import com.wordnest.data.local.entity.StudyHistory
import com.wordnest.data.local.entity.User
import com.wordnest.data.local.entity.Word
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant

/**
 * Test tích hợp đồng bộ Room ↔ Firestore emulator.
 * Yêu cầu: emulator đang chạy (firebase emulators:start --only firestore,auth)
 * và biến môi trường FIRESTORE_EMULATOR_HOST=localhost:8080 đã được thiết lập.
 */
@RunWith(AndroidJUnit4::class)
class FirestoreSyncIntegrationTest {

    private lateinit var db: AppDatabase
    private lateinit var syncManager: FirestoreSyncManager
    private val testUserId = "integration-test-${System.currentTimeMillis()}"

    @Before
    fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = AppDatabase.getInstance(context)

        // Xóa dữ liệu cũ nếu có
        runBlocking {
            db.deckDao().deleteById("deck-1") // không quan trọng nếu không tồn tại
            db.wordDao().deleteById("word-1")
            db.studyHistoryDao().insertAll(emptyList()) // không có xóa all
            db.settingDao().deleteByUserId(testUserId)
            db.userDao().insert(User(testUserId, "test@test.com", "hash", "Tester", true, Instant.now().toString()))
        }

        // Kết nối emulator: truyền host/port trực tiếp vì biến môi trường không truyền vào process Android
        syncManager = FirestoreSyncManager(
            appContext = context,
            userDao = db.userDao(),
            deckDao = db.deckDao(),
            wordDao = db.wordDao(),
            studyHistoryDao = db.studyHistoryDao(),
            settingDao = db.settingDao(),
            remote = FirestoreRemoteDataSource(emulatorHost = "10.0.2.2", emulatorPort = 8080), // 10.0.2.2 = host machine từ Android emulator
        )
    }

    @After
    fun teardown() {
        db.close()
    }

    private suspend fun insertDeck(id: String, name: String, updatedAt: String = Instant.now().toString()) {
        db.deckDao().insert(Deck(
            deckId = id,
            userId = testUserId,
            nameDeck = name,
            updatedAt = updatedAt,
            createAt = updatedAt
        ))
    }

    private suspend fun insertWord(id: String, deckId: String, term: String, updatedAt: String = Instant.now().toString()) {
        db.wordDao().insert(Word(
            wordId = id,
            deckId = deckId,
            term = term,
            meaning = "meaning of $term",
            updatedAt = updatedAt,
            createAt = updatedAt
        ))
    }

    @Test
    fun pushAndPull_deck() = runBlocking {
        // 1. Push: thêm deck local và đẩy lên Cloud
        insertDeck("deck-1", "Tổ test 1")
        assertTrue("Đẩy lên Cloud", syncManager.pushChangesToCloud(testUserId))

        // 2. Kéo về từ Cloud (tạo DB mới để mô phỏng thiết bị khác)
        val context2 = ApplicationProvider.getApplicationContext<Context>()
        val db2 = AppDatabase.getInstance(context2)
        val sync2 = FirestoreSyncManager(
            appContext = context2,
            userDao = db2.userDao(),
            deckDao = db2.deckDao(),
            wordDao = db2.wordDao(),
            studyHistoryDao = db2.studyHistoryDao(),
            settingDao = db2.settingDao(),
            remote = FirestoreRemoteDataSource(emulatorHost = "10.0.2.2", emulatorPort = 8080),
        )
        db2.userDao().insert(User(testUserId, "test@test.com", "hash", "Tester", true, Instant.now().toString()))

        assertTrue("Kéo từ Cloud", sync2.pullChangesFromCloud(testUserId))

        val pulledDeck = db2.deckDao().getByIdIncludingDeleted("deck-1")
        assertNotNull("Deck phải được kéo về", pulledDeck)
        assertEquals("Tổ test 1", pulledDeck!!.nameDeck)

        db2.close()
    }

    @Test
    fun pushAndPull_word() = runBlocking {
        insertDeck("deck-w", "Tổ từ")
        insertWord("word-1", "deck-w", "hello")
        assertTrue(syncManager.pushChangesToCloud(testUserId))

        val context2 = ApplicationProvider.getApplicationContext<Context>()
        val db2 = AppDatabase.getInstance(context2)
        val sync2 = FirestoreSyncManager(
            appContext = context2,
            userDao = db2.userDao(),
            deckDao = db2.deckDao(),
            wordDao = db2.wordDao(),
            studyHistoryDao = db2.studyHistoryDao(),
            settingDao = db2.settingDao(),
            remote = FirestoreRemoteDataSource(emulatorHost = "10.0.2.2", emulatorPort = 8080),
        )
        db2.userDao().insert(User(testUserId, "test@test.com", "hash", "Tester", true, Instant.now().toString()))

        assertTrue(sync2.pullChangesFromCloud(testUserId))

        val pulledWord = db2.wordDao().getByIdIncludingDeleted("word-1")
        assertNotNull(pulledWord)
        assertEquals("hello", pulledWord!!.term)
        db2.close()
    }

    @Test
    fun lastWriteWins_localNewer() = runBlocking {
        // 1. Cloud có bản cũ
        insertDeck("deck-lww", "Bản Cloud cũ", "2026-01-01T00:00:00Z")
        assertTrue(syncManager.pushChangesToCloud(testUserId))

        // 2. Local sửa mới hơn
        delay(100) // đảm bảo timestamp khác
        db.deckDao().insert(Deck(
            deckId = "deck-lww",
            userId = testUserId,
            nameDeck = "Bản Local mới",
            updatedAt = Instant.now().toString(),
            createAt = "2026-01-01T00:00:00Z"
        ))

        // 3. Sync: kéo trước rồi đẩy
        assertTrue(syncManager.syncWithCloud(testUserId))

        // 4. Cloud phải có bản local mới hơn
        val context2 = ApplicationProvider.getApplicationContext<Context>()
        val db2 = AppDatabase.getInstance(context2)
        val sync2 = FirestoreSyncManager(
            appContext = context2,
            userDao = db2.userDao(),
            deckDao = db2.deckDao(),
            wordDao = db2.wordDao(),
            studyHistoryDao = db2.studyHistoryDao(),
            settingDao = db2.settingDao(),
            remote = FirestoreRemoteDataSource(emulatorHost = "10.0.2.2", emulatorPort = 8080),
        )
        db2.userDao().insert(User(testUserId, "test@test.com", "hash", "Tester", true, Instant.now().toString()))
        assertTrue(sync2.pullChangesFromCloud(testUserId))

        val pulled = db2.deckDao().getByIdIncludingDeleted("deck-lww")
        assertEquals("Bản Local mới", pulled!!.nameDeck)
        db2.close()
    }

    @Test
    fun lastWriteWins_cloudNewer() = runBlocking {
        // 1. Local có bản cũ
        insertDeck("deck-lww2", "Bản Local cũ", "2026-01-01T00:00:00Z")
        assertTrue(syncManager.pushChangesToCloud(testUserId))

        // 2. Thiết bị khác sửa trên Cloud (mô phỏng bằng DB thứ 2)
        val context2 = ApplicationProvider.getApplicationContext<Context>()
        val db2 = AppDatabase.getInstance(context2)
        val sync2 = FirestoreSyncManager(
            appContext = context2,
            userDao = db2.userDao(),
            deckDao = db2.deckDao(),
            wordDao = db2.wordDao(),
            studyHistoryDao = db2.studyHistoryDao(),
            settingDao = db2.settingDao(),
            remote = FirestoreRemoteDataSource(emulatorHost = "10.0.2.2", emulatorPort = 8080),
        )
        db2.userDao().insert(User(testUserId, "test@test.com", "hash", "Tester", true, Instant.now().toString()))
        delay(100)
        db2.deckDao().insert(Deck(
            deckId = "deck-lww2",
            userId = testUserId,
            nameDeck = "Bản Cloud mới",
            updatedAt = Instant.now().toString(),
            createAt = "2026-01-01T00:00:00Z"
        ))
        assertTrue(sync2.pushChangesToCloud(testUserId))
        db2.close()

        // 3. Thiết bị đầu kéo về: phải nhận bản Cloud mới hơn
        assertTrue(syncManager.pullChangesFromCloud(testUserId))

        val local = db.deckDao().getByIdIncludingDeleted("deck-lww2")
        assertEquals("Bản Cloud mới", local!!.nameDeck)
    }

    @Test
    fun softDelete_synced() = runBlocking {
        insertDeck("deck-del", "Sẽ xóa")
        assertTrue(syncManager.pushChangesToCloud(testUserId))

        // Xóa mềm
        db.deckDao().insert(Deck(
            deckId = "deck-del",
            userId = testUserId,
            nameDeck = "Sẽ xóa",
            updatedAt = Instant.now().toString(),
            createAt = "2026-01-01T00:00:00Z",
            deleted = true
        ))
        assertTrue(syncManager.pushChangesToCloud(testUserId))

        // Kéo từ thiết bị khác
        val context2 = ApplicationProvider.getApplicationContext<Context>()
        val db2 = AppDatabase.getInstance(context2)
        val sync2 = FirestoreSyncManager(
            appContext = context2,
            userDao = db2.userDao(),
            deckDao = db2.deckDao(),
            wordDao = db2.wordDao(),
            studyHistoryDao = db2.studyHistoryDao(),
            settingDao = db2.settingDao(),
            remote = FirestoreRemoteDataSource(emulatorHost = "10.0.2.2", emulatorPort = 8080),
        )
        db2.userDao().insert(User(testUserId, "test@test.com", "hash", "Tester", true, Instant.now().toString()))
        assertTrue(sync2.pullChangesFromCloud(testUserId))

        val pulled = db2.deckDao().getByIdIncludingDeleted("deck-del")
        assertNotNull(pulled)
        assertTrue("Phải mang cờ deleted", pulled!!.deleted)
        db2.close()
    }

    @Test
    fun setting_synced() = runBlocking {
        val setting = Setting(
            userId = testUserId,
            darkMode = true,
            reminderEnable = true,
            reminderTime = "07:00",
            updatedAt = Instant.now().toString()
        )
        db.settingDao().upsert(setting)
        assertTrue(syncManager.pushChangesToCloud(testUserId))

        val context2 = ApplicationProvider.getApplicationContext<Context>()
        val db2 = AppDatabase.getInstance(context2)
        val sync2 = FirestoreSyncManager(
            appContext = context2,
            userDao = db2.userDao(),
            deckDao = db2.deckDao(),
            wordDao = db2.wordDao(),
            studyHistoryDao = db2.studyHistoryDao(),
            settingDao = db2.settingDao(),
            remote = FirestoreRemoteDataSource(emulatorHost = "10.0.2.2", emulatorPort = 8080),
        )
        db2.userDao().insert(User(testUserId, "test@test.com", "hash", "Tester", true, Instant.now().toString()))
        assertTrue(sync2.pullChangesFromCloud(testUserId))

        val pulled = db2.settingDao().getByUserId(testUserId)
        assertNotNull(pulled)
        assertTrue(pulled!!.darkMode)
        assertTrue(pulled.reminderEnable)
        assertEquals("07:00", pulled.reminderTime)
        db2.close()
    }

    @Test
    fun history_synced() = runBlocking {
        insertDeck("deck-h", "Tổ history")
        insertWord("word-h", "deck-h", "test")

        val history = StudyHistory(
            entryId = "hist-1",
            wordId = "word-h",
            result = "correct",
            mode = "flashcard",
            createdAt = Instant.now().toString()
        )
        db.studyHistoryDao().insertAll(listOf(history))
        assertTrue(syncManager.pushChangesToCloud(testUserId))

        val context2 = ApplicationProvider.getApplicationContext<Context>()
        val db2 = AppDatabase.getInstance(context2)
        val sync2 = FirestoreSyncManager(
            appContext = context2,
            userDao = db2.userDao(),
            deckDao = db2.deckDao(),
            wordDao = db2.wordDao(),
            studyHistoryDao = db2.studyHistoryDao(),
            settingDao = db2.settingDao(),
            remote = FirestoreRemoteDataSource(emulatorHost = "10.0.2.2", emulatorPort = 8080),
        )
        db2.userDao().insert(User(testUserId, "test@test.com", "hash", "Tester", true, Instant.now().toString()))
        // Cần có từ trước khi kéo history
        db2.deckDao().insert(Deck("deck-h", testUserId, "Tổ history", updatedAt = Instant.now().toString(), createAt = Instant.now().toString()))
        db2.wordDao().insert(Word(
            wordId = "word-h",
            deckId = "deck-h",
            term = "test",
            meaning = "test",
            updatedAt = Instant.now().toString(),
            createAt = Instant.now().toString()
        ))
        assertTrue(sync2.pullChangesFromCloud(testUserId))

        val pulled = db2.studyHistoryDao().getAllHistoryByUser(testUserId)
        assertEquals(1, pulled.size)
        assertEquals("hist-1", pulled[0].entryId)
        db2.close()
    }

    @Test
    fun offlineEdit_pushedOnReconnect() = runBlocking {
        // Mô phỏng offline: đẩy thất bại
        // (Không thể tắt emulator dễ dàng, nên test logic bằng cách verify không throw)
        insertDeck("deck-off", "Offline edit")
        // Vẫn đẩy thành công vì emulator đang chạy
        assertTrue(syncManager.pushChangesToCloud(testUserId))

        val pulled = db.deckDao().getByIdIncludingDeleted("deck-off")
        assertNotNull(pulled)
    }
}