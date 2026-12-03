package com.wordnest.data.study

import com.wordnest.data.repository.HistoryMode
import com.wordnest.data.repository.HistoryResult
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/**
 * Các cách học hợp lệ làm đầu vào cho [StudyRequest] và [ReviewAnswer] (contracts/study-session.md + 009).
 * - [FLASHCARD], [QUIZ], [TYPE_IN]: ba cách học cụ thể (cũng là giá trị lưu trong `StudyHistory.mode`).
 * - [MIXED]: chế độ học tổng hợp từ Trang chủ, chọn từ theo SRS và trộn ngẫu nhiên 3 cách học theo từng câu
 *   (mỗi câu trả lời vẫn lưu đúng mode cụ thể của câu đó vào `StudyHistory`).
 * Không đưa các màn kết quả hay thống kê vào enum này.
 */
enum class StudySessionMode(val wireValue: String) {
    FLASHCARD("flashcard"),
    QUIZ("quiz"),
    TYPE_IN("type_in"),
    MIXED("mixed"),
    ;

    fun toHistoryMode(): HistoryMode = when (this) {
        FLASHCARD -> HistoryMode.FLASHCARD
        QUIZ -> HistoryMode.QUIZ
        TYPE_IN -> HistoryMode.TYPE_IN
        MIXED -> HistoryMode.FLASHCARD
    }

    companion object {
        fun fromWireOrNull(raw: String?): StudySessionMode? =
            entries.firstOrNull { it.wireValue == raw }
    }
}

/**
 * Phạm vi lọc từ trong phiên học:
 * - [DUE]: chỉ từ mới và từ đã học đến hạn/quá hạn/thiếu lịch; áp trần từ mới mặc định 5.
 * - [ALL]: ôn thêm tự do toàn bộ phạm vi active; vẫn giới hạn tối đa 20 từ/phiên, không áp trần 5 từ mới.
 */
enum class StudyScope(val wireValue: String) {
    DUE("due"),
    ALL("all"),
    ;

    companion object {
        fun fromWireOrNull(raw: String?): StudyScope? =
            entries.firstOrNull { it.wireValue == raw }
    }
}

/** Kết quả nhị phân đúng/sai dùng chung cho cả Flashcard, Trắc nghiệm và Điền từ. */
enum class AnswerOutcome {
    CORRECT,
    WRONG,
    ;

    fun toHistoryResult(): HistoryResult = when (this) {
        CORRECT -> HistoryResult.CORRECT
        WRONG -> HistoryResult.WRONG
    }
}

/**
 * Yêu cầu lập phiên học dùng chung cho 006 (Trang chủ) và 007 (Chi tiết Tổ).
 * [userId] luôn lấy từ phiên xác thực tại AppContainer, không nhận từ query route.
 */
data class StudyRequest(
    val userId: String,
    val deckId: String? = null,
    val mode: StudySessionMode = StudySessionMode.FLASHCARD,
    val scope: StudyScope = StudyScope.DUE,
    val sessionSize: Int = DEFAULT_SESSION_SIZE,
    val maxNewPerSession: Int = DEFAULT_MAX_NEW_PER_SESSION,
) {
    init {
        require(userId.isNotBlank()) { "userId must not be blank" }
        require(deckId == null || deckId.isNotBlank()) { "deckId must be null or non-blank" }
        require(sessionSize > 0) { "sessionSize must be positive, got $sessionSize" }
        require(maxNewPerSession >= 0) { "maxNewPerSession must be non-negative, got $maxNewPerSession" }
        require(maxNewPerSession <= sessionSize) {
            "maxNewPerSession ($maxNewPerSession) must not exceed sessionSize ($sessionSize)"
        }
    }

    companion object {
        const val DEFAULT_SESSION_SIZE = 20
        const val SMALL_VAULT_SESSION_SIZE = 10
        const val SMALL_VAULT_WORD_THRESHOLD = 20
        const val DEFAULT_MAX_NEW_PER_SESSION = 5

        fun globalDefault(
            userId: String,
            mode: StudySessionMode = StudySessionMode.FLASHCARD,
            scope: StudyScope = StudyScope.DUE,
        ): StudyRequest = StudyRequest(
            userId = userId,
            deckId = null,
            mode = mode,
            scope = scope,
        )

        /** Yêu cầu học tổng hợp trên Trang chủ: toàn kho, chọn từ theo SRS và trộn ngẫu nhiên 3 cách học. */
        fun globalSrsMixed(userId: String): StudyRequest = StudyRequest(
            userId = userId,
            deckId = null,
            mode = StudySessionMode.MIXED,
            scope = StudyScope.DUE,
            sessionSize = DEFAULT_SESSION_SIZE,
            maxNewPerSession = DEFAULT_SESSION_SIZE,
        )
    }
}

/**
 * Bộ tạo khóa `entry_id` xác định cho mỗi câu trả lời (data-model.md).
 * Dùng mã hóa kèm độ dài không mơ hồ theo namespace `v1`, không phụ thuộc kết quả hay timestamp
 * để retry cùng câu luôn dùng đúng một khóa duy nhất.
 */
