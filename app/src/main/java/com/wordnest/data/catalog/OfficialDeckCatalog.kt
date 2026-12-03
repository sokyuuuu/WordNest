package com.wordnest.data.catalog

import com.google.firebase.Timestamp
import com.wordnest.data.local.entity.DeckStyle
import com.wordnest.util.Constants
import com.wordnest.util.WordStatus
import java.text.Normalizer
import java.time.Instant
import java.util.Locale

/**
 * Hợp đồng đọc Kho Tổ chính thức 004 ↔ 005:
 * 14 trường cấp bộ, 6 trường mỗi từ, không dùng trường `schemaVersion`.
 */
object OfficialDeckCatalogContract {
    const val COLLECTION_NAME = "officialDecks"
    const val BUNDLED_ID_PREFIX = "bundled:"
    const val ALL_CATEGORY_LABEL = "Tất cả"

    val CATEGORIES: List<String> = listOf("Cơ bản", "IELTS", "TOEIC", "Chủ đề")
    val WORD_STATUSES: Set<String> = setOf(
        WordStatus.EGG.storage,
        WordStatus.CHICK.storage,
        WordStatus.BIRD.storage,
    )

    val SEED_DECK_IDS: Set<String> = setOf(
        "deck-basic",
        "deck-travel",
        "deck-ielts",
        "deck-it",
        "deck-birds",
    )

    val SEED_BASIC_WORD_IDS: Set<String> = (1..8).map { "w$it" }.toSet()

    const val MAX_NAME_LENGTH = Constants.MAX_DECK_NAME_LENGTH
    const val MAX_DESCRIPTION_LENGTH = Constants.MAX_DECK_DESC_LENGTH
    const val MAX_VERSION_LENGTH = 32
    const val MIN_ORDER = 0
    const val MAX_ORDER = 100_000
    const val MAX_WORDS = 500
    const val MAX_TERM_LENGTH = Constants.MAX_WORD_TERM_LENGTH
    const val MAX_MEANING_LENGTH = Constants.MAX_WORD_MEANING_LENGTH
    const val MAX_PHONETIC_LENGTH = Constants.MAX_WORD_PHONETIC_LENGTH
    const val MAX_EXAMPLE_LENGTH = Constants.MAX_WORD_EXAMPLE_LENGTH
    const val MAX_NOTE_LENGTH = Constants.MAX_WORD_NOTE_LENGTH

    const val REMOTE_TIMEOUT_MS = 5_000L

    const val SOURCE_REMOTE_LABEL = "Kho Tổ trực tuyến"
    const val SOURCE_BUNDLED_LABEL = "Bộ mẫu trong ứng dụng"
    const val BUNDLED_FALLBACK_WARNING = "Đang dùng bộ mẫu trong ứng dụng. Bạn có thể thử tải lại."
    const val EMPTY_DECK_NOTE = "Bộ Tổ này chưa có từ để thêm."
}

enum class CatalogSource {
    REMOTE,
    BUNDLED,
}

enum class CatalogFallbackReason {
    GUEST_OR_UNAUTHENTICATED,
    TIMEOUT,
    PERMISSION_DENIED,
    NETWORK_UNAVAILABLE,
    INDEX_OR_PRECONDITION,
    EMPTY_REMOTE,
    ALL_INVALID_REMOTE,
    UNKNOWN_ERROR,
}

/**
 * Từ mẫu chỉ đọc trong danh mục. [sampleStatus] chỉ mang tính minh họa từ kho 004,
 * tuyệt đối không mang sang tiến độ cá nhân khi clone.
 */
data class OfficialDeckWordDto(
    val term: String,
    val meaning: String,
    val phonetic: String? = null,
    val example: String? = null,
    val note: String? = null,
    val sampleStatus: String = WordStatus.EGG.storage,
)

/**
 * Bộ Tổ mẫu chỉ đọc độc lập với entity Room.
 * [version] là nhãn phiên bản nội dung (1–32 ký tự); không yêu cầu trường `schemaVersion`.
 */
