package com.wordnest.data.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.wordnest.BaseDbTest
import com.wordnest.data.local.entity.Deck
import com.wordnest.data.local.entity.Setting
import com.wordnest.data.local.entity.StudyHistory
import com.wordnest.data.local.entity.User
import com.wordnest.data.local.entity.Word
import com.wordnest.util.Constants
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Kiểm thử logic đồng bộ (push/pull/gộp/xoá mềm) với Room in-memory và một nguồn Cloud giả lập,
 * không phụ thuộc Firestore thật.
 */
@RunWith(RobolectricTestRunner::class)
class FirestoreSyncManagerTest : BaseDbTest() {

    private lateinit var remote: FakeSyncRemoteDataSource
    private lateinit var manager: FirestoreSyncManager

    @Before
    fun setUpManager() {
        remote = FakeSyncRemoteDataSource()
        manager = FirestoreSyncManager(
            appContext = ApplicationProvider.getApplicationContext<Context>(),
            userDao = db.userDao(),
            deckDao = db.deckDao(),
            wordDao = db.wordDao(),
            studyHistoryDao = db.studyHistoryDao(),
            settingDao = db.settingDao(),
            remote = remote,
        )
    }

    // region Đẩy dữ liệu lên Cloud

    @Test
    fun push_uploadsDecksAndWords_includingSoftDeleted() = runBlocking {
        db.deckDao().insert(deck("d1", updatedAt = "2026-01-01T00:00:00Z"))
        db.deckDao().insert(deck("d2", updatedAt = "2026-01-02T00:00:00Z", deleted = true))
        db.wordDao().insert(word("w1", "d1", updatedAt = "2026-01-01T00:00:00Z"))
        db.wordDao().insert(word("w2", "d2", updatedAt = "2026-01-02T00:00:00Z", deleted = true))

        manager.pushChangesToCloud(testUserId)

        assertEquals(setOf("d1", "d2"), remote.decks.keys)
        assertFalse(remote.decks.getValue("d1").deleted)
        assertTrue("Tổ đã xoá mềm vẫn phải được đẩy lên Cloud", remote.decks.getValue("d2").deleted)

        assertEquals(setOf("w1", "w2"), remote.words.keys)
        assertTrue("Từ đã xoá mềm vẫn phải được đẩy lên Cloud", remote.words.getValue("w2").deleted)
        assertFalse(manager.isSyncing.value)
    }

    @Test
    fun push_onlyUploadsRecordsOfGivenAccount() = runBlocking {
        db.userDao().insert(User(userId = "other-user", email = "other@wordnest.app", createAt = "2026-01-01T00:00:00Z"))
        db.deckDao().insert(deck("d-mine", updatedAt = "2026-01-01T00:00:00Z"))
        db.deckDao().insert(deck("d-other", userId = "other-user", updatedAt = "2026-01-01T00:00:00Z"))

        manager.pushChangesToCloud(testUserId)

        assertEquals(setOf("d-mine"), remote.decks.keys)
    }

    // endregion

    // region Kéo dữ liệu từ Cloud

    @Test
    fun pull_insertsRecordsMissingLocally() = runBlocking {
        remote.decks["d1"] = deck("d1", name = "Từ Cloud", updatedAt = "2026-01-01T00:00:00Z")
        remote.words["w1"] = word("w1", "d1", updatedAt = "2026-01-01T00:00:00Z")

        manager.pullChangesFromCloud(testUserId)

        val localDeck = db.deckDao().getByIdIncludingDeleted("d1")
        assertNotNull(localDeck)
        assertEquals("Từ Cloud", localDeck!!.nameDeck)
        assertNotNull(db.wordDao().getByIdIncludingDeleted("w1"))
        assertFalse(manager.isSyncing.value)
    }

