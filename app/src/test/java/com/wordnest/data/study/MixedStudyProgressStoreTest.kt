package com.wordnest.data.study

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MixedStudyProgressStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var dsScope: CoroutineScope
    private lateinit var dataStore: DataStore<Preferences>
    private lateinit var store: DataStoreMixedStudyProgressStore

    @Before
    fun setUp() {
        dsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        dataStore = PreferenceDataStoreFactory.create(
            scope = dsScope,
            produceFile = { tempFolder.newFile("mixed_store_test.preferences_pb") },
        )
        store = DataStoreMixedStudyProgressStore(dataStore)
    }

    @After
    fun tearDown() {
        if (::dsScope.isInitialized) dsScope.cancel()
    }

    @Test
    fun saveAndLoadInProgress_roundTripsPerUserAndSanitizesFlashcardToTypeIn() = runTest {
        val savedA = SavedMixedSession(
            userId = "user-a",
            sessionId = "sess-1",
            items = listOf(
                SavedMixedItem("w1", StudySessionMode.QUIZ),
                SavedMixedItem("w2", StudySessionMode.FLASHCARD), // Di sản cũ -> phải chuyển thành TYPE_IN
                SavedMixedItem("w3", StudySessionMode.TYPE_IN),
            ),
            currentIndex = 1,
            committedOutcomes = mapOf("w1" to AnswerOutcome.CORRECT),
            skippedWordIds = setOf("w-del"),
            isRetryWrongOnly = true,
        )
        store.saveInProgress(savedA)

        val loadedA = store.loadState("user-a")
        val inProgress = loadedA.inProgress!!
        assertEquals("sess-1", inProgress.sessionId)
        assertEquals(1, inProgress.currentIndex)
        assertEquals(StudySessionMode.QUIZ, inProgress.items[0].mode)
        assertEquals(StudySessionMode.TYPE_IN, inProgress.items[1].mode)
        assertEquals(StudySessionMode.TYPE_IN, inProgress.items[2].mode)
        assertEquals(mapOf("w1" to AnswerOutcome.CORRECT), inProgress.committedOutcomes)
        assertEquals(setOf("w-del"), inProgress.skippedWordIds)
        assertTrue(inProgress.isRetryWrongOnly)

        // Cô lập theo userId
        val loadedB = store.loadState("user-b")
        assertNull(loadedB.inProgress)
        assertTrue(loadedB.retryRequiredWordIds.isEmpty())
    }

    @Test
    fun updateAfterCompletion_clearsInProgressAndPersistsRetryAndPriorityLists() = runTest {
        store.saveInProgress(
            SavedMixedSession(
                userId = "user-a",
                sessionId = "sess-2",
                items = listOf(SavedMixedItem("w1", StudySessionMode.QUIZ)),
                currentIndex = 0,
                committedOutcomes = emptyMap(),
                skippedWordIds = emptySet(),
                isRetryWrongOnly = false,
            ),
        )

        store.updateAfterCompletion(
            userId = "user-a",
            retryRequiredWordIds = listOf("w1", "w2", "w1"),
            priorityWrongWordIds = listOf("w1", "w2"),
        )

        val observed = store.observeState("user-a").first()
        assertNull(observed.inProgress)
        assertEquals(listOf("w1", "w2"), observed.retryRequiredWordIds)
        assertEquals(listOf("w1", "w2"), observed.priorityWrongWordIds)

        store.clearRetryRequirement("user-a")
        val clearedRetry = store.loadState("user-a")
        assertTrue(clearedRetry.retryRequiredWordIds.isEmpty())
        assertEquals(listOf("w1", "w2"), clearedRetry.priorityWrongWordIds)
    }

    @Test
    fun corruptJson_fallsBackSafelyToEmptyState() {
        val decoded = DataStoreMixedStudyProgressStore.decodeState("{corrupt-json", expectedUserId = "user-a")
        assertEquals(MixedReviewState(), decoded)
    }
}