data class OfficialDeckDto(
    val deckId: String,
    val name: String,
    val description: String,
    val category: String,
    val icon: String,
    val color: String,
    val version: String,
    val visible: Boolean,
    val order: Int,
    val wordCount: Int,
    val words: List<OfficialDeckWordDto>,
    val createdAt: Instant? = null,
    val updatedAt: Instant? = null,
    val createdBy: String? = null,
    val updatedBy: String? = null,
) {
    val isEmptyDeck: Boolean get() = words.isEmpty()
    val canClone: Boolean get() = words.isNotEmpty()
}

/**
 * Ảnh chụp danh mục từ một nguồn duy nhất (REMOTE hoặc BUNDLED, không trộn hai nguồn).
 */
data class CatalogSnapshot(
    val source: CatalogSource,
    val decks: List<OfficialDeckDto>,
    val loadedAt: Instant,
    val warningMessage: String? = null,
    val fallbackReason: CatalogFallbackReason? = null,
    val droppedInvalidCount: Int = 0,
)

sealed interface OfficialDeckValidationResult {
    data class Valid(val deck: OfficialDeckDto) : OfficialDeckValidationResult
    data class Invalid(val deckId: String, val reason: String) : OfficialDeckValidationResult
}

/**
 * Kiểm tra chặt chẽ dữ liệu mẫu theo hợp đồng 004:
 * - Sai kiểu, thiếu trường bắt buộc, quá giới hạn, sai token DeckStyle, lệch wordCount hoặc trùng từ
 *   đều loại NGUYÊN BỘ, không cắt ngắn chuỗi hoặc bỏ lẻ từng từ lỗi.
 */
object OfficialDeckCatalogValidator {

    fun unicodeLength(value: String): Int = value.codePointCount(0, value.length)

    fun normalizeTermKey(term: String): String =
        Normalizer.normalize(term.trim(), Normalizer.Form.NFC).lowercase(Locale.ROOT)

    fun sortDecks(decks: List<OfficialDeckDto>): List<OfficialDeckDto> =
        decks.sortedWith(compareBy<OfficialDeckDto> { it.order }.thenBy { it.deckId })

