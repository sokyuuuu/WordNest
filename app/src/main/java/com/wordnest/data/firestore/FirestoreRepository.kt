package com.wordnest.data.firestore

import android.content.Context
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldPath
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.SetOptions
import com.google.firebase.firestore.WriteBatch
import com.wordnest.data.study.StudyWord
import com.wordnest.util.WordStatus
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.util.Date

/**
 * Repository Firestore (FB3): đọc/ghi deck, card, progress theo schema
 * users/{uid}/decks/{deckId}, users/{uid}/decks/{deckId}/cards/{cardId},
 * users/{uid}/progress/{cardId}, users/{uid}/meta
 *
 * - Offline cache tự động (Firestore SDK làm sẵn).
 * - Chỉ hoạt động khi user đã đăng nhập (FirebaseAuth.currentUser != null).
 * - Chế độ khách (chưa login) → repository trả empty/error, ViewModel fallback sang local.
 */
class FirestoreRepository(
    private val context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {

    private val db = FirebaseFirestore.getInstance()
    private val auth = FirebaseAuth.getInstance()

    // ---------- Helpers ----------

    private val uid: String?
        get() = auth.currentUser?.uid

    private suspend fun <T> requireAuth(block: suspend (String) -> T): T = withContext(ioDispatcher) {
        val currentUid = uid ?: throw IllegalStateException("Chưa đăng nhập (guest mode)")
        block(currentUid)
    }

    private fun deckCol(uid: String) = db.collection("users/$uid/decks")
    private fun cardCol(uid: String, deckId: String) = db.collection("users/$uid/decks/$deckId/cards")
    private fun progressCol(uid: String) = db.collection("users/$uid/progress")
    private fun metaDoc(uid: String) = db.document("users/$uid/meta")

    // ---------- Deck CRUD ----------

    /** Tạo deck mới, trả về deck có id. */
    suspend fun createDeck(name: String, description: String = ""): Deck = requireAuth { uid ->
        val ref = deckCol(uid).document()
        val deck = Deck(id = ref.id, name = name, description = description)
        ref.set(deck).await()
        deck
    }

    /** Cập nhật deck (name, description). */
    suspend fun updateDeck(deck: Deck) = requireAuth { uid ->
        deckCol(uid).document(deck.id!!).set(deck).await()
    }

    /** Xoá deck + toàn bộ cards + progress bên trong (batch). */
    suspend fun deleteDeck(deckId: String) = requireAuth { uid ->
        val batch = db.batch()
        val cardsSnap = cardCol(uid, deckId).get().await()
        cardsSnap.documents.forEach { batch.delete(it.reference) }
        val progressSnap = progressCol(uid).whereEqualTo("deckId", deckId).get().await()
        progressSnap.documents.forEach { batch.delete(it.reference) }
        batch.delete(deckCol(uid).document(deckId))
        batch.commit().await()
    }

    /** Stream danh sách deck (real-time) — dùng MutableStateFlow + listener. */
    fun deckStream(): Flow<List<Deck>> = callbackFlow {
        val currentUid = uid ?: throw IllegalStateException("Chưa đăng nhập")
        val registration = deckCol(currentUid)
            .orderBy("updatedAt", Query.Direction.DESCENDING)
            .addSnapshotListener { snap, error ->
                if (error != null) {
                    close(error)
                    return@addSnapshotListener
                }
                if (snap == null) return@addSnapshotListener
                val decks = snap.documents.mapNotNull { doc ->
                    runCatching { doc.toObject(Deck::class.java) }
                        .getOrNull()
                        ?.also { it.id = doc.id }
                }
                trySend(decks)
            }
        awaitClose { registration.remove() }
    }

    /** Lấy 1 lần (não real-time). */
    suspend fun getDecksOnce(): List<Deck> = requireAuth { uid ->
        deckCol(uid)
            .orderBy("updatedAt", Query.Direction.DESCENDING)
            .get()
            .await()
            .documents
            .mapNotNull { doc -> doc.toObject(Deck::class.java)?.also { it.id = doc.id } }
    }

    // ---------- Card CRUD ----------

    /** Thêm nhiều card vào deck (batch). */
    suspend fun addCards(deckId: String, cards: List<Card>) = requireAuth { uid ->
        val batch = db.batch()
        val col = cardCol(uid, deckId)
        cards.forEach { card ->
            val ref = col.document()
            batch.set(ref, card.copy(id = ref.id))
        }
        batch.commit().await()
        // Cập nhật cardCount deck
        val deckRef = deckCol(uid).document(deckId)
        db.runTransaction { tx ->
            val snap = tx.get(deckRef)
            val current = (snap.get("cardCount") as? Long)?.toInt() ?: 0
            tx.update(deckRef, "cardCount", current + cards.size, "updatedAt", Date())
            null // Transaction lambda must return a value
        }.await()
    }

    /** Cập nhật 1 card. */
    suspend fun updateCard(card: Card) = requireAuth { uid ->
        cardCol(uid, card.deckId).document(card.id!!).set(card).await()
    }

    /** Xoá 1 card + progress liên quan. */
    suspend fun deleteCard(cardId: String, deckId: String) = requireAuth { uid ->
        val batch = db.batch()
        batch.delete(cardCol(uid, deckId).document(cardId))
        batch.delete(progressCol(uid).document(cardId))
        batch.commit().await()
        // Giảm cardCount
        val deckRef = deckCol(uid).document(deckId)
        db.runTransaction { tx ->
            val snap = tx.get(deckRef)
            val current = (snap.get("cardCount") as? Long)?.toInt() ?: 0
            tx.update(deckRef, "cardCount", maxOf(0, current - 1), "updatedAt", Date())
            null // Transaction lambda must return a value
        }.await()
    }

    /** Lấy toàn bộ card của 1 deck. */
    suspend fun getCardsOnce(deckId: String): List<Card> = requireAuth { uid ->
        cardCol(uid, deckId)
            .orderBy("createdAt", Query.Direction.ASCENDING)
            .get()
            .await()
            .documents
            .mapNotNull { doc -> doc.toObject(Card::class.java)?.also { it.id = doc.id } }
    }

    /** Stream card của 1 deck (real-time). */
    fun cardStream(deckId: String): StateFlow<List<Card>> {
        val flow = MutableStateFlow<List<Card>>(emptyList())
        val currentUid = uid ?: throw IllegalStateException("Chưa đăng nhập")
        val listener = cardCol(currentUid, deckId)
            .orderBy("createdAt", Query.Direction.ASCENDING)
            .addSnapshotListener { snap, error ->
                if (error != null || snap == null) return@addSnapshotListener
                val cards = snap.documents.mapNotNull { doc ->
                    doc.toObject(Card::class.java)?.also { it.id = doc.id }
                }
                flow.value = cards
            }
        return flow
    }

    // ---------- Progress (SRS) ----------

    /** Cập nhật tiến độ 1 thẻ (gọi sau mỗi lần review). */
    suspend fun updateProgress(progress: CardProgress) = requireAuth { uid ->
        progressCol(uid).document(progress.cardId).set(progress, SetOptions.merge()).await()
    }

    /** Lấy tiến độ của nhiều card cùng lúc. */
    suspend fun getProgressesOnce(cardIds: List<String>): Map<String, CardProgress> = requireAuth { uid ->
        if (cardIds.isEmpty()) return@requireAuth emptyMap()
        // Firestore 'in' query limit 30 → chia chunk
        cardIds.chunked(30).flatMap { chunk ->
            progressCol(uid).whereIn(FieldPath.documentId(), chunk).get().await().documents
        }.associateBy(
            { it.id!! },
            { it.toObject(CardProgress::class.java)!! }
        )
    }

    /** Stream tiến độ của 1 deck (real-time). */
    fun progressStream(deckId: String): StateFlow<Map<String, CardProgress>> {
        val flow = MutableStateFlow<Map<String, CardProgress>>(emptyMap())
        val currentUid = uid ?: throw IllegalStateException("Chưa đăng nhập")
        val listener = progressCol(currentUid)
            .whereEqualTo("deckId", deckId)
            .addSnapshotListener { snap, error ->
                if (error != null || snap == null) return@addSnapshotListener
                val map = snap.documents.mapNotNull { doc ->
                    doc.toObject(CardProgress::class.java)?.also { it.cardId = doc.id }
                }.associateBy({ it.cardId }, { it })
                flow.value = map
            }
        return flow
    }

    // ---------- User Meta ----------

    /** Tạo/cập nhật metadata user (gọi sau login hoặc khi đổi cài đặt). */
    suspend fun upsertUserMeta(meta: UserMeta) = requireAuth { uid ->
        metaDoc(uid).set(meta, SetOptions.merge()).await()
    }

    /** Stream metadata user. */
    fun userMetaStream(): StateFlow<UserMeta?> {
        val flow = MutableStateFlow<UserMeta?>(null)
        val currentUid = uid ?: throw IllegalStateException("Chưa đăng nhập")
        val listener = metaDoc(currentUid).addSnapshotListener { snap, error ->
            if (error != null || snap == null || !snap.exists()) {
                flow.value = null
                return@addSnapshotListener
            }
            flow.value = snap.toObject(UserMeta::class.java)?.copy(uid = snap.id)
        }
        return flow
    }

    // ---------- Sync helpers (local → cloud) ----------

    /** Push toàn bộ dữ liệu local (StudyWord) lên Firestore cho deck hiện tại. */
    suspend fun syncLocalToCloud(deckId: String, words: List<StudyWord>) = requireAuth { uid ->
        // 1. Đảm bảo deck tồn tại (tạo nếu chưa có)
        val deckRef = deckCol(uid).document(deckId)
        val deckSnap = deckRef.get().await()
        if (!deckSnap.exists()) {
            val deck = Deck(id = deckId, name = "Đồng bộ từ local", cardCount = words.size)
            deckRef.set(deck).await()
        }

        // 2. Cards + Progress batch
        val batch = db.batch()
        words.forEach { word ->
            val cardRef = cardCol(uid, deckId).document(word.id)
            batch.set(cardRef, Card(
                id = word.id,
                deckId = deckId,
                term = word.term,
                meaning = word.meaning,
                phonetic = word.phonetic,
            ))
            batch.set(progressCol(uid).document(word.id), CardProgress(
                cardId = word.id,
                deckId = deckId,
                status = word.status.ordinal,
                lastReviewedAt = word.lastReviewedAt?.toFirestoreDate(),
            ), SetOptions.merge())
        }
        batch.commit().await()
    }

    /** Pull dữ liệu từ Firestore → List<StudyWord> cho 1 deck. */
    suspend fun pullDeckAsStudyWords(deckId: String): List<StudyWord> = requireAuth { uid ->
        val cards = getCardsOnce(deckId)
        val progresses = getProgressesOnce(cards.map { it.id!! })
        cards.map { card ->
            val prog = progresses[card.id!!]
            StudyWord(
                id = card.id!!,
                term = card.term,
                meaning = card.meaning,
                phonetic = card.phonetic,
                status = FirestoreStatus.fromOrdinal(prog?.status ?: 0).let {
                    when (it) {
                        FirestoreStatus.EGG -> WordStatus.EGG
                        FirestoreStatus.CHICK -> WordStatus.CHICK
                        FirestoreStatus.BIRD -> WordStatus.BIRD
                    }
                },
                lastReviewedAt = prog?.lastReviewedAt?.toLocalDate(),
            )
        }
    }

    companion object {
        /** Kiểm tra user đã đăng nhập chưa (dùng để gating UI). */
        fun isLoggedIn(context: Context): Boolean = FirebaseAuth.getInstance().currentUser != null
    }
}