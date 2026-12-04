package com.wordnest.viewmodel

import androidx.lifecycle.SavedStateHandle
import com.wordnest.BaseDbTest
import com.wordnest.data.auth.ReadySession
import com.wordnest.data.local.entity.User
import com.wordnest.data.repository.DeckRepository
import com.wordnest.data.repository.StudySessionRepository
import com.wordnest.data.repository.WordRepository
import com.wordnest.data.study.DeckStudyFixtures
import com.wordnest.data.study.StudyScope
import com.wordnest.data.study.StudySessionMode
import com.wordnest.data.study.SystemStudyClock
import com.wordnest.ui.navigation.StudyNavigation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Kiểm thử đơn vị cho [StudyReadyViewModel] (009 — U01–U04, T005–T009):
 * - Chỉ xem trước dữ liệu, không tạo phiên hay ghi lịch sử/SRS trước khi bấm Bắt đầu (U01).
 * - Hiển thị đúng Tổ, cách học, phạm vi và số từ dự kiến theo SRS/ALL.
 * - Chặn nhấn đúp khi bấm Bắt đầu (U04).
 * - Xác minh lại khi bấm Bắt đầu: Tổ bị xóa, Trắc nghiệm tụt xuống < 4 nghĩa, đổi tài khoản (U04).
 * - Giữ phạm vi qua SavedStateHandle khi xoay máy.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class StudyReadyViewModelTest : BaseDbTest() {

    private val testDispatcher = UnconfinedTestDispatcher()
    private lateinit var clock: SystemStudyClock
    private lateinit var sessions: MutableStateFlow<ReadySession?>
    private lateinit var uidFlow: MutableStateFlow<String>
    private lateinit var deckRepo: DeckRepository
    private lateinit var wordRepo: WordRepository
    private lateinit var sessionRepo: StudySessionRepository

    @Before
    fun setUpReady() = runTest {
        Dispatchers.setMain(testDispatcher)
        clock = SystemStudyClock(
            instantProvider = { DeckStudyFixtures.NOW_INSTANT },
            zoneProvider = { DeckStudyFixtures.ZONE_UTC },
        )
        sessions = MutableStateFlow(ReadySession(DeckStudyFixtures.USER_A, 1L))
        uidFlow = MutableStateFlow(DeckStudyFixtures.USER_A)
        deckRepo = DeckRepository(db.deckDao(), db, activeSession = sessions, dayFlow = clock.currentDay)
        wordRepo = WordRepository(db.wordDao(), db.deckDao(), activeSession = sessions, database = db)
        sessionRepo = StudySessionRepository(db, clock = clock, currentUserId = uidFlow, activeSession = sessions)

        DeckStudyFixtures.users().forEach { db.userDao().insert(it) }
        db.deckDao().insertAll(DeckStudyFixtures.decks())
        db.wordDao().insertAll(
            DeckStudyFixtures.singleWordDeckWords() +
                DeckStudyFixtures.oneDueFourDistinctMeaningsWords() +
                DeckStudyFixtures.fortyFiveWordsDeck() +
                DeckStudyFixtures.otherUserSameContentWords(),
        )
    }

    @After
    fun tearDownReady() {
        Dispatchers.resetMain()
    }

    private fun createVm(
        deckId: String,
        mode: StudySessionMode,
        scope: StudyScope = StudyScope.DUE,
        handle: SavedStateHandle? = null,
    ): StudyReadyViewModel {
        val route = StudyNavigation.buildReadyRoute(deckId, mode, scope)
        val parsed = StudyNavigation.parseReadyRoute(route, currentUserId = uidFlow.value)
        return StudyReadyViewModel(
            routeResult = parsed,
            deckRepository = deckRepo,
            wordRepository = wordRepo,
            studySessionProvider = sessionRepo,
            studyClock = clock,
            currentUserId = uidFlow,
            activeSession = sessions,
            savedStateHandle = handle,
        )
    }

    @Test
    fun previewOnly_showsExpectedCountsAndNeverWritesHistoryOrMutatesSrsBeforeStart() = runTest {
        val wordBefore = db.wordDao().getById("${DeckStudyFixtures.DECK_A_SINGLE}-w1")!!
        val vm = createVm(DeckStudyFixtures.DECK_A_45_WORDS, StudySessionMode.FLASHCARD, StudyScope.DUE)

        val state = awaitReal { vm.uiState.first { it.phase is StudyReadyPhase.ReadyPreview } }
        val preview = state.phase as StudyReadyPhase.ReadyPreview
        assertEquals(DeckStudyFixtures.DECK_A_45_WORDS, preview.deckId)
        assertEquals("Tổ 45 Từ (SRS & Toàn bộ)", preview.deckName)
        assertEquals(StudySessionMode.FLASHCARD, preview.mode)
        assertEquals(StudyScope.DUE, preview.scope)
        assertEquals(20, preview.expectedSessionCount)
        assertEquals(35, preview.totalScopeCount)
        assertEquals(20, preview.reviewedDueCount)
        assertEquals(0, preview.newWordCount)
        assertTrue(state.canStart)

        // Không có bất kỳ bản ghi lịch sử hay thay đổi tiến độ SRS nào trước khi bấm Bắt đầu (U01)
        assertTrue(db.studyHistoryDao().getByWordId("${DeckStudyFixtures.DECK_A_SINGLE}-w1").isEmpty())
        assertEquals(wordBefore, db.wordDao().getById("${DeckStudyFixtures.DECK_A_SINGLE}-w1"))
    }

    @Test
    fun doubleTapStart_emitsLaunchStudyEventExactlyOnce() = runTest {
        val vm = createVm(DeckStudyFixtures.DECK_A_SINGLE, StudySessionMode.TYPE_IN, StudyScope.DUE)
        awaitReal { vm.uiState.first { it.canStart } }

        val launched = mutableListOf<StudyReadyEvent>()
        val job = backgroundScope.launch(testDispatcher) {
            vm.events.collect { launched.add(it) }
        }

        vm.onStartClicked()
        vm.onStartClicked()
        vm.onStartClicked()
        awaitCondition { launched.isNotEmpty() }

        assertEquals(1, launched.size)
        val req = (launched.single() as StudyReadyEvent.LaunchStudy).request
        assertEquals(DeckStudyFixtures.USER_A, req.userId)
        assertEquals(DeckStudyFixtures.DECK_A_SINGLE, req.deckId)
        assertEquals(StudySessionMode.TYPE_IN, req.mode)
        assertEquals(StudyScope.DUE, req.scope)

        job.cancel()
    }

    @Test
    fun deckDeletedWhileOnReadyScreen_blocksStartAndShowsMissingDeck() = runTest {
        val vm = createVm(DeckStudyFixtures.DECK_A_SINGLE, StudySessionMode.FLASHCARD, StudyScope.DUE)
        awaitReal { vm.uiState.first { it.canStart } }

        val launched = mutableListOf<StudyReadyEvent>()
        val job = backgroundScope.launch(testDispatcher) {
            vm.events.collect { launched.add(it) }
        }

        // Xóa mềm Tổ trong lúc đang đứng ở trang chuẩn bị
        assertTrue(deckRepo.deleteDeck(DeckStudyFixtures.DECK_A_SINGLE).isSuccess)
        vm.onStartClicked()

        val after = awaitReal { vm.uiState.first { it.phase is StudyReadyPhase.MissingOrForbiddenDeck } }
        assertFalse(after.canStart)
        assertTrue(launched.isEmpty())
        job.cancel()
    }

    @Test
    fun quizMeaningsDropBelowFourBeforeStart_blocksStartWithNotEnoughMeanings() = runTest {
        val vm = createVm(
            DeckStudyFixtures.DECK_A_ONE_DUE_FOUR_MEANINGS,
            StudySessionMode.QUIZ,
            StudyScope.DUE,
        )
        awaitReal { vm.uiState.first { it.canStart } }

        val launched = mutableListOf<StudyReadyEvent>()
        val job = backgroundScope.launch(testDispatcher) {
            vm.events.collect { launched.add(it) }
        }

        // Xóa 1 từ nhiễu khiến ngân hàng Tổ chỉ còn 3 nghĩa phân biệt -> không đủ Trắc nghiệm
        assertTrue(wordRepo.deleteWord("${DeckStudyFixtures.DECK_A_ONE_DUE_FOUR_MEANINGS}-fut1").isSuccess)
        vm.onStartClicked()

        val after = awaitReal { vm.uiState.first { it.phase is StudyReadyPhase.NotEnoughDistinctMeanings } }
        val phase = after.phase as StudyReadyPhase.NotEnoughDistinctMeanings
        assertEquals(3, phase.distinctMeaningCount)
        assertFalse(after.canStart)
        assertTrue(launched.isEmpty())
        job.cancel()
    }

    @Test
    fun accountSwitchWhileOnReadyScreen_cancelsContextAndNeverLaunchesForOldUser() = runTest {
        val vm = createVm(DeckStudyFixtures.DECK_A_SINGLE, StudySessionMode.FLASHCARD, StudyScope.DUE)
        awaitReal { vm.uiState.first { it.canStart } }

        val launched = mutableListOf<StudyReadyEvent>()
        val job = backgroundScope.launch(testDispatcher) {
            vm.events.collect { launched.add(it) }
        }

        // Đổi tài khoản sang USER_B
        uidFlow.value = DeckStudyFixtures.USER_B
        sessions.value = ReadySession(DeckStudyFixtures.USER_B, 2L)

        val cancelled = awaitReal { vm.uiState.first { it.phase == StudyReadyPhase.CancelledUserChanged } }
        assertFalse(cancelled.canStart)
        vm.onStartClicked()
        assertTrue(launched.isEmpty())
        job.cancel()
    }

    @Test
    fun emptyDueOnReadyScreen_doesNotAutoSwitchScope_andExplicitAllPersistsAcrossRecreation() = runTest {
        val futureDeckId = "deck-ready-future"
        db.deckDao().insert(DeckStudyFixtures.deck(futureDeckId, DeckStudyFixtures.USER_A, "Tổ Hẹn Tương Lai"))
        val futureWords = DeckStudyFixtures.oneDueFourDistinctMeaningsWords(futureDeckId, DeckStudyFixtures.TODAY)
            .map { it.copy(nextReviewAt = DeckStudyFixtures.TODAY.plusDays(7).toString(), lastReviewedAt = "2026-05-19T08:00:00Z") }
        db.wordDao().insertAll(futureWords)

        val handle = SavedStateHandle()
        val vm1 = createVm(futureDeckId, StudySessionMode.QUIZ, StudyScope.DUE, handle = handle)

        val dueState = awaitReal { vm1.uiState.first { it.phase is StudyReadyPhase.EmptyDue } }
        assertEquals(StudyScope.DUE, dueState.scope)
        assertFalse(dueState.canStart)

        // Chủ động bấm "Ôn toàn bộ Tổ" -> cập nhật sang ALL nhưng KHÔNG tự chạy bài
        vm1.switchToAllScope()
        val allState = awaitReal { vm1.uiState.first { it.phase is StudyReadyPhase.ReadyPreview } }
        val preview = allState.phase as StudyReadyPhase.ReadyPreview
        assertEquals(StudyScope.ALL, preview.scope)
        assertEquals(4, preview.expectedSessionCount)
        assertTrue(allState.canStart)

        // Xoay máy / tạo lại ViewModel với cùng SavedStateHandle vẫn giữ phạm vi ALL
        val vm2 = createVm(futureDeckId, StudySessionMode.QUIZ, StudyScope.DUE, handle = handle)
        val restored = awaitReal { vm2.uiState.first { it.phase is StudyReadyPhase.ReadyPreview } }
        assertEquals(StudyScope.ALL, restored.scope)
    }

    @Test
    fun otherUserDeckAndEmptyDeck_handledSafelyWithoutLeakingName() = runTest {
        val forbiddenVm = createVm(DeckStudyFixtures.DECK_B_SAME_CONTENT, StudySessionMode.FLASHCARD, StudyScope.DUE)
        val forbidden = awaitReal { forbiddenVm.uiState.first { it.phase is StudyReadyPhase.MissingOrForbiddenDeck } }
        assertFalse(forbidden.canStart)
        assertFalse((forbidden.phase as StudyReadyPhase.MissingOrForbiddenDeck).message.contains("Cùng Nội Dung"))

        val emptyVm = createVm(DeckStudyFixtures.DECK_A_EMPTY, StudySessionMode.FLASHCARD, StudyScope.DUE)
        val empty = awaitReal { emptyVm.uiState.first { it.phase is StudyReadyPhase.EmptyVocabulary } }
        assertFalse(empty.canStart)
    }
}
