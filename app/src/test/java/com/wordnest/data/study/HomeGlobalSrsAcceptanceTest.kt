package com.wordnest.data.study

import android.app.Application
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.test.core.app.ApplicationProvider
import com.wordnest.BaseDbTest
import com.wordnest.data.StudyHistoryRepository
import com.wordnest.data.auth.ReadySession
import com.wordnest.data.local.entity.Deck
import com.wordnest.data.local.entity.User
import com.wordnest.data.local.entity.Word
import com.wordnest.data.remote.AiAssistantRepository
import com.wordnest.data.remote.AiChatTurn
import com.wordnest.data.remote.AiResult
import com.wordnest.data.remote.ClozeExample
import com.wordnest.data.repository.DeckRepository
import com.wordnest.data.repository.StudyReviewRepository
import com.wordnest.data.repository.StudySessionRepository
import com.wordnest.ui.navigation.StudyNavigation
import com.wordnest.util.WordStatus
import com.wordnest.viewmodel.HomeViewModel
import com.wordnest.viewmodel.StudyMode
import com.wordnest.viewmodel.StudyViewModel
import com.wordnest.viewmodel.StudyViewModelFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * Kiểm chứng toàn bộ ma trận S01–S06 cho Trang chủ và SRS toàn kho (009 — T011–T013):
 * - S01: Vừa học Tổ A rồi mở Home Start -> vào thẳng global DUE, chọn từ ở B/C, không mang deckId cũ.
 * - S02: Từ học hôm qua hẹn tương lai bị loại; từ học hôm qua đến hạn hôm nay được chọn.
 * - S03: 12 cần ôn + 30 mới + 50 tương lai qua nhiều Tổ -> đúng 17 câu (12 ôn + 5 mới), 0 tương lai.
 * - S04: 30 mới -> 5 câu; chỉ tương lai -> EmptyDue; >20 cần ôn -> tối đa 20 cần ôn trước.
 * - S05: Đóng/mở app sau lưu câu, qua nửa đêm -> không ghi trùng, không học lại từ tương lai, Home/planner đồng nhất.
 * - S06: Home hết due -> global ALL trực tiếp qua hành động riêng, không phải bấm lại ở EmptyDue.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class HomeGlobalSrsAcceptanceTest : BaseDbTest() {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = UnconfinedTestDispatcher()
    private val userId = "s-matrix-user"
    private var nowInstant: Instant = Instant.parse("2026-06-10T09:00:00Z")
    private val today: LocalDate get() = nowInstant.atZone(ZoneOffset.UTC).toLocalDate()

    private lateinit var app: Application
    private lateinit var dsScope: CoroutineScope
    private lateinit var dataStore: DataStore<Preferences>
    private lateinit var mixedStore: DataStoreMixedStudyProgressStore
    private lateinit var dayRepo: StudyHistoryRepository
    private lateinit var clock: SystemStudyClock
    private lateinit var uidFlow: MutableStateFlow<String>
    private lateinit var sessions: MutableStateFlow<ReadySession?>
    private lateinit var sessionRepo: StudySessionRepository
    private lateinit var reviewRepo: StudyReviewRepository
    private lateinit var wordSource: RoomStudyWordSource
    private lateinit var deckRepo: DeckRepository

    @Before
    fun setUpSrs() = runTest {
        Dispatchers.setMain(testDispatcher)
        app = ApplicationProvider.getApplicationContext()
        dsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        dataStore = PreferenceDataStoreFactory.create(
            scope = dsScope,
            produceFile = { tempFolder.newFile("home_srs_test.preferences_pb") },
        )
        nowInstant = Instant.parse("2026-06-10T09:00:00Z")
        clock = SystemStudyClock(
            instantProvider = { nowInstant },
            zoneProvider = { ZoneOffset.UTC },
        )
        uidFlow = MutableStateFlow(userId)
        sessions = MutableStateFlow(ReadySession(userId, 1L))
        mixedStore = DataStoreMixedStudyProgressStore(dataStore)
        dayRepo = StudyHistoryRepository.forDataStore(
            dataStore = dataStore,
            currentUserId = uidFlow,
            historyDao = db.studyHistoryDao(),
            activeSession = sessions,
            zoneProvider = clock::zoneId,
        )
        sessionRepo = StudySessionRepository(db, clock = clock, currentUserId = uidFlow, activeSession = sessions)
        reviewRepo = StudyReviewRepository(db, currentUserId = uidFlow, activeSession = sessions)
        wordSource = RoomStudyWordSource(db.wordDao(), uidFlow, zoneProvider = clock::zoneId, activeSession = sessions)
        deckRepo = DeckRepository(db.deckDao(), db, activeSession = sessions, dayFlow = clock.currentDay)

        db.userDao().insert(User(userId, "s@fixture.invalid", createAt = "2026-05-01T00:00:00Z"))
    }

    @After
    fun tearDownSrs() {
        if (::dsScope.isInitialized) dsScope.cancel()
        Dispatchers.resetMain()
    }

    private fun createStudyVm(
        rawRoute: String,
        quizSeed: Long = 42L,
        usePersistence: Boolean = false,
        aiRepository: AiAssistantRepository? = null,
    ): StudyViewModel {
        val parsed = StudyNavigation.parseRoute(rawRoute, currentUserId = userId)
        return StudyViewModelFactory(
            application = app,
            routeResult = parsed,
            source = wordSource,
            sessionProvider = sessionRepo,
            reviewRecorder = reviewRepo,
            studyDayRecorder = if (usePersistence) dayRepo else null,
            studyClock = clock,
            currentUserId = uidFlow,
            activeSession = sessions,
            quizSeedProvider = { quizSeed },
            aiRepository = aiRepository,
            mixedProgressStore = if (usePersistence) mixedStore else null,
        ).create(StudyViewModel::class.java)
    }

    private fun createHomeVm(usePersistence: Boolean = false): HomeViewModel = HomeViewModel(
        application = app,
        studyDays = if (usePersistence) dayRepo.completedGlobalReviewDays else flowOf(emptySet()),
        source = wordSource,
        deckRepository = deckRepo,
        currentUserId = uidFlow,
        studyClock = clock,
        mixedProgressStore = if (usePersistence) mixedStore else null,
    )

    @Test
    fun s01_homeStartAfterStudyingDeckA_picksDueWordsFromDecksBAndCWithoutLeakingDeckId() = runTest {
        db.deckDao().insertAll(
            listOf(
                Deck("deck-a", userId, "Tổ A", createAt = "2026-06-01T08:00:00Z"),
                Deck("deck-b", userId, "Tổ B", createAt = "2026-06-02T08:00:00Z"),
                Deck("deck-c", userId, "Tổ C", createAt = "2026-06-03T08:00:00Z"),
            ),
        )
        db.wordDao().insertAll(
            listOf(
                Word("wa-1", "deck-a", "alpha", "một", createAt = "2026-06-01T08:00:01Z", updatedAt = "2026-06-01T08:00:01Z"),
                Word("wb-1", "deck-b", "bravo", "hai", status = WordStatus.CHICK.storage, nextReviewAt = "2026-06-09", lastReviewedAt = "2026-06-03T08:00:00Z", createAt = "2026-06-02T08:00:01Z", updatedAt = "2026-06-03T08:00:00Z"),
                Word("wc-1", "deck-c", "charlie", "ba", status = WordStatus.CHICK.storage, nextReviewAt = "2026-06-10", lastReviewedAt = "2026-06-04T08:00:00Z", createAt = "2026-06-03T08:00:01Z", updatedAt = "2026-06-04T08:00:00Z"),
            ),
        )

        // 1. Học xong Tổ A
        val deckVm = createStudyVm(StudyNavigation.buildRoute("deck-a", StudySessionMode.FLASHCARD, StudyScope.DUE))
        deckVm.ensureSessionStarted()
        awaitReal { deckVm.uiPhase.first { it == StudyUiPhase.Ready } }
        assertEquals(1, deckVm.sessionSize)
        deckVm.markCard(true)
        awaitReal { deckVm.uiPhase.first { it == StudyUiPhase.Result } }

        // 2. Quay về Home bấm "Bắt đầu học" -> route toàn kho mặc định, không mang deck-a
        val homeStudyVm = createStudyVm(StudyNavigation.buildRoute())
        homeStudyVm.ensureSessionStarted()
        awaitReal { homeStudyVm.uiPhase.first { it == StudyUiPhase.Ready } }

        assertNull(homeStudyVm.activeRequest.value?.deckId)
        assertEquals(StudyScope.DUE, homeStudyVm.activeRequest.value?.scope)
        assertEquals(2, homeStudyVm.sessionSize)
        assertEquals("wb-1", homeStudyVm.currentCard?.id)
        homeStudyVm.markCard(true)
        awaitReal { homeStudyVm.cardIndex.first { it == 1 } }
        assertEquals("wc-1", homeStudyVm.currentCard?.id)
    }

    @Test
    fun s02_yesterdayFutureExcluded_yesterdayDueTodayIncluded() = runTest {
        db.deckDao().insert(Deck("deck-s02", userId, "Tổ S02", createAt = "2026-06-01T08:00:00Z"))
        db.wordDao().insertAll(
            listOf(
                // Học hôm qua (06-09), hẹn tương lai (06-15) -> KHÔNG vào DUE hôm nay (06-10)
                Word(
                    wordId = "w-future",
                    deckId = "deck-s02",
                    term = "future",
                    meaning = "tương lai",
                    status = WordStatus.CHICK.storage,
                    correctStreak = 2,
                    intervalDays = 6,
                    nextReviewAt = "2026-06-15",
                    lastReviewedAt = "2026-06-09T09:00:00Z",
                    createAt = "2026-06-01T08:00:01Z",
                    updatedAt = "2026-06-09T09:00:00Z",
                ),
                // Học hôm qua (06-09), hẹn hôm nay (06-10) -> ĐƯỢC ôn theo SRS
                Word(
                    wordId = "w-due-today",
                    deckId = "deck-s02",
                    term = "today",
                    meaning = "hôm nay",
                    status = WordStatus.EGG.storage,
                    correctStreak = 1,
                    intervalDays = 1,
                    nextReviewAt = "2026-06-10",
                    lastReviewedAt = "2026-06-09T09:00:00Z",
                    createAt = "2026-06-01T08:00:02Z",
                    updatedAt = "2026-06-09T09:00:00Z",
                ),
            ),
        )

        val plan = sessionRepo.prepareSession(StudyRequest.globalDefault(userId), expectedGeneration = 1L)
        assertTrue(plan is StudySessionPlanResult.Ready)
        val ready = plan as StudySessionPlanResult.Ready
        assertEquals(listOf("w-due-today"), ready.targets.map { it.id })
    }

    @Test
    fun s03_multiDeck_12Reviewed30New50Future_producesExact17TargetsWithNoFuture() = runTest {
        db.deckDao().insertAll(
            listOf(
                Deck("d1", userId, "Tổ 1", createAt = "2026-06-01T08:00:00Z"),
                Deck("d2", userId, "Tổ 2", createAt = "2026-06-02T08:00:00Z"),
                Deck("d3", userId, "Tổ 3", createAt = "2026-06-03T08:00:00Z"),
            ),
        )
        val decks = listOf("d1", "d2", "d3")
        val words = ArrayList<Word>(92)
        repeat(12) { i ->
            words.add(
                Word(
                    wordId = "rev-%02d".format(i),
                    deckId = decks[i % 3],
                    term = "rev$i",
                    meaning = "ôn $i",
                    status = WordStatus.CHICK.storage,
                    correctStreak = 2,
                    intervalDays = 6,
                    nextReviewAt = today.minusDays((12 - i).toLong()).toString(),
                    lastReviewedAt = "2026-06-01T08:%02d:00Z".format(i),
                    createAt = "2026-05-01T08:%02d:00Z".format(i),
                    updatedAt = "2026-06-01T08:%02d:00Z".format(i),
                ),
            )
        }
        repeat(30) { i ->
            words.add(
                Word(
                    wordId = "new-%02d".format(i),
                    deckId = decks[i % 3],
                    term = "new$i",
                    meaning = "mới $i",
                    status = WordStatus.EGG.storage,
                    nextReviewAt = null,
                    lastReviewedAt = null,
                    createAt = "2026-06-01T09:%02d:00Z".format(i),
                    updatedAt = "2026-06-01T09:%02d:00Z".format(i),
                ),
            )
        }
        repeat(50) { i ->
            words.add(
                Word(
                    wordId = "fut-%02d".format(i),
                    deckId = decks[i % 3],
                    term = "fut$i",
                    meaning = "tương lai $i",
                    status = WordStatus.BIRD.storage,
                    correctStreak = 4,
                    intervalDays = 21,
                    nextReviewAt = today.plusDays((i + 1).toLong()).toString(),
                    lastReviewedAt = "2026-06-05T08:%02d:00Z".format(i % 60),
                    createAt = "2026-05-10T08:%02d:00Z".format(i % 60),
                    updatedAt = "2026-06-05T08:%02d:00Z".format(i % 60),
                ),
            )
        }
        db.wordDao().insertAll(words)

        val plan = sessionRepo.prepareSession(StudyRequest.globalDefault(userId), expectedGeneration = 1L)
        assertTrue(plan is StudySessionPlanResult.Ready)
        val ready = plan as StudySessionPlanResult.Ready
        assertEquals(17, ready.targets.size)
        assertEquals(12, ready.targets.count { it.id.startsWith("rev-") })
        assertEquals(5, ready.targets.count { it.id.startsWith("new-") })
        assertTrue(ready.targets.none { it.id.startsWith("fut-") })
        // Home count là 42 (12 ôn + 30 mới), lớn hơn kích thước phiên 17
        assertEquals(42, ready.totalDueAtStart)
        val homeVm = createHomeVm()
        assertEquals(42, awaitReal { homeVm.dueCount.first { it == 42 } })
    }

    @Test
    fun s04_boundaryCounts_30New_onlyFuture_andOver20ReviewedDue() = runTest {
        db.deckDao().insert(Deck("d-bound", userId, "Tổ Biên", createAt = "2026-06-01T08:00:00Z"))

        // Case 1: Chỉ 30 từ mới -> đúng 5 câu
        db.wordDao().insertAll(
            (1..30).map { i ->
                Word("n-$i", "d-bound", "new$i", "mới $i", createAt = "2026-06-01T08:%02d:00Z".format(i), updatedAt = "2026-06-01T08:%02d:00Z".format(i))
            },
        )
        val onlyNew = sessionRepo.prepareSession(StudyRequest.globalDefault(userId), expectedGeneration = 1L) as StudySessionPlanResult.Ready
        assertEquals(5, onlyNew.targets.size)

        // Case 2: Chỉ có từ tương lai -> EmptyDue
        db.wordDao().deleteByDeck("d-bound")
        db.wordDao().insertAll(
            (1..10).map { i ->
                Word(
                    wordId = "f-$i",
                    deckId = "d-bound",
                    term = "fut$i",
                    meaning = "tương lai $i",
                    status = WordStatus.BIRD.storage,
                    correctStreak = 4,
                    intervalDays = 21,
                    nextReviewAt = today.plusDays(i.toLong()).toString(),
                    lastReviewedAt = "2026-06-05T08:00:00Z",
                    createAt = "2026-05-01T08:%02d:00Z".format(i),
                    updatedAt = "2026-06-05T08:00:00Z",
                )
            },
        )
        val onlyFuture = sessionRepo.prepareSession(StudyRequest.globalDefault(userId), expectedGeneration = 1L)
        assertTrue(onlyFuture is StudySessionPlanResult.EmptyDue)

        // Case 3: 25 từ đã học đến hạn + 5 từ mới -> tối đa 20 từ ôn trước, 0 từ mới
        db.wordDao().insertAll(
            (1..25).map { i ->
                Word(
                    wordId = "r-$i",
                    deckId = "d-bound",
                    term = "rev$i",
                    meaning = "ôn $i",
                    status = WordStatus.CHICK.storage,
                    correctStreak = 2,
                    intervalDays = 6,
                    nextReviewAt = today.minusDays(1).toString(),
                    lastReviewedAt = "2026-06-01T08:%02d:00Z".format(i),
                    createAt = "2026-05-01T08:%02d:00Z".format(i),
                    updatedAt = "2026-06-01T08:%02d:00Z".format(i),
                )
            } + (1..5).map { i ->
                Word("nm-$i", "d-bound", "newmix$i", "mới $i", createAt = "2026-06-01T09:%02d:00Z".format(i), updatedAt = "2026-06-01T09:%02d:00Z".format(i))
            },
        )
        val over20 = sessionRepo.prepareSession(StudyRequest.globalDefault(userId), expectedGeneration = 1L) as StudySessionPlanResult.Ready
        assertEquals(20, over20.targets.size)
        assertTrue(over20.targets.all { it.id.startsWith("r-") })
    }

    @Test
    fun s05_and_s06_reopenAfterCommit_midnightRollover_andDirectGlobalFreeReview() = runTest {
        db.deckDao().insert(Deck("d-s05", userId, "Tổ S05", createAt = "2026-06-01T08:00:00Z"))
        db.wordDao().insert(
            Word("w-s05", "d-s05", "nest", "tổ chim", createAt = "2026-06-01T08:00:01Z", updatedAt = "2026-06-01T08:00:01Z"),
        )

        val homeVm = createHomeVm()
        assertEquals(1, awaitReal { homeVm.dueCount.first { it == 1 } })

        // 1. Học xong từ duy nhất hôm nay -> hẹn ngày mai (2026-06-11)
        val vm1 = createStudyVm(StudyNavigation.buildRoute())
        vm1.ensureSessionStarted()
        awaitReal { vm1.uiPhase.first { it == StudyUiPhase.Ready } }
        vm1.markCard(true)
        awaitReal { vm1.uiPhase.first { it == StudyUiPhase.Result } }
        assertEquals(1, db.studyHistoryDao().getByWordId("w-s05").size)
        assertEquals(0, awaitReal { homeVm.dueCount.first { it == 0 } })

        // 2. Mô phỏng đóng/mở app cùng ngày: mở lại DUE không học lại từ đã hẹn ngày mai
        val vm2Due = createStudyVm(StudyNavigation.buildRoute())
        vm2Due.ensureSessionStarted()
        awaitReal { vm2Due.uiPhase.first { it is StudyUiPhase.EmptyDue } }
        assertEquals(1, db.studyHistoryDao().getByWordId("w-s05").size)

        // 3. S06: Home hết due -> bấm "Ôn thêm tự do" đi thẳng global ALL (không gặp EmptyDue)
        val vm2Free = createStudyVm(
            StudyNavigation.buildRoute(deckId = null, mode = StudySessionMode.FLASHCARD, scope = StudyScope.ALL),
        )
        vm2Free.ensureSessionStarted()
        awaitReal { vm2Free.uiPhase.first { it == StudyUiPhase.Ready } }
        assertFalse(vm2Free.uiPhase.value is StudyUiPhase.EmptyDue)
        assertEquals(1, vm2Free.sessionSize)
        assertEquals("w-s05", vm2Free.currentCard?.id)

        // 4. Qua nửa đêm sang 2026-06-11 -> Home và phiên DUE mới cùng nhìn thấy w-s05 đến hạn
        nowInstant = Instant.parse("2026-06-11T00:05:00Z")
        homeVm.refreshDay()
        assertEquals(1, awaitReal { homeVm.dueCount.first { it == 1 } })

        val vmNextDay = createStudyVm(StudyNavigation.buildRoute())
        vmNextDay.ensureSessionStarted()
        awaitReal { vmNextDay.uiPhase.first { it == StudyUiPhase.Ready } }
        assertEquals(1, vmNextDay.sessionSize)
        assertEquals("w-s05", vmNextDay.currentCard?.id)
    }

    private suspend fun answerCurrentMixedStep(
        vm: StudyViewModel,
        answerCorrect: Boolean,
    ): String {
        val beforeIdx = vm.mixedIndex.value
        val wordId = when (val mode = vm.mode.value) {
            StudyMode.QUIZ -> {
                val q = vm.currentQuestion!!
                val pick = if (answerCorrect) q.correctIndex else (q.correctIndex + 1) % q.options.size
                vm.answerQuestion(pick)
                awaitReal { vm.selected.first { it == pick } }
                vm.nextQuizQuestion()
                q.word.id
            }
            StudyMode.TYPE_IN -> {
                val w = vm.currentTypeWord!!
                vm.submitTyped(if (answerCorrect) w.term else "definitely-wrong-answer")
                awaitReal { vm.typedCorrect.first { it == answerCorrect } }
                vm.nextTypeWord()
                w.id
            }
            else -> throw AssertionError("Mixed session must only use QUIZ or TYPE_IN (never FLASHCARD), got $mode")
        }
        awaitReal {
            combine(vm.uiPhase, vm.mixedIndex) { phase, idx -> phase to idx }.first { (phase, idx) ->
                phase == StudyUiPhase.Result || (phase == StudyUiPhase.Ready && idx > beforeIdx)
            }
        }
        return wordId
    }

    @Test
    fun homeMixedSrs_vault12Words_runs10MixedQuestionsAcrossOnlyQuizAndTypeInAndCommitsToRoom() = runTest {
        db.deckDao().insertAll(
            listOf(
                Deck("dm-1", userId, "Tổ Mix 1", createAt = "2026-06-01T08:00:00Z"),
                Deck("dm-2", userId, "Tổ Mix 2", createAt = "2026-06-02T08:00:00Z"),
            ),
        )
        db.wordDao().insertAll(
            (1..12).map { i ->
                Word(
                    wordId = "wm-%02d".format(i),
                    deckId = if (i % 2 == 0) "dm-2" else "dm-1",
                    term = "word$i",
                    meaning = "nghĩa khác biệt $i",
                    createAt = "2026-06-01T08:%02d:00Z".format(i),
                    updatedAt = "2026-06-01T08:%02d:00Z".format(i),
                )
            },
        )

        val vm = createStudyVm(
            StudyNavigation.buildRoute(deckId = null, mode = StudySessionMode.MIXED, scope = StudyScope.DUE),
            quizSeed = 12345L,
        )
        vm.ensureSessionStarted()
        awaitReal { vm.uiPhase.first { it == StudyUiPhase.Ready } }

        assertTrue(vm.isMixedSession)
        assertEquals(10, vm.sessionSize)

        val seenModes = mutableSetOf<StudyMode>()
        val answeredIds = mutableListOf<String>()

        while (vm.uiPhase.value != StudyUiPhase.Result) {
            seenModes.add(vm.mode.value)
            answeredIds.add(answerCurrentMixedStep(vm, answerCorrect = true))
        }

        // Chỉ có 2 cách học: Trắc nghiệm và Điền từ (tuyệt đối không có Flashcard)
        assertEquals(setOf(StudyMode.QUIZ, StudyMode.TYPE_IN), seenModes)
        assertFalse(StudyMode.FLASHCARD in seenModes)
        assertEquals(10, answeredIds.size)
        assertEquals(10, vm.result.value?.totalCount)
        assertEquals(10, vm.result.value?.correctCount)
        assertEquals(100, vm.result.value?.accuracyPercent)
        assertTrue(vm.result.value?.passedThreshold == true)
        assertEquals(StudySessionMode.MIXED, vm.result.value?.sessionMode)

        // Kiểm tra Room: lịch sử chỉ lưu mode cụ thể (quiz/type_in), không bao giờ lưu "mixed" hoặc "flashcard"
        val concreteModes = setOf("quiz", "type_in")
        for (id in answeredIds) {
            val history = db.studyHistoryDao().getByWordId(id)
            assertEquals(1, history.size)
            assertTrue("Expected concrete quiz/type_in mode, got ${history.first().mode}", history.first().mode in concreteModes)
            val savedWord = db.wordDao().getById(id)!!
            assertEquals("2026-06-11", savedWord.nextReviewAt)
        }
    }

    @Test
    fun homeMixedSrs_fewerThanFourDistinctMeanings_usesTypeInOnlyWithoutFlashcardOrQuiz() = runTest {
        db.deckDao().insert(Deck("dm-small", userId, "Tổ Nhỏ", createAt = "2026-06-01T08:00:00Z"))
        db.wordDao().insertAll(
            listOf(
                Word("ws-1", "dm-small", "cat", "con mèo", createAt = "2026-06-01T08:01:00Z", updatedAt = "2026-06-01T08:01:00Z"),
                Word("ws-2", "dm-small", "dog", "con chó", createAt = "2026-06-01T08:02:00Z", updatedAt = "2026-06-01T08:02:00Z"),
                Word("ws-3", "dm-small", "bird", "con chim", createAt = "2026-06-01T08:03:00Z", updatedAt = "2026-06-01T08:03:00Z"),
            ),
        )

        val vm = createStudyVm(
            StudyNavigation.buildRoute(deckId = null, mode = StudySessionMode.MIXED, scope = StudyScope.DUE),
            quizSeed = 77L,
        )
        vm.ensureSessionStarted()
        awaitReal { vm.uiPhase.first { it == StudyUiPhase.Ready } }

        assertEquals(3, vm.sessionSize)
        val seenModes = mutableSetOf<StudyMode>()
        while (vm.uiPhase.value != StudyUiPhase.Result) {
            seenModes.add(vm.mode.value)
            answerCurrentMixedStep(vm, answerCorrect = true)
        }
        assertEquals(setOf(StudyMode.TYPE_IN), seenModes)
        assertEquals(3, vm.result.value?.totalCount)
    }

    @Test
    fun homeMixedSrs_zeroDueWords_startsImmediatelyAndContinueCyclesRemainingThenWraps() = runTest {
        db.deckDao().insert(Deck("dm-fut", userId, "Tổ Ôn Củng Cố", createAt = "2026-06-01T08:00:00Z"))
        db.wordDao().insertAll(
            (1..12).map { i ->
                Word(
                    wordId = "wf-%02d".format(i),
                    deckId = "dm-fut",
                    term = "future$i",
                    meaning = "nghĩa tương lai $i",
                    status = WordStatus.BIRD.storage,
                    correctStreak = 4,
                    intervalDays = 21,
                    nextReviewAt = today.plusDays(i.toLong()).toString(),
                    lastReviewedAt = "2026-06-05T08:%02d:00Z".format(i),
                    createAt = "2026-05-01T08:%02d:00Z".format(i),
                    updatedAt = "2026-06-05T08:%02d:00Z".format(i),
                )
            },
        )

        val vm = createStudyVm(
            StudyNavigation.buildRoute(deckId = null, mode = StudySessionMode.MIXED, scope = StudyScope.DUE),
            quizSeed = 99L,
        )
        vm.ensureSessionStarted()
        awaitReal { vm.uiPhase.first { it == StudyUiPhase.Ready } }
        assertEquals(10, vm.sessionSize)

        suspend fun completeCurrentMixedSession(): List<String> {
            val ids = mutableListOf<String>()
            while (vm.uiPhase.value != StudyUiPhase.Result) {
                ids.add(answerCurrentMixedStep(vm, answerCorrect = true))
            }
            return ids
        }

        val session1Ids = completeCurrentMixedSession()
        assertEquals(10, session1Ids.size)
        assertEquals("wf-01", session1Ids.first())

        // Phiên 2: lấy nốt 2 từ còn lại không trùng
        vm.continueSession()
        awaitReal { vm.uiPhase.first { it == StudyUiPhase.Ready } }
        assertEquals(2, vm.sessionSize)
        val session2Ids = completeCurrentMixedSession()
        assertEquals(listOf("wf-11", "wf-12"), session2Ids)

        // Phiên 3: quay vòng gọn lại top 10 ưu tiên SRS
        vm.continueSession()
        awaitReal { vm.uiPhase.first { it == StudyUiPhase.Ready } }
        assertEquals(10, vm.sessionSize)
    }

    @Test
    fun homeMixedSrs_exitMidSession_savesProgressAndResumesExactQuestion_andStreakOnlyIncreasesOnCompletion() = runTest {
        db.deckDao().insert(Deck("dm-res", userId, "Tổ Lưu Tiến Trình", createAt = "2026-06-01T08:00:00Z"))
        db.wordDao().insertAll(
            (1..12).map { i ->
                Word(
                    wordId = "wr-%02d".format(i),
                    deckId = "dm-res",
                    term = "resume$i",
                    meaning = "nghĩa khôi phục $i",
                    createAt = "2026-06-01T08:%02d:00Z".format(i),
                    updatedAt = "2026-06-01T08:%02d:00Z".format(i),
                )
            },
        )

        val homeVm = createHomeVm(usePersistence = true)
        assertEquals(0, awaitReal { homeVm.eggDay.first() })
        val initialSummary = awaitReal { homeVm.mixedReviewSummary.first { it.nextSessionWordCount == 10 } }
        assertFalse(initialSummary.hasInProgress)

        // 1. Làm 4/10 câu (3 đúng, 1 sai) rồi thoát giữa chừng
        val vm1 = createStudyVm(
            StudyNavigation.buildRoute(deckId = null, mode = StudySessionMode.MIXED, scope = StudyScope.DUE),
            quizSeed = 2026L,
            usePersistence = true,
        )
        vm1.ensureSessionStarted()
        awaitReal { vm1.uiPhase.first { it == StudyUiPhase.Ready } }
        assertEquals(10, vm1.sessionSize)

        val firstFourIds = mutableListOf<String>()
        repeat(4) { step ->
            firstFourIds.add(answerCurrentMixedStep(vm1, answerCorrect = step != 1))
        }
        assertEquals(4, vm1.mixedIndex.value)
        vm1.requestExit()

        // Thoát giữa chừng: Home hiện tiến trình đang làm dở (4/10, còn 6 câu) và chuỗi ngày ấp VẪN là 0!
        val midSummary = awaitReal { homeVm.mixedReviewSummary.first { it.hasInProgress } }
        assertEquals(4, midSummary.inProgressAnsweredCount)
        assertEquals(10, midSummary.inProgressTotalCount)
        assertEquals(6, midSummary.inProgressRemainingCount)
        assertEquals(0, homeVm.eggDay.value)
        assertTrue(awaitReal { dayRepo.completedGlobalReviewDays.first() }.isEmpty())

        // 2. Mở lại "Bắt đầu học" bằng ViewModel hoàn toàn mới -> khôi phục đúng từ câu 5/10 (index 4)
        val vm2 = createStudyVm(
            StudyNavigation.buildRoute(deckId = null, mode = StudySessionMode.MIXED, scope = StudyScope.DUE),
            quizSeed = 9999L,
            usePersistence = true,
        )
        vm2.ensureSessionStarted()
        awaitReal { vm2.uiPhase.first { it == StudyUiPhase.Ready } }
        assertEquals(4, vm2.mixedIndex.value)
        assertEquals(10, vm2.sessionSize)

        val remainingSixIds = mutableListOf<String>()
        while (vm2.uiPhase.value != StudyUiPhase.Result) {
            remainingSixIds.add(answerCurrentMixedStep(vm2, answerCorrect = true))
        }
        assertEquals(6, remainingSixIds.size)
        assertTrue(remainingSixIds.none { it in firstFourIds })

        // Tổng hợp cả trước và sau khi thoát: 9/10 = 90% (> 70%) -> tăng chuỗi ngày ấp lên 1 & xóa inProgress
        val res = vm2.result.value!!
        assertEquals(10, res.totalCount)
        assertEquals(9, res.correctCount)
        assertEquals(90, res.accuracyPercent)
        assertTrue(res.passedThreshold)
        assertEquals(1, awaitReal { homeVm.eggDay.first { it == 1 } })
        assertNull(mixedStore.loadState(userId).inProgress)
    }

    @Test
    fun homeMixedSrs_accuracyAtOrBelow70_locksNewSessionUntilWrongWordsRetriedAbove70() = runTest {
        db.deckDao().insert(Deck("dm-gate", userId, "Tổ Ngưỡng 70", createAt = "2026-06-01T08:00:00Z"))
        db.wordDao().insertAll(
            (1..15).map { i ->
                Word(
                    wordId = "wg-%02d".format(i),
                    deckId = "dm-gate",
                    term = "gate$i",
                    meaning = "nghĩa ngưỡng $i",
                    createAt = "2026-06-01T08:%02d:00Z".format(i),
                    updatedAt = "2026-06-01T08:%02d:00Z".format(i),
                )
            },
        )

        val homeVm = createHomeVm(usePersistence = true)
        val vm = createStudyVm(
            StudyNavigation.buildRoute(deckId = null, mode = StudySessionMode.MIXED, scope = StudyScope.DUE),
            quizSeed = 314L,
            usePersistence = true,
        )
        vm.ensureSessionStarted()
        awaitReal { vm.uiPhase.first { it == StudyUiPhase.Ready } }

        // Trả lời đúng đúng 7/10 = 70% (KHÔNG trên 70% -> chưa đạt!)
        val wrongIds = mutableListOf<String>()
        var step = 0
        while (vm.uiPhase.value != StudyUiPhase.Result) {
            val correct = step < 7
            val id = answerCurrentMixedStep(vm, answerCorrect = correct)
            if (!correct) wrongIds.add(id)
            step++
        }

        val failedRes = vm.result.value!!
        assertEquals(70, failedRes.accuracyPercent)
        assertFalse(failedRes.passedThreshold)
        assertEquals(3, failedRes.wrongWords.size)
        // Đã hoàn thành phiên "Bắt đầu học" -> chuỗi ngày ấp TĂNG NGAY lên 1 (không phụ thuộc tỷ lệ đúng/sai),
        // nhưng phiên từ mới vẫn bị khóa ở đúng 3 từ làm sai do chưa vượt trên 70%!
        assertEquals(1, awaitReal { homeVm.eggDay.first { it == 1 } })
        val lockedSummary = awaitReal { homeVm.mixedReviewSummary.first { it.hasPendingRetry } }
        assertEquals(3, lockedSummary.pendingRetryCount)

        // Phiên kế tiếp bị khóa ở đúng 3 từ vừa làm sai (không mở phiên từ mới)
        val retryVm = createStudyVm(
            StudyNavigation.buildRoute(deckId = null, mode = StudySessionMode.MIXED, scope = StudyScope.DUE),
            quizSeed = 271L,
            usePersistence = true,
        )
        retryVm.ensureSessionStarted()
        awaitReal { retryVm.uiPhase.first { it == StudyUiPhase.Ready } }
        assertTrue(retryVm.isMixedRetryWrongSession)
        assertEquals(3, retryVm.sessionSize)

        val retriedIds = mutableListOf<String>()
        while (retryVm.uiPhase.value != StudyUiPhase.Result) {
            retriedIds.add(answerCurrentMixedStep(retryVm, answerCorrect = true))
        }
        assertEquals(wrongIds.toSet(), retriedIds.toSet())
        assertTrue(retryVm.result.value!!.passedThreshold)
        assertEquals(100, retryVm.result.value!!.accuracyPercent)
        // Đạt > 70%: gỡ khóa phiên mới; chuỗi ngày ấp trong cùng ngày vẫn giữ đúng 1!
        assertEquals(1, homeVm.eggDay.value)
        assertTrue(mixedStore.loadState(userId).retryRequiredWordIds.isEmpty())
    }

    @Test
    fun homeMixedSrs_passedAbove70WithFewWrongWords_prioritizesWrongWordsFirstInNextSession() = runTest {
        db.deckDao().insert(Deck("dm-prio", userId, "Tổ Ưu Tiên Sai", createAt = "2026-06-01T08:00:00Z"))
        db.wordDao().insertAll(
            (1..15).map { i ->
                Word(
                    wordId = "wp-%02d".format(i),
                    deckId = "dm-prio",
                    term = "prio$i",
                    meaning = "nghĩa ưu tiên $i",
                    createAt = "2026-06-01T08:%02d:00Z".format(i),
                    updatedAt = "2026-06-01T08:%02d:00Z".format(i),
                )
            },
        )

        val vm = createStudyVm(
            StudyNavigation.buildRoute(deckId = null, mode = StudySessionMode.MIXED, scope = StudyScope.DUE),
            quizSeed = 505L,
            usePersistence = true,
        )
        vm.ensureSessionStarted()
        awaitReal { vm.uiPhase.first { it == StudyUiPhase.Ready } }

        // Đúng 8/10 = 80% (> 70% ĐẠT), sai 2 từ cuối -> mở phiên mới NHƯNG ưu tiên 2 từ sai lên đầu phiên kế tiếp
        val wrongIds = mutableListOf<String>()
        var step = 0
        while (vm.uiPhase.value != StudyUiPhase.Result) {
            val correct = step < 8
            val id = answerCurrentMixedStep(vm, answerCorrect = correct)
            if (!correct) wrongIds.add(id)
            step++
        }
        assertTrue(vm.result.value!!.passedThreshold)
        assertEquals(wrongIds, mixedStore.loadState(userId).priorityWrongWordIds)
        assertTrue(mixedStore.loadState(userId).retryRequiredWordIds.isEmpty())

        // Bấm học tiếp phiên mới -> 2 từ sai nằm ngay đầu + 5 từ mới còn lại = 7 câu
        vm.continueSession()
        awaitReal { vm.uiPhase.first { it == StudyUiPhase.Ready } }
        assertFalse(vm.isMixedRetryWrongSession)
        assertEquals(7, vm.sessionSize)
        val session2Ids = mutableListOf<String>()
        while (vm.uiPhase.value != StudyUiPhase.Result) {
            session2Ids.add(answerCurrentMixedStep(vm, answerCorrect = true))
        }
        assertEquals(wrongIds, session2Ids.take(2))
        // Sau khi làm đúng hết ở phiên 2 -> xóa sạch priorityWrongWordIds
        assertTrue(mixedStore.loadState(userId).priorityWrongWordIds.isEmpty())
    }

    @Test
    fun homeMixedSrs_blocksAiClozeGeneration_andDeckStudyNeverIncrementsEggDay() = runTest {
        db.deckDao().insert(Deck("dm-ai", userId, "Tổ Kiểm AI & Streak", createAt = "2026-06-01T08:00:00Z"))
        db.wordDao().insertAll(
            listOf(
                Word("wa-1", "dm-ai", "harbor", "bến cảng", createAt = "2026-06-01T08:01:00Z", updatedAt = "2026-06-01T08:01:00Z"),
                Word("wa-2", "dm-ai", "anchor", "mỏ neo", createAt = "2026-06-01T08:02:00Z", updatedAt = "2026-06-01T08:02:00Z"),
            ),
        )

        var aiClozeCalls = 0
        val spyAi = object : AiAssistantRepository {
            override suspend fun chat(history: List<AiChatTurn>, userMessage: String): AiResult<String> =
                AiResult.Success("ok")
            override suspend fun assistStudyWord(word: String, meaning: String, history: List<AiChatTurn>, userRequest: String): AiResult<String> =
                AiResult.Success("ok")
            override suspend fun generateClozeExample(word: String, meaning: String): AiResult<ClozeExample> {
                aiClozeCalls++
                return AiResult.Success(ClozeExample("The ship reached the ___.", "Con tàu cập bến."))
            }
        }

        // 1. Hoàn thành toàn bộ một Tổ bằng Flashcard -> KHÔNG được tăng chuỗi ngày ấp!
        val homeVm = createHomeVm(usePersistence = true)
        val deckVm = createStudyVm(
            StudyNavigation.buildRoute("dm-ai", StudySessionMode.FLASHCARD, StudyScope.ALL),
            usePersistence = true,
        )
        deckVm.ensureSessionStarted()
        awaitReal { deckVm.uiPhase.first { it == StudyUiPhase.Ready } }
        deckVm.markCard(true)
        awaitReal { deckVm.cardIndex.first { it == 1 } }
        deckVm.markCard(true)
        awaitReal { deckVm.uiPhase.first { it == StudyUiPhase.Result } }

        // Room có lịch sử nhưng chuỗi ngày ấp (completedGlobalReviewDays) VẪN là 0!
        assertEquals(2, db.studyHistoryDao().countAll())
        assertTrue(awaitReal { dayRepo.completedGlobalReviewDays.first() }.isEmpty())
        assertEquals(0, homeVm.eggDay.value)

        // 2. Mở "Bắt đầu học" (MIXED, < 4 nghĩa nên 100% TYPE_IN) -> gọi generateTypeInClozeExample bị chặn tuyệt đối (0 lần gọi AI)
        val mixedVm = createStudyVm(
            StudyNavigation.buildRoute(deckId = null, mode = StudySessionMode.MIXED, scope = StudyScope.DUE),
            usePersistence = true,
            aiRepository = spyAi,
        )
        mixedVm.ensureSessionStarted()
        awaitReal { mixedVm.uiPhase.first { it == StudyUiPhase.Ready } }
        assertEquals(StudyMode.TYPE_IN, mixedVm.mode.value)
        mixedVm.generateTypeInClozeExample()
        assertEquals(0, aiClozeCalls)

        // Hoàn thành "Bắt đầu học" đạt 100% -> lúc này chuỗi ngày ấp mới tăng lên 1!
        while (mixedVm.uiPhase.value != StudyUiPhase.Result) {
            answerCurrentMixedStep(mixedVm, answerCorrect = true)
        }
        assertEquals(1, awaitReal { homeVm.eggDay.first { it == 1 } })
    }
}
