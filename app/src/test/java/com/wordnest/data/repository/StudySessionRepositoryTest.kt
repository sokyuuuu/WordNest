package com.wordnest.data.repository

import com.wordnest.BaseDbTest
import com.wordnest.data.auth.ReadySession
import com.wordnest.data.local.entity.Deck
import com.wordnest.data.local.entity.User
import com.wordnest.data.local.entity.Word
import com.wordnest.data.study.SrsFixtures
import com.wordnest.data.study.StudyRequest
import com.wordnest.data.study.StudyScope
import com.wordnest.data.study.StudySessionMode
import com.wordnest.data.study.StudySessionPlanResult
import com.wordnest.data.study.SystemStudyClock
import com.wordnest.util.WordStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.Instant
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
class StudySessionRepositoryTest : BaseDbTest() {

    private var currentInstant: Instant = SrsFixtures.NOW_INSTANT
    private lateinit var clock: SystemStudyClock
    private lateinit var sessions: MutableStateFlow<ReadySession?>
    private lateinit var repo: StudySessionRepository

    @Before
    fun setUpRepo() = runTest {
        currentInstant = SrsFixtures.NOW_INSTANT
        clock = SystemStudyClock(
            instantProvider = { currentInstant },
            zoneProvider = { ZoneOffset.UTC },
        )
        sessions = MutableStateFlow(ReadySession(SrsFixtures.USER_A, 1L))
        repo = StudySessionRepository(
            database = db,
            clock = clock,
            activeSession = sessions,
        )

        db.userDao().insert(User(userId = SrsFixtures.USER_A, email = "a@srs.local", createAt = "2026-05-01T00:00:00Z"))
        db.userDao().insert(User(userId = SrsFixtures.USER_B, email = "b@srs.local", createAt = "2026-05-01T00:00:00Z"))
        db.deckDao().insertAll(SrsFixtures.truthTableDecks())
    }

    @Test
    fun invalidVocabularyGate_returnsInvalidVocabularyInsteadOfEmptyDueOrSilentFilter() = runTest {
        db.wordDao().insertAll(SrsFixtures.invalidVocabularyWords(SrsFixtures.DECK_A1))

        val res = repo.prepareSession(
            request = StudyRequest.globalDefault(SrsFixtures.USER_A),
            expectedGeneration = 1L,
        )

        assertTrue("Blank term/meaning must return InvalidVocabulary, got $res", res is StudySessionPlanResult.InvalidVocabulary)
        val invalid = res as StudySessionPlanResult.InvalidVocabulary
        assertEquals(2, invalid.invalidCount)
        assertEquals(setOf("w-blank-term", "w-blank-meaning"), invalid.ownedWordIds.toSet())
        assertEquals(2, invalid.rawDueCount)
    }

