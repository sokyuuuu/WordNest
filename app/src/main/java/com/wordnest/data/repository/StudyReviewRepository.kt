package com.wordnest.data.repository

import androidx.room.withTransaction
import com.wordnest.data.auth.ReadySession
import com.wordnest.data.local.AppDatabase
import com.wordnest.data.local.entity.StudyHistory
import com.wordnest.data.study.ReviewAnswer
import com.wordnest.data.study.ReviewCommitResult
import com.wordnest.data.study.SrsDuePolicy
import com.wordnest.data.study.SrsEngine
import com.wordnest.data.study.SrsProgress
import com.wordnest.util.WordStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import java.time.Instant

/** Giao diện ghi câu trả lời nguyên tử để ViewModel và kiểm thử tách biệt khỏi Room. */
interface StudyReviewRecorder {
    suspend fun recordAnswer(answer: ReviewAnswer): ReviewCommitResult
}

/**
 * Repository lưu nguyên tử từng câu trả lời học (SRS progress + `study_history`) trong một
 * Room `withTransaction` duy nhất (D2, FR-006, FR-014, SC-005).
 *
 * Bảo đảm:
 * - Đọc lại hàng Word mới nhất kèm xác minh quyền chủ sở hữu (`Deck.user_id`) và trạng thái active.
 * - Dùng `entryId` xác định (không phụ thuộc kết quả/timestamp): retry cùng payload trả [ReviewCommitResult.Duplicate],
 *   khác payload hoặc khác chủ sở hữu trả [ReviewCommitResult.Conflict] và không ghi đè.
 * - Sparse UPDATE chỉ sửa các cột tiến độ + `updated_at` đơn điệu (`max(reviewedAt, previous+1ms)`),
 *   không ghi đè nội dung từ (`term`/`meaning`/`example`/`note`).
 * - Chèn lịch sử bằng `insertAbort` (không REPLACE): lỗi insert rollback toàn bộ cập nhật tiến độ.
 * - Đổi tài khoản / mất lease trước commit -> rollback toàn bộ và trả [ReviewCommitResult.UserChanged].
 */
