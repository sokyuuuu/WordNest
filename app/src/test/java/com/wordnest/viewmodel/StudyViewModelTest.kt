package com.wordnest.viewmodel

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.wordnest.BaseDbTest
import com.wordnest.data.StudyDayRecorder
import com.wordnest.data.auth.ReadySession
import com.wordnest.data.local.entity.Deck
import com.wordnest.data.local.entity.User
import com.wordnest.data.local.entity.Word
import com.wordnest.data.repository.HistoryMode
import com.wordnest.data.repository.HistoryResult
import com.wordnest.data.repository.StudyHistoryRoomRepository
import com.wordnest.data.repository.StudyReviewRecorder
import com.wordnest.data.repository.StudyReviewRepository
import com.wordnest.data.repository.StudySessionRepository
import com.wordnest.data.repository.WordRepository
import com.wordnest.data.study.AnswerOutcome
import com.wordnest.data.study.DeckStudyFixtures
import com.wordnest.data.study.ReviewAnswer
import com.wordnest.data.study.ReviewCommitResult
import com.wordnest.data.study.RoomStudyWordSource
import com.wordnest.data.study.StudyRequest
import com.wordnest.data.study.StudyScope
import com.wordnest.data.study.StudySessionMode
import com.wordnest.data.study.StudyUiPhase
import com.wordnest.data.study.SystemStudyClock
import com.wordnest.util.ExampleHole
import com.wordnest.util.WordStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class StudyViewModelTest : BaseDbTest() {

    private val testDispatcher = UnconfinedTestDispatcher()
    private val today = LocalDate.of(2026, 4, 20)
    private var currentInstant = Instant.parse("2026-04-20T10:00:00Z")
    private lateinit var app: Application
    private lateinit var clock: SystemStudyClock
    private lateinit var currentUserId: MutableStateFlow<String>
    private lateinit var sessions: MutableStateFlow<ReadySession?>
    private lateinit var wordSource: RoomStudyWordSource
    private lateinit var historyRepo: StudyHistoryRoomRepository
    private lateinit var reviewRepo: StudyReviewRepository
    private lateinit var sessionRepo: StudySessionRepository
    private lateinit var dayRecorder: FakeStudyDayRecorder

    private class FakeStudyDayRecorder : StudyDayRecorder {
        val recordedDays = mutableListOf<Pair<String, LocalDate>>()
        override val studyDays: Flow<Set<LocalDate>> = flowOf(emptySet())
        override suspend fun recordStudyDay(date: LocalDate) {
            recordedDays.add("default" to date)
        }
        override suspend fun recordStudyDayForUser(userId: String, date: LocalDate, sessionGeneration: Long?): Boolean {
            recordedDays.add(userId to date)
            return true
        }
        override suspend fun reconcileStudyDays(userId: String): Boolean = true
    }

    @Before
    fun setUpVm() = runTest {
        Dispatchers.setMain(testDispatcher)
        app = ApplicationProvider.getApplicationContext()
        currentInstant = Instant.parse("2026-04-20T10:00:00Z")
        clock = SystemStudyClock(
            instantProvider = { currentInstant },
            zoneProvider = { ZoneOffset.UTC },
        )
        currentUserId = MutableStateFlow(testUserId)
        sessions = MutableStateFlow(ReadySession(testUserId, 1L))
        wordSource = RoomStudyWordSource(
            wordDao = db.wordDao(),
            currentUserId = currentUserId,
            zoneProvider = clock::zoneId,
            activeSession = sessions,
        )
        historyRepo = StudyHistoryRoomRepository(db.studyHistoryDao(), currentUserId, sessions, db)
        reviewRepo = StudyReviewRepository(db, currentUserId = currentUserId, activeSession = sessions)
        sessionRepo = StudySessionRepository(db, clock = clock, currentUserId = currentUserId, activeSession = sessions)
        dayRecorder = FakeStudyDayRecorder()

        db.deckDao().insert(
            Deck(
                deckId = "d-basic",
                userId = testUserId,
                nameDeck = "Từ vựng cơ bản",
                createAt = "2026-04-01T08:00:00Z",
            ),
        )
        db.wordDao().insertAll(
            listOf(
                Word("w1", "d-basic", "airport", "Sân bay", status = WordStatus.EGG.storage, nextReviewAt = null, lastReviewedAt = null, createAt = "2026-04-01T08:00:01Z", updatedAt = "2026-04-01T08:00:01Z"),
                Word("w2", "d-basic", "apple", "Quả táo", status = WordStatus.EGG.storage, nextReviewAt = null, lastReviewedAt = null, createAt = "2026-04-01T08:00:02Z", updatedAt = "2026-04-01T08:00:02Z"),
                Word("w3", "d-basic", "book", "Cuốn sách", status = WordStatus.CHICK.storage, correctStreak = 2, intervalDays = 6, nextReviewAt = "2026-04-20", lastReviewedAt = "2026-04-14T08:00:00Z", createAt = "2026-04-01T08:00:03Z", updatedAt = "2026-04-14T08:00:00Z"),
                Word("w4", "d-basic", "computer", "Máy tính", status = WordStatus.BIRD.storage, correctStreak = 4, intervalDays = 21, nextReviewAt = "2026-04-18", lastReviewedAt = "2026-03-28T08:00:00Z", createAt = "2026-04-01T08:00:04Z", updatedAt = "2026-03-28T08:00:00Z"),
                Word("w5", "d-basic", "clock", "Đồng hồ", status = WordStatus.BIRD.storage, correctStreak = 5, intervalDays = 38, nextReviewAt = "2026-04-19", lastReviewedAt = "2026-03-12T08:00:00Z", createAt = "2026-04-01T08:00:05Z", updatedAt = "2026-03-12T08:00:00Z"),
            ),
        )
    }

    @After
    fun tearDownVm() {
        Dispatchers.resetMain()
    }

    private fun createViewModel(
        recorder: StudyReviewRecorder = reviewRepo,
        seed: Long = 42L,
    ): StudyViewModel = StudyViewModel(
        application = app,
        source = wordSource,
        sessionProvider = sessionRepo,
        reviewRecorder = recorder,
        studyDayRecorder = dayRecorder,
        studyClock = clock,
        currentUserId = currentUserId,
        activeSession = sessions,
        quizSeedProvider = { seed },
    )

    @Test
    fun readOnlyStatisticsUsage_neverMutatesStatusOrCreatesHistoryOrStudyDays() = runTest {
        val statsVm = createViewModel()
        val loaded = awaitReal { statsVm.words.first { it.size == 5 } }
        assertEquals(5, loaded.size)
        assertEquals(StudyUiPhase.Idle, statsVm.uiPhase.value)

        // w4 và w5 bỏ lâu không được tự hạ bậc (không còn idle demotion khi đọc)
        val w4 = db.wordDao().getById("w4")!!
        assertEquals(WordStatus.BIRD.storage, w4.status)
        assertEquals("2026-03-28T08:00:00Z", w4.updatedAt)
        assertEquals(0, db.studyHistoryDao().countAll())
        assertTrue(dayRecorder.recordedDays.isEmpty())
    }

    @Test
    fun allThreeModes_produceIdenticalSrsProgressForSameCorrectAndWrongInputs() = runTest {
        // Chuẩn bị 3 Tổ tách biệt, mỗi Tổ có 1 từ đích đến hạn giống hệt nhau về tiến độ SRS (SC-001);
        // Tổ Quiz có thêm 3 từ tương lai để làm ngân hàng đáp án nhiễu (không bị chấm tiến độ).
        db.deckDao().insertAll(
            listOf(
                Deck("d-eq-fc", testUserId, "Tổ EQ FC", createAt = "2026-04-01T08:00:00Z"),
                Deck("d-eq-qz", testUserId, "Tổ EQ QZ", createAt = "2026-04-01T08:00:00Z"),
                Deck("d-eq-ty", testUserId, "Tổ EQ TY", createAt = "2026-04-01T08:00:00Z"),
            ),
        )
        db.wordDao().insertAll(
            listOf(
                Word("eq-fc", "d-eq-fc", "nest", "tổ chim", status = WordStatus.BIRD.storage, correctStreak = 4, wrongCount = 2, intervalDays = 38, nextReviewAt = "2026-04-20", lastReviewedAt = "2026-03-13T08:00:00Z", createAt = "2026-04-01T08:00:10Z", updatedAt = "2026-03-13T08:00:00Z", easeFactor = 2.5),
                Word("eq-qz", "d-eq-qz", "wing", "đôi cánh", status = WordStatus.BIRD.storage, correctStreak = 4, wrongCount = 2, intervalDays = 38, nextReviewAt = "2026-04-20", lastReviewedAt = "2026-03-13T08:00:00Z", createAt = "2026-04-01T08:00:11Z", updatedAt = "2026-03-13T08:00:00Z", easeFactor = 2.5),
                Word("eq-qz-d1", "d-eq-qz", "sky", "bầu trời", status = WordStatus.BIRD.storage, nextReviewAt = "2026-05-20", lastReviewedAt = "2026-04-19T08:00:00Z", createAt = "2026-04-01T08:00:12Z", updatedAt = "2026-04-19T08:00:00Z"),
                Word("eq-qz-d2", "d-eq-qz", "cloud", "đám mây", status = WordStatus.BIRD.storage, nextReviewAt = "2026-05-20", lastReviewedAt = "2026-04-19T08:00:00Z", createAt = "2026-04-01T08:00:13Z", updatedAt = "2026-04-19T08:00:00Z"),
                Word("eq-qz-d3", "d-eq-qz", "wind", "cơn gió", status = WordStatus.BIRD.storage, nextReviewAt = "2026-05-20", lastReviewedAt = "2026-04-19T08:00:00Z", createAt = "2026-04-01T08:00:14Z", updatedAt = "2026-04-19T08:00:00Z"),
                Word("eq-ty", "d-eq-ty", "beak", "mỏ chim", status = WordStatus.BIRD.storage, correctStreak = 4, wrongCount = 2, intervalDays = 38, nextReviewAt = "2026-04-20", lastReviewedAt = "2026-03-13T08:00:00Z", createAt = "2026-04-01T08:00:15Z", updatedAt = "2026-03-13T08:00:00Z", easeFactor = 2.5),
            ),
        )

        // 1. Flashcard: chấm sai eq-fc
        val vmFc = createViewModel()
        vmFc.startSession(StudyRequest(testUserId, deckId = "d-eq-fc", mode = StudySessionMode.FLASHCARD, scope = StudyScope.DUE))
        awaitReal { vmFc.uiPhase.first { it == StudyUiPhase.Ready } }
        assertEquals("eq-fc", vmFc.currentCard?.id)
        vmFc.markCard(false)
        awaitReal { vmFc.uiPhase.first { it == StudyUiPhase.Result } }

        // 2. Quiz: chấm sai eq-qz (1 target đến hạn + 3 đáp án nhiễu tương lai)
        val vmQz = createViewModel()
        vmQz.startSession(StudyRequest(testUserId, deckId = "d-eq-qz", mode = StudySessionMode.QUIZ, scope = StudyScope.DUE))
        awaitReal { vmQz.uiPhase.first { it == StudyUiPhase.Ready } }
        val qz = vmQz.currentQuestion!!
        assertEquals("eq-qz", qz.word.id)
        vmQz.answerQuestion((qz.correctIndex + 1) % qz.options.size)
        awaitReal { vmQz.selected.first { it != null } }
        vmQz.nextQuizQuestion()
        awaitReal { vmQz.uiPhase.first { it == StudyUiPhase.Result } }

        // 3. Type-in: chấm sai eq-ty
        val vmTy = createViewModel()
        vmTy.startSession(StudyRequest(testUserId, deckId = "d-eq-ty", mode = StudySessionMode.TYPE_IN, scope = StudyScope.DUE))
        awaitReal { vmTy.uiPhase.first { it == StudyUiPhase.Ready } }
        assertEquals("eq-ty", vmTy.currentTypeWord?.id)
        vmTy.submitTyped("wrong-answer")
        awaitReal { vmTy.typedCorrect.first { it == false } }
        vmTy.nextTypeWord()
        awaitReal { vmTy.uiPhase.first { it == StudyUiPhase.Result } }

        val fcWord = db.wordDao().getById("eq-fc")!!
        val qzWord = db.wordDao().getById("eq-qz")!!
        val tyWord = db.wordDao().getById("eq-ty")!!

        // Cả 3 mode ra kết quả SRS y hệt nhau (BIRD -> CHICK, streak=0, wrong=3, interval=1, EF=1.96, due=2026-04-21)
        listOf(fcWord, qzWord, tyWord).forEach { w ->
            assertEquals(WordStatus.CHICK.storage, w.status)
            assertEquals(0, w.correctStreak)
            assertEquals(3, w.wrongCount)
            assertEquals(1, w.intervalDays)
            assertEquals("2026-04-21", w.nextReviewAt)
            assertEquals(1.96, w.easeFactor, 0.0001)
        }
        assertEquals(HistoryMode.FLASHCARD.storage, db.studyHistoryDao().getByWordId("eq-fc").single().mode)
        assertEquals(HistoryMode.QUIZ.storage, db.studyHistoryDao().getByWordId("eq-qz").single().mode)
        assertEquals(HistoryMode.TYPE_IN.storage, db.studyHistoryDao().getByWordId("eq-ty").single().mode)
        // Từ nhiễu trong ngân hàng Quiz không bao giờ bị ghi lịch sử hay sửa tiến độ
        assertTrue(db.studyHistoryDao().getByWordId("eq-qz-d1").isEmpty())
        assertEquals("2026-04-19T08:00:00Z", db.wordDao().getById("eq-qz-d1")?.updatedAt)
    }

    @Test
    fun leaveMidSession_keepsCommittedWordsAndLeavesUnansweredWordsUntouched() = runTest {
        val vm = createViewModel()
        vm.ensureSessionStarted()
        awaitReal { vm.uiPhase.first { it == StudyUiPhase.Ready } }
        assertEquals(5, vm.sessionSize)

        // Thứ tự planner: w4 (quá hạn 04-18), w5 (quá hạn 04-19), w3 (hôm nay 04-20), w1 (mới), w2 (mới)
        val firstId = vm.currentCard!!.id
        val secondId = "w5"
        assertEquals("w4", firstId)

        // Chấm đúng 1 câu rồi rời màn hình (không hoàn thành 4 từ còn lại)
        vm.markCard(true)
        awaitReal { vm.cardIndex.first { it == 1 } }
        assertEquals(secondId, vm.currentCard?.id)

        // w4 đã được lưu tiến độ & lịch sử; w5/w3/w1/w2 chưa trả lời phải còn nguyên y cũ
        val savedW4 = db.wordDao().getById("w4")!!
        assertEquals(5, savedW4.correctStreak)
        assertEquals("2026-04-20T10:00:00Z", savedW4.lastReviewedAt)
        assertEquals(1, db.studyHistoryDao().countAll())
        assertEquals(listOf(testUserId to today), dayRecorder.recordedDays)

        val untouchedW1 = db.wordDao().getById("w1")!!
        assertNull(untouchedW1.lastReviewedAt)
        assertEquals(0, untouchedW1.correctStreak)
    }

    @Test
    fun saveErrorKeepsSameQuestionAndEntryId_retryCommitsOnceWithoutDuplicating() = runTest {
        var shouldFail = true
        val seenEntryIds = mutableListOf<String>()
        val flakyRecorder = object : StudyReviewRecorder {
            override suspend fun recordAnswer(answer: ReviewAnswer): ReviewCommitResult {
                seenEntryIds.add(answer.entryId)
                if (shouldFail) throw IllegalStateException("Disk full")
                return reviewRepo.recordAnswer(answer)
            }
        }

        val vm = createViewModel(recorder = flakyRecorder)
        vm.ensureSessionStarted()
        awaitReal { vm.uiPhase.first { it == StudyUiPhase.Ready } }
        val targetId = vm.currentCard!!.id

        // Lần 1: lỗi lưu -> KHÔNG chuyển câu, hiện saveError, không ghi ngày học
        vm.markCard(true)
        awaitReal { vm.saveError.first { it != null } }
        assertEquals(0, vm.cardIndex.value)
        assertEquals(targetId, vm.currentCard?.id)
        assertTrue(vm.hasPendingRetry)
        assertEquals(0, db.studyHistoryDao().countAll())
        assertTrue(dayRecorder.recordedDays.isEmpty())

        // Lần 2: retry dùng đúng cùng entryId -> lưu thành công và chuyển sang câu tiếp theo
        shouldFail = false
        vm.retryPendingAnswer()
        awaitReal { vm.cardIndex.first { it == 1 } }
        assertNull(vm.saveError.value)
        assertEquals(2, seenEntryIds.size)
        assertEquals("Retry must reuse identical deterministic entryId", seenEntryIds[0], seenEntryIds[1])
        assertEquals(1, db.studyHistoryDao().countAll())
        assertEquals(1, dayRecorder.recordedDays.size)
    }

    @Test
    fun us3_continueSessionOnlyOnExplicitClick_andFreeReviewChainsAllWithoutBoostingFutureWords() = runTest {
        // Tạo thêm 25 từ mới (tổng 3 reviewed + 27 new = 30 due) để test nhiều phiên liên tiếp
        val extraWords = (6..30).map { i ->
            Word(
                wordId = "w%02d".format(i),
                deckId = "d-basic",
                term = "term$i",
                meaning = "nghĩa $i",
                status = WordStatus.EGG.storage,
                createAt = "2026-04-01T08:01:%02dZ".format(i),
                updatedAt = "2026-04-01T08:01:%02dZ".format(i),
            )
        }
        db.wordDao().insertAll(extraWords)

        val vm = createViewModel()
        vm.ensureSessionStarted()
        awaitReal { vm.uiPhase.first { it == StudyUiPhase.Ready } }
        // 3 reviewedDue + tối đa 5 new = 8 thẻ cho phiên DUE đầu tiên
        assertEquals(8, vm.sessionSize)

        repeat(8) {
            vm.markCard(true)
            awaitReal { vm.uiPhase.first { it == StudyUiPhase.Ready || it == StudyUiPhase.Result } }
        }

        // Ở màn kết quả: KHÔNG tự mở phiên mới, remainingDue = 22
        assertEquals(StudyMode.FLASHCARD_RESULT, vm.mode.value)
        assertEquals(StudyUiPhase.Result, vm.uiPhase.value)
        assertEquals(22, vm.remainingCounts.value?.dueCount)

        // Chỉ click Học tiếp phiên mới -> mở phiên mới với 5 từ mới (trần 5 mới)
        vm.continueSession()
        awaitReal { vm.uiPhase.first { it == StudyUiPhase.Ready } }
        assertEquals(StudyMode.FLASHCARD, vm.mode.value)
        assertEquals(5, vm.sessionSize)

        // Kiểm tra Ôn thêm tự do (scope ALL) trên toàn bộ 30 từ:
        // Lượt 1: 20 từ; Lượt 2 (Học tiếp): 10 từ còn lại không trùng; các từ đã hẹn tương lai không tăng streak khi đúng
        val w4BeforePractice = db.wordDao().getById("w4")!!
        assertEquals("2026-06-12", w4BeforePractice.nextReviewAt)
        val streakBeforePractice = w4BeforePractice.correctStreak

        vm.startFreeReview(StudySessionMode.FLASHCARD)
        awaitReal { vm.uiPhase.first { it == StudyUiPhase.Ready } }
        assertEquals(20, vm.sessionSize)
        val pass1Ids = mutableListOf<String>()
        repeat(20) {
            pass1Ids.add(vm.currentCard!!.id)
            vm.markCard(true)
            awaitReal { vm.uiPhase.first { it == StudyUiPhase.Ready || it == StudyUiPhase.Result } }
        }
        assertEquals(StudyUiPhase.Result, vm.uiPhase.value)
        assertEquals(10, vm.remainingCounts.value?.remainingAllCount)

        // w4 đã hẹn tương lai -> trả lời đúng trong ôn tự do KHÔNG tăng streak hay lịch (FR-012)
        val w4AfterPractice = db.wordDao().getById("w4")!!
        assertEquals(streakBeforePractice, w4AfterPractice.correctStreak)
        assertEquals(w4BeforePractice.nextReviewAt, w4AfterPractice.nextReviewAt)

        // Học tiếp chuỗi ALL -> đúng 10 từ còn lại, không trùng với 20 từ lượt 1
        vm.continueSession()
        awaitReal { vm.uiPhase.first { it == StudyUiPhase.Ready } }
        assertEquals(10, vm.sessionSize)
        val pass2Ids = mutableListOf<String>()
        repeat(10) {
            pass2Ids.add(vm.currentCard!!.id)
            vm.markCard(true)
            awaitReal { vm.uiPhase.first { it == StudyUiPhase.Ready || it == StudyUiPhase.Result } }
        }
        assertTrue(pass1Ids.intersect(pass2Ids.toSet()).isEmpty())
        assertEquals(0, vm.remainingCounts.value?.remainingAllCount)
    }

    @Test
    fun midSessionUserSwitchAndWordDeletion_cancelOrSkipCleanlyWithoutCrossAccountWrite() = runTest {
        db.userDao().insert(User("user-other", "other@wordnest.local", createAt = "2026-04-01T00:00:00Z"))
        val vm = createViewModel()
        vm.ensureSessionStarted()
        awaitReal { vm.uiPhase.first { it == StudyUiPhase.Ready } }

        // Xóa mềm thẻ thứ 2 (w5) trước khi chuyển sang -> phải tự bỏ qua w5
        db.wordDao().softDelete("w5", "2026-04-20T10:01:00Z")
        vm.markCard(true) // chấm w4
        awaitReal { vm.cardIndex.first { it == 2 } }
        assertEquals("w3", vm.currentCard?.id)
        assertTrue(db.studyHistoryDao().getByWordId("w5").isEmpty())

        // Đổi tài khoản giữa phiên -> hủy phiên ngay lập tức (CancelledUserChanged)
        sessions.value = ReadySession("user-other", 2L)
        currentUserId.value = "user-other"
        awaitReal { vm.uiPhase.first { it == StudyUiPhase.CancelledUserChanged } }

        // Thao tác trễ không được ghi lịch sử hay sửa w3
        val historyBefore = db.studyHistoryDao().countAll()
        vm.markCard(true)
        assertEquals(historyBefore, db.studyHistoryDao().countAll())
    }

    @Test
    fun typeIn_currentTypeExample_replacesWordWithHoleAndUpdatesLive() = runTest {
        val wordRepo = WordRepository(db.wordDao(), db.deckDao(), { currentInstant.toString() }, { "2026-04-20" })
        assertTrue(wordRepo.updateExample("w1", "I go to the airport by bus.").isSuccess)
        assertTrue(wordRepo.updateExample("w2", "I eat an ___ every day.").isSuccess)
        assertTrue(wordRepo.updateExample("w3", "A notebook is on the desk.").isSuccess)

        val vm = createViewModel()
        awaitReal { vm.words.first { it.size == 5 } }
        vm.startTypeIn(scopeOverride = StudyScope.ALL)
        awaitReal { vm.uiPhase.first { it == StudyUiPhase.Ready } }

        val seenById = mutableMapOf<String, String?>()
        repeat(vm.typeTotal) { step ->
            val current = vm.currentTypeWord!!
            seenById[current.id] = vm.currentTypeExample.value
            if (current.id == "w4") {
                // Cập nhật ví dụ live qua WordRepository -> currentTypeExample cập nhật ngay
                val generated = "Check the ${current.term} carefully."
                assertTrue(wordRepo.updateExample(current.id, generated).isSuccess)
                val expected = ExampleHole.replace(generated, current.term)
                assertEquals(expected, awaitReal { vm.currentTypeExample.first { it == expected } })
            }
            val prevIdx = vm.typeIndex.value
            vm.submitTyped(current.term)
            awaitReal { vm.typedCorrect.first { it != null } }
            vm.nextTypeWord()
            if (step < vm.typeTotal - 1) {
                awaitReal { vm.typeIndex.first { it > prevIdx } }
                awaitReal { vm.typedCorrect.first { it == null } }
            } else {
                awaitReal { vm.uiPhase.first { it == StudyUiPhase.Result } }
            }
        }

        assertEquals("I go to the ___ by bus.", seenById["w1"])
        assertEquals("I eat an ___ every day.", seenById["w2"])
        assertNull(seenById["w3"])
        assertNull(seenById["w5"])
    }

    // ================= 007: US1, US2, US3 Regression & Lifecycle Tests =================

    @Test
    fun deckTypeIn_worksWithSingleWord_independentOfCanStartQuiz() = runTest {
        // Tổ chỉ có 1 từ trong khi d-basic có 5 từ: canStartQuiz của phiên theo Tổ phải là false,
        // nhưng Điền từ vẫn chạy bình thường trên đúng 1 từ đó (T014, FR-002).
        db.deckDao().insert(Deck("d-one", testUserId, "Tổ Một Từ", createAt = "2026-04-02T08:00:00Z"))
        db.wordDao().insert(
            Word(
                wordId = "one-w1",
                deckId = "d-one",
                term = "anchor",
                meaning = "mỏ neo",
                createAt = "2026-04-02T08:00:01Z",
                updatedAt = "2026-04-02T08:00:01Z",
            ),
        )

        val vm = createViewModel()
        awaitReal { vm.words.first { it.size == 6 } }
        vm.startSession(StudyRequest(testUserId, deckId = "d-one", mode = StudySessionMode.TYPE_IN, scope = StudyScope.DUE))
        awaitReal { vm.uiPhase.first { it == StudyUiPhase.Ready } }

        assertEquals(StudyMode.TYPE_IN, vm.mode.value)
        assertEquals(1, vm.typeTotal)
        assertEquals("one-w1", vm.currentTypeWord?.id)
        assertFalse("canStartQuiz must reflect deck bank only (1 meaning < 4)", vm.canStartQuiz)

        vm.submitTyped("anchor")
        awaitReal { vm.typedCorrect.first { it == true } }
        vm.nextTypeWord()
        awaitReal { vm.uiPhase.first { it == StudyUiPhase.Result } }
        assertEquals(1, vm.result.value?.correctCount)
        assertEquals(1, vm.result.value?.totalCount)
    }

    @Test
    fun fortyFiveWordDeck_srsApplies20And5Caps_andAllChains20_20_5() = runTest {
        val deckId = "d-45"
        db.deckDao().insert(Deck(deckId, testUserId, "Tổ 45 Từ", createAt = "2026-04-02T08:00:00Z"))
        db.wordDao().insertAll(DeckStudyFixtures.fortyFiveWordsDeck(deckId = deckId, today = today))

        // 1. Scope DUE: 25 reviewedDue + 10 new + 10 future
        // Phiên 1: 20 reviewedDue + 0 new
        val vmDue = createViewModel()
        vmDue.startSession(StudyRequest(testUserId, deckId = deckId, mode = StudySessionMode.FLASHCARD, scope = StudyScope.DUE))
        awaitReal { vmDue.uiPhase.first { it == StudyUiPhase.Ready } }
        assertEquals(20, vmDue.sessionSize)
        val srsPass1 = mutableListOf<String>()
        repeat(20) {
            srsPass1.add(vmDue.currentCard!!.id)
            vmDue.markCard(true)
            awaitReal { vmDue.uiPhase.first { it == StudyUiPhase.Ready || it == StudyUiPhase.Result } }
        }
        assertTrue("First DUE session must pick 20 reviewedDue words first", srsPass1.all { it.contains("-rev-") })
        assertEquals(15, vmDue.remainingCounts.value?.dueCount)

        // Phiên 2 (continueSession): 5 reviewedDue còn lại + tối đa 5 new = 10 từ
        vmDue.continueSession()
        awaitReal { vmDue.uiPhase.first { it == StudyUiPhase.Ready } }
        assertEquals(10, vmDue.sessionSize)
        val srsPass2 = mutableListOf<String>()
        repeat(10) {
            srsPass2.add(vmDue.currentCard!!.id)
            vmDue.markCard(true)
            awaitReal { vmDue.uiPhase.first { it == StudyUiPhase.Ready || it == StudyUiPhase.Result } }
        }
        assertEquals(5, srsPass2.count { it.contains("-rev-") })
        assertEquals(5, srsPass2.count { it.contains("-new-") })
        assertEquals(5, vmDue.remainingCounts.value?.dueCount)

        // Phiên 3 (continueSession): 5 new cuối -> hết due (10 từ future tuyệt đối không lọt vào DUE)
        vmDue.continueSession()
        awaitReal { vmDue.uiPhase.first { it == StudyUiPhase.Ready } }
        assertEquals(5, vmDue.sessionSize)
        repeat(5) {
            assertTrue(vmDue.currentCard!!.id.contains("-new-"))
            vmDue.markCard(true)
            awaitReal { vmDue.uiPhase.first { it == StudyUiPhase.Ready || it == StudyUiPhase.Result } }
        }
        assertEquals(0, vmDue.remainingCounts.value?.dueCount)

        // Gọi lại DUE khi đã hết -> EmptyDue, không tự đổi sang ALL (FR-006, US2 AC4)
        vmDue.continueSession()
        awaitReal { vmDue.uiPhase.first { it is StudyUiPhase.EmptyDue } }
        assertEquals(StudyScope.DUE, vmDue.activeRequest.value?.scope)

        // 2. Scope ALL trên đúng Tổ 45 từ -> chuỗi phiên 20 / 20 / 5 không trùng lặp (SC-004)
        val vmAll = createViewModel()
        vmAll.startSession(StudyRequest(testUserId, deckId = deckId, mode = StudySessionMode.FLASHCARD, scope = StudyScope.ALL))
        awaitReal { vmAll.uiPhase.first { it == StudyUiPhase.Ready } }
        assertEquals(20, vmAll.sessionSize)
        val allPass1 = mutableSetOf<String>()
        repeat(20) {
            allPass1.add(vmAll.currentCard!!.id)
            vmAll.markCard(true)
            awaitReal { vmAll.uiPhase.first { it == StudyUiPhase.Ready || it == StudyUiPhase.Result } }
        }
        assertEquals(25, vmAll.remainingCounts.value?.remainingAllCount)

        vmAll.continueSession()
        awaitReal { vmAll.uiPhase.first { it == StudyUiPhase.Ready } }
        assertEquals(20, vmAll.sessionSize)
        val allPass2 = mutableSetOf<String>()
        repeat(20) {
            allPass2.add(vmAll.currentCard!!.id)
            vmAll.markCard(true)
            awaitReal { vmAll.uiPhase.first { it == StudyUiPhase.Ready || it == StudyUiPhase.Result } }
        }
        assertEquals(5, vmAll.remainingCounts.value?.remainingAllCount)

        vmAll.continueSession()
        awaitReal { vmAll.uiPhase.first { it == StudyUiPhase.Ready } }
        assertEquals(5, vmAll.sessionSize)
        val allPass3 = mutableSetOf<String>()
        repeat(5) {
            allPass3.add(vmAll.currentCard!!.id)
            vmAll.markCard(true)
            awaitReal { vmAll.uiPhase.first { it == StudyUiPhase.Ready || it == StudyUiPhase.Result } }
        }
        assertEquals(0, vmAll.remainingCounts.value?.remainingAllCount)
        assertEquals(45, (allPass1 + allPass2 + allPass3).size)
    }

    @Test
    fun requestExitDuringAnswerSaving_defersUntilCommitCompletes_andKeepsCommitWithoutExtraAnswer() = runTest {
        val gate = CompletableDeferred<Unit>()
        val gatedRecorder = object : StudyReviewRecorder {
            override suspend fun recordAnswer(answer: ReviewAnswer): ReviewCommitResult {
                gate.await()
                return reviewRepo.recordAnswer(answer)
            }
        }
        val vm = createViewModel(recorder = gatedRecorder)
        vm.startSession(StudyRequest(testUserId, deckId = "d-basic", mode = StudySessionMode.FLASHCARD, scope = StudyScope.DUE))
        awaitReal { vm.uiPhase.first { it == StudyUiPhase.Ready } }

        val exits = mutableListOf<StudyExitTarget>()
        val collectJob = backgroundScope.launch(testDispatcher) {
            vm.exitEvents.collect { exits.add(it) }
        }

        // Bấm chấm câu đầu tiên -> đang ở AnswerSaving
        vm.markCard(true)
        awaitReal { vm.uiPhase.first { it == StudyUiPhase.AnswerSaving } }

        // Người dùng bấm Back ngay lúc đang lưu -> phải hoãn thoát (chưa emit exit)
        vm.requestExit()
        assertTrue(vm.isExitPending)
        assertTrue("Must wait for in-flight Room transaction before exiting", exits.isEmpty())

        // Cho giao dịch hoàn tất -> giữ commit câu đầu, không ghi câu 2, rồi mới thoát
        gate.complete(Unit)
        awaitCondition { exits.size == 1 }
        assertEquals(StudyExitTarget.ORIGIN, exits.single())
        assertEquals(1, db.studyHistoryDao().countAll())
        assertEquals(1, dayRecorder.recordedDays.size)
        collectJob.cancel()
    }

    @Test
    fun requestExitDuringFailedAnswerSaving_exitsCleanlyAfterRollbackWithoutReplay() = runTest {
        val gate = CompletableDeferred<Unit>()
        val failingRecorder = object : StudyReviewRecorder {
            override suspend fun recordAnswer(answer: ReviewAnswer): ReviewCommitResult {
                gate.await()
                throw IllegalStateException("Simulated rollback")
            }
        }
        val vm = createViewModel(recorder = failingRecorder)
        vm.startSession(StudyRequest(testUserId, deckId = "d-basic", mode = StudySessionMode.FLASHCARD, scope = StudyScope.DUE))
        awaitReal { vm.uiPhase.first { it == StudyUiPhase.Ready } }

        val exits = mutableListOf<StudyExitTarget>()
        val collectJob = backgroundScope.launch(testDispatcher) {
            vm.exitEvents.collect { exits.add(it) }
        }

        vm.markCard(true)
        awaitReal { vm.uiPhase.first { it == StudyUiPhase.AnswerSaving } }
        vm.requestExit()
        assertTrue(exits.isEmpty())

        gate.complete(Unit)
        awaitCondition { exits.size == 1 }
        assertEquals(StudyExitTarget.ORIGIN, exits.single())
        assertFalse(vm.hasPendingRetry)
        assertNull(vm.saveError.value)
        assertEquals(0, db.studyHistoryDao().countAll())
        collectJob.cancel()
    }

    @Test
    fun midSessionDeckSoftDelete_stopsSafelyAndExitsToDeckList_keepingPriorCommits() = runTest {
        val vm = createViewModel()
        vm.startSession(StudyRequest(testUserId, deckId = "d-basic", mode = StudySessionMode.FLASHCARD, scope = StudyScope.DUE))
        awaitReal { vm.uiPhase.first { it == StudyUiPhase.Ready } }

        // Lưu xong câu 1
        vm.markCard(true)
        awaitReal { vm.cardIndex.first { it == 1 } }
        assertEquals(1, db.studyHistoryDao().countAll())

        // Xóa mềm cả Tổ giữa phiên -> câu tiếp theo dừng an toàn với MissingOrForbiddenDeck
        db.deckDao().softDeleteWithWords("d-basic", "2026-04-20T10:05:00Z")
        vm.markCard(true)
        val phase = awaitReal { vm.uiPhase.first { it is StudyUiPhase.MissingOrForbiddenDeck } }
        assertTrue(phase is StudyUiPhase.MissingOrForbiddenDeck)
        // Câu đã lưu trước đó còn nguyên; câu sau không ghi thêm
        assertEquals(1, db.studyHistoryDao().countAll())

        val exits = mutableListOf<StudyExitTarget>()
        val collectJob = backgroundScope.launch(testDispatcher) {
            vm.exitEvents.collect { exits.add(it) }
        }
        vm.requestExit()
        awaitCondition { exits.size == 1 }
        assertEquals(StudyExitTarget.DECK_LIST, exits.single())
        collectJob.cancel()
    }

    @Test
    fun midSessionQuizDistractorDeleted_stopsWithNotEnoughMeanings_neverBorrowsFromOtherDeck() = runTest {
        // Tạo Tổ A đúng 4 nghĩa + Tổ B có 5 nghĩa khác để đảm bảo không mượn đáp án từ Tổ B
        db.deckDao().insert(Deck("d-quiz-a", testUserId, "Tổ Quiz A", createAt = "2026-04-02T08:00:00Z"))
        db.wordDao().insertAll(
            listOf(
                Word("qa1", "d-quiz-a", "sun", "mặt trời", createAt = "2026-04-02T08:00:01Z", updatedAt = "2026-04-02T08:00:01Z"),
                Word("qa2", "d-quiz-a", "moon", "mặt trăng", createAt = "2026-04-02T08:00:02Z", updatedAt = "2026-04-02T08:00:02Z"),
                Word("qa3", "d-quiz-a", "star", "ngôi sao", createAt = "2026-04-02T08:00:03Z", updatedAt = "2026-04-02T08:00:03Z"),
                Word("qa4", "d-quiz-a", "rain", "cơn mưa", createAt = "2026-04-02T08:00:04Z", updatedAt = "2026-04-02T08:00:04Z"),
            ),
        )

        val vm = createViewModel()
        vm.startSession(StudyRequest(testUserId, deckId = "d-quiz-a", mode = StudySessionMode.QUIZ, scope = StudyScope.DUE))
        awaitReal { vm.uiPhase.first { it == StudyUiPhase.Ready } }
        assertEquals(4, vm.quizTotal)

        // Trả lời câu 1
        val q1 = vm.currentQuestion!!
        vm.answerQuestion(q1.correctIndex)
        awaitReal { vm.selected.first { it != null } }

        // Xóa mềm từ thứ 4 (qa4) giữa phiên -> Tổ Quiz A chỉ còn 3 nghĩa (< 4) dù d-basic vẫn có 5 nghĩa
        db.wordDao().softDelete("qa4", "2026-04-20T10:02:00Z")
        vm.nextQuizQuestion()

        val phase = awaitReal { vm.uiPhase.first { it is StudyUiPhase.NotEnoughDistinctMeanings } }
        assertTrue(phase is StudyUiPhase.NotEnoughDistinctMeanings)
        assertEquals(3, (phase as StudyUiPhase.NotEnoughDistinctMeanings).distinctMeaningCount)
        // Câu 1 đã commit vẫn được giữ nguyên, các câu còn lại không ghi thêm
        assertEquals(1, db.studyHistoryDao().countAll())
    }

    @Test
    fun renamingDeckMidSession_updatesStudyContextDeckNameWithoutRestartingQueue() = runTest {
        val vm = createViewModel()
        vm.startSession(StudyRequest(testUserId, deckId = "d-basic", mode = StudySessionMode.FLASHCARD, scope = StudyScope.DUE))
        awaitReal { vm.uiPhase.first { it == StudyUiPhase.Ready } }
        assertEquals("Từ vựng cơ bản", vm.studyContext.value.deckName)

        vm.markCard(true)
        awaitReal { vm.cardIndex.first { it == 1 } }

        db.deckDao().updateInfo(
            deckId = "d-basic",
            name = "Từ vựng nâng cao / IELTS? & Cơ bản",
            description = null,
            icon = "book",
            color = "#4CAF7A",
            updatedAt = "2026-04-20T10:10:00Z",
        )

        val updated = awaitReal {
            vm.studyContext.first { it.deckName == "Từ vựng nâng cao / IELTS? & Cơ bản" }
        }
        assertEquals("Từ vựng nâng cao / IELTS? & Cơ bản", updated.deckName)
        // Phiên đang chạy không bị reset về thẻ 0
        assertEquals(1, vm.cardIndex.value)
        assertEquals(StudyUiPhase.Ready, vm.uiPhase.value)
    }
}