    fun validateRemoteMap(
        deckId: String,
        data: Map<String, Any?>,
        requireVisibleTrue: Boolean = true,
    ): OfficialDeckValidationResult {
        if (deckId.isBlank()) {
            return OfficialDeckValidationResult.Invalid(deckId, "Thiếu mã document Tổ mẫu.")
        }

        val rawName = data["name"] as? String
            ?: return OfficialDeckValidationResult.Invalid(deckId, "Trường name thiếu hoặc sai kiểu.")
        val name = rawName.trim()
        if (name.isEmpty() || unicodeLength(name) > OfficialDeckCatalogContract.MAX_NAME_LENGTH) {
            return OfficialDeckValidationResult.Invalid(deckId, "Trường name vượt giới hạn hoặc rỗng.")
        }

        val rawDesc = data["description"] as? String
            ?: return OfficialDeckValidationResult.Invalid(deckId, "Trường description thiếu hoặc sai kiểu.")
        val description = rawDesc.trim()
        if (unicodeLength(description) > OfficialDeckCatalogContract.MAX_DESCRIPTION_LENGTH) {
            return OfficialDeckValidationResult.Invalid(deckId, "Trường description vượt 500 ký tự.")
        }

        val category = data["category"] as? String
            ?: return OfficialDeckValidationResult.Invalid(deckId, "Trường category thiếu hoặc sai kiểu.")
        if (category !in OfficialDeckCatalogContract.CATEGORIES) {
            return OfficialDeckValidationResult.Invalid(deckId, "Danh mục category không thuộc allowlist 004.")
        }

        val icon = data["icon"] as? String
            ?: return OfficialDeckValidationResult.Invalid(deckId, "Trường icon thiếu hoặc sai kiểu.")
        if (!DeckStyle.isValidIcon(icon)) {
            return OfficialDeckValidationResult.Invalid(deckId, "Token icon không thuộc DeckStyle.")
        }

        val color = data["color"] as? String
            ?: return OfficialDeckValidationResult.Invalid(deckId, "Trường color thiếu hoặc sai kiểu.")
        if (!DeckStyle.isValidColor(color)) {
            return OfficialDeckValidationResult.Invalid(deckId, "Token color không thuộc DeckStyle.")
        }

        val rawVersion = data["version"] as? String
            ?: return OfficialDeckValidationResult.Invalid(deckId, "Trường version thiếu hoặc sai kiểu.")
        val version = rawVersion.trim()
        if (version.isEmpty() || unicodeLength(version) > OfficialDeckCatalogContract.MAX_VERSION_LENGTH) {
            return OfficialDeckValidationResult.Invalid(deckId, "Trường version rỗng hoặc vượt 32 ký tự.")
        }

        val visible = data["visible"] as? Boolean
            ?: return OfficialDeckValidationResult.Invalid(deckId, "Trường visible thiếu hoặc không phải boolean.")
        if (requireVisibleTrue && !visible) {
            return OfficialDeckValidationResult.Invalid(deckId, "Bộ Tổ đang ẩn (visible=false).")
        }

        val order = parseExactInt(data["order"])
            ?: return OfficialDeckValidationResult.Invalid(deckId, "Trường order thiếu hoặc không phải số nguyên.")
        if (order < OfficialDeckCatalogContract.MIN_ORDER || order > OfficialDeckCatalogContract.MAX_ORDER) {
            return OfficialDeckValidationResult.Invalid(deckId, "Trường order ngoài phạm vi 0..100000.")
        }

        val createdAt = parseInstant(data["createdAt"])
            ?: return OfficialDeckValidationResult.Invalid(deckId, "Trường createdAt thiếu hoặc không phải Timestamp.")
        val updatedAt = parseInstant(data["updatedAt"])
            ?: return OfficialDeckValidationResult.Invalid(deckId, "Trường updatedAt thiếu hoặc không phải Timestamp.")

        val createdBy = (data["createdBy"] as? String)?.trim()
        if (createdBy.isNullOrEmpty()) {
            return OfficialDeckValidationResult.Invalid(deckId, "Trường createdBy thiếu hoặc rỗng.")
        }
        val updatedBy = (data["updatedBy"] as? String)?.trim()
        if (updatedBy.isNullOrEmpty()) {
            return OfficialDeckValidationResult.Invalid(deckId, "Trường updatedBy thiếu hoặc rỗng.")
        }

        val rawWords = data["words"] as? List<*>
            ?: return OfficialDeckValidationResult.Invalid(deckId, "Trường words thiếu hoặc không phải danh sách.")
        if (rawWords.size > OfficialDeckCatalogContract.MAX_WORDS) {
            return OfficialDeckValidationResult.Invalid(deckId, "Danh sách từ vượt tối đa 500 từ.")
        }

        val wordCount = parseExactInt(data["wordCount"])
            ?: return OfficialDeckValidationResult.Invalid(deckId, "Trường wordCount thiếu hoặc không phải số nguyên.")
        if (wordCount < 0 || wordCount > OfficialDeckCatalogContract.MAX_WORDS || wordCount != rawWords.size) {
            return OfficialDeckValidationResult.Invalid(deckId, "wordCount không khớp kích thước mảng words.")
        }

        val validatedWords = ArrayList<OfficialDeckWordDto>(rawWords.size)
        val seenTermKeys = HashSet<String>(rawWords.size)
        for ((index, rawWord) in rawWords.withIndex()) {
            val wordMap = rawWord as? Map<*, *>
                ?: return OfficialDeckValidationResult.Invalid(deckId, "Từ thứ ${index + 1} không phải map hợp lệ.")
            val wordDto = parseWordMap(wordMap)
                ?: return OfficialDeckValidationResult.Invalid(deckId, "Từ thứ ${index + 1} sai kiểu hoặc vượt giới hạn.")
            val key = normalizeTermKey(wordDto.term)
            if (!seenTermKeys.add(key)) {
                return OfficialDeckValidationResult.Invalid(deckId, "Từ thứ ${index + 1} bị trùng term trong cùng Tổ.")
            }
            validatedWords.add(wordDto)
        }

        return OfficialDeckValidationResult.Valid(
            OfficialDeckDto(
                deckId = deckId,
                name = name,
                description = description,
                category = category,
                icon = icon,
                color = color,
                version = version,
                visible = visible,
                order = order,
                wordCount = wordCount,
                words = validatedWords,
                createdAt = createdAt,
                updatedAt = updatedAt,
                createdBy = createdBy,
                updatedBy = updatedBy,
            ),
        )
    }

