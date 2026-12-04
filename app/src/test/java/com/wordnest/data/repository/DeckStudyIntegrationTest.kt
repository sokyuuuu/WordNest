package com.wordnest.data.repository

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.wordnest.BaseDbTest
import com.wordnest.data.StudyDayRecorder
import com.wordnest.data.auth.ReadySession
import com.wordnest.data.local.entity.Word
import com.wordnest.data.study.DeckStudyFixtures
import com.wordnest.data.study.RoomStudyWordSource
import com.wordnest.data.study.SrsDuePolicy
import com.wordnest.data.study.StudyRequest
import com.wordnest.data.study.StudyScope
import com.wordnest.data.study.StudySessionMode
import com.wordnest.data.study.StudySessionPlanResult
import com.wordnest.data.study.StudyUiPhase
import com.wordnest.data.study.SystemStudyClock
import com.wordnest.util.WordStatus
import com.wordnest.viewmodel.StudyViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.Instant
import java.time.LocalDate

/**
 * Kiểm thử tích hợp Room in-memory cho 007 (T020, T026, FR-005, FR-007–009, FR-013, SC-003, SC-005):
 * - Cô lập tuyệt đối theo hai user / nhiều Tổ (không lọt target hoặc đáp án nhiễu sang Tổ/tài khoản khác).
 * - Chỉ ghi SRS + history cho target đã trả lời; từ làm nhiễu không bị chạm tới.
 * - Tổ đã xóa / không thuộc quyền trả MissingOrForbiddenDeck trước start (không lộ tên Tổ).
 * - Ma trận đủ 3 mode × 2 scope cập nhật SRS/lịch sử/ngày học theo đúng bảng 006.
 * - Ôn tự do (ALL) trên từ hẹn tương lai: trả lời đúng ghi lịch sử nhưng không thưởng tiến độ; trả lời sai vẫn hẹn sớm.
 * - Số liệu remainingDue khớp thống kê Tổ (`DeckDao`) và Trang chủ (`WordDao`).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class DeckStudyIntegrationTest : BaseDbTest() {

    private val testDispatcher = UnconfinedTestDispatcher()
    private var nowInstant: Instant = DeckStudyFixtures.NOW_INSTANT
    private lateinit var app: Application
    private lateinit var clock: SystemStudyClock
    private lateinit var currentUserId: MutableStateFlow<String>
    private lateinit var sessions: MutableStateFlow<ReadySession?>
    private lateinit var sessionRepo: StudySessionRepository
    private lateinit var reviewRepo: StudyReviewRepository
    private lateinit var wordSource: RoomStudyWordSource
    private lateinit var dayRecorder: RecordingStudyDayRecorder

    private class RecordingStudyDayRecorder : StudyDayRecorder {
        val recorded = mutableListOf<Pair<String, LocalDate>>()
        override val studyDays: Flow<Set<LocalDate>> = flowOf(emptySet())
        override suspend fun recordStudyDay(date: LocalDate) {
            recorded.add("default" to date)
        }
        override suspend fun recordStudyDayForUser(userId: String, date: LocalDate, sessionGeneration: Long?): Boolean {
            recorded.add(userId to date)
            return true
        }
        override suspend fun reconcileStudyDays(userId: String): Boolean = true
    }

    @Before
    fun setUpIntegration() = runTest {
        Dispatchers.setMain(testDispatcher)
        app = ApplicationProvider.getApplicationContext()
        nowInstant = DeckStudyFixtures.NOW_INSTANT
        clock = SystemStudyClock(
            instantProvider = { nowInstant },
            zoneProvider = { DeckStudyFixtures.ZONE_UTC },
        )
        currentUserId = MutableStateFlow(DeckStudyFixtures.USER_A)
        sessions = MutableStateFlow(ReadySession(DeckStudyFixtures.USER_A, 1L))
        sessionRepo = StudySessionRepository(db, clock = clock, currentUserId = currentUserId, activeSession = sessions)
        reviewRepo = StudyReviewRepository(db, currentUserId = currentUserId, activeSession = sessions)
        wordSource = RoomStudyWordSource(db.wordDao(), currentUserId, zoneProvider = clock::zoneId, activeSession = sessions)
        dayRecorder = RecordingStudyDayRecorder()

        DeckStudyFixtures.users().forEach { db.userDao().insert(it) }
        db.deckDao().insertAll(DeckStudyFixtures.decks())
        db.wordDao().insertAll(
            DeckStudyFixtures.singleWordDeckWords() +
                DeckStudyFixtures.oneDueFourDistinctMeaningsWords() +
                DeckStudyFixtures.duplicateNormalizedMeaningWords() +
                DeckStudyFixtures.otherDeckWords() +
                DeckStudyFixtures.otherUserSameContentWords() +
                listOf(
                    Word(
                        wordId = "deleted-deck-word",
                        deckId = DeckStudyFixtures.DECK_A_DELETED,
                        term = "ghosted",
                        meaning = "trong tổ đã xóa",
                        createAt = "2026-05-01T08:00:01Z",
                        updatedAt = "2026-05-01T08:00:01Z",
                    ),
                ),
        )
    }

    @After
    fun tearDownIntegration() {
        Dispatchers.resetMain()
    }

    private fun createVm(seed: Long = 17L): StudyViewModel = StudyViewModel(
        application = app,
        source = wordSource,
        sessionProvider = sessionRepo,
        reviewRecorder = reviewRepo,
        studyDayRecorder = dayRecorder,
        studyClock = clock,
        currentUserId = currentUserId,
        activeSession = sessions,
        quizSeedProvider = { seed },
    )

    @Test
    fun deckQuizIsolation_neverBorrowsDistractorsFromOtherDecksOrUsers_andOnlyCommitsTargets() = runTest {
        // 1. DECK_A_SINGLE chỉ có 1 từ dù DECK_A_OTHER (cùng USER_A) và DECK_B_SAME_CONTENT (USER_B) có nhiều nghĩa
        // -> Quiz cho DECK_A_SINGLE phải bị từ chối với NotEnoughDistinctMeanings(1), tuyệt đối không mượn đáp án!
        val singleQuiz = sessionRepo.prepareSession(
            StudyRequest(
                userId = DeckStudyFixtures.USER_A,
                deckId = DeckStudyFixtures.DECK_A_SINGLE,
                mode = StudySessionMode.QUIZ,
                scope = StudyScope.DUE,
            ),
            expectedGeneration = 1L,
        )
        assertTrue(singleQuiz is StudySessionPlanResult.NotEnoughDistinctMeanings)
        assertEquals(1, (singleQuiz as StudySessionPlanResult.NotEnoughDistinctMeanings).distinctMeaningCount)

        // 2. DECK_A_ONE_DUE_FOUR_MEANINGS: 1 target due + 3 distractors tương lai thuộc đúng Tổ
        val vm = createVm()
        vm.startSession(
            StudyRequest(
                userId = DeckStudyFixtures.USER_A,
                deckId = DeckStudyFixtures.DECK_A_ONE_DUE_FOUR_MEANINGS,
                mode = StudySessionMode.QUIZ,
                scope = StudyScope.DUE,
            ),
        )
        awaitReal { vm.uiPhase.first { it == StudyUiPhase.Ready } }
        assertEquals(1, vm.quizTotal)
        val q = vm.currentQuestion!!
        assertEquals("${DeckStudyFixtures.DECK_A_ONE_DUE_FOUR_MEANINGS}-due1", q.word.id)
        val allowedMeanings = setOf("bến cảng", "ngọn hải đăng", "la bàn", "hải trình")
        assertEquals(allowedMeanings, q.options.toSet())

        // Trả lời đúng target duy nhất -> kết phiên
        vm.answerQuestion(q.correctIndex)
        awaitReal { vm.selected.first { it != null } }
        vm.nextQuizQuestion()
        awaitReal { vm.uiPhase.first { it == StudyUiPhase.Result } }

        // Chỉ duy nhất target due1 có lịch sử & tiến độ mới; 3 từ làm nhiễu + từ cùng nội dung của USER_B nguyên vẹn
        val due1History = db.studyHistoryDao().getByWordId("${DeckStudyFixtures.DECK_A_ONE_DUE_FOUR_MEANINGS}-due1")
        assertEquals(1, due1History.size)
        assertEquals(HistoryMode.QUIZ.storage, due1History.single().mode)
        assertEquals(HistoryResult.CORRECT.storage, due1History.single().result)

        listOf("fut1", "fut2", "fut3").forEach { suffix ->
            val distractorId = "${DeckStudyFixtures.DECK_A_ONE_DUE_FOUR_MEANINGS}-$suffix"
            assertTrue("Distractor $distractorId must never have study history", db.studyHistoryDao().getByWordId(distractorId).isEmpty())
        }
        assertTrue(db.studyHistoryDao().getByWordId("${DeckStudyFixtures.DECK_B_SAME_CONTENT}-w2").isEmpty())
    }

    @Test
    fun deletedOrForbiddenDeck_returnsMissingOrForbiddenWithoutLeakingName() = runTest {
        val deletedPlan = sessionRepo.prepareSession(
            StudyRequest(DeckStudyFixtures.USER_A, DeckStudyFixtures.DECK_A_DELETED, StudySessionMode.FLASHCARD, StudyScope.ALL),
            expectedGeneration = 1L,
        )
        assertTrue(deletedPlan is StudySessionPlanResult.MissingOrForbiddenDeck)

        val otherUserPlan = sessionRepo.prepareSession(
            StudyRequest(DeckStudyFixtures.USER_A, DeckStudyFixtures.DECK_B_SAME_CONTENT, StudySessionMode.FLASHCARD, StudyScope.ALL),
            expectedGeneration = 1L,
        )
        assertTrue(otherUserPlan is StudySessionPlanResult.MissingOrForbiddenDeck)

        val vm = createVm()
        vm.startSession(
            StudyRequest(DeckStudyFixtures.USER_A, DeckStudyFixtures.DECK_B_SAME_CONTENT, StudySessionMode.FLASHCARD, StudyScope.ALL),
        )
        val phase = awaitReal { vm.uiPhase.first { it is StudyUiPhase.MissingOrForbiddenDeck } }
        assertTrue(phase is StudyUiPhase.MissingOrForbiddenDeck)
        assertNull("Must never leak another user's deck name", vm.studyContext.value.deckName)
    }

    @Test
    fun threeModesByTwoScopes_applyUnified006SrsRulesAndSyncCountsWithDeckAndHome() = runTest {
        // Tạo 6 Tổ giống hệt nhau về cấu trúc (1 từ due + 3 từ tương lai với 4 nghĩa phân biệt)
        // để chạy đủ 3 mode × 2 scope độc lập và đối chiếu kết quả SRS/history/ngày học/số đếm (SC-005).
        val today = DeckStudyFixtures.TODAY
        val todayIso = SrsDuePolicy.formatLocalDate(today)
        val combinations = listOf(
            Triple("m-fc-due", StudySessionMode.FLASHCARD, StudyScope.DUE),
            Triple("m-qz-due", StudySessionMode.QUIZ, StudyScope.DUE),
            Triple("m-ty-due", StudySessionMode.TYPE_IN, StudyScope.DUE),
            Triple("m-fc-all", StudySessionMode.FLASHCARD, StudyScope.ALL),
            Triple("m-qz-all", StudySessionMode.QUIZ, StudyScope.ALL),
            Triple("m-ty-all", StudySessionMode.TYPE_IN, StudyScope.ALL),
        )

        for ((deckId, _, _) in combinations) {
            db.deckDao().insert(DeckStudyFixtures.deck(deckId, DeckStudyFixtures.USER_A, "Tổ $deckId"))
            db.wordDao().insertAll(DeckStudyFixtures.oneDueFourDistinctMeaningsWords(deckId, today))
        }

        val dueCountBefore = db.wordDao().countDueByUser(DeckStudyFixtures.USER_A, todayIso)
        var answeredDueDecks = 0

        for ((deckId, mode, scope) in combinations) {
            val vm = createVm(seed = 2026L)
            vm.startSession(StudyRequest(DeckStudyFixtures.USER_A, deckId, mode, scope))
            awaitReal { vm.uiPhase.first { it == StudyUiPhase.Ready } }

            if (scope == StudyScope.DUE) {
                // Chỉ có 1 từ đến hạn -> trả lời đúng: streak 2->3, interval 6->15, due = today + 15
                when (mode) {
                    StudySessionMode.FLASHCARD -> {
                        assertEquals(1, vm.sessionSize)
                        vm.markCard(true)
                        awaitReal { vm.uiPhase.first { it == StudyUiPhase.Result } }
                    }
                    StudySessionMode.QUIZ -> {
                        assertEquals(1, vm.quizTotal)
                        vm.answerQuestion(vm.currentQuestion!!.correctIndex)
                        awaitReal { vm.selected.first { it != null } }
                        vm.nextQuizQuestion()
                        awaitReal { vm.uiPhase.first { it == StudyUiPhase.Result } }
                    }
                    StudySessionMode.TYPE_IN -> {
                        assertEquals(1, vm.typeTotal)
                        vm.submitTyped(vm.currentTypeWord!!.term)
                        awaitReal { vm.typedCorrect.first { it == true } }
                        vm.nextTypeWord()
                        awaitReal { vm.uiPhase.first { it == StudyUiPhase.Result } }
                    }
                    StudySessionMode.MIXED -> error("Deck matrix only tests single-mode deck sessions")
                }
                answeredDueDecks++
                val dueWord = db.wordDao().getById("$deckId-due1")!!
                assertEquals(3, dueWord.correctStreak)
                assertEquals(15, dueWord.intervalDays)
                assertEquals(today.plusDays(15).toString(), dueWord.nextReviewAt)
                assertEquals(0, vm.remainingCounts.value?.dueCount)
                // Đối chiếu số due của DeckDao khớp 0
                val deckStats = db.deckDao().getDeckWithStatsById(deckId, todayIso)!!
                assertEquals(0, deckStats.dueCount)
            } else {
                // Scope ALL trên 4 từ:
                // - due1: trả lời đúng -> lịch SRS chạy 2->3, interval 15
                // - fut1 (BIRD, nextReview = D+10): trả lời ĐÚNG -> practice protection, lịch/streak KHÔNG đổi, có lịch sử!
                // - fut2 (BIRD, nextReview = D+12): trả lời SAI -> phạt theo 006: BIRD->CHICK, streak=0, interval=1, D+1!
                // - fut3: trả lời đúng -> practice protection, lịch giữ nguyên D+4
                val totalSteps = 4
                repeat(totalSteps) { step ->
                    val word = when (mode) {
                        StudySessionMode.FLASHCARD -> vm.currentCard!!
                        StudySessionMode.QUIZ -> vm.currentQuestion!!.word
                        StudySessionMode.TYPE_IN -> vm.currentTypeWord!!
                        StudySessionMode.MIXED -> error("Deck matrix only tests single-mode deck sessions")
                    }
                    val answerCorrect = !word.id.endsWith("-fut2")
                    when (mode) {
                        StudySessionMode.FLASHCARD -> {
                            val prevIdx = vm.cardIndex.value
                            vm.markCard(answerCorrect)
                            if (step < totalSteps - 1) {
                                awaitReal { vm.cardIndex.first { it > prevIdx } }
                            } else {
                                awaitReal { vm.uiPhase.first { it == StudyUiPhase.Result } }
                            }
                        }
                        StudySessionMode.QUIZ -> {
                            val prevIdx = vm.quizIndex.value
                            val q = vm.currentQuestion!!
                            val pick = if (answerCorrect) q.correctIndex else (q.correctIndex + 1) % q.options.size
                            vm.answerQuestion(pick)
                            awaitReal { vm.selected.first { it != null } }
                            vm.nextQuizQuestion()
                            if (step < totalSteps - 1) {
                                awaitReal { vm.quizIndex.first { it > prevIdx } }
                                awaitReal { vm.selected.first { it == null } }
                            } else {
                                awaitReal { vm.uiPhase.first { it == StudyUiPhase.Result } }
                            }
                        }
                        StudySessionMode.TYPE_IN -> {
                            val prevIdx = vm.typeIndex.value
                            vm.submitTyped(if (answerCorrect) word.term else "wrong-typed-word")
                            awaitReal { vm.typedCorrect.first { it != null } }
                            vm.nextTypeWord()
                            if (step < totalSteps - 1) {
                                awaitReal { vm.typeIndex.first { it > prevIdx } }
                                awaitReal { vm.typedCorrect.first { it == null } }
                            } else {
                                awaitReal { vm.uiPhase.first { it == StudyUiPhase.Result } }
                            }
                        }
                        StudySessionMode.MIXED -> error("Deck matrix only tests single-mode deck sessions")
                    }
                }
                answeredDueDecks++

                // 1. due1 được lập lịch bình thường
                val due1 = db.wordDao().getById("$deckId-due1")!!
                assertEquals(3, due1.correctStreak)
                assertEquals(today.plusDays(15).toString(), due1.nextReviewAt)

                // 2. fut1 đúng sớm -> giữ nguyên streak=4, interval=21, nextReview=D+10, vẫn ghi history
                val fut1 = db.wordDao().getById("$deckId-fut1")!!
                assertEquals(WordStatus.BIRD.storage, fut1.status)
                assertEquals(4, fut1.correctStreak)
                assertEquals(21, fut1.intervalDays)
                assertEquals(today.plusDays(10).toString(), fut1.nextReviewAt)
                assertEquals(1, db.studyHistoryDao().getByWordId("$deckId-fut1").size)

                // 3. fut2 sai khi ôn tự do -> áp quy tắc phạt 006: BIRD->CHICK, streak=0, interval=1, D+1
                val fut2 = db.wordDao().getById("$deckId-fut2")!!
                assertEquals(WordStatus.CHICK.storage, fut2.status)
                assertEquals(0, fut2.correctStreak)
                assertEquals(1, fut2.wrongCount)
                assertEquals(1, fut2.intervalDays)
                assertEquals(today.plusDays(1).toString(), fut2.nextReviewAt)
                val fut2Hist = db.studyHistoryDao().getByWordId("$deckId-fut2").single()
                assertEquals(mode.wireValue, fut2Hist.mode)
                assertEquals(HistoryResult.WRONG.storage, fut2Hist.result)

                // remainingAllCount = 0 sau khi học đủ 4 từ
                assertEquals(0, vm.remainingCounts.value?.remainingAllCount)
            }
        }

        // Đối chiếu tổng due toàn tài khoản (Home) giảm đúng bằng số từ due đã hoàn thành ở 6 Tổ
        val dueCountAfter = db.wordDao().countDueByUser(DeckStudyFixtures.USER_A, todayIso)
        assertEquals(dueCountBefore - answeredDueDecks, dueCountAfter)

        // Ngày học chỉ ghi cho USER_A đúng ngày TODAY
        assertTrue(dayRecorder.recorded.isNotEmpty())
        assertTrue(dayRecorder.recorded.all { it.first == DeckStudyFixtures.USER_A && it.second == today })
    }
}
