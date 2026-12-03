package com.wordnest.data.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.wordnest.BaseDbTest
import com.wordnest.data.auth.ReadySession
import com.wordnest.data.local.entity.Deck
import com.wordnest.data.local.entity.Word
import com.wordnest.data.local.entity.Setting
import com.wordnest.data.local.entity.StudyHistory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
class FirestoreSessionSyncTest : BaseDbTest() {
    private class Remote : SyncRemoteDataSource {
        @Volatile var listening = false
        var fetchCount = 0
        var uploadCount = 0
        var afterDeckFetch: () -> Unit = {}
        var decks = emptyList<Deck>()
        override suspend fun fetchDecks(userId: String): List<Deck> {
            fetchCount++
            afterDeckFetch()
            return decks
        }
        override suspend fun fetchWords(userId: String) = emptyList<Word>()
        override suspend fun fetchStudyHistory(userId: String) = emptyList<StudyHistory>()
        override suspend fun fetchSetting(userId: String): Setting? = null
        override fun observeRemoteChanges(userId: String): Flow<Unit> = flow {
            listening = true
            try { awaitCancellation() } finally { listening = false }
        }
        override suspend fun uploadDecks(userId: String, decks: List<Deck>) { uploadCount++ }
        override suspend fun uploadWords(userId: String, words: List<Word>) { uploadCount++ }
        override suspend fun uploadStudyHistory(userId: String, entries: List<StudyHistory>) { uploadCount++ }
        override suspend fun uploadSetting(userId: String, setting: Setting) { uploadCount++ }
    }

    private fun manager(sessions: MutableStateFlow<ReadySession?>, remote: Remote) = FirestoreSyncManager(
        ApplicationProvider.getApplicationContext<Context>(), db, remote,
        pushDebounceMs = 0, pullDebounceMs = 0,
        activeSession = sessions, authenticatedUid = { testUserId },
    )

    @Test
    fun readyToNullCancelsCloudListenerWithoutWaitingForAnotherAccount() = runBlocking {
        val sessions = MutableStateFlow<ReadySession?>(ReadySession(testUserId, 1L))
        val remote = Remote()
        val work = launch(Dispatchers.Default) { manager(sessions, remote).runAutoSync(sessions, MutableStateFlow(true)) }
        try {
            awaitCondition { remote.listening }
            sessions.value = null
            awaitCondition { !remote.listening }
        } finally {
            work.cancelAndJoin()
        }
    }

    @Test
    fun cloudCallbackAfterClosingGateCannotApplyToRoom() = runBlocking {
        val sessions = MutableStateFlow<ReadySession?>(ReadySession(testUserId, 1L))
        val remote = Remote().apply {
            decks = listOf(Deck("remote", testUserId, "Cloud", createAt = "2026-01-01T00:00:00Z"))
            afterDeckFetch = { sessions.value = null }
        }
        val result = runCatching { manager(sessions, remote).syncWithCloud(testUserId) }

        assertTrue(result.exceptionOrNull() is CancellationException)
        assertNull(db.deckDao().getByIdIncludingDeleted("remote"))
        assertEquals(0, remote.uploadCount)
    }

    @Test
    fun closedAdmissionDoesNotFetchOrUploadBeforeConsent() = runBlocking {
        val sessions = MutableStateFlow<ReadySession?>(null)
        val remote = Remote()
        assertFalse(manager(sessions, remote).syncWithCloud(testUserId))
        assertEquals(0, remote.fetchCount)
        assertEquals(0, remote.uploadCount)
    }

    @Test
    fun unexpectedSdkIdentityDoesNotTerminateOuterCollectorForNextSession() = runBlocking {
        val sessions = MutableStateFlow<ReadySession?>(ReadySession(testUserId, 1L))
        val sdkUid = AtomicReference("unexpected")
        val identityChecks = AtomicInteger()
        val remote = Remote()
        val manager = FirestoreSyncManager(
            ApplicationProvider.getApplicationContext<Context>(), db, remote,
            pushDebounceMs = 0, pullDebounceMs = 0, activeSession = sessions,
            authenticatedUid = { identityChecks.incrementAndGet(); sdkUid.get() },
        )
        val work = launch(Dispatchers.Default) { manager.runAutoSync(sessions, MutableStateFlow(true)) }
        try {
            awaitCondition { identityChecks.get() > 0 }
            assertTrue(work.isActive)
            assertFalse(remote.listening)
            sdkUid.set("account-b")
            sessions.value = ReadySession("account-b", 2L)
            awaitCondition { remote.listening && remote.fetchCount > 0 }
            assertTrue(work.isActive)
        } finally {
            work.cancelAndJoin()
        }
    }
}