    fun validateDto(
        deck: OfficialDeckDto,
        requireVisibleTrue: Boolean = true,
    ): OfficialDeckValidationResult {
        if (deck.deckId.isBlank()) {
            return OfficialDeckValidationResult.Invalid(deck.deckId, "Thiếu mã Tổ mẫu.")
        }
        val name = deck.name.trim()
        if (name.isEmpty() || unicodeLength(name) > OfficialDeckCatalogContract.MAX_NAME_LENGTH) {
            return OfficialDeckValidationResult.Invalid(deck.deckId, "Tên Tổ mẫu không hợp lệ.")
        }
        val description = deck.description.trim()
        if (unicodeLength(description) > OfficialDeckCatalogContract.MAX_DESCRIPTION_LENGTH) {
            return OfficialDeckValidationResult.Invalid(deck.deckId, "Mô tả Tổ mẫu vượt giới hạn.")
        }
        if (deck.category !in OfficialDeckCatalogContract.CATEGORIES) {
            return OfficialDeckValidationResult.Invalid(deck.deckId, "Danh mục Tổ mẫu không hợp lệ.")
        }
        if (!DeckStyle.isValidIcon(deck.icon) || !DeckStyle.isValidColor(deck.color)) {
            return OfficialDeckValidationResult.Invalid(deck.deckId, "Biểu tượng hoặc màu sắc Tổ mẫu không hợp lệ.")
        }
        val version = deck.version.trim()
        if (version.isEmpty() || unicodeLength(version) > OfficialDeckCatalogContract.MAX_VERSION_LENGTH) {
            return OfficialDeckValidationResult.Invalid(deck.deckId, "Phiên bản nội dung không hợp lệ.")
        }
        if (requireVisibleTrue && !deck.visible) {
            return OfficialDeckValidationResult.Invalid(deck.deckId, "Tổ mẫu đang bị ẩn.")
        }
        if (deck.order < OfficialDeckCatalogContract.MIN_ORDER || deck.order > OfficialDeckCatalogContract.MAX_ORDER) {
            return OfficialDeckValidationResult.Invalid(deck.deckId, "Thứ tự hiển thị ngoài phạm vi.")
        }
        if (deck.words.size > OfficialDeckCatalogContract.MAX_WORDS || deck.wordCount != deck.words.size) {
            return OfficialDeckValidationResult.Invalid(deck.deckId, "Số lượng từ không khớp wordCount hoặc vượt 500.")
        }

        val normalizedWords = ArrayList<OfficialDeckWordDto>(deck.words.size)
        val seenKeys = HashSet<String>(deck.words.size)
        for ((index, word) in deck.words.withIndex()) {
            val term = word.term.trim()
            val meaning = word.meaning.trim()
            if (term.isEmpty() || unicodeLength(term) > OfficialDeckCatalogContract.MAX_TERM_LENGTH) {
                return OfficialDeckValidationResult.Invalid(deck.deckId, "Từ thứ ${index + 1} có term không hợp lệ.")
            }
            if (meaning.isEmpty() || unicodeLength(meaning) > OfficialDeckCatalogContract.MAX_MEANING_LENGTH) {
                return OfficialDeckValidationResult.Invalid(deck.deckId, "Từ thứ ${index + 1} có meaning không hợp lệ.")
            }
            val phonetic = word.phonetic?.trim()?.ifEmpty { null }
            if (phonetic != null && unicodeLength(phonetic) > OfficialDeckCatalogContract.MAX_PHONETIC_LENGTH) {
                return OfficialDeckValidationResult.Invalid(deck.deckId, "Từ thứ ${index + 1} có phonetic vượt giới hạn.")
            }
            val example = word.example?.trim()?.ifEmpty { null }
            if (example != null && unicodeLength(example) > OfficialDeckCatalogContract.MAX_EXAMPLE_LENGTH) {
                return OfficialDeckValidationResult.Invalid(deck.deckId, "Từ thứ ${index + 1} có example vượt giới hạn.")
            }
            val note = word.note?.trim()?.ifEmpty { null }
            if (note != null && unicodeLength(note) > OfficialDeckCatalogContract.MAX_NOTE_LENGTH) {
                return OfficialDeckValidationResult.Invalid(deck.deckId, "Từ thứ ${index + 1} có note vượt giới hạn.")
            }
            if (word.sampleStatus !in OfficialDeckCatalogContract.WORD_STATUSES) {
                return OfficialDeckValidationResult.Invalid(deck.deckId, "Từ thứ ${index + 1} có status không hợp lệ.")
            }
            val key = normalizeTermKey(term)
            if (!seenKeys.add(key)) {
                return OfficialDeckValidationResult.Invalid(deck.deckId, "Từ thứ ${index + 1} bị trùng trong bộ.")
            }
            normalizedWords.add(
                OfficialDeckWordDto(
                    term = term,
                    meaning = meaning,
                    phonetic = phonetic,
                    example = example,
                    note = note,
                    sampleStatus = word.sampleStatus,
                ),
            )
        }

        return OfficialDeckValidationResult.Valid(
            deck.copy(
                name = name,
                description = description,
                version = version,
                words = normalizedWords,
            ),
        )
    }

