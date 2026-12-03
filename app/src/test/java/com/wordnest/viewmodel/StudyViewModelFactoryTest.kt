package com.wordnest.viewmodel

import android.app.Application
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.MutableCreationExtras
import androidx.test.core.app.ApplicationProvider
import com.wordnest.BaseDbTest
import com.wordnest.data.auth.ReadySession
import com.wordnest.data.repository.StudyReviewRepository
import com.wordnest.data.repository.StudySessionRepository
import com.wordnest.data.study.DeckStudyFixtures
import com.wordnest.data.study.RoomStudyWordSource
import com.wordnest.data.study.StudyScope
import com.wordnest.data.study.StudySessionMode
import com.wordnest.data.study.StudyUiPhase
import com.wordnest.data.study.SystemStudyClock
import com.wordnest.ui.navigation.StudyNavigation
import com.wordnest.ui.navigation.StudyOrigin
import com.wordnest.ui.navigation.StudyRouteParseResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Kiểm thử [StudyViewModelFactory] & vòng đời ViewModel theo entry (T011, T032, FR-010, FR-013–014, SC-006):
 * - Inject đúng StudyRequest đã validate cho cả route Tổ và route toàn kho.
 * - InvalidStudyRequest không rơi về học toàn kho.
 * - Mở Tổ A rồi mở Tổ B trên hai NavBackStackEntry (hai ViewModelStore) tạo ngữ cảnh độc lập, không rò từ/tên Tổ.
 * - Tái tạo UI / gọi lại `ensureSessionStarted()` trên cùng ViewModelStore không khởi động lại phiên đang chạy.
 * - Đổi UID hủy phiên cũ trên factory entry.
 * - Tab Thống kê dùng ViewModel riêng chỉ đọc, không tự mở phiên hay ghi lịch sử.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class StudyViewModelFactoryTest : BaseDbTest() {

    private val testDispatcher = UnconfinedTestDispatcher()
    private lateinit var app: Application
    private lateinit var clock: SystemStudyClock
    private lateinit var currentUserId: MutableStateFlow<String>
    private lateinit var sessions: MutableStateFlow<ReadySession?>
    private lateinit var wordSource: RoomStudyWordSource
    private lateinit var sessionRepo: StudySessionRepository
    private lateinit var reviewRepo: StudyReviewRepository

    @Before
    fun setUpFactoryTest() = runTest {
        Dispatchers.setMain(testDispatcher)
        app = ApplicationProvider.getApplicationContext()
        clock = SystemStudyClock(
            instantProvider = { DeckStudyFixtures.NOW_INSTANT },
            zoneProvider = { DeckStudyFixtures.ZONE_UTC },
        )
        currentUserId = MutableStateFlow(DeckStudyFixtures.USER_A)
        sessions = MutableStateFlow(ReadySession(DeckStudyFixtures.USER_A, 1L))
        wordSource = RoomStudyWordSource(
            wordDao = db.wordDao(),
            currentUserId = currentUserId,
            zoneProvider = clock::zoneId,
            activeSession = sessions,
        )
        sessionRepo = StudySessionRepository(db, clock = clock, currentUserId = currentUserId, activeSession = sessions)
        reviewRepo = StudyReviewRepository(db, currentUserId = currentUserId, activeSession = sessions)

        DeckStudyFixtures.users().forEach { db.userDao().insert(it) }
        db.deckDao().insertAll(DeckStudyFixtures.decks())
        db.wordDao().insertAll(
            DeckStudyFixtures.singleWordDeckWords() +
                DeckStudyFixtures.oneDueFourDistinctMeaningsWords() +
                DeckStudyFixtures.otherDeckWords(),
        )
    }

    @After
    fun tearDownFactoryTest() {
        Dispatchers.resetMain()
    }

    private fun factoryFor(routeResult: StudyRouteParseResult?): StudyViewModelFactory =
        StudyViewModelFactory(
            application = app,
            routeResult = routeResult,
            source = wordSource,
            sessionProvider = sessionRepo,
            reviewRecorder = reviewRepo,
            studyDayRecorder = null,
            studyClock = clock,
            currentUserId = currentUserId,
            activeSession = sessions,
            quizSeedProvider = { 42L },
        )

    @Test
    fun rejectsUnknownViewModelClass() {
        class OtherViewModel : ViewModel()
        val factory = factoryFor(null)
        assertThrows(IllegalArgumentException::class.java) {
            factory.create(OtherViewModel::class.java)
        }
    }

    @Test
    fun deckRouteFactory_startsScopedSessionWithVerifiedDeckNameAndOrigin() = runTest {
        val route = StudyNavigation.buildRoute(
            deckId = DeckStudyFixtures.DECK_A_SINGLE,
            mode = StudySessionMode.TYPE_IN,
            scope = StudyScope.DUE,
        )
        val parsed = StudyNavigation.parseRoute(route, currentUserId = DeckStudyFixtures.USER_A)
        val vm = ViewModelProvider(ViewModelStore(), factoryFor(parsed))[StudyViewModel::class.java]

        vm.ensureSessionStarted()
        awaitReal { vm.uiPhase.first { it == StudyUiPhase.Ready } }

        assertEquals(StudyMode.TYPE_IN, vm.mode.value)
        assertEquals(1, vm.typeTotal)
        assertEquals("${DeckStudyFixtures.DECK_A_SINGLE}-w1", vm.currentTypeWord?.id)
        assertEquals(DeckStudyFixtures.DECK_A_SINGLE, vm.studyContext.value.deckId)
        assertEquals("Tổ Một Từ", vm.studyContext.value.deckName)
        assertEquals(StudySessionMode.TYPE_IN, vm.studyContext.value.mode)
        assertEquals(StudyScope.DUE, vm.studyContext.value.scope)
        assertEquals(StudyOrigin.DECK_DETAIL, vm.studyContext.value.origin)
    }

    @Test
    fun invalidStudyRequest_transitionsToInvalidRequest_neverFallsBackToGlobalStudy() = runTest {
        val parsed = StudyNavigation.parseRoute("study?deckId=&mode=flashcard", currentUserId = DeckStudyFixtures.USER_A)
        assertTrue(parsed is StudyRouteParseResult.InvalidStudyRequest)

        val vm = ViewModelProvider(ViewModelStore(), factoryFor(parsed))[StudyViewModel::class.java]
        vm.ensureSessionStarted()
        val phase = awaitReal { vm.uiPhase.first { it != StudyUiPhase.Idle } }

        assertTrue("Expected InvalidRequest, got $phase", phase is StudyUiPhase.InvalidRequest)
        assertNull(vm.activeRequest.value)
        assertEquals(0, vm.sessionSize)
        assertEquals(0, db.studyHistoryDao().countAll())
    }

    @Test
    fun openingDeckAThenDeckB_onDistinctBackStackEntries_keepsContextsStrictlyIsolated() = runTest {
        val storeA = ViewModelStore()
        val parsedA = StudyNavigation.parseRoute(
            StudyNavigation.buildRoute(DeckStudyFixtures.DECK_A_SINGLE, StudySessionMode.FLASHCARD, StudyScope.DUE),
            currentUserId = DeckStudyFixtures.USER_A,
        )
        val vmA = ViewModelProvider(storeA, factoryFor(parsedA))[StudyViewModel::class.java]
        vmA.ensureSessionStarted()
        awaitReal { vmA.uiPhase.first { it == StudyUiPhase.Ready } }

        val storeB = ViewModelStore()
        val parsedB = StudyNavigation.parseRoute(
            StudyNavigation.buildRoute(DeckStudyFixtures.DECK_A_ONE_DUE_FOUR_MEANINGS, StudySessionMode.QUIZ, StudyScope.DUE),
            currentUserId = DeckStudyFixtures.USER_A,
        )
        val vmB = ViewModelProvider(storeB, factoryFor(parsedB))[StudyViewModel::class.java]
        vmB.ensureSessionStarted()
        awaitReal { vmB.uiPhase.first { it == StudyUiPhase.Ready } }

        assertNotEquals(vmA, vmB)
        assertEquals("Tổ Một Từ", vmA.studyContext.value.deckName)
        assertEquals(StudyMode.FLASHCARD, vmA.mode.value)
        assertEquals("anchor", vmA.currentCard?.term)

        assertEquals("Tổ 1 Hạn / 4 Nghĩa", vmB.studyContext.value.deckName)
        assertEquals(StudyMode.QUIZ, vmB.mode.value)
        assertEquals("harbor", vmB.currentQuestion?.word?.term)
        assertEquals(1, vmB.quizTotal)

        storeA.clear()
        storeB.clear()
    }

    @Test
    fun recompositionOrConfigurationChange_onSameStore_doesNotRestartRunningSession() = runTest {
        val store = ViewModelStore()
        val parsed = StudyNavigation.parseRoute(
            StudyNavigation.buildRoute(DeckStudyFixtures.DECK_A_OTHER, StudySessionMode.FLASHCARD, StudyScope.ALL),
            currentUserId = DeckStudyFixtures.USER_A,
        )
        val vm = ViewModelProvider(store, factoryFor(parsed))[StudyViewModel::class.java]
        vm.ensureSessionStarted()
        awaitReal { vm.uiPhase.first { it == StudyUiPhase.Ready } }

        val firstCardId = vm.currentCard?.id
        assertNotNull(firstCardId)
        vm.markCard(true)
        awaitReal { vm.cardIndex.first { it == 1 } }
        val secondCardId = vm.currentCard?.id

        // Mô phỏng recomposition / xoay máy gọi lại ensureSessionStarted() trên cùng ViewModel
        vm.ensureSessionStarted()
        vm.ensureSessionStarted()

        assertEquals(1, vm.cardIndex.value)
        assertEquals(secondCardId, vm.currentCard?.id)
        assertEquals(1, db.studyHistoryDao().countAll())
        store.clear()
    }

    @Test
    fun userChange_invalidatesFactoryScopedSessionImmediately() = runTest {
        val parsed = StudyNavigation.parseRoute(
            StudyNavigation.buildRoute(DeckStudyFixtures.DECK_A_SINGLE, StudySessionMode.FLASHCARD, StudyScope.DUE),
            currentUserId = DeckStudyFixtures.USER_A,
        )
        val vm = ViewModelProvider(ViewModelStore(), factoryFor(parsed))[StudyViewModel::class.java]
        vm.ensureSessionStarted()
        awaitReal { vm.uiPhase.first { it == StudyUiPhase.Ready } }

        sessions.value = ReadySession(DeckStudyFixtures.USER_B, 2L)
        currentUserId.value = DeckStudyFixtures.USER_B

        awaitReal { vm.uiPhase.first { it == StudyUiPhase.CancelledUserChanged } }
        vm.markCard(true)
        assertEquals(0, db.studyHistoryDao().countAll())
    }

    @Test
    fun statisticsTabViewModel_isReadOnlyAndIndependentFromStudyEntry() = runTest {
        val statsVm = ViewModelProvider(ViewModelStore(), factoryFor(null))[StudyViewModel::class.java]
        val loaded = awaitReal { statsVm.words.first { it.size == 10 } }
        assertEquals(10, loaded.size)
        assertEquals(StudyUiPhase.Idle, statsVm.uiPhase.value)
        assertNull(statsVm.activeRequest.value)
        assertEquals(0, db.studyHistoryDao().countAll())

        // Tạo riêng entry học: không làm ảnh hưởng state của statsVm
        val studyParsed = StudyNavigation.parseRoute(
            StudyNavigation.buildRoute(DeckStudyFixtures.DECK_A_SINGLE, StudySessionMode.FLASHCARD, StudyScope.DUE),
            currentUserId = DeckStudyFixtures.USER_A,
        )
        val studyVm = ViewModelProvider(ViewModelStore(), factoryFor(studyParsed))[StudyViewModel::class.java]
        studyVm.ensureSessionStarted()
        awaitReal { studyVm.uiPhase.first { it == StudyUiPhase.Ready } }

        assertEquals(StudyUiPhase.Idle, statsVm.uiPhase.value)
        assertEquals(StudyUiPhase.Ready, studyVm.uiPhase.value)
    }

    @Test
    fun createWithExtras_providesSavedStateHandleWithoutCrashing() {
        val parsed = StudyNavigation.parseRoute("study", currentUserId = DeckStudyFixtures.USER_A)
        val factory = factoryFor(parsed)
        val vm = factory.create(StudyViewModel::class.java, MutableCreationExtras())
        assertNotNull(vm)
        assertEquals(StudyUiPhase.Idle, vm.uiPhase.value)
    }
}
