package com.wordnest.reminder

import com.wordnest.BaseDbTest
import com.wordnest.data.StudyHistoryRepository
import com.wordnest.data.auth.ReadySession
import com.wordnest.data.local.entity.Deck
import com.wordnest.data.local.entity.Word
import com.wordnest.util.WordStatus
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.ZoneOffset

/**
 * Hồi quy T041 (FR-007, SC-007):
 * - Xác minh cơ chế nhắc học [matchesReminderSession] và quan sát ngày học [StudyHistoryRepository]
 *   chỉ đọc dữ liệu theo đúng phiên, không bao giờ ghi/sửa tiến độ SRS trên Room Word.
 */
@RunWith(RobolectricTestRunner::class)
class StudyRemindersTest : BaseDbTest() {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val dsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @After
    fun tearDownScope() {
        dsScope.cancel()
    }

    @Test
    fun observingStudyDaysAndCheckingReminderSession_neverMutatesWordProgressOrCreatesHistory() = runTest {
        db.deckDao().insert(Deck("d-rem", testUserId, "Tổ nhắc học", createAt = "2026-05-01T00:00:00Z"))
        val initialWord = Word(
            wordId = "w-rem",
            deckId = "d-rem",
            term = "alarm",
            meaning = "báo thức",
            status = WordStatus.BIRD.storage,
            correctStreak = 4,
            intervalDays = 21,
            nextReviewAt = "2026-04-01",
            lastReviewedAt = "2026-03-10T08:00:00Z",
            createAt = "2026-03-01T08:00:00Z",
            updatedAt = "2026-03-10T08:00:00Z",
            easeFactor = 2.5,
        )
        db.wordDao().insert(initialWord)

        val session = ReadySession(testUserId, 1L)
        assertTrue(matchesReminderSession(session, testUserId, 1L, testUserId))
        assertFalse(matchesReminderSession(session, "other-user", 1L, testUserId))

        val dataStore = PreferenceDataStoreFactory.create(
            scope = dsScope,
            produceFile = { tempFolder.newFile("reminder_days_test.preferences_pb") },
        )
        val dayRepo = StudyHistoryRepository.forDataStore(
            dataStore = dataStore,
            historyDao = db.studyHistoryDao(),
            activeSession = MutableStateFlow(session),
            zoneProvider = { ZoneOffset.UTC },
        )

        assertTrue(awaitReal { dayRepo.studyDays.first() }.isEmpty())
        assertTrue(dayRepo.reconcileStudyDays(testUserId))

        // Quan sát ngày học và đối soát không bao giờ thay đổi tiến độ SRS hay sinh history giả
        assertEquals(initialWord, db.wordDao().getById("w-rem"))
        assertEquals(0, db.studyHistoryDao().countAll())
    }
}