    @Test
    fun pull_overwritesOlderLocalRecords() = runBlocking {
        db.deckDao().insert(deck("d1", name = "Bản cũ", updatedAt = "2026-01-01T00:00:00Z"))
        db.wordDao().insert(word("w1", "d1", term = "cũ", updatedAt = "2026-01-01T00:00:00Z"))
        remote.decks["d1"] = deck("d1", name = "Bản mới", updatedAt = "2026-02-01T00:00:00Z")
        remote.words["w1"] = word("w1", "d1", term = "mới", updatedAt = "2026-02-01T00:00:00Z")

        manager.pullChangesFromCloud(testUserId)

        assertEquals("Bản mới", db.deckDao().getByIdIncludingDeleted("d1")!!.nameDeck)
        assertEquals("mới", db.wordDao().getByIdIncludingDeleted("w1")!!.term)
    }

    @Test
    fun pull_keepsNewerLocalRecords() = runBlocking {
        db.deckDao().insert(deck("d1", name = "Bản local mới", updatedAt = "2026-03-01T00:00:00Z"))
        db.wordDao().insert(word("w1", "d1", term = "local mới", updatedAt = "2026-03-01T00:00:00Z"))
        remote.decks["d1"] = deck("d1", name = "Bản Cloud cũ", updatedAt = "2026-01-01T00:00:00Z")
        remote.words["w1"] = word("w1", "d1", term = "cloud cũ", updatedAt = "2026-01-01T00:00:00Z")

        manager.pullChangesFromCloud(testUserId)

        assertEquals("Bản local mới", db.deckDao().getByIdIncludingDeleted("d1")!!.nameDeck)
        assertEquals("local mới", db.wordDao().getByIdIncludingDeleted("w1")!!.term)
    }

    @Test
    fun pull_appliesSoftDeleteFromCloud() = runBlocking {
        db.deckDao().insert(deck("d1", updatedAt = "2026-01-01T00:00:00Z"))
        db.wordDao().insert(word("w1", "d1", updatedAt = "2026-01-01T00:00:00Z"))
        remote.decks["d1"] = deck("d1", updatedAt = "2026-02-01T00:00:00Z", deleted = true)
        remote.words["w1"] = word("w1", "d1", updatedAt = "2026-02-01T00:00:00Z", deleted = true)

        manager.pullChangesFromCloud(testUserId)

        assertTrue(db.deckDao().getByIdIncludingDeleted("d1")!!.deleted)
        assertTrue(db.wordDao().getByIdIncludingDeleted("w1")!!.deleted)
        // Bản ghi đã xoá mềm không hiện ở truy vấn thường.
        assertNull(db.deckDao().getById("d1"))
        assertNull(db.wordDao().getById("w1"))
    }

    @Test
    fun pull_doesNotThrow_whenCloudUnavailable() = runBlocking {
        remote.failFetch = true

        manager.pullChangesFromCloud(testUserId)

        assertFalse(manager.isSyncing.value)
    }

    // endregion

    // region Gộp dữ liệu khách vào tài khoản

    @Test
    fun migrate_movesGuestDecksToAccount() = runBlocking {
        insertGuest()
        db.deckDao().insert(deck("guest-d", userId = Constants.DEFAULT_USER_ID, updatedAt = "2026-01-01T00:00:00Z"))
        db.wordDao().insert(word("guest-w", "guest-d", updatedAt = "2026-01-01T00:00:00Z"))

        manager.migrateFromGuestToUserAccount(
            oldUserId = Constants.DEFAULT_USER_ID,
            newUserId = testUserId,
        )

        assertEquals(testUserId, db.deckDao().getByIdIncludingDeleted("guest-d")!!.userId)
        assertTrue(db.deckDao().getAllDecksByUser(Constants.DEFAULT_USER_ID).isEmpty())
        // Từ đi theo Tổ vì chỉ tham chiếu deck_id.
        assertNotNull(db.wordDao().getByIdIncludingDeleted("guest-w"))
    }

    @Test
    fun migrate_createsUserRowForAccount() = runBlocking {
        val newUserId = "new-account-uid"

        manager.migrateFromGuestToUserAccount(newUserId = newUserId)

        assertNotNull(db.userDao().getById(newUserId))
    }

    @Test
    fun keepSeparate_guestDeckDoesNotAppearForAccount() = runBlocking {
        insertGuest()
        db.deckDao().insert(deck("guest-d", userId = Constants.DEFAULT_USER_ID, updatedAt = "2026-01-01T00:00:00Z"))

        assertTrue(db.deckDao().getAllDecksByUser(testUserId).isEmpty())
        assertEquals(listOf("guest-d"), db.deckDao().getAllDecksByUser(Constants.DEFAULT_USER_ID).map { it.deckId })
    }

