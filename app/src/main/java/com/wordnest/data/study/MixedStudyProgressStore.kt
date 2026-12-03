package com.wordnest.data.study

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.wordnest.data.wordNestDataStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64

/** Một câu hỏi đã lập kế hoạch trong phiên ôn tập tổng hợp (`MIXED`) để khôi phục đúng vị trí khi thoát giữa chừng. */
data class SavedMixedItem(
    val wordId: String,
    val mode: StudySessionMode,
)

/** Ảnh chụp phiên ôn tập tổng hợp đang học dở của một tài khoản. */
data class SavedMixedSession(
    val userId: String,
    val sessionId: String,
    val items: List<SavedMixedItem>,
    val currentIndex: Int,
    val committedOutcomes: Map<String, AnswerOutcome>,
    val skippedWordIds: Set<String>,
    val isRetryWrongOnly: Boolean,
) {
    val answeredCount: Int get() = committedOutcomes.size
    val totalCount: Int get() = items.size
    val remainingCount: Int get() = (items.size - currentIndex).coerceAtLeast(0)
}

/**
 * Trạng thái ôn tập tổng hợp bền vững theo từng người dùng:
 * - [inProgress]: phiên đang làm dở khi người dùng thoát giữa chừng.
 * - [retryRequiredWordIds]: danh sách từ làm sai bắt buộc ôn lại (phiên trước đạt <= 70%, khóa mở phiên từ mới).
 * - [priorityWrongWordIds]: danh sách từ làm sai của phiên đạt > 70% để ưu tiên chèn lên đầu phiên kế tiếp.
 */
data class MixedReviewState(
    val inProgress: SavedMixedSession? = null,
    val retryRequiredWordIds: List<String> = emptyList(),
    val priorityWrongWordIds: List<String> = emptyList(),
)

/** Kho lưu tiến trình và trạng thái từ sai của luồng "Bắt đầu học" (ôn tập tổng hợp). */
interface MixedStudyProgressStore {
    fun observeState(userId: String): Flow<MixedReviewState>
    suspend fun loadState(userId: String): MixedReviewState
    suspend fun saveInProgress(session: SavedMixedSession)
    suspend fun clearInProgress(userId: String)
    suspend fun updateAfterCompletion(
        userId: String,
        retryRequiredWordIds: List<String>,
        priorityWrongWordIds: List<String>,
    )
    suspend fun clearRetryRequirement(userId: String)
}

