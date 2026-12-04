package com.wordnest.data

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.wordnest.data.auth.ReadySession
import com.wordnest.data.local.dao.StudyHistoryDao
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * Giao diện ghi & đối soát ngày học theo UID (FR-007, D3).
 * Tách interface giúp [com.wordnest.viewmodel.StudyViewModel] và kiểm thử dễ mô phỏng lỗi DataStore.
 */
interface StudyDayRecorder {
    val studyDays: Flow<Set<LocalDate>>

    /**
     * Các ngày đã hoàn thành phiên "Bắt đầu học" ôn tập tổng hợp (không phụ thuộc tỷ lệ đúng/sai).
     * Chuỗi ngày ấp trên Trang chủ chỉ tăng từ nguồn này.
     */
    val completedGlobalReviewDays: Flow<Set<LocalDate>>
        get() = studyDays

    suspend fun recordStudyDay(date: LocalDate)

    /**
     * Ghi ngày học địa phương [date] cho đúng [userId] sau khi Room đã commit câu trả lời.
     * Trả `false` nếu DataStore lỗi hoặc phiên đã đổi (không ném lỗi làm hỏng phiên học;
     * Room history là nguồn phục hồi qua [reconcileStudyDays]).
     */
    suspend fun recordStudyDayForUser(
        userId: String,
        date: LocalDate,
        sessionGeneration: Long? = null,
    ): Boolean

    /**
     * Ghi nhận ngày hoàn thành phiên "Bắt đầu học" ôn tập tổng hợp để tăng chuỗi ngày ấp.
     */
    suspend fun recordCompletedGlobalReviewDay(
        userId: String,
        date: LocalDate,
        sessionGeneration: Long? = null,
    ): Boolean = recordStudyDayForUser(userId, date, sessionGeneration)

    /**
     * Đối soát ngày học từ toàn bộ Room `study_history` của [userId] (gồm cả Tổ/từ xóa mềm)
     * bằng phép hợp UNION vào DataStore; không bao giờ ghi đè làm mất ngày đã ghi sẵn.
     */
    suspend fun reconcileStudyDays(userId: String): Boolean
}

