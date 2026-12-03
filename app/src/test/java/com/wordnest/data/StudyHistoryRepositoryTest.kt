package com.wordnest.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.wordnest.BaseDbTest
import com.wordnest.data.auth.ReadySession
import com.wordnest.data.local.entity.Deck
import com.wordnest.data.local.entity.StudyHistory
import com.wordnest.data.local.entity.User
import com.wordnest.data.local.entity.Word
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * Kiểm thử T018 (FR-007, FR-014, SC-005):
 * - Tách ngày học theo UID, không sao chép legacy `study_days` sang tài khoản khác.
 * - Lỗi DataStore sau khi Room commit vẫn thấy ngày học qua Room history và phục hồi qua reconcile UNION.
 * - UNION giữ ngày cũ trong DataStore ngay cả khi history chưa đủ; bao gồm history của từ/Tổ đã xóa mềm.
 * - Ghi nhận rõ giới hạn CASCADE: hard-delete xóa history trước khi DataStore ghi được thì không còn nguồn phục hồi.
 */
@RunWith(RobolectricTestRunner::class)
class StudyHistoryRepositoryTest : BaseDbTest() {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var dsScope: CoroutineScope
    private lateinit var backingStore: DataStore<Preferences>

    private val userA = "user-days-a"
    private val userB = "user-days-b"

    @Before
    fun setUpDataStoreAndUsers() = runTest {
        dsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        backingStore = PreferenceDataStoreFactory.create(
            scope = dsScope,
            produceFile = { tempFolder.newFile("study_days_test.preferences_pb") },
        )
        db.userDao().insert(User(userId = userA, email = "a@days.local", createAt = "2026-05-01T00:00:00Z"))
        db.userDao().insert(User(userId = userB, email = "b@days.local", createAt = "2026-05-01T00:00:00Z"))
        db.deckDao().insertAll(
            listOf(
                Deck("deck-a", userA, "Tổ A", createAt = "2026-05-01T00:00:00Z"),
                Deck("deck-b", userB, "Tổ B", createAt = "2026-05-01T00:00:00Z"),
            ),
        )
        db.wordDao().insertAll(
            listOf(
                Word("word-a", "deck-a", "nest", "tổ chim", createAt = "2026-05-01T00:00:00Z"),
                Word("word-b", "deck-b", "wing", "đôi cánh", createAt = "2026-05-01T00:00:00Z"),
            ),
        )
    }

    @After
    fun tearDownDataStore() {
        if (::dsScope.isInitialized) dsScope.cancel()
    }

