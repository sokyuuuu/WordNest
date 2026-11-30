package com.wordnest.data.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.util.Log
import com.google.firebase.auth.FirebaseAuth
import com.wordnest.data.local.dao.DeckDao
import com.wordnest.data.local.dao.SettingDao
import com.wordnest.data.local.dao.StudyHistoryDao
import com.wordnest.data.local.dao.UserDao
import com.wordnest.data.local.dao.WordDao
import com.wordnest.data.local.entity.User
import com.wordnest.util.Constants
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import java.time.Instant

/** Thời gian chờ sau thay đổi cuối cùng trước khi đẩy lên Cloud. */
private const val PUSH_DEBOUNCE_MS = 2_000L

/**
 * `true` nếu bản ghi từ Cloud mới hơn bản ghi local (Last-Write-Wins).
 * So sánh theo thời điểm để không phụ thuộc định dạng chuỗi; nếu không parse được thì so chuỗi.
 */
internal fun isRemoteNewer(remoteUpdatedAt: String, localUpdatedAt: String): Boolean {
    val remote = runCatching { Instant.parse(remoteUpdatedAt) }.getOrNull()
    val local = runCatching { Instant.parse(localUpdatedAt) }.getOrNull()
    return if (remote != null && local != null) remote.isAfter(local) else remoteUpdatedAt > localUpdatedAt
}

/**
 * Quản lý đồng bộ 2 chiều (Room ↔ Firestore) và Migration dữ liệu Khách sang Tài khoản.
 */