object ReviewEntryId {
    private const val NAMESPACE_VERSION = "wordnest-review-v1"

    fun generate(
        sessionId: String,
        wordId: String,
        mode: StudySessionMode,
        occurrence: Int = 0,
    ): String {
        require(sessionId.isNotBlank()) { "sessionId must not be blank" }
        require(wordId.isNotBlank()) { "wordId must not be blank" }
        require(occurrence >= 0) { "occurrence must be non-negative" }
        val payload = buildString {
            append(NAMESPACE_VERSION)
            append('|')
            append(sessionId.length).append(':').append(sessionId)
            append('|')
            append(wordId.length).append(':').append(wordId)
            append('|')
            append(mode.wireValue.length).append(':').append(mode.wireValue)
            append('|')
            append(occurrence)
        }
        return UUID.nameUUIDFromBytes(payload.toByteArray(StandardCharsets.UTF_8)).toString()
    }
}

/** Một câu trả lời đã xác nhận chờ lưu nguyên tử vào Room. */
data class ReviewAnswer(
    val sessionId: String,
    val wordId: String,
    val mode: StudySessionMode,
    val occurrence: Int = 0,
    val result: AnswerOutcome,
    val reviewedAt: Instant,
    val today: LocalDate,
    val zoneId: ZoneId,
    val userId: String,
    val deckId: String? = null,
    val sessionGeneration: Long? = null,
) {
    val entryId: String
        get() = ReviewEntryId.generate(sessionId, wordId, mode, occurrence)
}

/** Kết quả giao dịch lưu câu trả lời từ StudyReviewRepository. */
sealed interface ReviewCommitResult {
    data class Committed(
        val entryId: String,
        val updatedProgress: SrsProgress,
        val schedulingApplied: Boolean,
        val reviewedAtIso: String,
        val updatedAtIso: String,
    ) : ReviewCommitResult

    data class Duplicate(val entryId: String) : ReviewCommitResult

    data class Conflict(
        val entryId: String,
        val reason: String,
    ) : ReviewCommitResult

    data class Removed(val wordId: String) : ReviewCommitResult

    data object UserChanged : ReviewCommitResult
}

/** Kết quả lập phiên từ StudySessionRepository (contracts/study-session.md). */
sealed interface StudySessionPlanResult {
    data class Ready(
        val sessionId: String,
        val request: StudyRequest,
        val capturedDate: LocalDate,
        val targets: List<StudyWord>,
        val answerBank: List<StudyWord>,
        val deckName: String? = null,
        val totalDueAtStart: Int,
        val reviewedDueAtStart: Int,
        val newAtStart: Int,
        val totalVocabularyCount: Int,
    ) : StudySessionPlanResult

    data class EmptyDue(
        val request: StudyRequest,
        val capturedDate: LocalDate,
        val totalVocabularyCount: Int,
        val deckName: String? = null,
    ) : StudySessionPlanResult

    data class EmptyVocabulary(
        val request: StudyRequest,
        val capturedDate: LocalDate,
        val deckName: String? = null,
    ) : StudySessionPlanResult

    data class InvalidVocabulary(
        val request: StudyRequest,
        val invalidCount: Int,
        val ownedWordIds: List<String>,
        val rawDueCount: Int,
    ) : StudySessionPlanResult

    data class NotEnoughDistinctMeanings(
        val request: StudyRequest,
        val distinctMeaningCount: Int,
        val requiredCount: Int = 4,
        val targetsCount: Int,
    ) : StudySessionPlanResult

    data class MissingOrForbiddenDeck(
        val request: StudyRequest,
    ) : StudySessionPlanResult

    data object UserChanged : StudySessionPlanResult
}

/** Số liệu còn lại sau khi kết thúc phiên học, truy vấn mới từ Room theo đúng phạm vi. */
data class RemainingStudyCounts(
    val dueCount: Int,
    val reviewedDueCount: Int,
    val newCount: Int,
    val totalActiveCount: Int,
    val remainingAllCount: Int,
)

/** Trạng thái máy trạng thái màn hình học (contracts/study-session.md). */
sealed interface StudyUiPhase {
    data object Idle : StudyUiPhase
    data object Loading : StudyUiPhase
    data object Ready : StudyUiPhase
    data object AnswerSaving : StudyUiPhase
    data object Result : StudyUiPhase
    data class EmptyDue(val totalVocabularyCount: Int) : StudyUiPhase
    data object EmptyVocabulary : StudyUiPhase
    data class InvalidVocabulary(
        val invalidCount: Int,
        val ownedWordIds: List<String>,
        val rawDueCount: Int,
    ) : StudyUiPhase
    data class NotEnoughDistinctMeanings(
        val distinctMeaningCount: Int,
        val requiredCount: Int = 4,
    ) : StudyUiPhase
    data class MissingOrForbiddenDeck(val message: String) : StudyUiPhase
    data class InvalidRequest(val message: String) : StudyUiPhase
    data class Error(val message: String) : StudyUiPhase
    data object CancelledUserChanged : StudyUiPhase
}
