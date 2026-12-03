package com.wordnest.data.repository

import com.wordnest.BaseDbTest
import com.wordnest.data.auth.ReadySession
import com.wordnest.data.local.entity.Deck
import com.wordnest.data.local.entity.User
import com.wordnest.data.local.entity.Word
import com.wordnest.data.study.AnswerOutcome
import com.wordnest.data.study.ReviewAnswer
import com.wordnest.data.study.ReviewCommitResult
import com.wordnest.data.study.SrsFixtures
import com.wordnest.data.study.StudySessionMode
import com.wordnest.util.WordStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
class StudyReviewRepositoryTest : BaseDbTest() {

    private val today = LocalDate.of(2026, 5, 10)
    private val zone = ZoneOffset.UTC
    private val now = Instant.parse("2026-05-10T10:00:00Z")

    @Before
    fun seedDecksAndWords() = runTest {
        db.userDao().insert(
            User(userId = SrsFixtures.USER_B, email = "b@wordnest.local", createAt = "2026-05-01T08:00:00Z"),
        )
        db.deckDao().insertAll(
            listOf(
                Deck("d1", testUserId, "Tổ 1", createAt = "2026-05-01T08:00:00Z"),
                Deck("d-other", SrsFixtures.USER_B, "Tổ B", createAt = "2026-05-01T08:00:00Z"),
            ),
        )
        db.wordDao().insertAll(
            listOf(
                Word(
                    wordId = "w1",
                    deckId = "d1",
                    term = "nest",
                    meaning = "tổ chim",
                    example = "Build a nest.",
                    note = "Giữ nguyên ghi chú",
                    status = WordStatus.EGG.storage,
                    correctStreak = 0,
                    wrongCount = 0,
                    intervalDays = 0,
                    nextReviewAt = null,
                    lastReviewedAt = null,
                    createAt = "2026-05-01T08:00:00Z",
                    updatedAt = "2026-05-10T10:00:00Z",
                    easeFactor = 2.5,
                ),
                Word(
                    wordId = "w-other",
                    deckId = "d-other",
                    term = "eagle",
                    meaning = "đại bàng",
                    createAt = "2026-05-01T08:00:00Z",
                    updatedAt = "2026-05-01T08:00:00Z",
                ),
            ),
        )
    }

    private fun sampleAnswer(
        sessionId: String = "sess-1",
        wordId: String = "w1",
        mode: StudySessionMode = StudySessionMode.FLASHCARD,
        occurrence: Int = 0,
        result: AnswerOutcome = AnswerOutcome.CORRECT,
        reviewedAt: Instant = now,
        userId: String = testUserId,
        deckId: String? = null,
        generation: Long? = null,
    ) = ReviewAnswer(
        sessionId = sessionId,
        wordId = wordId,
        mode = mode,
        occurrence = occurrence,
        result = result,
        reviewedAt = reviewedAt,
        today = today,
        zoneId = zone,
        userId = userId,
        deckId = deckId,
        sessionGeneration = generation,
    )

    @Test
    fun faultInjectionOnHistoryInsert_rollsBackWordProgressAtomically_andRetrySucceedsOnce() = runTest {
        var shouldFail = true
        val repo = StudyReviewRepository(
            database = db,
            beforeHistoryInsertHook = {
                if (shouldFail) throw IllegalStateException("Injected history failure")
            },
        )
        val answer = sampleAnswer()

        // Lần 1: lỗi ghi history -> phải rollback toàn bộ cập nhật trên bảng Word
        var threw = false
        try {
            repo.recordAnswer(answer)
        } catch (_: IllegalStateException) {
            threw = true
        }
        assertTrue(threw)

        val wordAfterRollback = db.wordDao().getById("w1")!!
        assertEquals(0, wordAfterRollback.correctStreak)
        assertEquals(0, wordAfterRollback.intervalDays)
        assertEquals(null, wordAfterRollback.lastReviewedAt)
        assertEquals("2026-05-10T10:00:00Z", wordAfterRollback.updatedAt)
        assertEquals(0, db.studyHistoryDao().countAll())

        // Lần 2: thử lại đúng cùng ReviewAnswer (cùng entryId) -> commit thành công
        shouldFail = false
        val committed = repo.recordAnswer(answer)
        assertTrue(committed is ReviewCommitResult.Committed)
        val committedResult = committed as ReviewCommitResult.Committed
        assertEquals(answer.entryId, committedResult.entryId)
        assertEquals(1, committedResult.updatedProgress.correctStreak)
        assertEquals(1, committedResult.updatedProgress.intervalDays)
        // updatedAt đơn điệu: trước đó đã là 10:00:00Z nên bản ghi mới phải là +1ms
        assertEquals("2026-05-10T10:00:00.001Z", committedResult.updatedAtIso)

        val wordAfterCommit = db.wordDao().getById("w1")!!
        assertEquals(1, wordAfterCommit.correctStreak)
        assertEquals(1, wordAfterCommit.intervalDays)
        assertEquals("2026-05-11", wordAfterCommit.nextReviewAt)
        assertEquals("2026-05-10T10:00:00Z", wordAfterCommit.lastReviewedAt)
        assertEquals("2026-05-10T10:00:00.001Z", wordAfterCommit.updatedAt)
        // Nội dung không bị chạm
        assertEquals("Build a nest.", wordAfterCommit.example)
        assertEquals("Giữ nguyên ghi chú", wordAfterCommit.note)
        assertEquals(1, db.studyHistoryDao().countAll())
    }

