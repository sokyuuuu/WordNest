package com.wordnest.data.firestore

import com.google.firebase.firestore.DocumentId
import kotlinx.serialization.Contextual
import java.time.LocalDate
import java.time.ZoneId
import java.util.Date

/**
 * Mô hình dữ liệu Firestore cho FB3 — sync đàn từ giữa thiết bị.
 * Schema: users/{uid}/decks/{deckId}/cards/{cardId}
 *         users/{uid}/progress/{cardId}
 *
 * Lưu ý: Firestore SDK dùng POJO (toObject). Mọi trường phải có giá trị mặc định
 * để tạo được constructor không tham số khi đọc dữ liệu.
 * Thời gian lưu dưới dạng java.util.Date (Firestore Timestamp); LocalDate trong
 * tiến độ học được đổi sang Date bằng toFirestoreDate() / toLocalDate().
 * Dùng `var` cho id để có thể gán sau khi đọc từ Firestore.
 */

@kotlinx.serialization.Serializable
data class Deck(
    @DocumentId var id: String? = null,
    val name: String = "",
    val description: String = "",
    val cardCount: Int = 0,
    @Contextual val createdAt: Date = Date(),
    @Contextual val updatedAt: Date = Date(),
) {
    fun withCardCount(count: Int) = copy(cardCount = count, updatedAt = Date())
}

@kotlinx.serialization.Serializable
data class Card(
    @DocumentId var id: String? = null,
    val deckId: String = "",
    val term: String = "",
    val meaning: String = "",
    val phonetic: String? = null,
    val example: String? = null,
    val imageUrl: String? = null,
    @Contextual val createdAt: Date = Date(),
    @Contextual val updatedAt: Date = Date(),
)

/** Tiến độ học của một thẻ (SRS) — lưu riêng để query nhanh tiến độ mà không cần join. */
@kotlinx.serialization.Serializable
data class CardProgress(
    @DocumentId var cardId: String = "",
    val deckId: String = "",
    val status: Int = 0,           // WordStatus ordinal: EGG=0, CHICK=1, BIRD=2
    val streak: Int = 0,
    @Contextual val lastReviewedAt: Date? = null,
    @Contextual val nextReviewAt: Date? = null,
    @Contextual val updatedAt: Date = Date(),
)

/** Metadata người dùng (đồng bộ cài đặt, thống kê tổng hợp). */
@kotlinx.serialization.Serializable
data class UserMeta(
    @DocumentId var uid: String? = null,
    val displayName: String? = null,
    val email: String? = null,
    val photoUrl: String? = null,
    val totalDecks: Int = 0,
    val totalCards: Int = 0,
    val totalStudyDays: Int = 0,
    val currentStreak: Int = 0,
    @Contextual val lastActiveAt: Date = Date(),
    @Contextual val createdAt: Date = Date(),
)

fun LocalDate.toFirestoreDate(): Date =
    Date.from(atStartOfDay(ZoneId.systemDefault()).toInstant())

fun Date.toLocalDate(): LocalDate =
    toInstant().atZone(ZoneId.systemDefault()).toLocalDate()

/** Chuyển đổi giữa WordStatus (domain) và Int (Firestore). */
enum class FirestoreStatus(val statusValue: Int) {
    EGG(0),
    CHICK(1),
    BIRD(2);

    companion object {
        fun fromOrdinal(ordinal: Int) = values().firstOrNull { it.statusValue == ordinal } ?: EGG
    }
}