    @Test
    fun quizAnswerBankValidation_catchesBlankMeaningOnFutureBankWord_andEnforces4DistinctNormalizedMeanings() = runTest {
        // 1 target đến hạn + 3 từ tương lai với nghĩa chuẩn hóa trùng nhau ("Quả táo", " quả  táo ", "QUẢ TÁO") -> chỉ có 2 nghĩa phân biệt
        db.wordDao().insertAll(
            listOf(
                Word("w1", SrsFixtures.DECK_A1, "airport", "Sân bay", nextReviewAt = SrsFixtures.TODAY.toString(), createAt = "2026-05-01T08:00:01Z"),
                Word("w2", SrsFixtures.DECK_A1, "apple1", "Quả táo", nextReviewAt = SrsFixtures.TODAY.plusDays(5).toString(), lastReviewedAt = "2026-05-09T08:00:00Z", createAt = "2026-05-01T08:00:02Z"),
                Word("w3", SrsFixtures.DECK_A1, "apple2", " quả  táo ", nextReviewAt = SrsFixtures.TODAY.plusDays(5).toString(), lastReviewedAt = "2026-05-09T08:00:00Z", createAt = "2026-05-01T08:00:03Z"),
                Word("w4", SrsFixtures.DECK_A1, "apple3", "QUẢ TÁO", nextReviewAt = SrsFixtures.TODAY.plusDays(5).toString(), lastReviewedAt = "2026-05-09T08:00:00Z", createAt = "2026-05-01T08:00:04Z"),
                // Tổ khác có thêm nghĩa nhưng request deckId=DECK_A1 KHÔNG được mượn từ DECK_A2
                Word("w-other-deck-1", SrsFixtures.DECK_A2, "book", "Cuốn sách", createAt = "2026-05-01T08:00:05Z"),
                Word("w-other-deck-2", SrsFixtures.DECK_A2, "pen", "Cây bút", createAt = "2026-05-01T08:00:06Z"),
            ),
        )

        val notEnough = repo.prepareSession(
            request = StudyRequest(
                userId = SrsFixtures.USER_A,
                deckId = SrsFixtures.DECK_A1,
                mode = StudySessionMode.QUIZ,
                scope = StudyScope.DUE,
            ),
            expectedGeneration = 1L,
        )
        assertTrue(notEnough is StudySessionPlanResult.NotEnoughDistinctMeanings)
        assertEquals(2, (notEnough as StudySessionPlanResult.NotEnoughDistinctMeanings).distinctMeaningCount)

        // Thêm "ma" và "má" (dấu tiếng Việt khác nhau là 2 nghĩa phân biệt -> đủ 4 nghĩa trong DECK_A1 dù chỉ có 1 target đến hạn!)
        db.wordDao().insertAll(
            listOf(
                Word("w5", SrsFixtures.DECK_A1, "ghost", "ma", nextReviewAt = SrsFixtures.TODAY.plusDays(5).toString(), lastReviewedAt = "2026-05-09T08:00:00Z", createAt = "2026-05-01T08:00:07Z"),
                Word("w6", SrsFixtures.DECK_A1, "cheek", "má", nextReviewAt = SrsFixtures.TODAY.plusDays(5).toString(), lastReviewedAt = "2026-05-09T08:00:00Z", createAt = "2026-05-01T08:00:08Z"),
            ),
        )
        val readyQuiz = repo.prepareSession(
            request = StudyRequest(
                userId = SrsFixtures.USER_A,
                deckId = SrsFixtures.DECK_A1,
                mode = StudySessionMode.QUIZ,
                scope = StudyScope.DUE,
            ),
            expectedGeneration = 1L,
        )
        assertTrue("1 due target + 4 distinct meanings in deck must allow Quiz", readyQuiz is StudySessionPlanResult.Ready)
        val ready = readyQuiz as StudySessionPlanResult.Ready
        assertEquals(listOf("w1"), ready.targets.map { it.id })
        assertEquals(6, ready.answerBank.size)
        assertTrue(ready.answerBank.all { it.deckId == SrsFixtures.DECK_A1 })
    }

    @Test
    fun malformedLocalNextReviewAt_isRepairedToNullWithUpdatedAtAndIncludedInDueSession() = runTest {
        db.wordDao().insert(
            Word(
                wordId = "w-bad-date",
                deckId = SrsFixtures.DECK_A1,
                term = "nest",
                meaning = "tổ chim",
                status = WordStatus.CHICK.storage,
                nextReviewAt = "2026-02-30",
                lastReviewedAt = "2026-05-01T08:00:00Z",
                createAt = "2026-05-01T08:00:00Z",
                updatedAt = "2026-05-10T10:00:00Z",
            ),
        )

        val result = repo.prepareSession(
            request = StudyRequest.globalDefault(SrsFixtures.USER_A),
            expectedGeneration = 1L,
        )
        assertTrue(result is StudySessionPlanResult.Ready)
        val ready = result as StudySessionPlanResult.Ready
        assertEquals(listOf("w-bad-date"), ready.targets.map { it.id })
        assertNull(ready.targets.single().nextReviewAt)

        val repaired = db.wordDao().getById("w-bad-date")!!
        assertNull(repaired.nextReviewAt)
        assertEquals("2026-05-10T10:00:00.001Z", repaired.updatedAt)
    }

    @Test
    fun ownershipIsolation_rejectsOtherUsersDeckDeletedDeckAndChangedSession() = runTest {
        db.wordDao().insertAll(SrsFixtures.truthTableValidWords())

        val otherDeck = repo.prepareSession(
            request = StudyRequest(userId = SrsFixtures.USER_A, deckId = SrsFixtures.DECK_B1),
            expectedGeneration = 1L,
        )
        assertTrue(otherDeck is StudySessionPlanResult.MissingOrForbiddenDeck)

        val deletedDeck = repo.prepareSession(
            request = StudyRequest(userId = SrsFixtures.USER_A, deckId = SrsFixtures.DECK_A_DELETED),
            expectedGeneration = 1L,
        )
        assertTrue(deletedDeck is StudySessionPlanResult.MissingOrForbiddenDeck)

        // Đổi user -> UserChanged
        sessions.value = ReadySession(SrsFixtures.USER_B, 2L)
        val changed = repo.prepareSession(
            request = StudyRequest.globalDefault(SrsFixtures.USER_A),
            expectedGeneration = 1L,
        )
        assertTrue(changed is StudySessionPlanResult.UserChanged)
    }
}
