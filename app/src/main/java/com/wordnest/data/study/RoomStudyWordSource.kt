package com.wordnest.data.study

import com.wordnest.data.auth.ReadySession
import com.wordnest.data.local.AppDatabase
import com.wordnest.data.local.dao.WordDao
import com.wordnest.data.local.entity.Word
import com.wordnest.util.Constants
import com.wordnest.util.DateTimeUtil
import com.wordnest.util.WordStatus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import java.time.ZoneId

/**
 * Triển khai chỉ đọc của [StudyWordSource] nối trực tiếp vào Room (`WordDao`).
 * - Chỉ phát các từ chưa xóa mềm thuộc các Tổ chưa xóa mềm của tài khoản đang đăng nhập.
 * - Mang đầy đủ tiến độ SRS và thời điểm thực [StudyWord.lastReviewedInstant];
 *   không có đường ghi/side effect trong lớp đọc này (T011, T042).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RoomStudyWordSource(
    private val wordDao: WordDao,
    private val currentUserId: StateFlow<String> = MutableStateFlow(Constants.DEFAULT_USER_ID),
    @Suppress("UNUSED_PARAMETER")
    private val nowProvider: () -> String = DateTimeUtil::nowIso,
    private val zoneProvider: () -> ZoneId = ZoneId::systemDefault,
    private val activeSession: StateFlow<ReadySession?>? = null,
    @Suppress("UNUSED_PARAMETER")
    private val database: AppDatabase? = null,
) : StudyWordSource {

    constructor(
        wordDao: WordDao,
        currentUserId: StateFlow<String> = MutableStateFlow(Constants.DEFAULT_USER_ID),
        nowProvider: () -> String = DateTimeUtil::nowIso,
        zoneId: ZoneId,
        activeSession: StateFlow<ReadySession?>? = null,
        database: AppDatabase? = null,
    ) : this(
        wordDao = wordDao,
        currentUserId = currentUserId,
        nowProvider = nowProvider,
        zoneProvider = { zoneId },
        activeSession = activeSession,
        database = database,
    )

    override fun words(): Flow<List<StudyWord>> =
        (activeSession?.flatMapLatest { session ->
            if (session == null) flowOf(emptyList()) else wordDao.observeActiveWordsByUser(session.uid)
        } ?: currentUserId
            .flatMapLatest { userId -> wordDao.observeActiveWordsByUser(userId) }
        )
            .map { entities ->
                val zone = zoneProvider()
                entities.map { it.toStudyWord(zone) }
            }

    companion object {
        fun Word.toStudyWord(zone: ZoneId): StudyWord {
            val instant = SrsDuePolicy.parseLastReviewedInstant(lastReviewedAt, zone)
            val derivedDate = instant?.atZone(zone)?.toLocalDate()
                ?: DateTimeUtil.parseIsoToLocalDate(lastReviewedAt, zone)
            return StudyWord(
                id = wordId,
                term = term,
                meaning = meaning,
                phonetic = phonetic,
                status = WordStatus.fromStorage(status),
                lastReviewedAt = derivedDate,
                example = example,
                deckId = deckId,
                updatedAt = updatedAt,
                correctStreak = correctStreak.coerceAtLeast(0),
                wrongCount = wrongCount.coerceAtLeast(0),
                intervalDays = intervalDays.coerceAtLeast(0),
                nextReviewAt = SrsDuePolicy.parseStrictLocalDate(nextReviewAt),
                lastReviewedInstant = instant,
                easeFactor = SrsEngine.normalizeEaseFactor(easeFactor),
                createAt = createAt,
            )
        }
    }
}