@OptIn(ExperimentalCoroutinesApi::class)
class StudyHistoryRepository private constructor(
    private val dataStore: DataStore<Preferences>,
    private val currentUserId: StateFlow<String>?,
    private val historyDao: StudyHistoryDao?,
    private val activeSession: StateFlow<ReadySession?>?,
    private val zoneProvider: () -> ZoneId,
) : StudyDayRecorder {

    constructor(
        context: Context,
        currentUserId: StateFlow<String>? = null,
        historyDao: StudyHistoryDao? = null,
        activeSession: StateFlow<ReadySession?>? = null,
        zoneProvider: () -> ZoneId = ZoneId::systemDefault,
    ) : this(
        dataStore = context.wordNestDataStore,
        currentUserId = currentUserId,
        historyDao = historyDao,
        activeSession = activeSession,
        zoneProvider = zoneProvider,
    )

    private val legacyStudyDaysKey = stringSetPreferencesKey("study_days")
    private val pendingReconciliationUids: MutableSet<String> =
        Collections.newSetFromMap(ConcurrentHashMap())

    fun hasPendingReconciliation(userId: String): Boolean = userId in pendingReconciliationUids

    private fun storedDays(userId: String?): Flow<Set<LocalDate>> =
        dataStore.data
            .catch { err ->
                runCatching { Log.w(TAG, "Không đọc được DataStore ngày học, dùng fallback Room", err) }
                emit(emptyPreferences())
            }
            .map { prefs ->
                prefs[if (userId == null) legacyStudyDaysKey else daysKey(userId)].orEmpty()
                    .mapNotNull { runCatching { LocalDate.parse(it) }.getOrNull() }
                    .toSet()
            }

    private fun daysForUser(userId: String): Flow<Set<LocalDate>> {
        val historyDays = historyDao?.observeAllHistoryByUser(userId)?.map { entries ->
            val zone = zoneProvider()
            entries.mapNotNull { entry ->
                runCatching { Instant.parse(entry.createdAt).atZone(zone).toLocalDate() }.getOrNull()
            }.toSet()
        } ?: flowOf(emptySet())
        // UNION ngày đã lưu trong DataStore với toàn bộ history Room (gồm Word/Deck xóa mềm).
        return combine(storedDays(userId), historyDays) { stored, history -> stored + history }
    }

    // Không bao giờ sao chép khóa legacy `study_days` chung thiết bị sang bất kỳ tài khoản nào.
    override val studyDays: Flow<Set<LocalDate>> = activeSession?.flatMapLatest {
        if (it == null) flowOf(emptySet()) else daysForUser(it.uid)
    } ?: currentUserId?.flatMapLatest(::daysForUser) ?: storedDays(null)

    private fun storedCompletedGlobalReviewDays(userId: String): Flow<Set<LocalDate>> =
        dataStore.data
            .catch { err ->
                runCatching { Log.w(TAG, "Không đọc được DataStore ngày hoàn thành ôn tập tổng hợp", err) }
                emit(emptyPreferences())
            }
            .map { prefs ->
                prefs[completedGlobalReviewDaysKey(userId)].orEmpty()
                    .mapNotNull { runCatching { LocalDate.parse(it) }.getOrNull() }
                    .toSet()
            }

    /** Chuỗi ngày ấp chỉ tính các ngày đã hoàn thành "Bắt đầu học" ôn tập tổng hợp (không phụ thuộc tỷ lệ đúng/sai). */
    override val completedGlobalReviewDays: Flow<Set<LocalDate>> = activeSession?.flatMapLatest {
        if (it == null) flowOf(emptySet()) else storedCompletedGlobalReviewDays(it.uid)
    } ?: currentUserId?.flatMapLatest { uid ->
        if (uid.isBlank()) flowOf(emptySet()) else storedCompletedGlobalReviewDays(uid)
    } ?: flowOf(emptySet())

    override suspend fun recordStudyDay(date: LocalDate) {
        val lease = activeSession?.value
        if (activeSession != null && lease == null) return
        val uid = lease?.uid ?: currentUserId?.value
        if (uid != null) {
            recordStudyDayForUser(uid, date, lease?.generation)
            return
        }
        runCatching {
            dataStore.edit { prefs ->
                prefs[legacyStudyDaysKey] = prefs[legacyStudyDaysKey].orEmpty() + date.toString()
            }
        }
    }

    override suspend fun recordStudyDayForUser(
        userId: String,
        date: LocalDate,
        sessionGeneration: Long?,
    ): Boolean {
        if (userId.isBlank()) return false
        if (!isUserLeaseValid(userId, sessionGeneration)) return false
        val key = daysKey(userId)
        return try {
            dataStore.edit { prefs ->
                if (!isUserLeaseValid(userId, sessionGeneration)) return@edit
                prefs[key] = prefs[key].orEmpty() + date.toString()
            }
            true
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            pendingReconciliationUids.add(userId)
            runCatching { Log.w(TAG, "Lỗi ghi DataStore ngày học cho $userId; sẽ đối soát từ Room", t) }
            false
        }
    }

    override suspend fun recordCompletedGlobalReviewDay(
        userId: String,
        date: LocalDate,
        sessionGeneration: Long?,
    ): Boolean {
        if (userId.isBlank()) return false
        if (!isUserLeaseValid(userId, sessionGeneration)) return false
        val completedKey = completedGlobalReviewDaysKey(userId)
        val studyKey = daysKey(userId)
        return try {
            dataStore.edit { prefs ->
                if (!isUserLeaseValid(userId, sessionGeneration)) return@edit
                prefs[completedKey] = prefs[completedKey].orEmpty() + date.toString()
                prefs[studyKey] = prefs[studyKey].orEmpty() + date.toString()
            }
            true
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            pendingReconciliationUids.add(userId)
            runCatching { Log.w(TAG, "Lỗi ghi DataStore ngày hoàn thành ôn tập cho $userId", t) }
            false
        }
    }

    /**
     * Đối soát ngày học từ Room `study_history` (gồm cả từ/Tổ xóa mềm) bằng phép hợp UNION.
     *
     * Giới hạn đã công bố (D3): nếu bản ghi từ bị hard-delete (CASCADE) làm mất history trước khi
     * DataStore kịp ghi ngày đó thì không còn nguồn để phục hồi; các ngày đã ghi vào DataStore
     * trước đó vẫn được giữ nguyên nhờ phép UNION.
     */
    override suspend fun reconcileStudyDays(userId: String): Boolean {
        if (userId.isBlank()) return false
        val dao = historyDao ?: return true
        val zone = zoneProvider()
        val historyDates = dao.getCreatedAtByUser(userId)
            .mapNotNull { raw ->
                runCatching { Instant.parse(raw).atZone(zone).toLocalDate().toString() }.getOrNull()
            }
            .toSet()

        if (historyDates.isEmpty()) {
            pendingReconciliationUids.remove(userId)
            return true
        }

        val key = daysKey(userId)
        return try {
            dataStore.edit { prefs ->
                // UNION: giữ nguyên mọi ngày cũ đã có trong DataStore và cộng thêm ngày từ history.
                prefs[key] = prefs[key].orEmpty() + historyDates
            }
            pendingReconciliationUids.remove(userId)
            true
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            pendingReconciliationUids.add(userId)
            runCatching { Log.w(TAG, "Lỗi đối soát DataStore ngày học cho $userId", t) }
            false
        }
    }

    private fun isUserLeaseValid(userId: String, sessionGeneration: Long?): Boolean {
        if (activeSession != null) {
            val current = activeSession.value ?: return false
            if (current.uid != userId) return false
            if (sessionGeneration != null && current.generation != sessionGeneration) return false
            return true
        }
        if (currentUserId != null) {
            return currentUserId.value == userId
        }
        return true
    }

    private fun daysKey(userId: String) = stringSetPreferencesKey("study_days_uid_$userId")

    private fun completedGlobalReviewDaysKey(userId: String) =
        stringSetPreferencesKey("completed_global_review_days_uid_$userId")

    companion object {
        private const val TAG = "StudyHistoryRepository"

        internal fun forDataStore(
            dataStore: DataStore<Preferences>,
            currentUserId: StateFlow<String>? = null,
            historyDao: StudyHistoryDao? = null,
            activeSession: StateFlow<ReadySession?>? = null,
            zoneProvider: () -> ZoneId = ZoneId::systemDefault,
        ): StudyHistoryRepository = StudyHistoryRepository(
            dataStore = dataStore,
            currentUserId = currentUserId,
            historyDao = historyDao,
            activeSession = activeSession,
            zoneProvider = zoneProvider,
        )
    }
}
