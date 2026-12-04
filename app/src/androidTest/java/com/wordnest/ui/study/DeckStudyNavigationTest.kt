package com.wordnest.ui.study

import android.app.Application
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.wordnest.data.auth.ReadySession
import com.wordnest.data.local.AppDatabase
import com.wordnest.data.local.entity.Deck
import com.wordnest.data.local.entity.User
import com.wordnest.data.local.entity.Word
import com.wordnest.data.repository.DeckRepository
import com.wordnest.data.repository.StudyReviewRepository
import com.wordnest.data.repository.StudySessionRepository
import com.wordnest.data.repository.WordRepository
import com.wordnest.data.study.RoomStudyWordSource
import com.wordnest.data.study.StudyModeEligibility
import com.wordnest.data.study.StudyScope
import com.wordnest.data.study.StudySessionMode
import com.wordnest.data.study.SystemStudyClock
import com.wordnest.ui.decks.DeckDetailScreen
import com.wordnest.ui.decks.DeckDetailViewModel
import com.wordnest.ui.home.HomeScreen
import com.wordnest.ui.navigation.StudyNavigation
import com.wordnest.ui.theme.WordNestTheme
import com.wordnest.util.WordStatus
import com.wordnest.viewmodel.HomeViewModel
import com.wordnest.viewmodel.StudyReadyViewModel
import com.wordnest.viewmodel.StudyViewModel
import com.wordnest.viewmodel.StudyViewModelFactory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

/**
 * Kiểm thử UI Compose & NavHost thật cho gói 007 + 009 (U01–U04, S01, S06, T009, T011, T023):
 * - Chi tiết Tổ có 3 nút hành động (`Role.Button`, không còn radio hay nút bắt đầu chung) mở trang chuẩn bị.
 * - Trang chuẩn bị hiển thị tên Tổ, cách học, phạm vi, số từ dự kiến, "Bạn đã sẵn sàng?", Back trái trên, "Bắt đầu" phía dưới;
 *   chưa ghi lịch sử/SRS trước khi bấm Bắt đầu.
 * - Back trên chuẩn bị -> Chi tiết Tổ; bấm Bắt đầu -> vào bài và loại chuẩn bị khỏi stack (`inclusive=true`)
 *   nên Back trong bài/kết quả quay thẳng về Chi tiết Tổ.
 * - Đường đi thật Home -> NavHost -> StudyFlow: "Bắt đầu học" đi thẳng global DUE qua nhiều Tổ;
 *   hết due bấm "Ôn thêm tự do" đi thẳng global ALL không dừng ở EmptyDue.
 */
class DeckStudyNavigationTest {

    @get:Rule
    val compose = createComposeRule()

    private lateinit var app: Application
    private lateinit var db: AppDatabase
    private val userId = "ui-009-user"
    private val sessions = MutableStateFlow<ReadySession?>(ReadySession(userId, 1L))
    private val uidFlow = MutableStateFlow(userId)
    private val clock = SystemStudyClock(
        instantProvider = { Instant.parse("2026-05-20T10:00:00Z") },
        zoneProvider = { ZoneOffset.UTC },
    )

