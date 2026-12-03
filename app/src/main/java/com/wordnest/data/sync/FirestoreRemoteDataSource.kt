package com.wordnest.data.sync

import android.util.Log
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.FirebaseFirestoreSettings
import com.google.firebase.firestore.QuerySnapshot
import com.google.firebase.firestore.Source
import com.wordnest.data.local.entity.Deck
import com.wordnest.data.local.entity.DeckStyle
import com.wordnest.data.local.entity.Setting
import com.wordnest.data.local.entity.StudyHistory
import com.wordnest.data.local.entity.Word
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.tasks.await
import java.time.Instant

internal class RemoteVersionChangedException : Exception()

/**
 * Bản thật của [SyncRemoteDataSource], đọc/ghi Firestore tại
 * `users/{uid}/decks` và `users/{uid}/words`.
 *
 * Nếu đặt biến môi trường `FIRESTORE_EMULATOR_HOST=host:port` (hoặc truyền
 * `emulatorHost`/`emulatorPort` khi tạo), sẽ tự kết nối emulator thay vì production.
 */
class FirestoreRemoteDataSource(
    private val emulatorHost: String? = null,
    private val emulatorPort: Int? = null,
    private val firestore: FirebaseFirestore? = null,
) : SyncRemoteDataSource {

    /** Khởi tạo lười để việc tạo manager không ném lỗi khi Firebase chưa sẵn sàng (ví dụ trong test). */
    private val db by lazy {
        firestore?.let { return@lazy it }
        val instance = FirebaseFirestore.getInstance()
        val host = emulatorHost ?: System.getenv("FIRESTORE_EMULATOR_HOST")?.split(":")?.first()
        val port = emulatorPort
            ?: System.getenv("FIRESTORE_EMULATOR_HOST")?.split(":")?.last()?.toIntOrNull()
            ?: System.getenv("FIRESTORE_EMULATOR_PORT")?.toIntOrNull()

        if (host != null && port != null) {
            val settings = FirebaseFirestoreSettings.Builder()
                .setHost("$host:$port")
                .setSslEnabled(false)
                .build()
            instance.firestoreSettings = settings
            Log.d(TAG, "Đã cấu hình Firestore emulator: $host:$port")
        }
        instance
    }

    private fun userDocument(userId: String) = db.collection("users").document(userId)

    override suspend fun fetchDecks(userId: String): List<Deck> =
        userDocument(userId).collection("decks").get(Source.SERVER).await().documents.mapNotNull { it.toDeckOrNull(userId) }

    override suspend fun fetchWords(userId: String): List<Word> =
        userDocument(userId).collection("words").get(Source.SERVER).await().documents.mapNotNull { doc ->
            FirestoreSrsMapper.decodeWord(
                docId = doc.id,
                data = doc.data.orEmpty(),
                onDiagnostic = { code -> Log.w(TAG, "Chuẩn hóa/bỏ qua word remote: $code") },
            )
        }

    override suspend fun fetchStudyHistory(userId: String): List<StudyHistory> =
        userDocument(userId).collection("history").get(Source.SERVER).await().documents.mapNotNull { doc ->
            FirestoreSrsMapper.decodeStudyHistory(
                docId = doc.id,
                data = doc.data.orEmpty(),
                onDiagnostic = { code -> Log.w(TAG, "Bỏ qua history remote: $code") },
            )
        }

    override suspend fun fetchSetting(userId: String): Setting? {
        val doc = userDocument(userId).collection("settings").document(SETTING_DOCUMENT).get(Source.SERVER).await()
        if (!doc.exists()) return null
        return runCatching { doc.toObject(Setting::class.java) }
            .onFailure { Log.e(TAG, "Bỏ qua setting lỗi ${doc.id}", it) }
            .getOrNull()
            ?.copy(userId = userId)
    }

    /**
     * Lắng nghe mọi thay đổi của `decks`, `words`, `history` và `settings/current`.
     * Mỗi sự kiện chỉ phát tín hiệu; [FirestoreSyncManager] sẽ tự kéo dữ liệu mới nhất về.
     */
    override fun observeRemoteChanges(userId: String): Flow<Unit> = callbackFlow {
        val userDoc = userDocument(userId)
        val onCollectionEvent: (QuerySnapshot?, FirebaseFirestoreException?) -> Unit =
            { _: QuerySnapshot?, error: FirebaseFirestoreException? ->
                if (error != null) {
                    Log.w(TAG, "Listener dữ liệu lỗi, Firestore sẽ tự thử lại", error)
                } else {
                    Log.d(TAG, "Listener: dữ liệu trên Cloud thay đổi")
                    trySend(Unit)
                }
            }
        val onSettingEvent: (DocumentSnapshot?, FirebaseFirestoreException?) -> Unit =
            { _: DocumentSnapshot?, error: FirebaseFirestoreException? ->
                if (error != null) {
                    Log.w(TAG, "Listener cài đặt lỗi, Firestore sẽ tự thử lại", error)
                } else {
                    Log.d(TAG, "Listener: cài đặt trên Cloud thay đổi")
                    trySend(Unit)
                }
            }

        val registrations = listOf(
            userDoc.collection("decks").addSnapshotListener(onCollectionEvent),
            userDoc.collection("words").addSnapshotListener(onCollectionEvent),
            userDoc.collection("history").addSnapshotListener(onCollectionEvent),
            userDoc.collection("settings").document(SETTING_DOCUMENT).addSnapshotListener(onSettingEvent),
        )

        awaitClose { registrations.forEach { it.remove() } }
    }.conflate()

    override suspend fun uploadDecks(userId: String, decks: List<Deck>) {
        val collection = userDocument(userId).collection("decks")
        uploadVersioned(decks, { collection.document(it.deckId) }, Deck::updatedAt)
    }

    override suspend fun uploadWords(userId: String, words: List<Word>) {
        val collection = userDocument(userId).collection("words")
        uploadVersioned(
            records = words,
            documentFor = { collection.document(it.wordId) },
            updatedAt = Word::updatedAt,
            payloadFor = FirestoreSrsMapper::encodeWord,
        )
    }

    override suspend fun uploadStudyHistory(userId: String, entries: List<StudyHistory>) {
        val collection = userDocument(userId).collection("history")
        for (entry in entries) {
            collection.document(entry.entryId).set(FirestoreSrsMapper.encodeStudyHistory(entry)).await()
        }
    }

    override suspend fun uploadSetting(userId: String, setting: Setting) {
        val document = userDocument(userId).collection("settings").document(SETTING_DOCUMENT)
        uploadVersioned(listOf(setting.copy(userId = userId)), { document }, Setting::updatedAt)
    }

    private suspend fun <T : Any> uploadVersioned(
        records: List<T>,
        documentFor: (T) -> DocumentReference,
        updatedAt: (T) -> String,
        payloadFor: (T) -> Any = { it },
    ) {
        for (chunk in records.chunked(100)) {
            val accepted = db.runTransaction { transaction ->
                val pending = chunk.mapNotNull { record ->
                    val document = documentFor(record)
                    val current = transaction.get(document)
                    val version = current.timestampText("updatedAt")
                        ?: current.timestampText("createAt")
                        ?: current.timestampText("createdAt")
                    if (version != null && isRemoteNewer(version, updatedAt(record))) {
                        return@runTransaction false
                    }
                    // Equal versions already reached the server, e.g. after a cancelled sync.
                    if (version == null || isRemoteNewer(updatedAt(record), version)) {
                        document to payloadFor(record)
                    } else {
                        null
                    }
                }
                pending.forEach { (document, payload) -> transaction.set(document, payload) }
                true
            }.await()
            if (!accepted) throw RemoteVersionChangedException()
        }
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