    private class FaultInjectableDataStore(
        private val delegate: DataStore<Preferences>,
        var failWrites: Boolean = false,
    ) : DataStore<Preferences> {
        override val data: Flow<Preferences> get() = delegate.data
        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
            if (failWrites) throw IOException("Simulated DataStore disk failure")
            return delegate.updateData(transform)
        }
    }

    @Test
    fun legacyDeviceWideStudyDays_neverLeakIntoAccountSpecificStudyDays() = runTest {
        val legacyKey = stringSetPreferencesKey("study_days")
        backingStore.edit { prefs ->
            prefs[legacyKey] = setOf("2026-04-01", "2026-04-02")
        }

        val sessions = MutableStateFlow<ReadySession?>(ReadySession(userA, 1L))
        val repo = StudyHistoryRepository.forDataStore(
            dataStore = backingStore,
            historyDao = db.studyHistoryDao(),
            activeSession = sessions,
            zoneProvider = { ZoneOffset.UTC },
        )

        // Tài khoản A không được kế thừa khóa study_days chung thiết bị
        assertTrue(awaitReal { repo.studyDays.first() }.isEmpty())

        // Ghi ngày cho A không được rò sang B
        val dayA = LocalDate.of(2026, 5, 10)
        assertTrue(repo.recordStudyDayForUser(userA, dayA, 1L))
        assertEquals(setOf(dayA), awaitReal { repo.studyDays.first { it == setOf(dayA) } })

        sessions.value = ReadySession(userB, 2L)
        assertTrue(awaitReal { repo.studyDays.first { it.isEmpty() } }.isEmpty())
    }

    @Test
    fun dataStoreFailureAfterRoomCommit_stillShowsDayViaRoomAndReconcilesWithUnionIncludingSoftDeleted() = runTest {
        val faultyStore = FaultInjectableDataStore(backingStore, failWrites = false)
        val sessions = MutableStateFlow<ReadySession?>(ReadySession(userA, 1L))
        val repo = StudyHistoryRepository.forDataStore(
            dataStore = faultyStore,
            historyDao = db.studyHistoryDao(),
            activeSession = sessions,
            zoneProvider = { ZoneOffset.UTC },
        )

        // Ngày cũ (05-01) chỉ nằm trong DataStore (mô phỏng history chưa tải đủ từ Cloud)
        val existingStoredDay = LocalDate.of(2026, 5, 1)
        assertTrue(repo.recordStudyDayForUser(userA, existingStoredDay, 1L))

        // Mô phỏng commit Room thành công ngày 05-10 nhưng DataStore gặp lỗi ghi
        val committedDay = LocalDate.of(2026, 5, 10)
        db.studyHistoryDao().insertAbort(
            StudyHistory("h-1", "word-a", "correct", "flashcard", "2026-05-10T10:00:00Z"),
        )
        faultyStore.failWrites = true
        assertFalse(repo.recordStudyDayForUser(userA, committedDay, 1L))
        assertTrue(repo.hasPendingReconciliation(userA))

        // Ngay cả khi DataStore chưa ghi được, luồng đọc UNION vẫn trả đủ cả 05-01 lẫn 05-10
        assertEquals(
            setOf(existingStoredDay, committedDay),
            awaitReal { repo.studyDays.first { it.size == 2 } },
        )

        // Xóa mềm cả từ và Tổ vẫn giữ được ngày 05-10 khi đối soát
        db.deckDao().softDeleteWithWords("deck-a", "2026-05-10T12:00:00Z")
        faultyStore.failWrites = false
        assertTrue(repo.reconcileStudyDays(userA))
        assertFalse(repo.hasPendingReconciliation(userA))

        // Kiểm tra trực tiếp trong DataStore: UNION giữ nguyên 05-01 và đã bổ sung 05-10
        val persistedSet = backingStore.data.first()[stringSetPreferencesKey("study_days_uid_$userA")].orEmpty()
        assertEquals(setOf("2026-05-01", "2026-05-10"), persistedSet)
    }

    @Test
    fun hardDeleteCascadeBeforeDataStoreWrite_documentsUnrecoverableLimitation_whilePersistedDaysSurvive() = runTest {
        val faultyStore = FaultInjectableDataStore(backingStore, failWrites = false)
        val sessions = MutableStateFlow<ReadySession?>(ReadySession(userA, 1L))
        val repo = StudyHistoryRepository.forDataStore(
            dataStore = faultyStore,
            historyDao = db.studyHistoryDao(),
            activeSession = sessions,
            zoneProvider = { ZoneOffset.UTC },
        )

        // Ngày 05-08 đã ghi thành công vào DataStore -> tồn tại ngay cả khi từ bị hard-delete
        val persistedDay = LocalDate.of(2026, 5, 8)
        assertTrue(repo.recordStudyDayForUser(userA, persistedDay, 1L))

        // Ngày 05-09 chỉ có trong Room vì DataStore lỗi, sau đó từ bị hard-delete (CASCADE xóa study_history)
        db.studyHistoryDao().insertAbort(
            StudyHistory("h-cascade", "word-a", "correct", "quiz", "2026-05-09T10:00:00Z"),
        )
        faultyStore.failWrites = true
        assertFalse(repo.recordStudyDayForUser(userA, LocalDate.of(2026, 5, 9), 1L))

        // Hard-delete Word kích hoạt FK CASCADE xóa study_history trước khi đối soát
        db.wordDao().deleteById("word-a")
        assertTrue(db.studyHistoryDao().getCreatedAtByUser(userA).isEmpty())

        faultyStore.failWrites = false
        assertTrue(repo.reconcileStudyDays(userA))

        // Giới hạn D3: ngày 05-09 mất nguồn phục hồi do CASCADE, nhưng ngày 05-08 đã ghi DataStore vẫn còn nguyên (UNION)
        val finalDays = awaitReal { repo.studyDays.first() }
        assertEquals(setOf(persistedDay), finalDays)
    }
}