class DataStoreMixedStudyProgressStore(
    private val dataStore: DataStore<Preferences>,
) : MixedStudyProgressStore {

    constructor(context: Context) : this(context.applicationContext.wordNestDataStore)

    override fun observeState(userId: String): Flow<MixedReviewState> {
        if (userId.isBlank()) return flowOf(MixedReviewState())
        val key = stateKey(userId)
        return dataStore.data
            .catch { err ->
                runCatching { Log.w(TAG, "Không đọc được tiến trình phiên trộn từ DataStore", err) }
                emit(emptyPreferences())
            }
            .map { prefs ->
                decodeState(prefs[key], expectedUserId = userId)
            }
    }

    override suspend fun loadState(userId: String): MixedReviewState {
        if (userId.isBlank()) return MixedReviewState()
        return try {
            val prefs = dataStore.data.first()
            decodeState(prefs[stateKey(userId)], expectedUserId = userId)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            runCatching { Log.w(TAG, "Không tải được tiến trình phiên trộn cho $userId", t) }
            MixedReviewState()
        }
    }

    override suspend fun saveInProgress(session: SavedMixedSession) {
        if (session.userId.isBlank()) return
        val key = stateKey(session.userId)
        runCatching {
            dataStore.edit { prefs ->
                val current = decodeState(prefs[key], expectedUserId = session.userId)
                prefs[key] = encodeState(current.copy(inProgress = session))
            }
        }.onFailure { err ->
            if (err is CancellationException) throw err
            runCatching { Log.w(TAG, "Không lưu được tiến trình phiên trộn cho ${session.userId}", err) }
        }
    }

    override suspend fun clearInProgress(userId: String) {
        if (userId.isBlank()) return
        val key = stateKey(userId)
        runCatching {
            dataStore.edit { prefs ->
                val current = decodeState(prefs[key], expectedUserId = userId)
                val updated = current.copy(inProgress = null)
                if (updated == MixedReviewState()) {
                    prefs.remove(key)
                } else {
                    prefs[key] = encodeState(updated)
                }
            }
        }.onFailure { err ->
            if (err is CancellationException) throw err
            runCatching { Log.w(TAG, "Không xóa được tiến trình dở cho $userId", err) }
        }
    }

    override suspend fun updateAfterCompletion(
        userId: String,
        retryRequiredWordIds: List<String>,
        priorityWrongWordIds: List<String>,
    ) {
        if (userId.isBlank()) return
        val key = stateKey(userId)
        val cleanRetry = retryRequiredWordIds.filter { it.isNotBlank() }.distinct()
        val cleanPriority = priorityWrongWordIds.filter { it.isNotBlank() }.distinct()
        runCatching {
            dataStore.edit { prefs ->
                val updated = MixedReviewState(
                    inProgress = null,
                    retryRequiredWordIds = cleanRetry,
                    priorityWrongWordIds = cleanPriority,
                )
                if (updated == MixedReviewState()) {
                    prefs.remove(key)
                } else {
                    prefs[key] = encodeState(updated)
                }
            }
        }.onFailure { err ->
            if (err is CancellationException) throw err
            runCatching { Log.w(TAG, "Không cập nhật được trạng thái sau phiên trộn cho $userId", err) }
        }
    }

    override suspend fun clearRetryRequirement(userId: String) {
        if (userId.isBlank()) return
        val key = stateKey(userId)
        runCatching {
            dataStore.edit { prefs ->
                val current = decodeState(prefs[key], expectedUserId = userId)
                val updated = current.copy(retryRequiredWordIds = emptyList())
                if (updated == MixedReviewState()) {
                    prefs.remove(key)
                } else {
                    prefs[key] = encodeState(updated)
                }
            }
        }.onFailure { err ->
            if (err is CancellationException) throw err
            runCatching { Log.w(TAG, "Không xóa được khóa ôn từ sai cho $userId", err) }
        }
    }

    private fun stateKey(userId: String): Preferences.Key<String> {
        val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(userId.toByteArray(Charsets.UTF_8))
        return stringPreferencesKey("mixed_review_state_$encoded")
    }

    companion object {
        private const val TAG = "MixedStudyProgressStore"
        private const val KEY_IN_PROGRESS = "inProgress"
        private const val KEY_RETRY_REQUIRED = "retryRequiredWordIds"
        private const val KEY_PRIORITY_WRONG = "priorityWrongWordIds"
        private const val KEY_USER_ID = "userId"
        private const val KEY_SESSION_ID = "sessionId"
        private const val KEY_ITEMS = "items"
        private const val KEY_WORD_ID = "wordId"
        private const val KEY_MODE = "mode"
        private const val KEY_CURRENT_INDEX = "currentIndex"
        private const val KEY_OUTCOMES = "committedOutcomes"
        private const val KEY_SKIPPED = "skippedWordIds"
        private const val KEY_IS_RETRY_WRONG = "isRetryWrongOnly"

        internal fun encodeState(state: MixedReviewState): String {
            val root = JSONObject()
            state.inProgress?.let { session ->
                val sessionObj = JSONObject()
                sessionObj.put(KEY_USER_ID, session.userId)
                sessionObj.put(KEY_SESSION_ID, session.sessionId)
                sessionObj.put(KEY_CURRENT_INDEX, session.currentIndex)
                sessionObj.put(KEY_IS_RETRY_WRONG, session.isRetryWrongOnly)

                val itemsArr = JSONArray()
                for (item in session.items) {
                    val itemObj = JSONObject()
                    itemObj.put(KEY_WORD_ID, item.wordId)
                    itemObj.put(KEY_MODE, item.mode.wireValue)
                    itemsArr.put(itemObj)
                }
                sessionObj.put(KEY_ITEMS, itemsArr)

                val outcomesObj = JSONObject()
                for ((wordId, outcome) in session.committedOutcomes) {
                    outcomesObj.put(wordId, outcome.name)
                }
                sessionObj.put(KEY_OUTCOMES, outcomesObj)

                val skippedArr = JSONArray()
                for (id in session.skippedWordIds) {
                    skippedArr.put(id)
                }
                sessionObj.put(KEY_SKIPPED, skippedArr)

                root.put(KEY_IN_PROGRESS, sessionObj)
            }

            root.put(KEY_RETRY_REQUIRED, JSONArray(state.retryRequiredWordIds))
            root.put(KEY_PRIORITY_WRONG, JSONArray(state.priorityWrongWordIds))
            return root.toString()
        }

        internal fun decodeState(raw: String?, expectedUserId: String): MixedReviewState {
            if (raw.isNullOrBlank()) return MixedReviewState()
            return runCatching {
                val root = JSONObject(raw)
                val retryIds = root.optJSONArray(KEY_RETRY_REQUIRED).toStringList().distinct()
                val priorityIds = root.optJSONArray(KEY_PRIORITY_WRONG).toStringList().distinct()

                val sessionObj = root.optJSONObject(KEY_IN_PROGRESS)
                val inProgress = sessionObj?.let { obj ->
                    val uid = obj.optString(KEY_USER_ID, "")
                    val sessionId = obj.optString(KEY_SESSION_ID, "")
                    if (uid != expectedUserId || sessionId.isBlank()) {
                        null
                    } else {
                        val itemsArr = obj.optJSONArray(KEY_ITEMS)
                        val items = buildList {
                            if (itemsArr != null) {
                                for (i in 0 until itemsArr.length()) {
                                    val entry = itemsArr.optJSONObject(i) ?: continue
                                    val wordId = entry.optString(KEY_WORD_ID, "")
                                    if (wordId.isBlank()) continue
                                    val parsedMode = StudySessionMode.fromWireOrNull(entry.optString(KEY_MODE, ""))
                                    // Phiên trộn chỉ dùng QUIZ hoặc TYPE_IN (không dùng FLASHCARD).
                                    val sanitizedMode = when (parsedMode) {
                                        StudySessionMode.QUIZ -> StudySessionMode.QUIZ
                                        else -> StudySessionMode.TYPE_IN
                                    }
                                    add(SavedMixedItem(wordId = wordId, mode = sanitizedMode))
                                }
                            }
                        }
                        if (items.isEmpty()) {
                            null
                        } else {
                            val outcomesObj = obj.optJSONObject(KEY_OUTCOMES)
                            val outcomes = LinkedHashMap<String, AnswerOutcome>()
                            if (outcomesObj != null) {
                                val keys = outcomesObj.keys()
                                while (keys.hasNext()) {
                                    val k = keys.next()
                                    val v = runCatching {
                                        AnswerOutcome.valueOf(outcomesObj.optString(k, ""))
                                    }.getOrNull()
                                    if (k.isNotBlank() && v != null) {
                                        outcomes[k] = v
                                    }
                                }
                            }
                            val skipped = obj.optJSONArray(KEY_SKIPPED).toStringList().toSet()
                            val idx = obj.optInt(KEY_CURRENT_INDEX, 0).coerceIn(0, items.size)
                            SavedMixedSession(
                                userId = uid,
                                sessionId = sessionId,
                                items = items,
                                currentIndex = idx,
                                committedOutcomes = outcomes,
                                skippedWordIds = skipped,
                                isRetryWrongOnly = obj.optBoolean(KEY_IS_RETRY_WRONG, false),
                            )
                        }
                    }
                }

                MixedReviewState(
                    inProgress = inProgress,
                    retryRequiredWordIds = retryIds,
                    priorityWrongWordIds = priorityIds,
                )
            }.getOrDefault(MixedReviewState())
        }

        private fun JSONArray?.toStringList(): List<String> {
            if (this == null) return emptyList()
            val out = ArrayList<String>(length())
            for (i in 0 until length()) {
                val value = optString(i, "")
                if (value.isNotBlank()) out.add(value)
            }
            return out
        }
    }
}
