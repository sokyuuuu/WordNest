package com.wordnest.data.repository

import androidx.room.withTransaction
import com.wordnest.data.auth.ReadySession
import com.wordnest.data.local.AppDatabase
import com.wordnest.data.study.RemainingStudyCounts
import com.wordnest.data.study.RoomStudyWordSource.Companion.toStudyWord
import com.wordnest.data.study.SrsDuePolicy
import com.wordnest.data.study.SrsSessionPlanner
import com.wordnest.data.study.StudyClock
import com.wordnest.data.study.StudyRequest
import com.wordnest.data.study.StudyScope
import com.wordnest.data.study.StudySessionMode
import com.wordnest.data.study.StudySessionPlanResult
import com.wordnest.data.study.StudyWord
import com.wordnest.util.countDistinctNormalizedMeanings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** Snapshot toàn bộ từ đang hoạt động của một Tổ đã xác minh quyền sở hữu (007). */
data class DeckStudySnapshot(
    val deckId: String,
    val deckName: String,
    val activeWords: List<StudyWord>,
    val capturedDate: LocalDate,
)

/** Kết quả kiểm tra lại phạm vi/ngân hàng sống trước mỗi câu hỏi giữa phiên (FR-005, FR-013). */
sealed interface ActiveBankCheckResult {
    data class Active(
        val words: List<StudyWord>,
        val deckName: String? = null,
    ) : ActiveBankCheckResult

    data object MissingOrForbiddenDeck : ActiveBankCheckResult
    data object UserChanged : ActiveBankCheckResult
}

/** Giao diện lập phiên học và kiểm tra quyền/số còn lại (dùng chung cho 006 và 007). */
interface StudySessionProvider {
    suspend fun prepareSession(
        request: StudyRequest,
        excludedWordIds: Set<String> = emptySet(),
        expectedGeneration: Long? = null,
        priorityWordIds: List<String> = emptyList(),
    ): StudySessionPlanResult

    suspend fun queryRemainingCounts(
        request: StudyRequest,
        excludedAllWordIds: Set<String> = emptySet(),
        expectedGeneration: Long? = null,
    ): RemainingStudyCounts?

    suspend fun getLatestActiveWord(
        wordId: String,
        userId: String,
        deckId: String? = null,
        expectedGeneration: Long? = null,
    ): StudyWord?

    /** Đọc snapshot một Tổ kèm xác minh quyền chủ sở hữu (không đọc toàn kho tài khoản). */
    suspend fun loadDeckSnapshot(
        userId: String,
        deckId: String,
        expectedGeneration: Long? = null,
    ): DeckStudySnapshot? = null

    /** Kiểm lại Tổ/phạm vi và lấy ngân hàng đáp án sống trước khi hiện câu hỏi kế tiếp. */
    suspend fun checkActiveScopeBank(
        request: StudyRequest,
        expectedGeneration: Long? = null,
    ): ActiveBankCheckResult? = null

    /** Quan sát tên Tổ đã xác minh quyền để cập nhật tiêu đề mà không khởi động lại phiên học. */
    fun observeOwnedDeckName(
        userId: String,
        deckId: String,
        expectedGeneration: Long? = null,
    ): Flow<String?> = emptyFlow()
}

/**
 * Repository chụp snapshot phiên học và xác minh quyền/nội dung từ Room (FR-008–010, FR-014–015).
 *
 * Bảo đảm:
 * - Xác minh phiên người dùng hiện tại (`activeSession` / `currentUserId`) và quyền sở hữu Tổ (`Deck.user_id`, `!deleted`).
 * - Tự sửa riêng các chuỗi `next_review_at` bị hỏng định dạng về `NULL` (cập nhật `updated_at`) trước khi lập phiên (data-model.md).
 * - Áp dụng cổng kiểm nội dung `InvalidVocabulary`: ứng viên hoặc ngân hàng Quiz có `term`/`meaning` rỗng
 *   trả [StudySessionPlanResult.InvalidVocabulary] kèm `invalidCount`, `ownedWordIds`, `rawDueCount`;
 *   tuyệt đối không lọc ngầm rồi trả `EmptyDue`.
 * - Ngân hàng đáp án Trắc nghiệm là toàn bộ từ active trong đúng phạm vi request (không mượn từ Tổ khác).
 */