    @Test
    fun duplicateSamePayloadReturnsDuplicate_andDifferentPayloadReturnsConflictWithoutMutating() = runTest {
        val repo = StudyReviewRepository(database = db)
        val answer = sampleAnswer(result = AnswerOutcome.CORRECT)

        val first = repo.recordAnswer(answer)
        assertTrue(first is ReviewCommitResult.Committed)

        // Gửi lại cùng khóa, cùng payload (nhấn đúp / retry sau commit) -> Duplicate, không tăng streak/history
        val dup = repo.recordAnswer(answer.copy(reviewedAt = now.plusSeconds(30)))
        assertTrue(dup is ReviewCommitResult.Duplicate)
        assertEquals(answer.entryId, (dup as ReviewCommitResult.Duplicate).entryId)
        assertEquals(1, db.wordDao().getById("w1")!!.correctStreak)
        assertEquals(1, db.studyHistoryDao().countAll())

        // Cùng khóa entryId nhưng kết quả khác (WRONG thay vì CORRECT) -> Conflict, không ghi đè
        val conflict = repo.recordAnswer(answer.copy(result = AnswerOutcome.WRONG))
        assertTrue(conflict is ReviewCommitResult.Conflict)
        assertEquals(1, db.wordDao().getById("w1")!!.correctStreak)
        assertEquals(0, db.wordDao().getById("w1")!!.wrongCount)
        assertEquals("correct", db.studyHistoryDao().getByEntryId(answer.entryId)?.result)
    }

    @Test
    fun deletedWordOrOtherUsersWord_returnsRemovedWithoutCreatingOrphanHistory() = runTest {
        val repo = StudyReviewRepository(database = db)

        // Từ thuộc user khác -> Removed
        val crossUser = repo.recordAnswer(sampleAnswer(wordId = "w-other"))
        assertTrue(crossUser is ReviewCommitResult.Removed)
        assertEquals(0, db.studyHistoryDao().countAll())

        // Từ bị xóa mềm giữa phiên -> Removed
        db.wordDao().softDelete("w1", "2026-05-10T10:05:00Z")
        val deletedWord = repo.recordAnswer(sampleAnswer(wordId = "w1"))
        assertTrue(deletedWord is ReviewCommitResult.Removed)
        assertEquals(0, db.studyHistoryDao().countAll())
    }

    @Test
    fun sessionChangedBeforeCommit_rollsBackEntireTransactionAndReturnsUserChanged() = runTest {
        val sessions = MutableStateFlow<ReadySession?>(ReadySession(testUserId, 1L))
        val repo = StudyReviewRepository(
            database = db,
            activeSession = sessions,
            beforeCommitHook = {
                // Mô phỏng người dùng đổi tài khoản ngay trước khi commit transaction
                sessions.value = ReadySession(SrsFixtures.USER_B, 2L)
            },
        )

        val res = repo.recordAnswer(sampleAnswer(generation = 1L))
        assertTrue(res is ReviewCommitResult.UserChanged)

        // Toàn bộ cập nhật trong Room đã bị rollback
        val word = db.wordDao().getById("w1")!!
        assertEquals(0, word.correctStreak)
        assertEquals(null, word.lastReviewedAt)
        assertEquals(0, db.studyHistoryDao().countAll())
    }
}
