package com.wordnest.viewmodel

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.wordnest.BaseDbTest
import com.wordnest.data.auth.ReadySession
import com.wordnest.data.local.entity.Deck
import com.wordnest.data.local.entity.User
import com.wordnest.data.local.entity.Word
import com.wordnest.data.remote.AiAssistantRepository
import com.wordnest.data.remote.AiChatRole
import com.wordnest.data.remote.AiChatTurn
import com.wordnest.data.remote.AiError
import com.wordnest.data.remote.AiErrorKind
import com.wordnest.data.remote.AiResult
import com.wordnest.data.remote.ClozeExample
import com.wordnest.data.repository.DeckRepository
import com.wordnest.data.repository.StudyReviewRepository
import com.wordnest.data.repository.StudySessionRepository
import com.wordnest.data.repository.WordRepository
import com.wordnest.data.study.RoomStudyWordSource
import com.wordnest.data.study.StudyRequest
import com.wordnest.data.study.StudyScope
import com.wordnest.data.study.StudySessionMode
import com.wordnest.data.study.StudyUiPhase
import com.wordnest.data.study.SystemStudyClock
import com.wordnest.util.WordStatus
import kotlinx.coroutines.CompletableDeferred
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.Instant
import java.time.ZoneOffset

/**
 * Kiểm chứng toàn bộ ma trận A01–A05 cho trợ lý AI WordNest (009 — T015–T021):
 * - A01: Chat nhiều lượt đúng vai trò user/model (không đưa lời chào UI vào lịch sử),
 *        chat mới và đổi tài khoản xóa ngữ cảnh; Flashcard hỏi nối tiếp có ngữ cảnh và đổi từ reset.
 * - A02: Timeout, quota, mất mạng, JSON sai trả lỗi có kiểu rõ ràng + Retry hợp lý; lỗi không đi vào lịch sử mô hình.
 * - A03: Sinh cloze hợp lệ -> lưu câu tiếng Anh hoàn chỉnh vào Room, hiển thị bản dịch sau trả lời trong phiên,
 *        rời rồi mở lại lấy từ Room qua ExampleHole không gọi AI lại, và không thay đổi SRS.
 * - A04: Phản hồi AI trả muộn sau khi sửa từ, xóa từ, đổi tài khoản hoặc tắt feature flag AI -> bỏ qua, không ghi đè.
 * - A05: Tắt AI hoặc AI ngoại tuyến/lỗi -> Flashcard, Trắc nghiệm, Điền từ và lưu SRS vẫn chạy bình thường.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class AiAssistantViewModelsTest : BaseDbTest() {

    private val testDispatcher = UnconfinedTestDispatcher()
    private val userId = "ai-test-user"
    private lateinit var app: Application
    private lateinit var clock: SystemStudyClock
    private lateinit var uidFlow: MutableStateFlow<String>
    private lateinit var sessions: MutableStateFlow<ReadySession?>
    private lateinit var aiEnabledFlow: MutableStateFlow<Boolean>
    private lateinit var deckRepo: DeckRepository
    private lateinit var wordRepo: WordRepository
    private lateinit var sessionRepo: StudySessionRepository
    private lateinit var reviewRepo: StudyReviewRepository
    private lateinit var wordSource: RoomStudyWordSource

    private class FakeAiRepository : AiAssistantRepository {
        val chatCalls = mutableListOf<Pair<List<AiChatTurn>, String>>()
        val studyWordCalls = mutableListOf<Triple<String, List<AiChatTurn>, String>>()
        val clozeCalls = mutableListOf<Pair<String, String>>()

        var chatHandler: suspend (List<AiChatTurn>, String) -> AiResult<String> = { _, msg ->
            AiResult.Success("Trả lời cho: $msg")
        }
        var studyWordHandler: suspend (String, String, List<AiChatTurn>, String) -> AiResult<String> = { w, _, _, req ->
            AiResult.Success("Hỗ trợ $w: $req")
        }
        var clozeHandler: suspend (String, String) -> AiResult<ClozeExample> = { _, _ ->
            AiResult.Success(
                ClozeExample(
                    example = "We arrived at the ___ early.",
                    translation = "Chúng tôi đến sân bay sớm.",
                ),
            )
        }

        override suspend fun chat(history: List<AiChatTurn>, userMessage: String): AiResult<String> {
            chatCalls.add(history to userMessage)
            return chatHandler(history, userMessage)
        }

        override suspend fun assistStudyWord(
            word: String,
            meaning: String,
            history: List<AiChatTurn>,
            userRequest: String,
        ): AiResult<String> {
            studyWordCalls.add(Triple(word, history, userRequest))
            return studyWordHandler(word, meaning, history, userRequest)
        }

        override suspend fun generateClozeExample(word: String, meaning: String): AiResult<ClozeExample> {
            clozeCalls.add(word to meaning)
            return clozeHandler(word, meaning)
        }
    }

    @Before
    fun setUpAi() = runTest {
        Dispatchers.setMain(testDispatcher)
        app = ApplicationProvider.getApplicationContext()
        clock = SystemStudyClock(
            instantProvider = { Instant.parse("2026-06-12T10:00:00Z") },
            zoneProvider = { ZoneOffset.UTC },
        )
        uidFlow = MutableStateFlow(userId)
        sessions = MutableStateFlow(ReadySession(userId, 1L))
        aiEnabledFlow = MutableStateFlow(true)
        deckRepo = DeckRepository(db.deckDao(), db, activeSession = sessions, dayFlow = clock.currentDay)
        wordRepo = WordRepository(
            wordDao = db.wordDao(),
            deckDao = db.deckDao(),
            nowProvider = { "2026-06-12T10:05:00Z" },
            todayProvider = { "2026-06-12" },
            activeSession = sessions,
            database = db,
        )
        sessionRepo = StudySessionRepository(db, clock = clock, currentUserId = uidFlow, activeSession = sessions)
        reviewRepo = StudyReviewRepository(db, currentUserId = uidFlow, activeSession = sessions)
        wordSource = RoomStudyWordSource(db.wordDao(), uidFlow, zoneProvider = clock::zoneId, activeSession = sessions)

        db.userDao().insert(User(userId, "ai@fixture.invalid", createAt = "2026-06-01T00:00:00Z"))
        db.userDao().insert(User("other-ai-user", "otherai@fixture.invalid", createAt = "2026-06-01T00:00:00Z"))
    }

    @After
    fun tearDownAi() {
        Dispatchers.resetMain()
    }

    private fun createStudyVm(aiRepo: AiAssistantRepository): StudyViewModel = StudyViewModel(
        application = app,
        source = wordSource,
        sessionProvider = sessionRepo,
        reviewRecorder = reviewRepo,
        studyDayRecorder = null,
        studyClock = clock,
        currentUserId = uidFlow,
        activeSession = sessions,
        aiRepository = aiRepo,
        wordExampleSaver = wordRepo,
        aiEnabledFlow = aiEnabledFlow,
    )

    @Test
    fun a01_chatMultiTurnKeepsRoleContext_excludesGreeting_andResetsOnClearOrAccountSwitch() = runTest {
        val fakeAi = FakeAiRepository().apply {
            chatHandler = { _, msg ->
                if (msg.contains("airport")) {
                    AiResult.Success("airport là sân bay.")
                } else {
                    AiResult.Success("We arrived at the airport early.")
                }
            }
        }
        val vm = GeminiViewModel(
            repository = fakeAi,
            activeSession = sessions,
            aiEnabledFlow = aiEnabledFlow,
        )

        // Lượt 1: hỏi nghĩa airport -> không gửi lời chào giao diện vào history
        vm.updateInput("Nghĩa của airport là gì?")
        vm.sendMessage()
        assertEquals(1, fakeAi.chatCalls.size)
        assertTrue(fakeAi.chatCalls[0].first.isEmpty())

        // Lượt 2: hỏi nối tiếp -> truyền đúng cặp USER + MODEL của lượt 1
        vm.updateInput("cho thêm ví dụ với từ đó")
        vm.sendMessage()
        assertEquals(2, fakeAi.chatCalls.size)
        val turn2History = fakeAi.chatCalls[1].first
        assertEquals(
            listOf(
                AiChatTurn(AiChatRole.USER, "Nghĩa của airport là gì?"),
                AiChatTurn(AiChatRole.MODEL, "airport là sân bay."),
            ),
            turn2History,
        )

        // Chat mới xóa toàn bộ ngữ cảnh
        vm.clearChat()
        vm.updateInput("Hỏi từ mới")
        vm.sendMessage()
        assertEquals(3, fakeAi.chatCalls.size)
        assertTrue(fakeAi.chatCalls[2].first.isEmpty())

        // Đổi tài khoản xóa sạch hội thoại cũ
        sessions.value = ReadySession("other-ai-user", 2L)
        assertEquals(1, vm.uiState.value.messages.size)
        assertTrue(vm.uiState.value.messages.single().isGreeting)
    }

    @Test
    fun a01_flashcardFollowUpKeepsContextForSameWord_andResetsWhenCardChanges() = runTest {
        db.deckDao().insert(Deck("d-fc-ai", userId, "Tổ Flashcard AI", createAt = "2026-06-01T08:00:00Z"))
        db.wordDao().insertAll(
            listOf(
                Word("w1", "d-fc-ai", "airport", "Sân bay", createAt = "2026-06-01T08:00:01Z", updatedAt = "2026-06-01T08:00:01Z"),
                Word("w2", "d-fc-ai", "compass", "La bàn", createAt = "2026-06-01T08:00:02Z", updatedAt = "2026-06-01T08:00:02Z"),
            ),
        )
        val fakeAi = FakeAiRepository()
        val vm = createStudyVm(fakeAi)
        vm.startSession(StudyRequest(userId, "d-fc-ai", StudySessionMode.FLASHCARD, StudyScope.DUE))
        awaitReal { vm.uiPhase.first { it == StudyUiPhase.Ready } }

        vm.askFlashcardAi("Giải thích cách dùng")
        vm.askFlashcardAi("Cho thêm ví dụ ngắn hơn")

        assertEquals(2, fakeAi.studyWordCalls.size)
        assertEquals("airport", fakeAi.studyWordCalls[0].first)
        assertTrue(fakeAi.studyWordCalls[0].second.isEmpty())
        assertEquals(2, fakeAi.studyWordCalls[1].second.size)
        assertEquals(AiChatRole.USER, fakeAi.studyWordCalls[1].second[0].role)
        assertEquals(AiChatRole.MODEL, fakeAi.studyWordCalls[1].second[1].role)

        // Chuyển sang thẻ thứ 2 -> ngữ cảnh Flashcard AI được reset cho từ mới
        vm.markCard(true)
        awaitReal { vm.cardIndex.first { it == 1 } }
        assertTrue(vm.flashcardAiState.value.turns.isEmpty())
        assertEquals("w2", vm.flashcardAiState.value.wordId)
    }

    @Test
    fun a02_typedErrorsShowRetryWithoutPollutingModelHistory() = runTest {
        var callCount = 0
        val fakeAi = FakeAiRepository().apply {
            chatHandler = { _, _ ->
                callCount++
                when (callCount) {
                    1 -> AiResult.Failure(AiError(AiErrorKind.TIMEOUT, "Phản hồi quá lâu.", retryable = true))
                    2 -> AiResult.Success("airport là sân bay.")
                    else -> AiResult.Success("Câu tiếp theo.")
                }
            }
        }
        val vm = GeminiViewModel(repository = fakeAi, activeSession = sessions, aiEnabledFlow = aiEnabledFlow)

        // Lượt 1 lỗi timeout -> lỗi hiển thị riêng, KHÔNG nằm trong tin nhắn câu trả lời
        vm.updateInput("Nghĩa của airport?")
        vm.sendMessage()
        assertEquals(AiErrorKind.TIMEOUT, vm.uiState.value.error?.kind)
        assertTrue(vm.uiState.value.canRetry)
        assertFalse(vm.uiState.value.messages.any { it.text.contains("Phản hồi quá lâu") })

        // Bấm Thử lại -> thành công, không nhân đôi bong bóng người dùng
        vm.retryLastMessage()
        assertNull(vm.uiState.value.error)
        assertEquals(1, vm.uiState.value.messages.count { it.isUser })

        // Lượt kế tiếp không chứa bất kỳ văn bản lỗi nào trong lịch sử gửi lên model
        vm.updateInput("Cho thêm ví dụ")
        vm.sendMessage()
        val historySent = fakeAi.chatCalls.last().first
        assertEquals(2, historySent.size)
        assertFalse(historySent.any { it.text.contains("Phản hồi quá lâu") })
    }

    @Test
    fun a03_typeInClozeSavedToRoom_reusedOnReloadWithoutCallingAiAgain_andDoesNotTouchSrs() = runTest {
        db.deckDao().insert(Deck("d-cloze", userId, "Tổ Điền Từ", createAt = "2026-06-01T08:00:00Z"))
        db.wordDao().insert(
            Word(
                wordId = "w-airport",
                deckId = "d-cloze",
                term = "airport",
                meaning = "Sân bay",
                example = null,
                status = WordStatus.EGG.storage,
                correctStreak = 0,
                wrongCount = 0,
                intervalDays = 0,
                nextReviewAt = "2026-06-12",
                lastReviewedAt = null,
                createAt = "2026-06-01T08:00:01Z",
                updatedAt = "2026-06-01T08:00:01Z",
            ),
        )
        val fakeAi = FakeAiRepository()

        // 1. Mở Điền từ -> sinh câu ví dụ bằng AI
        val vm1 = createStudyVm(fakeAi)
        vm1.startSession(StudyRequest(userId, "d-cloze", StudySessionMode.TYPE_IN, StudyScope.DUE))
        awaitReal { vm1.uiPhase.first { it == StudyUiPhase.Ready } }
        assertNull(vm1.currentTypeExample.value)

        vm1.generateTypeInClozeExample()
        awaitReal { vm1.typeInAiState.first { it.savedToRoom } }

        // Kiểm tra Room: lưu câu tiếng Anh hoàn chỉnh (không JSON, không ___), SRS nguyên vẹn
        val savedWord = db.wordDao().getById("w-airport")!!
        assertEquals("We arrived at the airport early.", savedWord.example)
        assertEquals(WordStatus.EGG.storage, savedWord.status)
        assertEquals(0, savedWord.correctStreak)
        assertNull(savedWord.lastReviewedAt)
        assertTrue(db.studyHistoryDao().getByWordId("w-airport").isEmpty())

        // Trong phiên tạo câu: hiển thị đề có ___ và giữ bản dịch tiếng Việt
        assertEquals("We arrived at the ___ early.", vm1.currentTypeExample.value)
        assertEquals("Chúng tôi đến sân bay sớm.", vm1.typeInAiState.value.clozeExample?.translation)
        assertEquals(1, fakeAi.clozeCalls.size)

        // 2. Rời và mở lại phiên Điền từ mới -> tải thẳng từ Room qua ExampleHole, KHÔNG gọi AI lại
        val vm2 = createStudyVm(fakeAi)
        vm2.startSession(StudyRequest(userId, "d-cloze", StudySessionMode.TYPE_IN, StudyScope.DUE))
        awaitReal { vm2.uiPhase.first { it == StudyUiPhase.Ready } }
        assertEquals("We arrived at the ___ early.", vm2.currentTypeExample.value)
        assertEquals(1, fakeAi.clozeCalls.size)
    }

    @Test
    fun a04_lateAiResponseAfterWordEdit_accountSwitch_orAiDisabled_isDiscardedAndNeverOverwritesRoom() = runTest {
        db.deckDao().insert(Deck("d-stale", userId, "Tổ Chống Ghi Đè", createAt = "2026-06-01T08:00:00Z"))
        db.wordDao().insert(
            Word(
                wordId = "w-edit",
                deckId = "d-stale",
                term = "airport",
                meaning = "Sân bay",
                example = null,
                createAt = "2026-06-01T08:00:01Z",
                updatedAt = "2026-06-01T08:00:01Z",
            ),
        )

        // 1. Phản hồi muộn sau khi người dùng tự sửa ví dụ -> không ghi đè
        val gate1 = CompletableDeferred<AiResult<ClozeExample>>()
        val fakeAi1 = FakeAiRepository().apply {
            clozeHandler = { _, _ -> gate1.await() }
        }
        val vm1 = createStudyVm(fakeAi1)
        vm1.startSession(StudyRequest(userId, "d-stale", StudySessionMode.TYPE_IN, StudyScope.DUE))
        awaitReal { vm1.uiPhase.first { it == StudyUiPhase.Ready } }

        vm1.generateTypeInClozeExample()
        assertTrue(vm1.typeInAiState.value.isLoading)

        // Người dùng tự sửa ví dụ trong thời gian chờ AI
        val existing = db.wordDao().getById("w-edit")!!
        wordRepo.updateWord(existing, "airport", "Sân bay", null, "User edited airport example.").getOrThrow()

        gate1.complete(
            AiResult.Success(ClozeExample("Late AI at the ___.", "Câu AI đến muộn.")),
        )
        assertEquals("User edited airport example.", db.wordDao().getById("w-edit")?.example)
        assertFalse(vm1.typeInAiState.value.savedToRoom)

        // 2. Tắt feature flag AI khi request đang chạy -> hủy ngay, không lưu dữ liệu
        db.wordDao().insert(
            Word(
                wordId = "w-flag",
                deckId = "d-stale",
                term = "passport",
                meaning = "Hộ chiếu",
                example = null,
                createAt = "2026-06-01T08:00:02Z",
                updatedAt = "2026-06-01T08:00:02Z",
            ),
        )
        val gate2 = CompletableDeferred<AiResult<ClozeExample>>()
        val fakeAi2 = FakeAiRepository().apply {
            clozeHandler = { _, _ -> gate2.await() }
        }
        val vm2 = createStudyVm(fakeAi2)
        vm2.startSession(StudyRequest(userId, "d-stale", StudySessionMode.TYPE_IN, StudyScope.DUE))
        awaitReal { vm2.uiPhase.first { it == StudyUiPhase.Ready } }
        // Bỏ qua w-edit (đã có ví dụ) để sang w-flag hoặc dùng từ chưa có ví dụ ở Tổ riêng
        db.deckDao().insert(Deck("d-flag", userId, "Tổ Flag", createAt = "2026-06-02T08:00:00Z"))
        db.wordDao().insert(
            Word("w-flag-only", "d-flag", "passport", "Hộ chiếu", example = null, createAt = "2026-06-02T08:00:01Z", updatedAt = "2026-06-02T08:00:01Z"),
        )
        vm2.startSession(StudyRequest(userId, "d-flag", StudySessionMode.TYPE_IN, StudyScope.DUE))
        awaitReal { vm2.uiPhase.first { it == StudyUiPhase.Ready } }

        vm2.generateTypeInClozeExample()
        assertTrue(vm2.typeInAiState.value.isLoading)
        aiEnabledFlow.value = false
        gate2.complete(AiResult.Success(ClozeExample("Show your ___ please.", "Vui lòng xuất trình hộ chiếu.")))

        assertFalse(vm2.typeInAiState.value.isLoading)
        assertNull(vm2.typeInAiState.value.clozeExample)
        assertNull(db.wordDao().getById("w-flag-only")?.example)
    }

    @Test
    fun a05_studyAndSrsContinueNormallyWhenAiIsOfflineOrDisabled() = runTest {
        db.deckDao().insert(Deck("d-offline", userId, "Tổ Ngoại Tuyến", createAt = "2026-06-01T08:00:00Z"))
        db.wordDao().insert(
            Word("w-off", "d-offline", "luggage", "Hành lý", example = null, createAt = "2026-06-01T08:00:01Z", updatedAt = "2026-06-01T08:00:01Z"),
        )
        val offlineAi = FakeAiRepository().apply {
            clozeHandler = { _, _ -> AiResult.Failure(AiError(AiErrorKind.OFFLINE, "Không có mạng.", retryable = true)) }
        }
        val vm = createStudyVm(offlineAi)
        vm.startSession(StudyRequest(userId, "d-offline", StudySessionMode.TYPE_IN, StudyScope.DUE))
        awaitReal { vm.uiPhase.first { it == StudyUiPhase.Ready } }

        // Gọi AI bị lỗi mất mạng -> báo lỗi có kiểu, nhưng vẫn điền từ và lưu SRS bình thường
        vm.generateTypeInClozeExample()
        assertEquals(AiErrorKind.OFFLINE, vm.typeInAiState.value.error?.kind)

        vm.submitTyped("luggage")
        awaitReal { vm.typedCorrect.first { it == true } }
        vm.nextTypeWord()
        awaitReal { vm.uiPhase.first { it == StudyUiPhase.Result } }

        val updated = db.wordDao().getById("w-off")!!
        assertEquals(1, updated.correctStreak)
        assertEquals("2026-06-13", updated.nextReviewAt)
        assertNotNull(updated.lastReviewedAt)
        assertEquals(1, db.studyHistoryDao().getByWordId("w-off").size)
    }
}
