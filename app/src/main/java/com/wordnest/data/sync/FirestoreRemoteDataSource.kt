package com.wordnest.data.sync

import android.util.Log
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.wordnest.data.local.entity.Deck
import com.wordnest.data.local.entity.DeckStyle
import com.wordnest.data.local.entity.Setting
import com.wordnest.data.local.entity.StudyHistory
import com.wordnest.data.local.entity.Word
import kotlinx.coroutines.tasks.await
import java.time.Instant

/**
 * Bản thật của [SyncRemoteDataSource], đọc/ghi Firestore tại
 * `users/{uid}/decks` và `users/{uid}/words`.
 */
class FirestoreRemoteDataSource : SyncRemoteDataSource {

    /** Khởi tạo lười để việc tạo manager không ném lỗi khi Firebase chưa sẵn sàng (ví dụ trong test). */
    private val db by lazy { FirebaseFirestore.getInstance() }

    private fun userDocument(userId: String) = db.collection("users").document(userId)

    override suspend fun fetchDecks(userId: String): List<Deck> =
        userDocument(userId).collection("decks").get().await().documents.mapNotNull { it.toDeckOrNull(userId) }

    override suspend fun fetchWords(userId: String): List<Word> =
        userDocument(userId).collection("words").get().await().documents.mapNotNull { doc ->
            runCatching { doc.toObject(Word::class.java) }
                .onFailure { Log.e(TAG, "Bỏ qua word lỗi ${doc.id}", it) }
                .getOrNull()
        }

    override suspend fun fetchStudyHistory(userId: String): List<StudyHistory> =
        userDocument(userId).collection("history").get().await().documents.mapNotNull { doc ->
            runCatching { doc.toObject(StudyHistory::class.java) }
                .onFailure { Log.e(TAG, "Bỏ qua history lỗi ${doc.id}", it) }
                .getOrNull()
        }

    override suspend fun fetchSetting(userId: String): Setting? {
        val doc = userDocument(userId).collection("settings").document(SETTING_DOCUMENT).get().await()
        if (!doc.exists()) return null
        return runCatching { doc.toObject(Setting::class.java) }
            .onFailure { Log.e(TAG, "Bỏ qua setting lỗi ${doc.id}", it) }
            .getOrNull()
            ?.copy(userId = userId)
    }

    override suspend fun uploadDecks(userId: String, decks: List<Deck>) {
        val collection = userDocument(userId).collection("decks")
        for (deck in decks) {
            collection.document(deck.deckId).set(deck).await()
        }
    }

    override suspend fun uploadWords(userId: String, words: List<Word>) {
        val collection = userDocument(userId).collection("words")
        for (word in words) {
            collection.document(word.wordId).set(word).await()
        }
    }

    override suspend fun uploadStudyHistory(userId: String, entries: List<StudyHistory>) {
        val collection = userDocument(userId).collection("history")
        for (entry in entries) {
            collection.document(entry.entryId).set(entry).await()
        }
    }

    override suspend fun uploadSetting(userId: String, setting: Setting) {
        userDocument(userId)
            .collection("settings")
            .document(SETTING_DOCUMENT)
            .set(setting.copy(userId = userId))
            .await()
    }

    /** Đọc Tổ theo cả schema mới (`nameDeck`) lẫn cũ (`name`), bỏ qua document không có tên. */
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

    private companion object {
        const val TAG = "FirestoreRemoteDataSource"
        const val SETTING_DOCUMENT = "current"
    }
}
