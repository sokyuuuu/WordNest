package com.wordnest.ui.study

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.wordnest.data.auth.ReadySession
import com.wordnest.data.local.AppDatabase
import com.wordnest.data.local.entity.Deck
import com.wordnest.data.local.entity.User
import com.wordnest.data.local.entity.Word
import com.wordnest.data.repository.StudyReviewRepository
import com.wordnest.data.repository.StudySessionRepository
import com.wordnest.data.study.RoomStudyWordSource
import com.wordnest.data.study.SystemStudyClock
import com.wordnest.ui.theme.WordNestTheme
import com.wordnest.viewmodel.StudyViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

/**
 * Kiểm thử UI Compose cho luồng học toàn cục 006 (T043, SC-007):
 * - Trạng thái kho trống (EmptyVocabulary) và nút quay về Trang chủ.
 * - Mở phiên Flashcard toàn cục, hoàn thành thẻ, xác minh nút "Học tiếp phiên mới" / "Ôn thêm tự do".
 */
class GlobalStudyFlowTest {

    @get:Rule
    val compose = createComposeRule()

    private lateinit var app: Application
    private lateinit var db: AppDatabase
    private val userId = "ui-study-user"
    private val sessions = MutableStateFlow<ReadySession?>(ReadySession(userId, 1L))
    private val uidFlow = MutableStateFlow(userId)
    private val clock = SystemStudyClock(
        instantProvider = { Instant.parse("2026-05-10T10:00:00Z") },
        zoneProvider = { ZoneOffset.UTC },
    )

    @Before
    fun setUp() = runBlocking {
        app = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        db.userDao().insert(User(userId, "ui@wordnest.local", createAt = "2026-05-01T00:00:00Z"))
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun createVm(): StudyViewModel = StudyViewModel(
        application = app,
        source = RoomStudyWordSource(db.wordDao(), uidFlow, zoneProvider = clock::zoneId, activeSession = sessions),
        sessionProvider = StudySessionRepository(db, clock = clock, currentUserId = uidFlow, activeSession = sessions),
        reviewRecorder = StudyReviewRepository(db, currentUserId = uidFlow, activeSession = sessions),
        studyDayRecorder = null,
        studyClock = clock,
        currentUserId = uidFlow,
        activeSession = sessions,
    )

    @Test
    fun emptyVocabulary_showsInviteAndExitsOnBack() {
        var exited = false
        val vm = createVm()

        compose.setContent {
            WordNestTheme {
                StudyFlowScreen(viewModel = vm, onExit = { exited = true })
            }
        }

        compose.waitForIdle()
        compose.onNodeWithText("Chưa có từ vựng nào để học").assertIsDisplayed()
        compose.onNodeWithText("Về trang chủ").performClick()
        assertTrue(exited)
    }

    @Test
    fun globalSession_completeSingleCardShowsFreeReviewAndMoreNewWordsShowsContinue() {
        runBlocking {
            db.deckDao().insert(Deck("d-ui", userId, "Tổ UI", createAt = "2026-05-01T00:00:00Z"))
            // 6 từ mới -> phiên đầu chọn 5 từ mới, còn lại 1 từ -> màn kết quả hiện "Học tiếp phiên mới"
            val words = (1..6).map { i ->
                Word(
                    wordId = "w-$i",
                    deckId = "d-ui",
                    term = "word$i",
                    meaning = "nghĩa $i",
                    createAt = "2026-05-01T08:00:%02dZ".format(i),
                    updatedAt = "2026-05-01T08:00:%02dZ".format(i),
                )
            }
            db.wordDao().insertAll(words)
        }

        val vm = createVm()
        compose.setContent {
            WordNestTheme {
                StudyFlowScreen(viewModel = vm, onExit = {})
            }
        }

        compose.waitForIdle()
        repeat(5) {
            compose.onNodeWithText("Đã thuộc").performClick()
            compose.waitForIdle()
        }
        compose.onNodeWithText("Học tiếp phiên mới").assertIsDisplayed()

        // Bấm Học tiếp phiên mới -> học nốt 1 từ cuối -> hết due -> hiện "Ôn thêm tự do"
        compose.onNodeWithText("Học tiếp phiên mới").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Đã thuộc").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Ôn thêm tự do").assertIsDisplayed()
    }
}