class StudyReviewRepository internal constructor(
    private val database: AppDatabase,
    private val srsEngine: SrsEngine = SrsEngine(),
    private val currentUserId: StateFlow<String>? = null,
    private val activeSession: StateFlow<ReadySession?>? = null,
    private val beforeHistoryInsertHook: (suspend (StudyHistory) -> Unit)? = null,
    private val beforeCommitHook: (suspend () -> Unit)? = null,
) : StudyReviewRecorder {

    constructor(
        database: AppDatabase,
        srsEngine: SrsEngine = SrsEngine(),
        currentUserId: StateFlow<String>? = null,
        activeSession: StateFlow<ReadySession?>? = null,
    ) : this(
        database = database,
        srsEngine = srsEngine,
        currentUserId = currentUserId,
        activeSession = activeSession,
        beforeHistoryInsertHook = null,
        beforeCommitHook = null,
    )

    private val wordDao = database.wordDao()
    private val studyHistoryDao = database.studyHistoryDao()

    override suspend fun recordAnswer(answer: ReviewAnswer): ReviewCommitResult {
        currentCoroutineContext().ensureActive()
        if (!isSessionValid(answer)) {
            return ReviewCommitResult.UserChanged
        }

        val entryId = answer.entryId
        val expectedResult = answer.result.toHistoryResult().storage
        val expectedMode = answer.mode.wireValue

        return try {
            database.withTransaction {
                currentCoroutineContext().ensureActive()
                if (!isSessionValid(answer)) throw SessionChangedAbort()

                // 1. Kiểm tra idempotence theo entryId trước mọi thao tác ghi.
                val existing = studyHistoryDao.getByEntryId(entryId)
                if (existing != null) {
                    val existingOwner = wordDao.getOwnerUserIdIncludingDeleted(existing.wordId)
                    return@withTransaction if (
                        existingOwner == answer.userId &&
                        existing.wordId == answer.wordId &&
                        existing.mode == expectedMode &&
                        existing.result == expectedResult
                    ) {
                        ReviewCommitResult.Duplicate(entryId)
                    } else {
                        ReviewCommitResult.Conflict(
                            entryId = entryId,
                            reason = "Khóa câu đã tồn tại với nội dung hoặc quyền sở hữu khác.",
                        )
                    }
                }

                // 2. Đọc lại hàng Word mới nhất kèm kiểm quyền và active qua JOIN Deck.
                val word = if (answer.deckId != null) {
                    wordDao.getActiveWordForUserInDeck(
                        wordId = answer.wordId,
                        userId = answer.userId,
                        deckId = answer.deckId,
                    )
                } else {
                    wordDao.getActiveWordForUser(
                        wordId = answer.wordId,
                        userId = answer.userId,
                    )
                } ?: return@withTransaction ReviewCommitResult.Removed(answer.wordId)

                // 3. Tính SRS từ hàng mới nhất trong Room (tránh dùng snapshot cũ trên ViewModel).
                val currentProgress = SrsProgress(
                    status = WordStatus.fromStorage(word.status),
                    correctStreak = word.correctStreak.coerceAtLeast(0),
                    wrongCount = word.wrongCount.coerceAtLeast(0),
                    intervalDays = word.intervalDays.coerceAtLeast(0),
                    nextReviewAt = SrsDuePolicy.parseStrictLocalDate(word.nextReviewAt),
                    lastReviewedInstant = SrsDuePolicy.parseLastReviewedInstant(word.lastReviewedAt, answer.zoneId),
                    easeFactor = SrsEngine.normalizeEaseFactor(word.easeFactor),
                )
                val output = srsEngine.review(
                    progress = currentProgress,
                    result = answer.result,
                    reviewedAt = answer.reviewedAt,
                    today = answer.today,
                    zone = answer.zoneId,
                )

                // 4. Tính updated_at đơn điệu cục bộ (>= max(reviewedAt, previousUpdatedAt + 1ms)).
                val previousUpdated = runCatching { Instant.parse(word.updatedAt) }.getOrNull()
                val nextUpdated = if (previousUpdated != null && !answer.reviewedAt.isAfter(previousUpdated)) {
                    previousUpdated.plusMillis(1)
                } else {
                    answer.reviewedAt
                }
                val updatedAtIso = nextUpdated.toString()
                val reviewedAtIso = answer.reviewedAt.toString()
                val nextReviewAtIso = output.progress.nextReviewAt?.let(SrsDuePolicy::formatLocalDate)

                // 5. Sparse UPDATE riêng các cột tiến độ SRS.
                val affectedRows = wordDao.updateSrsReviewProgress(
                    wordId = word.wordId,
                    userId = answer.userId,
                    status = output.progress.status.storage,
                    correctStreak = output.progress.correctStreak,
                    wrongCount = output.progress.wrongCount,
                    intervalDays = output.progress.intervalDays,
                    nextReviewAt = nextReviewAtIso,
                    lastReviewedAt = reviewedAtIso,
                    easeFactor = output.progress.easeFactor,
                    updatedAt = updatedAtIso,
                )
                if (affectedRows != 1) {
                    throw WordRemovedAbort()
                }

                // 6. Chèn lịch sử học bằng ABORT (lỗi sẽ rollback luôn bước 5).
                val historyEntry = StudyHistory(
                    entryId = entryId,
                    wordId = word.wordId,
                    result = expectedResult,
                    mode = expectedMode,
                    createdAt = reviewedAtIso,
                )
                beforeHistoryInsertHook?.invoke(historyEntry)
                studyHistoryDao.insertAbort(historyEntry)

                beforeCommitHook?.invoke()
                currentCoroutineContext().ensureActive()
                if (!isSessionValid(answer)) throw SessionChangedAbort()

                ReviewCommitResult.Committed(
                    entryId = entryId,
                    updatedProgress = output.progress,
                    schedulingApplied = output.schedulingApplied,
                    reviewedAtIso = reviewedAtIso,
                    updatedAtIso = updatedAtIso,
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: SessionChangedAbort) {
            ReviewCommitResult.UserChanged
        } catch (_: WordRemovedAbort) {
            ReviewCommitResult.Removed(answer.wordId)
        }
    }

    private fun isSessionValid(answer: ReviewAnswer): Boolean {
        if (answer.userId.isBlank()) return false
        if (activeSession != null) {
            val current = activeSession.value ?: return false
            if (current.uid != answer.userId) return false
            if (answer.sessionGeneration != null && current.generation != answer.sessionGeneration) return false
            return true
        }
        if (currentUserId != null) {
            return currentUserId.value == answer.userId
        }
        return true
    }

    private class SessionChangedAbort : RuntimeException()
    private class WordRemovedAbort : RuntimeException()
}