    // endregion

    // region Lịch sử học

    @Test
    fun push_onlyUploadsStudyHistoryOfGivenAccount() = runBlocking {
        insertOtherAccountWithWord("other-w")
        db.deckDao().insert(deck("d1", updatedAt = "2026-01-01T00:00:00Z"))
        db.wordDao().insert(word("w1", "d1", updatedAt = "2026-01-01T00:00:00Z"))
        db.studyHistoryDao().record(history("h-mine", "w1"))
        db.studyHistoryDao().record(history("h-other", "other-w"))

        manager.pushChangesToCloud(testUserId)

        assertEquals(setOf("h-mine"), remote.history.keys)
    }

    @Test
    fun push_uploadOnlyNewHistory_onSubsequentPushes() = runBlocking {
        db.deckDao().insert(deck("d1", updatedAt = "2026-01-01T00:00:00Z"))
        db.wordDao().insert(word("w1", "d1", updatedAt = "2026-01-01T00:00:00Z"))
        db.studyHistoryDao().record(history("h1", "w1"))
        manager.pushChangesToCloud(testUserId)

        db.studyHistoryDao().record(history("h2", "w1"))
        manager.pushChangesToCloud(testUserId)

        assertEquals(listOf("h2"), remote.uploadedHistoryBatches.last().map { it.entryId })
        assertEquals(setOf("h1", "h2"), remote.history.keys)
    }

    @Test
    fun pull_insertsStudyHistoryForExistingWord() = runBlocking {
        db.deckDao().insert(deck("d1", updatedAt = "2026-01-01T00:00:00Z"))
        db.wordDao().insert(word("w1", "d1", updatedAt = "2026-01-01T00:00:00Z"))
        remote.history["h1"] = history("h1", "w1")

        manager.pullChangesFromCloud(testUserId)
        manager.pullChangesFromCloud(testUserId)

        val entries = db.studyHistoryDao().getByWordId("w1")
        assertEquals(listOf("h1"), entries.map { it.entryId })
    }

    @Test
    fun pull_skipsStudyHistoryForUnknownWord() = runBlocking {
        db.deckDao().insert(deck("d1", updatedAt = "2026-01-01T00:00:00Z"))
        remote.history["h-missing"] = history("h-missing", "khong-co-tren-may")

        manager.pullChangesFromCloud(testUserId)

        assertEquals(0, db.studyHistoryDao().countAll())
    }

    @Test
    fun migrate_guestStudyHistoryFollowsWordToAccount() = runBlocking {
        insertGuest()
        db.deckDao().insert(deck("guest-d", userId = Constants.DEFAULT_USER_ID, updatedAt = "2026-01-01T00:00:00Z"))
        db.wordDao().insert(word("guest-w", "guest-d", updatedAt = "2026-01-01T00:00:00Z"))
        db.studyHistoryDao().record(history("guest-h", "guest-w"))

        manager.migrateFromGuestToUserAccount(
            oldUserId = Constants.DEFAULT_USER_ID,
            newUserId = testUserId,
        )

        assertEquals(
            listOf("guest-h"),
            db.studyHistoryDao().getAllHistoryByUser(testUserId).map { it.entryId },
        )
        assertTrue(db.studyHistoryDao().getAllHistoryByUser(Constants.DEFAULT_USER_ID).isEmpty())
    }

    // endregion

    // region Cài đặt

    @Test
    fun push_uploadsAccountSetting() = runBlocking {
        db.settingDao().upsert(setting(darkMode = true, updatedAt = "2026-05-01T00:00:00Z"))

        manager.pushChangesToCloud(testUserId)

        val uploaded = remote.settings.getValue(testUserId)
        assertTrue(uploaded.darkMode)
        assertEquals("2026-05-01T00:00:00Z", uploaded.updatedAt)
    }