class StudySessionRepository(
    private val database: AppDatabase,
    private val planner: SrsSessionPlanner = SrsSessionPlanner(),
    private val clock: StudyClock,
    private val currentUserId: StateFlow<String>? = null,
    private val activeSession: StateFlow<ReadySession?>? = null,
    private val sessionIdGenerator: () -> String = { UUID.randomUUID().toString() },
) : StudySessionProvider {

    private val deckDao = database.deckDao()
    private val wordDao = database.wordDao()

    override suspend fun prepareSession(
        request: StudyRequest,
        excludedWordIds: Set<String>,
        expectedGeneration: Long?,
        priorityWordIds: List<String>,
    ): StudySessionPlanResult {
        val today = clock.refresh()
        val zone = clock.zoneId()
        val now = clock.now()

        if (!isSessionValid(request.userId, expectedGeneration)) {
            return StudySessionPlanResult.UserChanged
        }

        val deckName: String? = if (request.deckId != null) {
            val deck = deckDao.getById(request.deckId)
            if (deck == null || deck.deleted || deck.userId != request.userId) {
                return StudySessionPlanResult.MissingOrForbiddenDeck(request)
            }
            deck.nameDeck
        } else {
            null
        }

        var rawEntities = loadActiveWordEntities(request)

        // Sửa riêng trường next_review_at bị hỏng định dạng ở dữ liệu local trước khi đếm/lập phiên (data-model.md).
        val malformed = rawEntities.filter { SrsDuePolicy.isMalformedNextReviewAt(it.nextReviewAt) }
        if (malformed.isNotEmpty()) {
            database.withTransaction {
                if (!isSessionValid(request.userId, expectedGeneration)) return@withTransaction
                for (bad in malformed) {
                    val prev = runCatching { Instant.parse(bad.updatedAt) }.getOrNull()
                    val nextUpdated = if (prev != null && !now.isAfter(prev)) prev.plusMillis(1) else now
                    wordDao.repairNextReviewAtToNull(
                        wordId = bad.wordId,
                        userId = request.userId,
                        updatedAt = nextUpdated.toString(),
                    )
                }
            }
            if (!isSessionValid(request.userId, expectedGeneration)) {
                return StudySessionPlanResult.UserChanged
            }
            rawEntities = loadActiveWordEntities(request)
        }

        if (!isSessionValid(request.userId, expectedGeneration)) {
            return StudySessionPlanResult.UserChanged
        }

        val activeWords = rawEntities.map { it.toStudyWord(zone) }
        if (activeWords.isEmpty()) {
            return StudySessionPlanResult.EmptyVocabulary(
                request = request,
                capturedDate = today,
                deckName = deckName,
            )
        }

        val rawDueCount = activeWords.count { SrsDuePolicy.isDueCandidate(it, today) }

        // Cổng hợp lệ nội dung: kiểm ứng viên của request và toàn bộ ngân hàng nếu mode = QUIZ hoặc MIXED.
        val candidatesToValidate = when {
            request.mode == StudySessionMode.MIXED -> activeWords
            request.scope == StudyScope.DUE -> activeWords.filter { SrsDuePolicy.isDueCandidate(it, today) }
            else -> activeWords.filter { it.id !in excludedWordIds }
        }
        val wordsToValidate = if (request.mode == StudySessionMode.QUIZ || request.mode == StudySessionMode.MIXED) {
            (candidatesToValidate + activeWords).distinctBy { it.id }
        } else {
            candidatesToValidate
        }
        val invalidWords = wordsToValidate.filter { !SrsDuePolicy.isVocabularyContentValid(it) }
        if (invalidWords.isNotEmpty()) {
            return StudySessionPlanResult.InvalidVocabulary(
                request = request,
                invalidCount = invalidWords.size,
                ownedWordIds = invalidWords.map { it.id },
                rawDueCount = rawDueCount,
            )
        }

        val planned = planner.plan(
            activeWords = activeWords,
            request = request,
            today = today,
            excludedWordIds = excludedWordIds,
            priorityWordIds = priorityWordIds,
        )

        if (planned.targets.isEmpty()) {
            return StudySessionPlanResult.EmptyDue(
                request = request,
                capturedDate = today,
                totalVocabularyCount = planned.totalActiveCount,
                deckName = deckName,
            )
        }

        if (request.mode == StudySessionMode.QUIZ) {
            val distinctMeanings = countDistinctNormalizedMeanings(activeWords)
            if (distinctMeanings < 4) {
                return StudySessionPlanResult.NotEnoughDistinctMeanings(
                    request = request,
                    distinctMeaningCount = distinctMeanings,
                    requiredCount = 4,
                    targetsCount = planned.targets.size,
                )
            }
        }

        return StudySessionPlanResult.Ready(
            sessionId = sessionIdGenerator(),
            request = request,
            capturedDate = today,
            targets = planned.targets,
            answerBank = activeWords,
            deckName = deckName,
            totalDueAtStart = planned.totalDueCount,
            reviewedDueAtStart = planned.totalReviewedDueCount,
            newAtStart = planned.totalNewCount,
            totalVocabularyCount = planned.totalActiveCount,
        )
    }

    override suspend fun queryRemainingCounts(
        request: StudyRequest,
        excludedAllWordIds: Set<String>,
        expectedGeneration: Long?,
    ): RemainingStudyCounts? {
        val today = clock.refresh()
        val zone = clock.zoneId()
        if (!isSessionValid(request.userId, expectedGeneration)) return null

        if (request.deckId != null) {
            val deck = deckDao.getById(request.deckId)
            if (deck == null || deck.deleted || deck.userId != request.userId) return null
        }

        val activeWords = loadActiveWordEntities(request).map { it.toStudyWord(zone) }
        val reviewedDue = activeWords.count {
            SrsDuePolicy.isReviewDue(it.lastReviewedInstant, it.nextReviewAt, today)
        }
        val newCount = activeWords.count { SrsDuePolicy.isNew(it.lastReviewedInstant) }
        val remainingAll = activeWords.count { it.id !in excludedAllWordIds }

        return RemainingStudyCounts(
            dueCount = reviewedDue + newCount,
            reviewedDueCount = reviewedDue,
            newCount = newCount,
            totalActiveCount = activeWords.size,
            remainingAllCount = remainingAll,
        )
    }

    override suspend fun getLatestActiveWord(
        wordId: String,
        userId: String,
        deckId: String?,
        expectedGeneration: Long?,
    ): StudyWord? {
        if (!isSessionValid(userId, expectedGeneration)) return null
        val zone = clock.zoneId()
        val entity = if (deckId != null) {
            wordDao.getActiveWordForUserInDeck(wordId, userId, deckId)
        } else {
            wordDao.getActiveWordForUser(wordId, userId)
        } ?: return null
        return entity.toStudyWord(zone)
    }

    override suspend fun loadDeckSnapshot(
        userId: String,
        deckId: String,
        expectedGeneration: Long?,
    ): DeckStudySnapshot? {
        if (!isSessionValid(userId, expectedGeneration)) return null
        val deck = deckDao.getById(deckId)
        if (deck == null || deck.deleted || deck.userId != userId) return null
        val today = clock.refresh()
        val zone = clock.zoneId()
        val activeWords = wordDao.getActiveWordsForUserInDeck(userId, deckId).map { it.toStudyWord(zone) }
        if (!isSessionValid(userId, expectedGeneration)) return null
        return DeckStudySnapshot(
            deckId = deck.deckId,
            deckName = deck.nameDeck,
            activeWords = activeWords,
            capturedDate = today,
        )
    }

    override suspend fun checkActiveScopeBank(
        request: StudyRequest,
        expectedGeneration: Long?,
    ): ActiveBankCheckResult {
        if (!isSessionValid(request.userId, expectedGeneration)) {
            return ActiveBankCheckResult.UserChanged
        }
        val deckName: String? = if (request.deckId != null) {
            val deck = deckDao.getById(request.deckId)
            if (deck == null || deck.deleted || deck.userId != request.userId) {
                return ActiveBankCheckResult.MissingOrForbiddenDeck
            }
            deck.nameDeck
        } else {
            null
        }
        val zone = clock.zoneId()
        val activeWords = loadActiveWordEntities(request).map { it.toStudyWord(zone) }
        if (!isSessionValid(request.userId, expectedGeneration)) {
            return ActiveBankCheckResult.UserChanged
        }
        return ActiveBankCheckResult.Active(words = activeWords, deckName = deckName)
    }

    override fun observeOwnedDeckName(
        userId: String,
        deckId: String,
        expectedGeneration: Long?,
    ): Flow<String?> = deckDao.observeById(deckId).map { deck ->
        if (!isSessionValid(userId, expectedGeneration)) {
            null
        } else if (deck == null || deck.deleted || deck.userId != userId) {
            null
        } else {
            deck.nameDeck
        }
    }

    private suspend fun loadActiveWordEntities(request: StudyRequest) =
        if (request.deckId != null) {
            wordDao.getActiveWordsForUserInDeck(request.userId, request.deckId)
        } else {
            wordDao.getActiveWordsForUser(request.userId)
        }

    private fun isSessionValid(userId: String, expectedGeneration: Long?): Boolean {
        if (userId.isBlank()) return false
        if (activeSession != null) {
            val current = activeSession.value ?: return false
            if (current.uid != userId) return false
            if (expectedGeneration != null && current.generation != expectedGeneration) return false
            return true
        }
        if (currentUserId != null) {
            return currentUserId.value == userId
        }
        return true
    }
}
