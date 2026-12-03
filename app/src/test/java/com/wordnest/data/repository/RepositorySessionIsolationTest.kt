package com.wordnest.data.repository

import app.cash.turbine.test
import com.wordnest.BaseDbTest
import com.wordnest.data.auth.ReadySession
import com.wordnest.data.auth.StartupFixtures
import com.wordnest.data.auth.StartupFixtures.A
import com.wordnest.data.auth.StartupFixtures.B
import com.wordnest.data.auth.StartupFixtures.GUEST
import com.wordnest.data.auth.StartupFixtures.NOW
import com.wordnest.data.local.entity.Word
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RepositorySessionIsolationTest : BaseDbTest() {
    private val sessions = MutableStateFlow<ReadySession?>(ReadySession(A, 1))
    private lateinit var decks: DeckRepository
    private lateinit var words: WordRepository

    @Before fun seedAccounts() = runBlocking {
        StartupFixtures.seed(db)
        db.wordDao().insert(Word("word-a", "deck-a", "apple", "táo", createAt = NOW))
        db.wordDao().insert(Word("word-b", "deck-b", "banana", "chuối", createAt = NOW))
        decks = DeckRepository(db.deckDao(), db, activeSession = sessions)
        words = WordRepository(db.wordDao(), db.deckDao(), activeSession = sessions)
    }

    @Test fun explicitIdsCannotReadAnotherAccountsDeckOrWord() = runBlocking {
        assertNotNull(decks.getDeckById("deck-a"))
        assertNotNull(words.getWordById("word-a"))
        assertNull(decks.getDeckById("deck-b"))
        assertNull(words.getWordById("word-b"))
        assertNull(awaitReal { decks.observeDeckWithWords("deck-b").first() })
        assertTrue(awaitReal { words.observeWordsByDeck("deck-b").first() }.isEmpty())
        assertNull(awaitReal { words.observeWordById("word-b").first() })
        assertTrue(awaitReal { decks.observeDecksWithStats(B).first() }.isEmpty())
        assertEquals(0, awaitReal { words.observeTotalWordCountByUser(B).first() })
        assertTrue(awaitReal { words.observeSearchAllWordsWithDeck(B, "banana").first() }.isEmpty())
    }

    @Test fun crossAccountWritesCannotTouchDeckWordsOrExamples() = runBlocking {
        val before = db.wordDao().getById("word-b")!!
        assertTrue(decks.updateDeck("deck-b", B, "Changed", null).isFailure)
        assertTrue(decks.updateDeck("deck-b", A, "Changed", null).isFailure)
        assertTrue(decks.deleteDeck("deck-b").isFailure)
        assertTrue(words.addWord("deck-b", "bird", "chim").isFailure)
        assertTrue(words.updateWord(before, "changed", "khác", null, null).isFailure)
        assertTrue(words.updateExample("word-b", "Changed example.").isFailure)
        assertTrue(words.deleteWord("word-b").isFailure)
        assertEquals(before, db.wordDao().getById("word-b"))
        assertEquals("IELTS", db.deckDao().getById("deck-b")!!.nameDeck)
    }

    @Test fun closedGateDoesNotGrantDefaultUserReadOrWrite() = runBlocking {
        sessions.value = null
        assertTrue(decks.createDeck(GUEST, "Guest bypass").isFailure)
        assertTrue(words.addWord("deck-guest", "bypass", "không").isFailure)
        assertNull(decks.getDeckById("deck-guest"))
        assertNull(words.getWordById("word-guest"))
        assertTrue(awaitReal { words.observeSearchAllWords(GUEST, "bird").first() }.isEmpty())
    }

    @Test fun lateWriteAfterUidOrGenerationChangesLeavesOriginalDataUntouched() = runBlocking {
        val changedDeckRepo = DeckRepository(db.deckDao(), db, nowProvider = {
            sessions.value = ReadySession(B, 2)
            NOW
        }, activeSession = sessions)
        assertTrue(changedDeckRepo.createDeck(A, "Late deck").isFailure)
        assertEquals(1, db.deckDao().countByUser(A))
        sessions.value = ReadySession(A, 3)
        val changedWordRepo = WordRepository(db.wordDao(), db.deckDao(), nowProvider = {
            sessions.value = ReadySession(A, 4)
            NOW
        }, activeSession = sessions)
        assertTrue(changedWordRepo.updateExample("word-a", "Late example.").isFailure)
        assertNull(db.wordDao().getById("word-a")!!.example)
    }

    @Test fun oldCollectorEmitsEmptyAtLogoutAndDoesNotResumeInAnotherGeneration() = runBlocking {
        val oldFlow = words.observeWordsByDeck("deck-a")
        oldFlow.test {
            assertEquals("word-a", awaitItem().single().wordId)
            sessions.value = null
            assertTrue(awaitItem().isEmpty())
            sessions.value = ReadySession(A, 2)
            assertTrue(awaitItem().isEmpty())
            cancelAndIgnoreRemainingEvents()
        }
        assertEquals("word-a", awaitReal { words.observeWordsByDeck("deck-a").first() }.single().wordId)
    }
}