    @Test
    fun pull_insertsRemoteSetting() = runBlocking {
        remote.settings[testUserId] = setting(
            darkMode = true,
            reminderEnable = true,
            updatedAt = "2026-05-01T00:00:00Z",
        )

        manager.pullChangesFromCloud(testUserId)

        val local = db.settingDao().getByUserId(testUserId)!!
        assertTrue(local.darkMode)
        assertTrue(local.reminderEnable)
        assertEquals(testUserId, local.userId)
    }

    @Test
    fun pull_keepsNewerLocalSetting() = runBlocking {
        db.settingDao().upsert(setting(darkMode = false, updatedAt = "2026-06-01T00:00:00Z"))
        remote.settings[testUserId] = setting(darkMode = true, updatedAt = "2026-01-01T00:00:00Z")

        manager.pullChangesFromCloud(testUserId)

        assertFalse(db.settingDao().getByUserId(testUserId)!!.darkMode)
    }

    @Test
    fun pull_overwritesOlderLocalSetting() = runBlocking {
        db.settingDao().upsert(setting(darkMode = false, updatedAt = "2026-01-01T00:00:00Z"))
        remote.settings[testUserId] = setting(darkMode = true, updatedAt = "2026-06-01T00:00:00Z")

        manager.pullChangesFromCloud(testUserId)

        assertTrue(db.settingDao().getByUserId(testUserId)!!.darkMode)
    }

    @Test
    fun pull_assignsSettingToAccountFromPath() = runBlocking {
        remote.settings[testUserId] = setting(userId = "uid-khac", updatedAt = "2026-05-01T00:00:00Z")

        manager.pullChangesFromCloud(testUserId)

        assertEquals(testUserId, db.settingDao().getByUserId(testUserId)!!.userId)
    }

    @Test
    fun migrate_movesGuestSettingToAccount() = runBlocking {
        insertGuest()
        db.settingDao().upsert(setting(userId = Constants.DEFAULT_USER_ID, darkMode = true))

        manager.migrateFromGuestToUserAccount(
            oldUserId = Constants.DEFAULT_USER_ID,
            newUserId = testUserId,
        )

        assertNull(db.settingDao().getByUserId(Constants.DEFAULT_USER_ID))
        assertTrue(db.settingDao().getByUserId(testUserId)!!.darkMode)
    }

    @Test
    fun migrate_keepsNewerAccountSetting() = runBlocking {
        insertGuest()
        db.settingDao().upsert(setting(darkMode = false, updatedAt = "2026-06-01T00:00:00Z"))
        db.settingDao().upsert(
            setting(userId = Constants.DEFAULT_USER_ID, darkMode = true, updatedAt = "2026-01-01T00:00:00Z")
        )

        manager.migrateFromGuestToUserAccount(
            oldUserId = Constants.DEFAULT_USER_ID,
            newUserId = testUserId,
        )

        assertFalse(db.settingDao().getByUserId(testUserId)!!.darkMode)
        assertNull(db.settingDao().getByUserId(Constants.DEFAULT_USER_ID))
    }

    @Test
    fun migrate_appliesNewerGuestSetting() = runBlocking {
        insertGuest()
        db.settingDao().upsert(setting(darkMode = false, updatedAt = "2026-01-01T00:00:00Z"))
        db.settingDao().upsert(
            setting(userId = Constants.DEFAULT_USER_ID, darkMode = true, updatedAt = "2026-06-01T00:00:00Z")
        )

        manager.migrateFromGuestToUserAccount(
            oldUserId = Constants.DEFAULT_USER_ID,
            newUserId = testUserId,
        )

        assertTrue(db.settingDao().getByUserId(testUserId)!!.darkMode)
        assertNull(db.settingDao().getByUserId(Constants.DEFAULT_USER_ID))
    }

    @Test
    fun keepSeparate_guestSettingDoesNotAppearForAccount() = runBlocking {
        insertGuest()
        db.settingDao().upsert(setting(userId = Constants.DEFAULT_USER_ID, darkMode = true))

        assertNull(db.settingDao().getByUserId(testUserId))
        assertTrue(db.settingDao().getByUserId(Constants.DEFAULT_USER_ID)!!.darkMode)
    }

    // endregion

    // region Đồng bộ thời gian thực

