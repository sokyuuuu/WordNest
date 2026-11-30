package com.wordnest.data.sync

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.wordnest.data.local.dao.DeckDao
import com.wordnest.data.local.dao.WordDao
import com.wordnest.data.local.entity.Deck
import com.wordnest.data.local.entity.Word
import com.wordnest.util.Constants
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.tasks.await
import android.util.Log

/**
 * Quản lý đồng bộ 2 chiều (Room ↔ Firestore) và Migration dữ liệu Khách sang Tài khoản.
 */
class FirestoreSyncManager(
    private val deckDao: DeckDao,
    private val wordDao: WordDao
) {
    private val db = FirebaseFirestore.getInstance()
    private val TAG = "FirestoreSyncManager"

    private val _isSyncing = MutableStateFlow(false)
    val isSyncing: StateFlow<Boolean> = _isSyncing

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
            // 1. Kéo Decks
            val deckCollection = db.collection("users").document(userId).collection("decks")
            val deckSnapshot = deckCollection.get().await()
            for (doc in deckSnapshot.documents) {
                val remoteDeck = doc.toObject(Deck::class.java)
                remoteDeck?.let {
                    val localDeck = deckDao.getDeckById(it.deckId)
                    if (localDeck == null || it.updatedAt > localDeck.updatedAt) {
                        deckDao.insert(it)
                    }
                }
            }

            // 2. Kéo Words
            val wordCollection = db.collection("users").document(userId).collection("words")
            val wordSnapshot = wordCollection.get().await()
            for (doc in wordSnapshot.documents) {
                val remoteWord = doc.toObject(Word::class.java)
                remoteWord?.let {
                    val localWord = wordDao.getByIdIncludingDeleted(it.wordId)
                    if (localWord == null || it.updatedAt > localWord.updatedAt) {
                        wordDao.insert(it)
                    }
                }
            }
            Log.d(TAG, "Đã kéo dữ liệu Decks và Words từ cloud thành công")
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
            // 1. Cập nhật userId trên toàn bộ Deck
            val deckUpdated = deckDao.migrateUserIdFromTo(oldUserId, newUserId)
            Log.d(TAG, "Đã cập nhật $deckUpdated Deck user_id từ $oldUserId sang $newUserId")

            // 2. Tùy chọn: Nếu cần, ta cũng có thể migrate Word table nếu có foreign key deck_id,
            //    nhưng Word chỉ tham chiếu deck_id, không chứa user_id trực tiếp nên không cần thay đổi.
            //    Chỉ việc Deck.user_id đã đủ để phân tách dữ liệu.

            // 3. Có thể xóa hoặc để lại user_default rỗng sau migration (lưu ở AuthRepository).

            Log.d(TAG, "Migration từ Khách -> Tài khoản $newUserId hoàn tất thành công")
        } catch (e: Exception) {
            Log.e(TAG, "Lỗi trong quá trình migration dữ liệu", e)
        }
    }
}