    private fun parseWordMap(map: Map<*, *>): OfficialDeckWordDto? {
        val rawTerm = map["term"] as? String ?: return null
        val term = rawTerm.trim()
        if (term.isEmpty() || unicodeLength(term) > OfficialDeckCatalogContract.MAX_TERM_LENGTH) return null

        val rawMeaning = map["meaning"] as? String ?: return null
        val meaning = rawMeaning.trim()
        if (meaning.isEmpty() || unicodeLength(meaning) > OfficialDeckCatalogContract.MAX_MEANING_LENGTH) return null

        val phonetic = parseOptionalString(map, "phonetic", OfficialDeckCatalogContract.MAX_PHONETIC_LENGTH)
            ?: return null
        val example = parseOptionalString(map, "example", OfficialDeckCatalogContract.MAX_EXAMPLE_LENGTH)
            ?: return null
        val note = parseOptionalString(map, "note", OfficialDeckCatalogContract.MAX_NOTE_LENGTH)
            ?: return null

        val status = map["status"] as? String ?: return null
        if (status !in OfficialDeckCatalogContract.WORD_STATUSES) return null

        return OfficialDeckWordDto(
            term = term,
            meaning = meaning,
            phonetic = phonetic.value,
            example = example.value,
            note = note.value,
            sampleStatus = status,
        )
    }

    private data class OptionalStringResult(val value: String?)

    private fun parseOptionalString(
        map: Map<*, *>,
        key: String,
        maxLength: Int,
    ): OptionalStringResult? {
        if (!map.containsKey(key)) return OptionalStringResult(null)
        val raw = map[key] ?: return OptionalStringResult(null)
        if (raw !is String) return null
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return OptionalStringResult(null)
        if (unicodeLength(trimmed) > maxLength) return null
        return OptionalStringResult(trimmed)
    }

    private fun parseExactInt(raw: Any?): Int? = when (raw) {
        is Int -> raw
        is Long -> if (raw in Int.MIN_VALUE..Int.MAX_VALUE) raw.toInt() else null
        else -> null
    }

    private fun parseInstant(raw: Any?): Instant? = when (raw) {
        is Instant -> raw
        is Timestamp -> Instant.ofEpochSecond(raw.seconds, raw.nanoseconds.toLong())
        else -> null
    }
}
