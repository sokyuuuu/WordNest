package com.wordnest.data.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.room.withTransaction
import com.wordnest.data.local.AppDatabase
import android.util.Log
import com.google.firebase.auth.FirebaseAuth
import com.wordnest.data.auth.ReadySession
import com.wordnest.data.local.entity.User
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant

/** Thời gian chờ sau thay đổi cuối cùng trước khi đẩy lên Cloud. */
private const val PUSH_DEBOUNCE_MS = 2_000L

/** Gom các tín hiệu thay đổi từ Cloud/mạng lại trước khi kéo, tránh kéo trùng. */
private const val PULL_DEBOUNCE_MS = 300L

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
 * Quản lý đồng bộ 2 chiều (Room ↔ Firestore) theo phiên đã được cấp quyền ([ReadySession]).
 * Chuyển dữ liệu khách cũ sang tài khoản thuộc [com.wordnest.data.repository.GuestDataImportRepository].
 */
@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class FirestoreSyncManager(
    private val appContext: Context,
    private val database: AppDatabase,
    private val remote: SyncRemoteDataSource = FirestoreRemoteDataSource(),
    private val pushDebounceMs: Long = PUSH_DEBOUNCE_MS,
    private val pullDebounceMs: Long = PULL_DEBOUNCE_MS,
    private val activeSession: StateFlow<ReadySession?>? = null,
    private val authenticatedUid: () -> String? = {
        FirebaseAuth.getInstance().currentUser?.takeUnless { it.isAnonymous }?.uid
    },
) {
    private val userDao = database.userDao()
    private val deckDao = database.deckDao()
    private val wordDao = database.wordDao()
    private val studyHistoryDao = database.studyHistoryDao()
    private val settingDao = database.settingDao()

    private val TAG = "FirestoreSyncManager"

    /** `entryId` đã có trên Cloud trong phiên chạy này, tránh ghi lại toàn bộ lịch sử mỗi lần. */
    private val pushedHistoryEntryIds = mutableMapOf<String, MutableSet<String>>()

    /**
     * Phiên bản `updatedAt` đã biết trên Cloud theo từng bản ghi. Dùng để không đẩy ngược
     * dữ liệu vừa kéo về (nếu không, listener thời gian thực sẽ tạo vòng lặp ghi liên tục).
     */
    private val cloudDeckVersions = mutableMapOf<String, MutableMap<String, String>>()
    private val cloudWordVersions = mutableMapOf<String, MutableMap<String, String>>()
    private val cloudSettingVersions = mutableMapOf<String, String>()

    /** Đảm bảo kéo/đẩy không chạy chồng nhau khi listener và người dùng cùng thay đổi dữ liệu. */
    private val syncMutex = Mutex()

    private val _isSyncing = MutableStateFlow(false)
    val isSyncing: StateFlow<Boolean> = _isSyncing

    private val _isOffline = MutableStateFlow(false)
    val isOffline: StateFlow<Boolean> = _isOffline

    /** Lần đồng bộ gần nhất bị lỗi khi kết nối máy chủ. */
    private val _syncError = MutableStateFlow(false)
    val syncError: StateFlow<Boolean> = _syncError

    /** Thời điểm đồng bộ thành công gần nhất, dùng hiển thị trong Cài đặt. */
    private val _lastSyncedAt = MutableStateFlow<Instant?>(null)
    val lastSyncedAt: StateFlow<Instant?> = _lastSyncedAt

    private val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Chạy đồng bộ ngoài vòng đời ViewModel để không bị hủy khi màn Đăng nhập đóng. */
    fun runInBackground(block: suspend () -> Unit) {
        val lease = activeSession?.value
        if (activeSession != null && lease == null) return
        backgroundScope.launch {
            coroutineScope {
                val work = launch { block() }
                if (activeSession != null) launch {
                    activeSession.first { it != lease }
                    work.cancel()
                }
                work.join()
                currentCoroutineContext().cancelChildren()
            }
        }
    }

    suspend fun runAutoSync(sessions: StateFlow<ReadySession?>) {
        runAutoSync(sessions, connectionChanges())
    }

    internal suspend fun runAutoSync(sessions: StateFlow<ReadySession?>, connectivity: Flow<Boolean>) {
        // Collect null too: closing admission must cancel the previous user's listeners immediately.
        sessions.collectLatest sessionChanged@ { session ->
            _lastSyncedAt.value = null
            _syncError.value = false
            _isOffline.value = false
            if (session == null) return@sessionChanged
            val uid = session.uid
            try {
                requireCurrent(uid, session)

                connectivity.distinctUntilChanged().collectLatest connectionChanged@ { online ->
                    _isOffline.value = !online
                    if (!online) return@connectionChanged

                    val localChanges = combine(
                        deckDao.observeAllDecksByUser(uid).distinctUntilChanged(),
                        wordDao.observeAllWordsByUser(uid).distinctUntilChanged(),
                        studyHistoryDao.observeAllHistoryByUser(uid).distinctUntilChanged(),
                        settingDao.observeByUserId(uid).distinctUntilChanged(),
                    ) { _, _, _, _ -> Unit }.debounce(pushDebounceMs)

                    merge(flowOf(Unit), remote.observeRemoteChanges(uid).debounce(pullDebounceMs), localChanges)
                        .collect { syncWithCloud(session) }
                }
            } catch (_: SessionInvalidated) {
                // An SDK snapshot may change before admission emits null. Keep the outer collector alive for B.
                currentCoroutineContext().ensureActive()
            }
        }
    }

    private fun connectionChanges(): Flow<Boolean> = callbackFlow {
        val manager = appContext.getSystemService(ConnectivityManager::class.java)
        fun reportConnection() {
            val capabilities = manager.activeNetwork?.let(manager::getNetworkCapabilities)
            trySend(capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true)
        }

        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                trySend(capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
            }

            override fun onLost(network: Network) {
                reportConnection()
            }
        }
        manager.registerDefaultNetworkCallback(callback)
        reportConnection()
        awaitClose { manager.unregisterNetworkCallback(callback) }
    }

    suspend fun syncWithCloud(session: ReadySession): Boolean = syncWithCloud(session.uid, session)

    suspend fun syncWithCloud(userId: String): Boolean = syncWithCloud(userId, activeSession?.value)

    private suspend fun syncWithCloud(userId: String, lease: ReadySession?): Boolean = runSync(userId, lease) {
        pullFromCloud(userId, lease)
        try {
            pushToCloud(userId, lease)
        } catch (_: RemoteVersionChangedException) {
            // Another device wrote after our pull. Merge its version before retrying.
            pullFromCloud(userId, lease)
            pushToCloud(userId, lease)
        }
    }

    internal suspend fun pushChangesToCloud(userId: String): Boolean {
        val lease = activeSession?.value
        return runSync(userId, lease) { pushToCloud(userId, lease) }
    }

    internal suspend fun pullChangesFromCloud(userId: String): Boolean {
        val lease = activeSession?.value
        return runSync(userId, lease) { pullFromCloud(userId, lease) }
    }

    private suspend fun runSync(userId: String, lease: ReadySession?, sync: suspend () -> Unit): Boolean = syncMutex.withLock {
        if (_isOffline.value) return@withLock false
        if (activeSession != null && (lease == null || lease.uid != userId || activeSession.value != lease)) return@withLock false
        _isSyncing.value = true
        try {
            requireCurrent(userId, lease)
            sync()
            requireCurrent(userId, lease)
            _syncError.value = false
            _lastSyncedAt.value = Instant.now()
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Lỗi đồng bộ", e)
            _syncError.value = true
            false
        } finally {
            _isSyncing.value = false
        }
    }

    private suspend fun pushToCloud(userId: String, lease: ReadySession?) {
        requireCurrent(userId, lease)
        val deckVersions = versionsFor(cloudDeckVersions, userId)
        val changedDecks = deckDao.getAllDecksByUser(userId)
            .filter { canUpload(it.updatedAt, deckVersions[it.deckId]) }
        if (changedDecks.isNotEmpty()) {
            requireCurrent(userId, lease)
            remote.uploadDecks(userId, changedDecks)
            requireCurrent(userId, lease)
            changedDecks.forEach { deckVersions[it.deckId] = it.updatedAt }
        }

        val wordVersions = versionsFor(cloudWordVersions, userId)
        val changedWords = wordDao.getAllWordsByUser(userId)
            .filter { canUpload(it.updatedAt, wordVersions[it.wordId]) }
        if (changedWords.isNotEmpty()) {
            requireCurrent(userId, lease)
            remote.uploadWords(userId, changedWords)
            requireCurrent(userId, lease)
            changedWords.forEach { wordVersions[it.wordId] = it.updatedAt }
        }

        val pushedEntryIds = pushedHistoryEntryIds.getOrPut(userId) { mutableSetOf() }
        val pendingHistory = studyHistoryDao.getAllHistoryByUser(userId)
            .filter { it.entryId !in pushedEntryIds }
        if (pendingHistory.isNotEmpty()) {
            requireCurrent(userId, lease)
            remote.uploadStudyHistory(userId, pendingHistory)
            requireCurrent(userId, lease)
            pushedEntryIds += pendingHistory.map { it.entryId }
        }

        val setting = settingDao.getByUserId(userId)
        if (setting != null && canUpload(setting.updatedAt, cloudSettingVersions[userId])) {
            requireCurrent(userId, lease)
            remote.uploadSetting(userId, setting)
            requireCurrent(userId, lease)
            cloudSettingVersions[userId] = setting.updatedAt
        }
    }

    private fun canUpload(localVersion: String, cloudVersion: String?): Boolean =
        cloudVersion == null || isRemoteNewer(localVersion, cloudVersion)

    private suspend fun pullFromCloud(userId: String, lease: ReadySession?) {
        requireCurrent(userId, lease)
        val remoteDecks = remote.fetchDecks(userId)
        requireCurrent(userId, lease)
        val remoteWords = remote.fetchWords(userId)
        requireCurrent(userId, lease)
        val remoteHistory = remote.fetchStudyHistory(userId)
        requireCurrent(userId, lease)
        val remoteSetting = remote.fetchSetting(userId)
        requireCurrent(userId, lease)

        database.withTransaction {
            requireCurrent(userId, lease)
            ensureUserRow(userId)
            for (deck in remoteDecks) {
                requireCurrent(userId, lease)
                if (deck.userId != userId) continue
                val local = deckDao.getByIdIncludingDeleted(deck.deckId)
                if (local == null) {
                    deckDao.insert(deck)
                } else if (local.userId == userId && isRemoteNewer(deck.updatedAt, local.updatedAt)) {
                    deckDao.update(deck)
                }
            }

            val ownedDeckIds = deckDao.getAllDecksByUser(userId).mapTo(mutableSetOf()) { it.deckId }
            for (word in remoteWords) {
                requireCurrent(userId, lease)
                if (word.deckId !in ownedDeckIds) continue
                val local = wordDao.getByIdIncludingDeleted(word.wordId)
                if (local == null) {
                    wordDao.insert(word)
                } else if (local.deckId in ownedDeckIds && isRemoteNewer(word.updatedAt, local.updatedAt)) {
                    wordDao.update(word)
                }
            }

            if (remoteHistory.isNotEmpty()) {
                requireCurrent(userId, lease)
                val localWordIds = wordDao.getAllWordsByUser(userId).mapTo(mutableSetOf()) { it.wordId }
                val localHistoryIds = studyHistoryDao.getAllHistoryByUser(userId)
                    .mapTo(mutableSetOf()) { it.entryId }
                val importable = remoteHistory.filter {
                    it.wordId in localWordIds && it.entryId !in localHistoryIds
                }
                if (importable.isNotEmpty()) studyHistoryDao.insertAll(importable)
            }

            if (remoteSetting != null) {
                requireCurrent(userId, lease)
                val local = settingDao.getByUserId(userId)
                if (local == null || isRemoteNewer(remoteSetting.updatedAt, local.updatedAt)) {
                    settingDao.upsert(remoteSetting.copy(userId = userId))
                }
            }
            requireCurrent(userId, lease)
        }

        // Only mark cloud versions after the Room transaction commits.
        requireCurrent(userId, lease)
        cloudDeckVersions[userId] = remoteDecks.associate { it.deckId to it.updatedAt }.toMutableMap()
        cloudWordVersions[userId] = remoteWords.associate { it.wordId to it.updatedAt }.toMutableMap()
        pushedHistoryEntryIds[userId] = remoteHistory.mapTo(mutableSetOf()) { it.entryId }
        if (remoteSetting == null) cloudSettingVersions.remove(userId)
        else cloudSettingVersions[userId] = remoteSetting.updatedAt
    }

    private suspend fun requireCurrent(userId: String, lease: ReadySession?) {
        currentCoroutineContext().ensureActive()
        if (activeSession == null) return // Explicitly ungated seam for existing database/emulator tests.
        if (lease == null || lease.uid != userId || activeSession.value != lease) {
            throw SessionInvalidated()
        }
        if (authenticatedUid() != userId) {
            throw SessionInvalidated()
        }
    }

    private class SessionInvalidated : CancellationException("Session invalidated")

    /** Bảng phiên bản Cloud của từng người dùng (tạo mới khi cần). */
    private fun versionsFor(
        store: MutableMap<String, MutableMap<String, String>>,
        userId: String,
    ): MutableMap<String, String> = store.getOrPut(userId) { mutableMapOf() }

    internal suspend fun ensureAccount(userId: String) = database.withTransaction {
        ensureUserRow(userId)
    }

    /** Khóa ngoại Deck → User yêu cầu có bản ghi User cho uid trước khi ghi Tổ. */
    private suspend fun ensureUserRow(userId: String) {
        if (userDao.getById(userId) != null) return
        // FirebaseAuth có thể chưa sẵn sàng (test/Robolectric): vẫn tạo User với email dự phòng.
        val account = runCatching { FirebaseAuth.getInstance().currentUser }.getOrNull()
            ?.takeIf { it.uid == userId }
        val email = account?.email?.takeIf { userDao.getByEmail(it) == null }
        userDao.insertIfAbsent(
            User(
                userId = userId,
                email = email ?: "$userId@wordnest.local",
                displayName = account?.displayName,
                createAt = Instant.now().toString(),
            )
        )
    }

}