    @Test
    fun realtime_appliesRemoteDeckWordHistoryAndSetting() = runBlocking {
        val job = launch(Dispatchers.Default) {
            realtimeManager().runAutoSync(MutableStateFlow(testUserId))
        }
        try {
            delay(200) // chờ listener đăng ký và lượt kéo đầu tiên chạy xong

            remote.decks["d-rt"] = deck("d-rt", name = "Tổ realtime", updatedAt = "2026-07-01T00:00:00Z")
            remote.words["w-rt"] = word("w-rt", "d-rt", term = "realtime", updatedAt = "2026-07-01T00:00:00Z")
            remote.history["h-rt"] = history("h-rt", "w-rt")
            remote.settings[testUserId] = setting(darkMode = true, updatedAt = "2026-07-01T00:00:00Z")
            remote.emitRemoteChange()

            awaitUntil {
                db.deckDao().getByIdIncludingDeleted("d-rt")?.nameDeck == "Tổ realtime" &&
                    db.wordDao().getByIdIncludingDeleted("w-rt") != null &&
                    db.studyHistoryDao().getByWordId("w-rt").any { it.entryId == "h-rt" } &&
                    db.settingDao().getByUserId(testUserId)?.darkMode == true
            }
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun realtime_doesNotEchoPulledChangesBackToCloud() = runBlocking {
        val job = launch(Dispatchers.Default) {
            realtimeManager().runAutoSync(MutableStateFlow(testUserId))
        }
        try {
            delay(200)
            remote.decks["d-rt"] = deck("d-rt", updatedAt = "2026-07-01T00:00:00Z")
            remote.words["w-rt"] = word("w-rt", "d-rt", updatedAt = "2026-07-01T00:00:00Z")
            remote.emitRemoteChange()
            awaitUntil { db.wordDao().getByIdIncludingDeleted("w-rt") != null }

            // Chờ qua vài nhịp debounce đẩy: dữ liệu vừa kéo không được ghi ngược lên Cloud.
            delay(500)

            assertTrue("Không được đẩy lại Tổ vừa kéo", remote.uploadedDeckBatches.isEmpty())
            assertTrue("Không được đẩy lại từ vừa kéo", remote.uploadedWordBatches.isEmpty())
            assertTrue("Không được đẩy lại lịch sử vừa kéo", remote.uploadedHistoryBatches.isEmpty())
            assertTrue("Không được đẩy lại cài đặt vừa kéo", remote.uploadedSettingBatches.isEmpty())
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun realtime_keepsNewerLocalRecord() = runBlocking {
        db.deckDao().insert(deck("d-rt", name = "Bản local mới", updatedAt = "2026-08-01T00:00:00Z"))
        val job = launch(Dispatchers.Default) {
            realtimeManager().runAutoSync(MutableStateFlow(testUserId))
        }
        try {
            delay(200)
            remote.decks["d-rt"] = deck("d-rt", name = "Bản Cloud cũ", updatedAt = "2026-07-01T00:00:00Z")
            remote.emitRemoteChange()
            delay(500)

            assertEquals("Bản local mới", db.deckDao().getByIdIncludingDeleted("d-rt")!!.nameDeck)
        } finally {
            job.cancelAndJoin()
        }
    }

    // endregion

    // region Đồng bộ lại sau khi offline

    @Test
    fun reconnect_pushesLocalChangesThatFailedWhileOffline() = runBlocking {
        db.deckDao().insert(deck("d-offline", updatedAt = "2026-09-01T00:00:00Z"))
        remote.failUpload = true

        manager.pushChangesToCloud(testUserId)

        assertTrue("Đẩy khi offline phải thất bại", remote.decks.isEmpty())

        // Có mạng trở lại: kéo rồi đẩy lại các thay đổi còn tồn đọng.
        remote.failUpload = false
        manager.syncWithCloud(testUserId)

        assertEquals(setOf("d-offline"), remote.decks.keys)
    }

    @Test
    fun reconnect_keepsOfflineEditWhenCloudCopyIsOlder() = runBlocking {
        db.deckDao().insert(
            deck("d1", name = "Bản sửa offline", updatedAt = "2026-09-01T00:00:00Z")
        )
        remote.decks["d1"] = deck("d1", name = "Bản Cloud cũ", updatedAt = "2026-08-01T00:00:00Z")

        manager.syncWithCloud(testUserId)

        assertEquals("Bản sửa offline", remote.decks.getValue("d1").nameDeck)
        assertEquals("Bản sửa offline", db.deckDao().getByIdIncludingDeleted("d1")!!.nameDeck)
    }

    @Test
    fun reconnect_appliesNewerCloudCopyInsteadOfOfflineEdit() = runBlocking {
        db.deckDao().insert(
            deck("d1", name = "Bản sửa offline", updatedAt = "2026-08-01T00:00:00Z")
        )
        remote.decks["d1"] = deck("d1", name = "Bản Cloud mới", updatedAt = "2026-09-01T00:00:00Z")

        manager.syncWithCloud(testUserId)

        assertEquals("Bản Cloud mới", db.deckDao().getByIdIncludingDeleted("d1")!!.nameDeck)
        assertEquals("Bản Cloud mới", remote.decks.getValue("d1").nameDeck)
    }

    // endregion

    // region Trạng thái đồng bộ

    @Test
    fun failedPull_setsErrorFlag() = runBlocking {
        remote.failFetch = true

        assertFalse(manager.pullChangesFromCloud(testUserId))

        assertTrue(manager.syncError.value)
        assertNull(manager.lastSyncedAt.value)
    }

    @Test
    fun failedPush_setsErrorFlag() = runBlocking {
        db.deckDao().insert(deck("d1", updatedAt = "2026-01-01T00:00:00Z"))
        remote.failUpload = true

        assertFalse(manager.pushChangesToCloud(testUserId))

        assertTrue(manager.syncError.value)
        assertNull(manager.lastSyncedAt.value)
    }

    @Test
    fun successfulSync_setsTimestampAndClearsError() = runBlocking {
        db.deckDao().insert(deck("d1", updatedAt = "2026-01-01T00:00:00Z"))
        remote.failUpload = true
        assertFalse(manager.syncWithCloud(testUserId))
        assertTrue(manager.syncError.value)

        remote.failUpload = false
        assertTrue(manager.syncWithCloud(testUserId))
        assertFalse(manager.syncError.value)
        assertNotNull(manager.lastSyncedAt.value)
    }

    @Test
    fun partialSync_keepsErrorWhenPullFailsButPushSucceeds() = runBlocking {
        remote.failFetch = true

        assertFalse(manager.syncWithCloud(testUserId))

        assertTrue("Kéo thất bại thì vẫn phải báo lỗi dù đẩy thành công", manager.syncError.value)
    }

    // endregion

    private fun realtimeManager() = FirestoreSyncManager(
        appContext = ApplicationProvider.getApplicationContext<Context>(),
        userDao = db.userDao(),
        deckDao = db.deckDao(),
        wordDao = db.wordDao(),
        studyHistoryDao = db.studyHistoryDao(),
        settingDao = db.settingDao(),
        remote = remote,
        pushDebounceMs = 50,
        pullDebounceMs = 50,
    )

    private suspend fun awaitUntil(timeoutMs: Long = 10_000, condition: suspend () -> Boolean) {
        withTimeout(timeoutMs) {
            while (!condition()) delay(20)
        }
    }

    private suspend fun insertGuest() {
        db.userDao().insert(
            User(
                userId = Constants.DEFAULT_USER_ID,
                email = "guest@wordnest.local",
                createAt = "2026-01-01T00:00:00Z",
            )
        )
    }

    /** Tạo một tài khoản khác cùng Tổ/từ để kiểm tra dữ liệu không bị lẫn giữa các tài khoản. */
    private suspend fun insertOtherAccountWithWord(wordId: String) {
        db.userDao().insert(
            User(userId = "other-user", email = "other@wordnest.app", createAt = "2026-01-01T00:00:00Z")
        )
        db.deckDao().insert(deck("other-d", userId = "other-user", updatedAt = "2026-01-01T00:00:00Z"))
        db.wordDao().insert(word(wordId, "other-d", updatedAt = "2026-01-01T00:00:00Z"))
    }

    private fun deck(
        id: String,
        userId: String = testUserId,
        name: String = "Tổ $id",
        updatedAt: String,
        deleted: Boolean = false,
    ) = Deck(
        deckId = id,
        userId = userId,
        nameDeck = name,
        description = null,
        createAt = updatedAt,
        updatedAt = updatedAt,
        deleted = deleted,
    )

    private fun word(
        id: String,
        deckId: String,
        term: String = "term-$id",
        updatedAt: String,
        deleted: Boolean = false,
    ) = Word(
        wordId = id,
        deckId = deckId,
        term = term,
        meaning = "nghĩa $id",
        createAt = updatedAt,
        updatedAt = updatedAt,
        deleted = deleted,
    )

    private fun history(
        id: String,
        wordId: String,
        createdAt: String = "2026-01-01T00:00:00Z",
    ) = StudyHistory(
        entryId = id,
        wordId = wordId,
        result = "correct",
        mode = "quiz",
        createdAt = createdAt,
    )

    private fun setting(
        userId: String = testUserId,
        darkMode: Boolean = false,
        reminderEnable: Boolean = false,
        updatedAt: String = "2026-01-01T00:00:00Z",
    ) = Setting(
        userId = userId,
        darkMode = darkMode,
        reminderEnable = reminderEnable,
        updatedAt = updatedAt,
    )
}

/** Nguồn Cloud trong bộ nhớ, mô phỏng `users/{uid}/decks` và `users/{uid}/words`. */
private class FakeSyncRemoteDataSource : SyncRemoteDataSource {

    val decks = linkedMapOf<String, Deck>()
    val words = linkedMapOf<String, Word>()
    val history = linkedMapOf<String, StudyHistory>()
    val settings = linkedMapOf<String, Setting>()
    val uploadedHistoryBatches = mutableListOf<List<StudyHistory>>()
    val uploadedDeckBatches = mutableListOf<List<Deck>>()
    val uploadedWordBatches = mutableListOf<List<Word>>()
    val uploadedSettingBatches = mutableListOf<List<Setting>>()
    var failFetch = false
    var failUpload = false

    /** Giả lập listener Firestore: phát một tín hiệu ngay khi đăng ký (snapshot ban đầu). */
    private val changes = MutableSharedFlow<Unit>(replay = 1, extraBufferCapacity = 16)

    init {
        changes.tryEmit(Unit)
    }

    fun emitRemoteChange() {
        changes.tryEmit(Unit)
    }

    override fun observeRemoteChanges(userId: String): Flow<Unit> = changes

    override suspend fun fetchDecks(userId: String): List<Deck> {
        if (failFetch) throw IllegalStateException("Cloud không khả dụng")
        return decks.values.filter { it.userId == userId }
    }

    override suspend fun fetchWords(userId: String): List<Word> {
        if (failFetch) throw IllegalStateException("Cloud không khả dụng")
        return words.values.toList()
    }

    override suspend fun fetchStudyHistory(userId: String): List<StudyHistory> {
        if (failFetch) throw IllegalStateException("Cloud không khả dụng")
        return history.values.toList()
    }

    override suspend fun fetchSetting(userId: String): Setting? {
        if (failFetch) throw IllegalStateException("Cloud không khả dụng")
        return settings[userId]
    }

    override suspend fun uploadDecks(userId: String, decks: List<Deck>) {
        if (failUpload) throw IllegalStateException("Cloud không khả dụng")
        uploadedDeckBatches += decks.toList()
        for (deck in decks) this.decks[deck.deckId] = deck
    }

    override suspend fun uploadWords(userId: String, words: List<Word>) {
        if (failUpload) throw IllegalStateException("Cloud không khả dụng")
        uploadedWordBatches += words.toList()
        for (word in words) this.words[word.wordId] = word
    }

    override suspend fun uploadStudyHistory(userId: String, entries: List<StudyHistory>) {
        if (failUpload) throw IllegalStateException("Cloud không khả dụng")
        uploadedHistoryBatches += entries.toList()
        for (entry in entries) this.history[entry.entryId] = entry
    }

    override suspend fun uploadSetting(userId: String, setting: Setting) {
        if (failUpload) throw IllegalStateException("Cloud không khả dụng")
        uploadedSettingBatches += listOf(setting.copy(userId = userId))
        settings[userId] = setting.copy(userId = userId)
    }
}
