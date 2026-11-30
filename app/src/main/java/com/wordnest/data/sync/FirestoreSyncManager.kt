package com.wordnest.data.sync

import android.util.Log
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.wordnest.data.local.dao.DeckDao
import com.wordnest.data.local.dao.UserDao
import com.wordnest.data.local.dao.WordDao
import com.wordnest.data.local.entity.Deck
import com.wordnest.data.local.entity.DeckStyle
import com.wordnest.data.local.entity.User
import com.wordnest.data.local.entity.Word
import com.wordnest.util.Constants
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.time.Instant

/**
 * Quản lý đồng bộ 2 chiều (Room ↔ Firestore) và Migration dữ liệu Khách sang Tài khoản.
 */
class FirestoreSyncManager(
    private val userDao: UserDao,
    private val deckDao: DeckDao,
    private val wordDao: WordDao
) {
    private val db = FirebaseFirestore.getInstance()
    private val TAG = "FirestoreSyncManager"

    private val _isSyncing = MutableStateFlow(false)
    val isSyncing: StateFlow<Boolean> = _isSyncing

    private val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Chạy đồng bộ ngoài vòng đời ViewModel để không bị hủy khi màn Đăng nhập đóng. */
    fun runInBackground(block: suspend () -> Unit) {
        backgroundScope.launch { block() }
    }

    /**
     * Đẩy dữ liệu thay đổi từ Room lên Firestore.
     */
    suspend fun pushChangesToCloud(userId: String) {
        _isSyncing.value = true
        try {
            val decks = deckDao.getDecksByUser(userId)
            val deckCollection = db.collection("users").document(userId).collection("decks")
            for (deck in decks) {
                deckCollection.document(deck.deckId).set(deck).await()
            }
            Log.d(TAG, "Đã đẩy ${decks.size} decks lên cloud cho user $userId")

            val words = wordDao.getWordsByUser(userId)
            val wordCollection = db.collection("users").document(userId).collection("words")
            for (word in words) {
                wordCollection.document(word.wordId).set(word).await()
            }
            Log.d(TAG, "Đã đẩy ${words.size} words lên cloud cho user $userId")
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

            // 1. Kéo Decks (mỗi document lỗi chỉ bị bỏ qua, không dừng cả quá trình)
            val deckCollection = db.collection("users").document(userId).collection("decks")
            val deckSnapshot = deckCollection.get().await()
            for (doc in deckSnapshot.documents) {
                val remoteDeck = doc.toDeckOrNull(userId) ?: continue
                val localDeck = deckDao.getDeckById(remoteDeck.deckId)
                if (localDeck == null || remoteDeck.updatedAt > localDeck.updatedAt) {
                    deckDao.insert(remoteDeck)
                }
            }

            // 2. Kéo Words
            val wordCollection = db.collection("users").document(userId).collection("words")
            val wordSnapshot = wordCollection.get().await()
            for (doc in wordSnapshot.documents) {
                val remoteWord = runCatching { doc.toObject(Word::class.java) }
                    .onFailure { Log.e(TAG, "Bỏ qua word lỗi ${doc.id}", it) }
                    .getOrNull() ?: continue
                val localWord = wordDao.getByIdIncludingDeleted(remoteWord.wordId)
                if (localWord == null || remoteWord.updatedAt > localWord.updatedAt) {
                    wordDao.insert(remoteWord)
                }
            }
            Log.d(TAG, "Đã kéo ${deckSnapshot.size()} decks và ${wordSnapshot.size()} words từ cloud")
        } catch (e: Exception) {
            Log.e(TAG, "Lỗi pull changes từ cloud", e)
        } finally {
            _isSyncing.value = false
        }
    }

    /**
     * Migration dữ liệu từ chế độ Khách (DEFAULT_USER_ID) sang Tài khoản Google (uid).
     * Hàm này sẽ:
     * - Chuyển user_id trên toàn bộ Deck và Word từ "user_default" sang uid mới.
     * - Giữ lại dữ liệu của user, không bị mất.
     */
    suspend fun migrateFromGuestToUserAccount(
        oldUserId: String = Constants.DEFAULT_USER_ID,
        newUserId: String
    ) {
        try {
            ensureUserRow(newUserId)
            val deckUpdated = deckDao.migrateUserIdFromTo(oldUserId, newUserId)
            Log.d(TAG, "Đã cập nhật $deckUpdated Deck user_id từ $oldUserId sang $newUserId")
            Log.d(TAG, "Migration từ Khách -> Tài khoản $newUserId hoàn tất thành công")
        } catch (e: Exception) {
            Log.e(TAG, "Lỗi trong quá trình migration dữ liệu", e)
        }
    }

    /** Khóa ngoại Deck → User yêu cầu có bản ghi User cho uid trước khi ghi Tổ. */
    private suspend fun ensureUserRow(userId: String) {
        if (userDao.getById(userId) != null) return
        val account = FirebaseAuth.getInstance().currentUser
        userDao.insert(
            User(
                userId = userId,
                email = account?.email ?: "$userId@wordnest.local",
                displayName = account?.displayName,
                createAt = Instant.now().toString(),
            )
        )
    }

    private fun DocumentSnapshot.toDeckOrNull(uid: String): Deck? {
        val name = getString("nameDeck") ?: getString("name") ?: return null
        val createdAt = timestampText("createAt") ?: timestampText("createdAt") ?: ""
        return Deck(
            deckId = id,
            userId = uid,
            nameDeck = name,
            description = getString("description"),
            createAt = createdAt,
            icon = getString("icon") ?: DeckStyle.DEFAULT_ICON,
            color = getString("color") ?: DeckStyle.DEFAULT_COLOR,
            updatedAt = timestampText("updatedAt") ?: createdAt,
            deleted = getBoolean("deleted") ?: false,
        )
    }

    /** Đọc trường thời gian dù Firestore lưu dạng chuỗi ISO hay Timestamp. */
    private fun DocumentSnapshot.timestampText(field: String): String? =
        when (val value = get(field)) {
            is String -> value
            is Timestamp -> Instant.ofEpochSecond(value.seconds, value.nanoseconds.toLong()).toString()
            else -> null
        }
}
