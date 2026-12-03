package com.wordnest.data.auth

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.wordnest.data.AppSettings
import com.wordnest.data.SettingsRepository
import com.wordnest.data.StudyHistoryRepository
import com.wordnest.data.local.AppDatabase
import com.wordnest.data.local.entity.Deck
import com.wordnest.data.local.entity.Setting
import com.wordnest.data.local.entity.StudyHistory
import com.wordnest.data.local.entity.User
import com.wordnest.data.local.entity.Word
import com.wordnest.data.repository.DeckRepository
import com.wordnest.data.repository.HistoryMode
import com.wordnest.data.repository.HistoryResult
import com.wordnest.data.repository.StudyHistoryRoomRepository
import com.wordnest.data.repository.WordRepository
import com.wordnest.data.study.RoomStudyWordSource
import com.wordnest.util.Constants
import com.wordnest.util.WordStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.ZoneId

/** Real Room/repository integration; identities are fixtures and never touch Firebase. */
@RunWith(AndroidJUnit4::class)
class SessionIsolationIntegrationTest {
    private lateinit var db: AppDatabase
    private val sessions = MutableStateFlow<ReadySession?>(ReadySession("a", 1L))
    private val uid = MutableStateFlow("a")

    @Before
    fun setup() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java,
        ).build()
        for (owner in listOf("a", "b")) {
            db.userDao().insert(User(userId = owner, email = "$owner@fixture.invalid", createAt = EARLY))
            db.deckDao().insert(Deck("deck-$owner", owner, "Tổ $owner", createAt = EARLY))
            db.wordDao().insert(Word("word-$owner", "deck-$owner", "word $owner", "nghĩa $owner", createAt = EARLY))
            db.studyHistoryDao().record(StudyHistory("history-$owner", "word-$owner", if (owner == "a") "correct" else "wrong", "quiz", if (owner == "a") EARLY else LATER))
            db.settingDao().upsert(Setting(userId = owner, darkMode = owner == "a"))
        }
    }

    @After
    fun teardown() { db.close() }

    @Test
    fun nullGateAndAccountSwitchIsolateDeckSearchStudyStatisticsAndSettings() = runBlocking {
        withTimeout(15_000L) {
            val decks = DeckRepository(db.deckDao(), db, activeSession = sessions)
            val words = WordRepository(db.wordDao(), db.deckDao(), activeSession = sessions)
            val study = RoomStudyWordSource(db.wordDao(), uid, activeSession = sessions, database = db)
            val history = StudyHistoryRoomRepository(db.studyHistoryDao(), uid, sessions, database = db)
            val settings = SettingsRepository(db.settingDao(), uid, activeSession = sessions, database = db)
            val days = StudyHistoryRepository(ApplicationProvider.getApplicationContext(), uid, db.studyHistoryDao(), sessions)
            val oldDecks = decks.observeDecksWithStats("a")
            val oldSearch = words.observeSearchAllWordsWithDeck("a", "word")

            assertEquals(listOf("deck-a"), oldDecks.first().map { it.deck.deckId })
            assertEquals(listOf("word-a"), oldSearch.first().map { it.word.wordId })
            val staleWord = study.words().first().single()
            assertEquals("word-a", staleWord.id)
            assertEquals(1.0, history.observeAccuracy().first(), 0.0001)
            assertTrue(settings.settings.first().darkMode)
            assertEquals(setOf(Instant.parse(EARLY).atZone(ZoneId.systemDefault()).toLocalDate()), days.studyDays.first())

            sessions.value = null
            uid.value = Constants.DEFAULT_USER_ID
            assertTrue(oldDecks.first().isEmpty())
            assertTrue(oldSearch.first().isEmpty())
            assertTrue(study.words().first().isEmpty())
            assertTrue(history.observeRecentActivity().first().isEmpty())
            assertTrue(days.studyDays.first().isEmpty())
            assertEquals(AppSettings(), settings.settings.first())
            settings.setDarkMode(true)
            assertNull(db.settingDao().getByUserId(Constants.DEFAULT_USER_ID))

            uid.value = "b"
            sessions.value = ReadySession("b", 3L)
            assertTrue(oldDecks.first().isEmpty())
            assertTrue(oldSearch.first().isEmpty())
            assertNull(decks.observeDeckById("deck-a").first())
            assertEquals(listOf("deck-b"), decks.observeDecksWithStats("b").first().map { it.deck.deckId })
            assertEquals(listOf("word-b"), words.observeSearchAllWordsWithDeck("b", "word").first().map { it.word.wordId })
            assertEquals(listOf("word-b"), study.words().first().map { it.id })
            assertEquals(0.0, history.observeAccuracy().first(), 0.0001)
            assertEquals(listOf("word b"), history.observeRecentActivity().first().map { it.term })
            assertFalse(settings.settings.first().darkMode)
            assertEquals(setOf(Instant.parse(LATER).atZone(ZoneId.systemDefault()).toLocalDate()), days.studyDays.first())

            // A pending answer/route from A cannot mutate A while B is admitted.
            val reviewRepo = com.wordnest.data.repository.StudyReviewRepository(db, activeSession = sessions)
            val staleCommit = reviewRepo.recordAnswer(
                com.wordnest.data.study.ReviewAnswer(
                    sessionId = "stale-session-a",
                    wordId = staleWord.id,
                    mode = com.wordnest.data.study.StudySessionMode.FLASHCARD,
                    result = com.wordnest.data.study.AnswerOutcome.CORRECT,
                    reviewedAt = Instant.parse(LATER),
                    today = Instant.parse(LATER).atZone(ZoneId.systemDefault()).toLocalDate(),
                    zoneId = ZoneId.systemDefault(),
                    userId = "a",
                    sessionGeneration = 1L,
                ),
            )
            assertTrue(staleCommit is com.wordnest.data.study.ReviewCommitResult.UserChanged)
            history.record("word-a", HistoryResult.WRONG, HistoryMode.QUIZ)
            assertEquals(WordStatus.EGG.storage, db.wordDao().getById("word-a")?.status)
            assertEquals(listOf("history-a"), db.studyHistoryDao().getByWordId("word-a").map { it.entryId })
            assertTrue(decks.deleteDeck("deck-a").isFailure)
            assertFalse(db.deckDao().getByIdIncludingDeleted("deck-a")!!.deleted)

            // 005/006/007: Clone và lập phiên học của A bị chặn khi B đang giữ phiên; B chỉ thấy dữ liệu B.
            val cloner = com.wordnest.data.repository.PresetDeckCloneRepository(
                database = db,
                sessionValidator = com.wordnest.data.repository.CloneSessionValidator { targetUid, epoch ->
                    val current = sessions.value
                    current != null && current.uid == targetUid && current.generation == epoch
                },
            )
            val samplePreset = com.wordnest.data.seed.BundledOfficialDeckCatalog.catalogDecks().first()
            val blockedRequest = cloner.buildRequest(
                snapshot = samplePreset,
                requestedName = samplePreset.name,
                userId = "a",
                authEpoch = 1L,
                confirmedAt = Instant.parse(LATER),
                zoneId = ZoneId.systemDefault(),
            )
            val blockedClone = cloner.clone(blockedRequest)
            assertTrue(blockedClone is com.wordnest.data.repository.CloneResult.AccountChanged)

            val studySessionRepo = com.wordnest.data.repository.StudySessionRepository(
                database = db,
                clock = com.wordnest.data.study.SystemStudyClock(),
                currentUserId = uid,
                activeSession = sessions,
            )
            val stalePlanA = studySessionRepo.prepareSession(
                request = com.wordnest.data.study.StudyRequest.globalDefault("a"),
                expectedGeneration = 1L,
            )
            assertTrue(stalePlanA is com.wordnest.data.study.StudySessionPlanResult.UserChanged)
            val validPlanB = studySessionRepo.prepareSession(
                request = com.wordnest.data.study.StudyRequest.globalDefault("b"),
                expectedGeneration = 3L,
            )
            assertTrue(validPlanB is com.wordnest.data.study.StudySessionPlanResult.Ready)
            assertEquals(listOf("word-b"), (validPlanB as com.wordnest.data.study.StudySessionPlanResult.Ready).targets.map { it.id })
        }
    }

    private companion object {
        const val EARLY = "2026-12-01T00:00:00Z"
        const val LATER = "2026-12-02T00:00:00Z"
    }
}
