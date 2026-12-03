package com.wordnest.data.repository

import androidx.room.withTransaction
import com.wordnest.data.auth.ReadySession
import com.wordnest.data.local.AppDatabase
import com.wordnest.data.local.dao.HistoryActivity
import com.wordnest.data.local.dao.StudyHistoryDao
import com.wordnest.data.local.entity.StudyHistory
import com.wordnest.data.local.entity.Word
import com.wordnest.util.Constants
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import java.time.Instant
import java.util.UUID

enum class HistoryResult(val storage: String) {
    CORRECT("correct"),
    WRONG("wrong"),
}

enum class HistoryMode(val storage: String) {
    FLASHCARD("flashcard"),
    QUIZ("quiz"),
    TYPE_IN("type_in"),
}

/**
 * Repository tầng Room cho bảng `study_history` theo hợp đồng `contracts/study-history-contract.md`.
 * - Hỗ trợ truyền [entryId] xác định để retry không sinh khóa mới trùng lặp (T015).
 * - Màn Thống kê (Ngọc ST1) đọc [observeAccuracy], [observeRecentActivity], [observeWordsToReview].
 */
@OptIn(ExperimentalCoroutinesApi::class)
class StudyHistoryRoomRepository(
    private val dao: StudyHistoryDao,
    private val currentUserId: StateFlow<String> = MutableStateFlow(Constants.DEFAULT_USER_ID),
    private val activeSession: StateFlow<ReadySession?>? = null,
    private val database: AppDatabase? = null,
) {
    /** F23 – Độ chính xác %: correct / (correct + wrong). Trả 0.0 nếu chưa có dữ liệu. */
    fun observeAccuracy(): Flow<Double> = activeSession?.flatMapLatest {
        if (it == null) flowOf(0.0) else dao.observeAccuracy(it.uid)
    } ?: currentUserId.flatMapLatest { dao.observeAccuracy(it) }

    /** F23 – Hoạt động gần đây (mới nhất trước) kèm tên từ & Tổ. */
    fun observeRecentActivity(limit: Int = 5): Flow<List<HistoryActivity>> =
        activeSession?.flatMapLatest {
            if (it == null) flowOf(emptyList()) else dao.observeRecentActivity(limit, it.uid)
        } ?: currentUserId.flatMapLatest { dao.observeRecentActivity(limit, it) }

    /** F23 – Từ làm sai gần nhất (distinct theo từ, mới nhất trước). */
    fun observeWordsToReview(limit: Int = 20): Flow<List<Word>> =
        activeSession?.flatMapLatest {
            if (it == null) flowOf(emptyList()) else dao.observeWordsToReview(limit, it.uid)
        } ?: currentUserId.flatMapLatest { dao.observeWordsToReview(limit, it) }

    suspend fun record(
        wordId: String,
        result: HistoryResult,
        mode: HistoryMode,
        at: Instant = Instant.now(),
        entryId: String? = null,
    ) {
        val lease = activeSession?.value
        if (activeSession != null && lease == null) return
        val uid = lease?.uid ?: currentUserId.value
        val resolvedEntryId = entryId?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString()
        val persist: suspend () -> Unit = persist@ {
            fun requireLease() {
                if (activeSession != null && activeSession.value != lease) throw SessionChanged()
                if (currentUserId.value != uid) throw SessionChanged()
            }
            requireLease()
            if (entryId != null) {
                val existing = dao.getByEntryId(resolvedEntryId)
                if (existing != null) {
                    if (existing.wordId == wordId && existing.result == result.storage && existing.mode == mode.storage) {
                        return@persist
                    }
                    throw IllegalStateException("Xung đột entryId=$resolvedEntryId với nội dung lịch sử khác.")
                }
            }
            dao.recordForUser(
                entryId = resolvedEntryId,
                wordId = wordId,
                result = result.storage,
                mode = mode.storage,
                createdAt = at.toString(),
                userId = uid,
            )
            requireLease()
        }
        try {
            if (database == null) persist() else database.withTransaction { persist() }
        } catch (_: SessionChanged) {
            // A pending answer must not commit after its session has been invalidated.
        }
    }

    suspend fun getByEntryId(entryId: String): StudyHistory? = dao.getByEntryId(entryId)

    private class SessionChanged : RuntimeException()
}