@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class FirestoreSyncManager(
    private val appContext: Context,
    private val userDao: UserDao,
    private val deckDao: DeckDao,
    private val wordDao: WordDao,
    private val studyHistoryDao: StudyHistoryDao,
    private val settingDao: SettingDao,
    private val remote: SyncRemoteDataSource = FirestoreRemoteDataSource(),
) {
    private val TAG = "FirestoreSyncManager"

    /** `entryId` đã đẩy thành công trong phiên chạy này, tránh ghi lại toàn bộ lịch sử mỗi lần. */
    private val pushedHistoryEntryIds = mutableMapOf<String, MutableSet<String>>()

    private val _isSyncing = MutableStateFlow(false)
    val isSyncing: StateFlow<Boolean> = _isSyncing

    private val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Chạy đồng bộ ngoài vòng đời ViewModel để không bị hủy khi màn Đăng nhập đóng. */
    fun runInBackground(block: suspend () -> Unit) {
        backgroundScope.launch { block() }
    }

    /**
     * Vòng đồng bộ tự động: khi có tài khoản, kéo dữ liệu về một lần, rồi đẩy lên Cloud
     * sau mỗi thay đổi trong Room (gom lại theo [PUSH_DEBOUNCE_MS]).
     * Khi đổi/đăng xuất tài khoản, vòng cũ bị hủy.
     */
    suspend fun runAutoSync(currentUserId: StateFlow<String>) {
        currentUserId
            .collectLatest { uid ->
                if (uid == Constants.DEFAULT_USER_ID) return@collectLatest
                coroutineScope {
                    launch {
                        networkAvailable().collect { pullChangesFromCloud(uid) }
                    }
                    combine(
                        deckDao.observeAllDecksByUser(uid),
                        wordDao.observeAllWordsByUser(uid),
                        studyHistoryDao.observeAllHistoryByUser(uid),
                        settingDao.observeByUserId(uid),
                    ) { _, _, _, _ -> Unit }
                        .debounce(PUSH_DEBOUNCE_MS)
                        .collect { pushChangesToCloud(uid) }
                }
            }
    }

    /** Phát tín hiệu mỗi khi có mạng (kể cả ngay lúc đăng ký nếu đang online). */
    private fun networkAvailable(): Flow<Unit> = callbackFlow {
        val manager = appContext.getSystemService(ConnectivityManager::class.java)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                trySend(Unit)
            }
        }
        manager.registerDefaultNetworkCallback(callback)
        awaitClose { manager.unregisterNetworkCallback(callback) }
    }

    /**
     * Đẩy dữ liệu từ Room lên Firestore, kể cả bản ghi đã xoá mềm (cờ `deleted`).
     */
    suspend fun pushChangesToCloud(userId: String) {
        _isSyncing.value = true
        try {
            val decks = deckDao.getAllDecksByUser(userId)
            remote.uploadDecks(userId, decks)
            Log.d(TAG, "Đã đẩy ${decks.size} decks lên cloud cho user $userId")

            val words = wordDao.getAllWordsByUser(userId)
            remote.uploadWords(userId, words)
            Log.d(TAG, "Đã đẩy ${words.size} words lên cloud cho user $userId")

            // Lịch sử học chỉ thêm mới, nên chỉ đẩy các bản ghi chưa đẩy trong phiên này.
            val history = studyHistoryDao.getAllHistoryByUser(userId)
            val pushedEntryIds = pushedHistoryEntryIds.getOrPut(userId) { mutableSetOf() }
            val pendingHistory = history.filter { it.entryId !in pushedEntryIds }
            if (pendingHistory.isNotEmpty()) {
                remote.uploadStudyHistory(userId, pendingHistory)
                pushedEntryIds += pendingHistory.map { it.entryId }
                Log.d(TAG, "Đã đẩy ${pendingHistory.size} history lên cloud cho user $userId")
            }

            settingDao.getByUserId(userId)?.let { setting ->
                remote.uploadSetting(userId, setting)
                Log.d(TAG, "Đã đẩy setting lên cloud cho user $userId")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Lỗi push changes lên cloud", e)
        } finally {
            _isSyncing.value = false
        }
    }

    /**
     * Kéo dữ liệu từ Cloud về Room.
     */
    suspend fun pullChangesFromCloud(userId: String) {
        _isSyncing.value = true
        try {
            ensureUserRow(userId)

            // 1. Kéo Decks (bản ghi lỗi đã bị nguồn Cloud bỏ qua, không dừng cả quá trình)
            val remoteDecks = remote.fetchDecks(userId)
            for (remoteDeck in remoteDecks) {
                val localDeck = deckDao.getByIdIncludingDeleted(remoteDeck.deckId)
                if (localDeck == null || isRemoteNewer(remoteDeck.updatedAt, localDeck.updatedAt)) {
                    deckDao.insert(remoteDeck)
                }
            }

            // 2. Kéo Words
            val remoteWords = remote.fetchWords(userId)
            for (remoteWord in remoteWords) {
                val localWord = wordDao.getByIdIncludingDeleted(remoteWord.wordId)
                if (localWord == null || isRemoteNewer(remoteWord.updatedAt, localWord.updatedAt)) {
                    wordDao.insert(remoteWord)
                }
            }
            // 3. Kéo lịch sử học; bỏ qua bản ghi trỏ tới từ không có trên máy (tránh vi phạm khoá ngoại).
            val remoteHistory = remote.fetchStudyHistory(userId)
            var importedHistory = 0
            if (remoteHistory.isNotEmpty()) {
                val localWordIds = wordDao.getAllWordsByUser(userId).mapTo(mutableSetOf()) { it.wordId }
                val importable = remoteHistory.filter { it.wordId in localWordIds }
                if (importable.isNotEmpty()) {
                    studyHistoryDao.insertAll(importable)
                    importedHistory = importable.size
                }
            }
            Log.d(TAG, "Đã kéo ${remoteDecks.size} decks, ${remoteWords.size} words và $importedHistory history từ cloud")

            // 4. Kéo cài đặt (Last-Write-Wins theo updated_at)
            val remoteSetting = remote.fetchSetting(userId)
            if (remoteSetting != null) {
                val localSetting = settingDao.getByUserId(userId)
                if (localSetting == null || isRemoteNewer(remoteSetting.updatedAt, localSetting.updatedAt)) {
                    settingDao.upsert(remoteSetting.copy(userId = userId))
                    Log.d(TAG, "Đã kéo setting từ cloud cho user $userId")
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Lỗi pull changes từ cloud", e)
        } finally {
            _isSyncing.value = false
        }
    }

    /**
     * Migration dữ liệu từ chế độ Khách (DEFAULT_USER_ID) sang Tài khoản Google (uid).
     * Chuyển user_id trên Deck; Word chỉ tham chiếu deck_id nên không cần đổi.
     */
    suspend fun migrateFromGuestToUserAccount(
        oldUserId: String = Constants.DEFAULT_USER_ID,
        newUserId: String
    ) {
        try {
            ensureUserRow(newUserId)
            val deckUpdated = deckDao.migrateUserIdFromTo(oldUserId, newUserId)
            Log.d(TAG, "Đã cập nhật $deckUpdated Deck user_id từ $oldUserId sang $newUserId")
            migrateSetting(oldUserId, newUserId)
            Log.d(TAG, "Migration từ Khách -> Tài khoản $newUserId hoàn tất thành công")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Lỗi trong quá trình migration dữ liệu", e)
        }
    }

    /**
     * Gộp cài đặt Khách sang Tài khoản. Nếu tài khoản đã có cài đặt thì giữ bản mới hơn
     * (Last-Write-Wins); dòng cài đặt Khách luôn được dọn để không lẫn sang lần sau.
     */
    private suspend fun migrateSetting(oldUserId: String, newUserId: String) {
        val guest = settingDao.getByUserId(oldUserId) ?: return
        val account = settingDao.getByUserId(newUserId)
        if (account == null) {
            settingDao.upsert(guest.copy(userId = newUserId))
        } else if (isRemoteNewer(guest.updatedAt, account.updatedAt)) {
            settingDao.upsert(
                account.copy(
                    reminderEnable = guest.reminderEnable,
                    reminderTime = guest.reminderTime,
                    darkMode = guest.darkMode,
                    ttsEnable = guest.ttsEnable,
                    autoSuggestEnabled = guest.autoSuggestEnabled,
                    updatedAt = guest.updatedAt,
                )
            )
        }
        settingDao.deleteByUserId(oldUserId)
    }

    /** Khóa ngoại Deck → User yêu cầu có bản ghi User cho uid trước khi ghi Tổ. */
    private suspend fun ensureUserRow(userId: String) {
        if (userDao.getById(userId) != null) return
        // FirebaseAuth có thể chưa sẵn sàng (test/Robolectric): vẫn tạo User với email dự phòng.
        val account = runCatching { FirebaseAuth.getInstance().currentUser }.getOrNull()
        userDao.insert(
            User(
                userId = userId,
                email = account?.email ?: "$userId@wordnest.local",
                displayName = account?.displayName,
                createAt = Instant.now().toString(),
            )
        )
    }

}
