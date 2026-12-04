package com.wordnest.data.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import com.wordnest.data.local.AppDatabase
import com.wordnest.data.local.entity.Deck
import com.wordnest.data.local.entity.Setting
import com.wordnest.data.local.entity.StudyHistory
import com.wordnest.data.local.entity.User
import com.wordnest.data.local.entity.Word
import com.wordnest.util.WordStatus
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** Run against the Firestore emulator on the host, with two independent Room databases. */
@RunWith(AndroidJUnit4::class)
class FirestoreSyncIntegrationTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val uid = UUID.randomUUID().toString()
    private lateinit var firebaseApp: FirebaseApp
    private lateinit var firestore: FirebaseFirestore
    private lateinit var firstDb: AppDatabase
    private lateinit var secondDb: AppDatabase
    private lateinit var first: FirestoreSyncManager
    private lateinit var second: FirestoreSyncManager

    @Before
    fun setup() {
        val options = FirebaseOptions.Builder()
            .setApplicationId("1:123456789:android:1234567890abcdef")
            .setApiKey("A00000000000000000000000000000000000000")
            .setProjectId("demo-wordnest")
            .build()
        firebaseApp = FirebaseApp.initializeApp(context, options, uid)
        firestore = FirebaseFirestore.getInstance(firebaseApp).apply {
            useEmulator("10.0.2.2", 8080)
        }
        val remote = FirestoreRemoteDataSource(firestore = firestore)
        firstDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        secondDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        first = FirestoreSyncManager(context, firstDb, remote)
        second = FirestoreSyncManager(context, secondDb, remote)
        runBlocking {
            firstDb.userDao().insert(User(userId = uid, email = "test@wordnest.local", createAt = EARLY))
        }
    }

    @After
    fun teardown() = runBlocking<Unit> {
        firstDb.close()
        secondDb.close()
        try {
            firestore.terminate().await()
        } finally {
            firebaseApp.delete()
        }
    }

    @Test
    fun restoresDeckWordProgressHistoryAndSettingsInCleanDatabase() = runBlocking {
        seedFirstDevice()
        firstDb.settingDao().upsert(Setting(userId = uid, darkMode = true, updatedAt = EARLY))
        assertNull(secondDb.userDao().getById(uid))
        assertTrue(first.syncWithCloud(uid))
        assertTrue(second.syncWithCloud(uid))

        assertEquals(deck(), secondDb.deckDao().getById("deck"))
        assertEquals(word(), secondDb.wordDao().getById("word"))
        assertEquals(listOf(history()), secondDb.studyHistoryDao().getAllHistoryByUser(uid))
        assertEquals(true, secondDb.settingDao().getByUserId(uid)?.darkMode)
    }

    @Test
    fun remoteEditsPreserveLocalWordsAndHistoryWaitingForSync() = runBlocking {
        seedFirstDevice()
        assertTrue(first.syncWithCloud(uid))
        assertTrue(second.syncWithCloud(uid))

        secondDb.wordDao().insert(word().copy(wordId = "only-local", term = "local"))
        secondDb.studyHistoryDao().insertAll(listOf(history().copy(entryId = "only-local-history")))
        firstDb.deckDao().update(deck().copy(nameDeck = "Renamed", updatedAt = LATE))
        firstDb.wordDao().update(word().copy(meaning = "Edited", updatedAt = LATE))
        assertTrue(first.syncWithCloud(uid))
        assertTrue(second.syncWithCloud(uid))

        assertEquals("Renamed", secondDb.deckDao().getById("deck")?.nameDeck)
        assertEquals("Edited", secondDb.wordDao().getById("word")?.meaning)
        assertNotNull(secondDb.wordDao().getById("only-local"))
        assertTrue(first.syncWithCloud(uid))
        assertNotNull(firstDb.wordDao().getById("only-local"))
        assertEquals(setOf("history", "only-local-history"), firstDb.studyHistoryDao()
            .getAllHistoryByUser(uid).map { it.entryId }.toSet())
    }

    @Test
    fun uploadRejectsAnOlderEditEvenIfAnotherDeviceHasNotPulled() = runBlocking {
        seedFirstDevice()
        assertTrue(first.syncWithCloud(uid))
        assertTrue(second.syncWithCloud(uid))

        firstDb.deckDao().update(deck().copy(nameDeck = "Newest", updatedAt = LATE))
        assertTrue(first.syncWithCloud(uid))
        secondDb.deckDao().update(deck().copy(nameDeck = "Stale", updatedAt = MIDDLE))
        assertFalse(second.pushChangesToCloud(uid))
        assertTrue(second.syncWithCloud(uid))
        assertEquals("Newest", secondDb.deckDao().getById("deck")?.nameDeck)
    }

    @Test
    fun softDeleteReachesSecondDevice() = runBlocking {
        seedFirstDevice()
        assertTrue(first.syncWithCloud(uid))
        assertTrue(second.syncWithCloud(uid))
        firstDb.deckDao().softDeleteWithWords("deck", LATE)
        assertTrue(first.syncWithCloud(uid))
        assertTrue(second.syncWithCloud(uid))

        assertNull(secondDb.deckDao().getById("deck"))
        assertNull(secondDb.wordDao().getById("word"))
        assertEquals(true, secondDb.deckDao().getByIdIncludingDeleted("deck")?.deleted)
        assertEquals(true, secondDb.wordDao().getByIdIncludingDeleted("word")?.deleted)
    }

    @Test
    fun offlineEditIsUploadedAutomaticallyOnReconnect() = runBlocking {
        val connectivity = MutableStateFlow(false)
        firestore.disableNetwork().await()
        val autoSync = launch { first.runAutoSync(MutableStateFlow<com.wordnest.data.auth.ReadySession?>(com.wordnest.data.auth.ReadySession(uid, 1L)), connectivity) }
        try {
            withTimeout(5_000) { first.isOffline.first { it } }
            seedFirstDevice()
            assertFalse(first.syncWithCloud(uid))
            assertNull(first.lastSyncedAt.value)
            assertNotNull(firstDb.wordDao().getById("word"))

            firestore.enableNetwork().await()
            val document = firestore.collection("users").document(uid).collection("words").document("word")
            assertFalse(document.get(Source.SERVER).await().exists())
            connectivity.value = true
            withTimeout(20_000) {
                while (!document.get(Source.SERVER).await().exists()) delay(100)
                first.lastSyncedAt.first { it != null }
            }
            assertFalse(first.isOffline.value)
            assertTrue(second.syncWithCloud(uid))
            assertEquals(word(), secondDb.wordDao().getById("word"))
        } finally {
            autoSync.cancelAndJoin()
        }
    }

    private suspend fun seedFirstDevice() {
        firstDb.deckDao().insert(deck())
        firstDb.wordDao().insert(word())
        firstDb.studyHistoryDao().insertAll(listOf(history()))
    }

    private fun deck() = Deck(
        deckId = "deck", userId = uid, nameDeck = "Words", createAt = EARLY, updatedAt = EARLY,
    )

    private fun word() = Word(
        wordId = "word", deckId = "deck", term = "nest", meaning = "tổ chim",
        status = WordStatus.BIRD.storage, lastReviewedAt = EARLY, createAt = EARLY, updatedAt = EARLY,
    )

    private fun history() = StudyHistory(
        entryId = "history", wordId = "word", mode = "quiz", result = "correct", createdAt = EARLY,
    )

    private companion object {
        const val EARLY = "2026-05-01T00:00:00Z"
        const val MIDDLE = "2026-05-02T00:00:00Z"
        const val LATE = "2026-05-03T00:00:00Z"
    }
}