    @Before
    fun setUp() = runBlocking {
        app = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        db.userDao().insert(User(userId, "ui009@fixture.invalid", createAt = "2026-05-01T00:00:00Z"))
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun createDetailVm(deckId: String): DeckDetailViewModel {
        val deckRepo = DeckRepository(db.deckDao(), db, activeSession = sessions, dayFlow = clock.currentDay)
        val wordRepo = WordRepository(db.wordDao(), db.deckDao(), activeSession = sessions, database = db)
        val sessionRepo = StudySessionRepository(db, clock = clock, currentUserId = uidFlow, activeSession = sessions)
        return DeckDetailViewModel(
            deckId = deckId,
            deckRepository = deckRepo,
            wordRepository = wordRepo,
            studySessionProvider = sessionRepo,
            studyClock = clock,
            currentUserId = uidFlow,
            activeSession = sessions,
        )
    }

    private fun createReadyVmForRoute(route: String): StudyReadyViewModel {
        val parsed = StudyNavigation.parseReadyRoute(route, currentUserId = userId)
        val deckRepo = DeckRepository(db.deckDao(), db, activeSession = sessions, dayFlow = clock.currentDay)
        val wordRepo = WordRepository(db.wordDao(), db.deckDao(), activeSession = sessions, database = db)
        val sessionRepo = StudySessionRepository(db, clock = clock, currentUserId = uidFlow, activeSession = sessions)
        return StudyReadyViewModel(
            routeResult = parsed,
            deckRepository = deckRepo,
            wordRepository = wordRepo,
            studySessionProvider = sessionRepo,
            studyClock = clock,
            currentUserId = uidFlow,
            activeSession = sessions,
        )
    }

    private fun createStudyVmForRoute(route: String): StudyViewModel {
        val parsed = StudyNavigation.parseRoute(route, currentUserId = userId)
        val factory = StudyViewModelFactory(
            application = app,
            routeResult = parsed,
            source = RoomStudyWordSource(db.wordDao(), uidFlow, zoneProvider = clock::zoneId, activeSession = sessions),
            sessionProvider = StudySessionRepository(db, clock = clock, currentUserId = uidFlow, activeSession = sessions),
            reviewRecorder = StudyReviewRepository(db, currentUserId = uidFlow, activeSession = sessions),
            studyDayRecorder = null,
            studyClock = clock,
            currentUserId = uidFlow,
            activeSession = sessions,
            quizSeedProvider = { 42L },
        )
        return factory.create(StudyViewModel::class.java)
    }

    @Test
    fun deckDetail_singleWord_hasButtonRole_disablesQuizWithReason_andOpensTypeInReadyDirectly() {
        runBlocking {
            db.deckDao().insert(Deck("d-single", userId, "Tổ Một Từ", createAt = "2026-05-01T08:00:00Z"))
            db.wordDao().insert(
                Word("w1", "d-single", "anchor", "mỏ neo", createAt = "2026-05-01T08:00:01Z", updatedAt = "2026-05-01T08:00:01Z"),
            )
        }

        var opened: Pair<StudySessionMode, StudyScope>? = null
        val vm = createDetailVm("d-single")

        compose.setContent {
            WordNestTheme {
                DeckDetailScreen(
                    viewModel = vm,
                    onNavigateBack = {},
                    onEditDeck = {},
                    onAddWord = {},
                    onStartStudy = { mode, scope -> opened = mode to scope },
                )
            }
        }

        compose.waitForIdle()
        compose.onNodeWithTag("deck_start_study_button").assertDoesNotExist()
        compose.onNodeWithTag("deck_scope_all_action").assertDoesNotExist()
        compose.onNodeWithText("Học Flashcard").assertIsDisplayed()
        compose.onNodeWithText("Trắc nghiệm").assertIsDisplayed()
        compose.onNodeWithText("Điền từ").assertIsDisplayed()
        compose.onNodeWithTag("deck_mode_quiz")
            .performScrollTo()
            .assertIsNotEnabled()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        compose.onNodeWithText(StudyModeEligibility.QUIZ_MIN_MEANINGS_REASON).assertIsDisplayed()

        compose.onNodeWithTag("deck_mode_type_in")
            .performScrollTo()
            .assertIsEnabled()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .performClick()

        assertEquals(StudySessionMode.TYPE_IN to StudyScope.ALL, opened)
    }

    @Test
    fun deckDetail_futureWords_enablesModeActionButtonsDirectlyWithoutSrsScopeToggle() {
        runBlocking {
            db.deckDao().insert(Deck("d-fut", userId, "Tổ Hẹn Tương Lai", createAt = "2026-05-01T08:00:00Z"))
            db.wordDao().insert(
                Word(
                    wordId = "wf1",
                    deckId = "d-fut",
                    term = "compass",
                    meaning = "la bàn",
                    status = WordStatus.BIRD.storage,
                    correctStreak = 4,
                    intervalDays = 21,
                    nextReviewAt = "2026-06-10",
                    lastReviewedAt = "2026-05-19T08:00:00Z",
                    createAt = "2026-05-01T08:00:01Z",
                    updatedAt = "2026-05-19T08:00:00Z",
                ),
            )
        }

        var opened: Pair<StudySessionMode, StudyScope>? = null
        val vm = createDetailVm("d-fut")

        compose.setContent {
            WordNestTheme {
                DeckDetailScreen(
                    viewModel = vm,
                    onNavigateBack = {},
                    onEditDeck = {},
                    onAddWord = {},
                    onStartStudy = { mode, scope -> opened = mode to scope },
                )
            }
        }

        compose.waitForIdle()
        compose.onNodeWithTag("deck_scope_all_action").assertDoesNotExist()
        compose.onNodeWithTag("deck_mode_flashcard").performScrollTo().assertIsEnabled().performClick()

        assertEquals(StudySessionMode.FLASHCARD to StudyScope.ALL, opened)
    }

    @Test
    fun realNavHost_deckToReadyToStudy_backSkipsReadyAndReturnsToDeckDetail() {
        runBlocking {
            db.deckDao().insert(Deck("d-nav", userId, "Tổ Du Lịch", createAt = "2026-05-01T08:00:00Z"))
            db.wordDao().insert(
                Word("wn1", "d-nav", "anchor", "mỏ neo", createAt = "2026-05-01T08:00:01Z", updatedAt = "2026-05-01T08:00:01Z"),
            )
        }

        compose.setContent {
            WordNestTheme {
                val navController = rememberNavController()
                NavHost(navController = navController, startDestination = "deck/d-nav") {
                    composable(
                        route = "deck/{deckId}",
                        arguments = listOf(navArgument("deckId") { type = NavType.StringType }),
                    ) { entry ->
                        val deckId = entry.arguments?.getString("deckId")!!
                        val detailVm = remember(deckId) { createDetailVm(deckId) }
                        DeckDetailScreen(
                            viewModel = detailVm,
                            onNavigateBack = {},
                            onEditDeck = {},
                            onAddWord = {},
                            onStartStudy = { mode, scope ->
                                navController.navigate(StudyNavigation.buildReadyRoute(deckId, mode, scope)) {
                                    launchSingleTop = true
                                }
                            },
                        )
                    }
                    composable(
                        route = StudyNavigation.READY_ROUTE_PATTERN,
                        arguments = StudyNavigation.navArguments,
                    ) { entry ->
                        val parsed = remember(entry) {
                            StudyNavigation.parseReadyNavArguments(entry.arguments, currentUserId = userId)
                        }
                        val readyVm = remember(entry) {
                            val deckRepo = DeckRepository(db.deckDao(), db, activeSession = sessions, dayFlow = clock.currentDay)
                            val wordRepo = WordRepository(db.wordDao(), db.deckDao(), activeSession = sessions, database = db)
                            val sessionRepo = StudySessionRepository(db, clock = clock, currentUserId = uidFlow, activeSession = sessions)
                            StudyReadyViewModel(parsed, deckRepo, wordRepo, sessionRepo, clock, uidFlow, sessions)
                        }
                        StudyReadyScreen(
                            viewModel = readyVm,
                            onNavigateBack = { navController.popBackStack() },
                            onLaunchStudy = { req ->
                                navController.navigate(StudyNavigation.buildRoute(req.deckId, req.mode, req.scope)) {
                                    popUpTo(entry.destination.id) { inclusive = true }
                                    launchSingleTop = true
                                }
                            },
                        )
                    }
                    composable(
                        route = StudyNavigation.ROUTE_PATTERN,
                        arguments = StudyNavigation.navArguments,
                    ) { entry ->
                        val parsed = remember(entry) {
                            StudyNavigation.parseNavArguments(entry.arguments, currentUserId = userId)
                        }
                        val studyVm = remember(entry) {
                            StudyViewModelFactory(
                                application = app,
                                routeResult = parsed,
                                source = RoomStudyWordSource(db.wordDao(), uidFlow, zoneProvider = clock::zoneId, activeSession = sessions),
                                sessionProvider = StudySessionRepository(db, clock = clock, currentUserId = uidFlow, activeSession = sessions),
                                reviewRecorder = StudyReviewRepository(db, currentUserId = uidFlow, activeSession = sessions),
                                studyDayRecorder = null,
                                studyClock = clock,
                                currentUserId = uidFlow,
                                activeSession = sessions,
                            ).create(StudyViewModel::class.java)
                        }
                        StudyFlowScreen(
                            viewModel = studyVm,
                            onExit = { navController.popBackStack() },
                        )
                    }
                }
            }
        }

        compose.waitForIdle()
        // 1. Bấm Flashcard -> mở trang chuẩn bị
        compose.onNodeWithTag("deck_mode_flashcard").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Bạn đã sẵn sàng?").assertIsDisplayed()
        compose.onNodeWithText("Tổ Du Lịch").assertIsDisplayed()
        compose.onNodeWithText("1 từ").assertIsDisplayed()
        // Chưa ghi lịch sử khi ở màn chuẩn bị (U01)
        runBlocking {
            assertTrue(db.studyHistoryDao().getByWordId("wn1").isEmpty())
        }

        // 2. Back trên chuẩn bị quay về Chi tiết Tổ (U02)
        compose.onNodeWithContentDescription("Quay lại").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("deck_mode_flashcard").performScrollTo().assertIsDisplayed()

        // 3. Mở lại chuẩn bị -> bấm Bắt đầu -> vào bài -> Back quay thẳng về Chi tiết Tổ (không lặp chuẩn bị!)
        compose.onNodeWithTag("deck_mode_flashcard").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("study_ready_start_button").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("anchor").assertIsDisplayed()

        compose.onNodeWithContentDescription("Quay lại").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Bạn đã sẵn sàng?").assertDoesNotExist()
        compose.onNodeWithTag("deck_mode_flashcard").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun realNavHost_homeStartGoesDirectlyToMixedSrs_bothWhenDueAndWhenZeroDue() {
        runBlocking {
            db.deckDao().insertAll(
                listOf(
                    Deck("d-home-1", userId, "Tổ Một", createAt = "2026-05-01T08:00:00Z"),
                    Deck("d-home-2", userId, "Tổ Hai", createAt = "2026-05-02T08:00:00Z"),
                ),
            )
            db.wordDao().insertAll(
                listOf(
                    Word(
                        wordId = "wh-fut",
                        deckId = "d-home-1",
                        term = "futureword",
                        meaning = "từ tương lai",
                        status = WordStatus.BIRD.storage,
                        correctStreak = 4,
                        intervalDays = 21,
                        nextReviewAt = "2026-06-15",
                        lastReviewedAt = "2026-05-19T08:00:00Z",
                        createAt = "2026-05-01T08:00:01Z",
                        updatedAt = "2026-05-19T08:00:00Z",
                    ),
                    Word(
                        wordId = "wh-due",
                        deckId = "d-home-2",
                        term = "dueword",
                        meaning = "từ đến hạn",
                        createAt = "2026-05-02T08:00:01Z",
                        updatedAt = "2026-05-02T08:00:01Z",
                    ),
                ),
            )
        }

        val homeVm = HomeViewModel(
            application = app,
            studyDays = flowOf(emptySet()),
            source = RoomStudyWordSource(db.wordDao(), uidFlow, zoneProvider = clock::zoneId, activeSession = sessions),
            deckRepository = DeckRepository(db.deckDao(), db, activeSession = sessions, dayFlow = clock.currentDay),
            currentUserId = uidFlow,
            studyClock = clock,
        )

        compose.setContent {
            WordNestTheme {
                val navController = rememberNavController()
                NavHost(navController = navController, startDestination = "home") {
                    composable("home") {
                        HomeScreen(
                            viewModel = homeVm,
                            onStudyClick = {
                                navController.navigate(
                                    StudyNavigation.buildRoute(null, StudySessionMode.MIXED, StudyScope.DUE),
                                ) { launchSingleTop = true }
                            },
                        )
                    }
                    composable(
                        route = StudyNavigation.ROUTE_PATTERN,
                        arguments = StudyNavigation.navArguments,
                    ) { entry ->
                        val parsed = remember(entry) {
                            StudyNavigation.parseNavArguments(entry.arguments, currentUserId = userId)
                        }
                        val studyVm = remember(entry) {
                            StudyViewModelFactory(
                                application = app,
                                routeResult = parsed,
                                source = RoomStudyWordSource(db.wordDao(), uidFlow, zoneProvider = clock::zoneId, activeSession = sessions),
                                sessionProvider = StudySessionRepository(db, clock = clock, currentUserId = uidFlow, activeSession = sessions),
                                reviewRecorder = StudyReviewRepository(db, currentUserId = uidFlow, activeSession = sessions),
                                studyDayRecorder = null,
                                studyClock = clock,
                                currentUserId = uidFlow,
                                activeSession = sessions,
                                quizSeedProvider = { 42L },
                            ).create(StudyViewModel::class.java)
                        }
                        StudyFlowScreen(
                            viewModel = studyVm,
                            onExit = { navController.popBackStack() },
                        )
                    }
                }
            }
        }

        compose.waitForIdle()
        // 1. Khi còn từ đến hạn -> nút là "Bắt đầu học", bấm vào đi thẳng phiên trộn SRS (không qua trang chuẩn bị)
        compose.onNodeWithText("Bắt đầu học").assertIsDisplayed()
        compose.onNodeWithTag("home_start_study_button").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Bạn đã sẵn sàng?").assertDoesNotExist()
        compose.onNodeWithText("Tất cả Tổ • Trộn 2 cách học (SRS)").assertIsDisplayed()

        // Quay về Trang chủ, giả lập đã hết từ đến hạn hôm nay
        compose.onNodeWithContentDescription("Quay lại").performClick()
        compose.waitForIdle()
        runBlocking {
            db.wordDao().updateSrsReviewProgress(
                wordId = "wh-due",
                userId = userId,
                status = WordStatus.CHICK.storage,
                correctStreak = 2,
                wrongCount = 0,
                intervalDays = 6,
                nextReviewAt = "2026-06-20",
                lastReviewedAt = "2026-05-20T10:00:00Z",
                easeFactor = 2.5,
                updatedAt = "2026-05-20T10:00:00Z",
            )
        }
        compose.waitForIdle()

        // 2. Khi hết từ đến hạn hôm nay -> nút vẫn là "Bắt đầu học" và đi thẳng vào phiên trộn SRS (không dừng ở EmptyDue)
        compose.onNodeWithText("Bắt đầu học").assertIsDisplayed()
        compose.onNodeWithText("Ôn thêm tự do").assertDoesNotExist()
        compose.onNodeWithTag("home_start_study_button").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Đã hoàn thành từ cần học hôm nay!").assertDoesNotExist()
        compose.onNodeWithText("Tất cả Tổ • Trộn 2 cách học (SRS)").assertIsDisplayed()
    }

    @Test
    fun quizBackButton_exitsToDeckOriginWithoutOpeningStatistics() {
        runBlocking {
            db.deckDao().insert(Deck("d-quiz", userId, "Tổ Giao Tiếp", createAt = "2026-05-01T08:00:00Z"))
            db.wordDao().insertAll(
                listOf(
                    Word("q1", "d-quiz", "harbor", "bến cảng", createAt = "2026-05-01T08:00:01Z", updatedAt = "2026-05-01T08:00:01Z"),
                    Word("q2", "d-quiz", "lighthouse", "ngọn hải đăng", createAt = "2026-05-01T08:00:02Z", updatedAt = "2026-05-01T08:00:02Z"),
                    Word("q3", "d-quiz", "compass", "la bàn", createAt = "2026-05-01T08:00:03Z", updatedAt = "2026-05-01T08:00:03Z"),
                    Word("q4", "d-quiz", "voyage", "hải trình", createAt = "2026-05-01T08:00:04Z", updatedAt = "2026-05-01T08:00:04Z"),
                ),
            )
        }

        var exited = false
        val route = StudyNavigation.buildRoute("d-quiz", StudySessionMode.QUIZ, StudyScope.ALL)
        val vm = createStudyVmForRoute(route)

        compose.setContent {
            WordNestTheme {
                StudyFlowScreen(viewModel = vm, onExit = { exited = true })
            }
        }

        compose.waitForIdle()
        compose.onNodeWithText("Tổ: Tổ Giao Tiếp").assertIsDisplayed()
        compose.onNodeWithContentDescription("Quay lại").performClick()
        compose.waitForIdle()

        assertTrue("Quiz Back must call onExit directly without opening Statistics", exited)
        compose.onNodeWithText("Tổng quan học tập").assertDoesNotExist()
    }
}
