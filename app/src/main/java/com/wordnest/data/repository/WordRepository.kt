package com.wordnest.data.repository

import androidx.room.withTransaction
import com.wordnest.data.auth.ReadySession
import com.wordnest.data.local.AppDatabase
import com.wordnest.data.local.dao.DeckDao
import com.wordnest.data.local.dao.WordDao
import com.wordnest.data.local.dao.WordWithDeck
import com.wordnest.data.local.entity.Word
import com.wordnest.util.Constants
import com.wordnest.util.DateTimeUtil
import com.wordnest.util.ExampleHole
import com.wordnest.util.Validation
import com.wordnest.util.ValidationException
import com.wordnest.util.WordStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import java.time.Instant
import java.util.UUID

/** Kết quả lưu có kiểm tra phiên bản câu ví dụ do AI sinh vào Room (009 — T019). */
sealed interface ExampleSaveResult {
    data class Saved(val example: String, val updatedAt: String) : ExampleSaveResult
    data object StaleOrModified : ExampleSaveResult
    data object RemovedOrForbidden : ExampleSaveResult
    data object SessionChanged : ExampleSaveResult
    data class InvalidInput(val message: String) : ExampleSaveResult
}

/** Giao diện nhỏ gọn cho luồng học lưu ví dụ AI an toàn mà không phụ thuộc cứng vào Room trong unit test. */
fun interface WordExampleSaver {
    suspend fun saveGeneratedExampleIfUnchanged(
        wordId: String,
        expectedUserId: String,
        expectedSessionGeneration: Long?,
        expectedTerm: String,
        expectedMeaning: String,
        expectedExample: String?,
        expectedUpdatedAt: String,
        newExample: String,
    ): ExampleSaveResult
}

/**
 * Repository cho các nghiệp vụ Từ vựng:
 *  - F04: Thêm từ vào Tổ
 *  - F05: Sửa, xóa mềm từ
 *  - F06: Xem danh sách từ trong 1 Tổ (có thể lọc theo status)
 *  - F07 (phần Từ): Tìm kiếm từ trong 1 Tổ hoặc toàn bộ Tổ của user
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WordRepository(
    private val wordDao: WordDao,
    private val deckDao: DeckDao,
    private val nowProvider: () -> String = DateTimeUtil::nowIso,
    private val todayProvider: () -> String = DateTimeUtil::todayDate,
    private val activeSession: StateFlow<ReadySession?>? = null,
    private val database: AppDatabase? = null,
) : WordExampleSaver {

    /** F06: Danh sách từ trong Tổ */
    fun observeWordsByDeck(deckId: String, statusFilter: String? = null): Flow<List<Word>> =
        scopedDeck(deckId, emptyList()) { if (statusFilter.isNullOrBlank()) {
            wordDao.observeWordsByDeck(deckId)
        } else {
            wordDao.observeWordsByStatus(deckId, statusFilter)
        } }

    fun observeWordById(wordId: String): Flow<Word?> =
        scoped(null) { lease ->
            wordDao.observeById(wordId).flatMapLatest { word ->
                if (word == null) flowOf(null) else deckDao.observeById(word.deckId).map { deck ->
                    word.takeIf { deck != null && owns(deck.userId, lease) }
                }
            }
        }

    suspend fun getWordById(wordId: String): Word? {
        val lease = activeSession?.value
        if (!valid(lease)) return null
        val word = wordDao.getById(wordId) ?: return null
        val deck = deckDao.getById(word.deckId) ?: return null
        return word.takeIf { owns(deck.userId, lease) }
    }

    /** Thống kê cấp độ đàn chim toàn hệ thống của User (cho màn Home / Thống kê) */
    fun observeCountByUserAndStatus(userId: String, status: String): Flow<Int> =
        scoped(0) { lease -> if (owns(userId, lease)) wordDao.observeCountByUserAndStatus(userId, status) else flowOf(0) }

    fun observeTotalWordCountByUser(userId: String): Flow<Int> =
        scoped(0) { lease -> if (owns(userId, lease)) wordDao.observeTotalWordCountByUser(userId) else flowOf(0) }

    fun observeDueCountByUser(userId: String): Flow<Int> =
        scoped(0) { lease -> if (owns(userId, lease)) wordDao.observeDueCountByUser(userId, todayProvider()) else flowOf(0) }

    /** F07: Tìm kiếm từ trong 1 Tổ */
    fun observeSearchInDeck(deckId: String, keyword: String): Flow<List<Word>> {
        val trimmed = keyword.trim()
        return scopedDeck(deckId, emptyList()) { if (trimmed.isEmpty()) {
            wordDao.observeWordsByDeck(deckId)
        } else {
            wordDao.observeSearchInDeck(deckId, Validation.escapeLike(trimmed))
        } }
    }

    /** F07: Tìm kiếm toàn cục mọi từ của user */
    fun observeSearchAllWords(userId: String, keyword: String): Flow<List<Word>> {
        val trimmed = keyword.trim()
        return scoped(emptyList()) { lease ->
            if (owns(userId, lease)) wordDao.observeSearchAllWords(userId, Validation.escapeLike(trimmed))
            else flowOf(emptyList())
        }
    }

    /** F07 (T048): Tìm kiếm toàn cục kèm thông tin Tổ chứa từ (`WordWithDeck`); từ khoá rỗng trả danh sách rỗng. */
    fun observeSearchAllWordsWithDeck(userId: String, keyword: String): Flow<List<WordWithDeck>> {
        val trimmed = keyword.trim()
        if (trimmed.isEmpty()) return flowOf(emptyList())
        return scoped(emptyList()) { lease ->
            if (owns(userId, lease)) wordDao.observeSearchAllWordsWithDeck(userId, Validation.escapeLike(trimmed))
            else flowOf(emptyList())
        }
    }

    /** F04: Thêm từ mới */
    suspend fun addWord(
        deckId: String,
        term: String,
        meaning: String,
        phonetic: String? = null,
        example: String? = null,
        note: String? = null
    ): Result<Word> = safeCall {
        val lease = captureLease()
        Validation.validateWordInput(term, meaning, phonetic, example, note)
        val owner = requireDeckAccess(deckId, lease)
        val cleanTerm = term.trim()
        val cleanMeaning = meaning.trim()
        val cleanPhonetic = phonetic?.trim()?.takeIf { it.isNotEmpty() }
        val cleanExample = example?.trim()?.takeIf { it.isNotEmpty() }
        val cleanNote = note?.trim()?.takeIf { it.isNotEmpty() }

        if (wordDao.existsByTerm(deckId, cleanTerm, excludeId = null)) {
            throw ValidationException("Từ “$cleanTerm” đã có trong Tổ này. Hãy nhập từ khác hoặc sửa từ hiện có.")
        }

        val now = nowProvider()
        val word = Word(
            wordId = UUID.randomUUID().toString(),
            deckId = deckId,
            term = cleanTerm,
            meaning = cleanMeaning,
            phonetic = cleanPhonetic,
            example = cleanExample,
            note = cleanNote,
            status = WordStatus.EGG.storage,
            correctStreak = 0,
            wrongCount = 0,
            intervalDays = 0,
            nextReviewAt = todayProvider(), // sẵn sàng ôn ngay hôm nay
            lastReviewedAt = null,
            createAt = now,
            updatedAt = now,
            deleted = false
        )
        requireAccess(owner, lease)
        wordDao.insert(word)
        word
    }

    /** F05: Sửa nội dung từ (giữ nguyên tiến độ học, cập nhật updated_at) */
    suspend fun updateWord(
        word: Word,
        newTerm: String,
        newMeaning: String,
        newPhonetic: String?,
        newExample: String?,
        newNote: String? = word.note
    ): Result<Word> = safeCall {
        val lease = captureLease()
        Validation.validateWordInput(newTerm, newMeaning, newPhonetic, newExample, newNote)
        val existing = wordDao.getById(word.wordId)
            ?: throw NoSuchElementException("Không tìm thấy từ này. Hãy quay lại danh sách từ.")
        val owner = requireDeckAccess(existing.deckId, lease)

        val cleanTerm = newTerm.trim()
        val cleanMeaning = newMeaning.trim()
        val cleanPhonetic = newPhonetic?.trim()?.takeIf { it.isNotEmpty() }
        val cleanExample = newExample?.trim()?.takeIf { it.isNotEmpty() }
        val cleanNote = newNote?.trim()?.takeIf { it.isNotEmpty() }

        if (wordDao.existsByTerm(existing.deckId, cleanTerm, excludeId = existing.wordId)) {
            throw ValidationException("Từ “$cleanTerm” đã có trong Tổ này. Hãy nhập từ khác hoặc sửa từ hiện có.")
        }

        val updated = existing.copy(
            term = cleanTerm,
            meaning = cleanMeaning,
            phonetic = cleanPhonetic,
            example = cleanExample,
            note = cleanNote,
            updatedAt = nowProvider()
        )
        requireAccess(owner, lease)
        wordDao.update(updated)
        updated
    }

    /** AI2 / F14: Cập nhật câu ví dụ (không đổi status hay last_reviewed_at, có cập nhật updated_at). */
    suspend fun updateExample(wordId: String, example: String): Result<Unit> = safeCall {
        val lease = captureLease()
        val existing = wordDao.getById(wordId)
            ?: throw NoSuchElementException("Không tìm thấy từ này. Hãy quay lại danh sách từ.")
        val owner = requireDeckAccess(existing.deckId, lease)
        val trimmed = example.trim()
        if (trimmed.length > Constants.MAX_WORD_EXAMPLE_LENGTH) {
            throw ValidationException(
                "Câu ví dụ tối đa ${Constants.MAX_WORD_EXAMPLE_LENGTH} ký tự. Hãy rút ngắn rồi lưu lại."
            )
        }
        val cleanExample = trimmed.takeIf { it.isNotEmpty() }
        val updatedAt = nowProvider()
        requireAccess(owner, lease)
        val updatedRows = wordDao.updateExample(wordId, cleanExample, updatedAt)
        if (updatedRows == 0) {
            throw NoSuchElementException("Không tìm thấy từ này. Hãy quay lại danh sách từ.")
        }
    }

    /**
     * 009 (T019): Lưu câu ví dụ tiếng Anh hoàn chỉnh do AI sinh vào `Word.example` với kiểm tra phiên bản nguyên tử:
     * - Từ chối chuỗi rỗng, quá độ dài, còn chứa `___` hoặc không khớp [ExampleHole.replace] với `expectedTerm`.
     * - Xác minh phiên tài khoản/generation, quyền sở hữu Tổ còn hoạt động và khớp `term`, `meaning`, `example`, `updated_at`
     *   trong cùng giao dịch để tuyệt đối không ghi đè ví dụ người dùng vừa sửa và không chạm bất kỳ cột SRS nào.
     */
    override suspend fun saveGeneratedExampleIfUnchanged(
        wordId: String,
        expectedUserId: String,
        expectedSessionGeneration: Long?,
        expectedTerm: String,
        expectedMeaning: String,
        expectedExample: String?,
        expectedUpdatedAt: String,
        newExample: String,
    ): ExampleSaveResult {
        val cleanExample = newExample.trim()
        if (cleanExample.isEmpty()) {
            return ExampleSaveResult.InvalidInput("Câu ví dụ không được để trống.")
        }
        if (cleanExample.length > Constants.MAX_WORD_EXAMPLE_LENGTH) {
            return ExampleSaveResult.InvalidInput(
                "Câu ví dụ tối đa ${Constants.MAX_WORD_EXAMPLE_LENGTH} ký tự.",
            )
        }
        if (cleanExample.contains(ExampleHole.HOLE) ||
            (cleanExample.startsWith("{") && cleanExample.endsWith("}"))
        ) {
            return ExampleSaveResult.InvalidInput("Câu ví dụ cần là câu tiếng Anh hoàn chỉnh, không lưu JSON hoặc chỗ trống.")
        }
        if (ExampleHole.replace(cleanExample, expectedTerm) == null) {
            return ExampleSaveResult.InvalidInput("Câu ví dụ không khớp với từ vựng hiện tại.")
        }
        if (!matchesExpectedSession(expectedUserId, expectedSessionGeneration)) {
            return ExampleSaveResult.SessionChanged
        }

        val normalizedExpectedExample = expectedExample?.trim()?.takeIf { it.isNotEmpty() }

        val performWrite: suspend () -> ExampleSaveResult = {
            if (!matchesExpectedSession(expectedUserId, expectedSessionGeneration)) {
                throw SessionInvalidatedAbort()
            }
            val currentWord = wordDao.getActiveWordForUser(wordId, expectedUserId)
            if (currentWord == null) {
                ExampleSaveResult.RemovedOrForbidden
            } else {
                val nextUpdatedAt = computeMonotonicUpdatedAt(currentWord.updatedAt)
                val updatedRows = wordDao.updateExampleIfUnchanged(
                    wordId = wordId,
                    userId = expectedUserId,
                    expectedTerm = expectedTerm,
                    expectedMeaning = expectedMeaning,
                    expectedExample = normalizedExpectedExample,
                    expectedUpdatedAt = expectedUpdatedAt,
                    newExample = cleanExample,
                    updatedAt = nextUpdatedAt,
                )
                if (!matchesExpectedSession(expectedUserId, expectedSessionGeneration)) {
                    throw SessionInvalidatedAbort()
                }
                if (updatedRows == 1) {
                    ExampleSaveResult.Saved(example = cleanExample, updatedAt = nextUpdatedAt)
                } else {
                    ExampleSaveResult.StaleOrModified
                }
            }
        }

        return try {
            val db = database
            if (db != null) {
                db.withTransaction { performWrite() }
            } else {
                performWrite()
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: SessionInvalidatedAbort) {
            ExampleSaveResult.SessionChanged
        }
    }

    private fun matchesExpectedSession(expectedUserId: String, expectedGeneration: Long?): Boolean {
        if (expectedUserId.isBlank()) return false
        val sessions = activeSession ?: return true
        val current = sessions.value ?: return false
        if (current.uid != expectedUserId) return false
        if (expectedGeneration != null && current.generation != expectedGeneration) return false
        return true
    }

    private fun computeMonotonicUpdatedAt(previousUpdatedAt: String): String {
        val nowRaw = nowProvider()
        val nowInstant = runCatching { Instant.parse(nowRaw) }.getOrNull()
        val prevInstant = runCatching { Instant.parse(previousUpdatedAt) }.getOrNull()
        if (nowInstant != null && prevInstant != null && !nowInstant.isAfter(prevInstant)) {
            return prevInstant.plusMillis(1).toString()
        }
        return nowRaw
    }

    private class SessionInvalidatedAbort : RuntimeException()

    /** F05: Xóa mềm từ (tuân thủ hợp đồng Firestore FB3) */
    suspend fun deleteWord(wordId: String): Result<Unit> = safeCall {
        val lease = captureLease()
        val existing = wordDao.getById(wordId)
            ?: throw NoSuchElementException("Không tìm thấy từ này. Hãy quay lại danh sách từ.")
        val owner = requireDeckAccess(existing.deckId, lease)
        val updatedAt = nowProvider()
        requireAccess(owner, lease)
        wordDao.softDelete(wordId, updatedAt)
    }

    private fun captureLease(): ReadySession? = activeSession?.value.also {
        check(valid(it)) { "Vui lòng đăng nhập lại để tiếp tục." }
    }

    private fun valid(lease: ReadySession?): Boolean = activeSession == null ||
        (lease != null && activeSession.value == lease)

    private fun owns(uid: String, lease: ReadySession?): Boolean = valid(lease) &&
        (activeSession == null || lease?.uid == uid)

    private fun requireAccess(uid: String, lease: ReadySession?) {
        check(owns(uid, lease)) { "Tài khoản đã thay đổi. Hãy mở lại danh sách từ." }
    }

    private suspend fun requireDeckAccess(deckId: String, lease: ReadySession?): String {
        val deck = deckDao.getById(deckId)
            ?: throw NoSuchElementException("Tổ này không còn tồn tại. Hãy quay lại danh sách Tổ.")
        requireAccess(deck.userId, lease)
        return deck.userId
    }

    private fun <T> scoped(empty: T, source: (ReadySession?) -> Flow<T>): Flow<T> {
        val sessions = activeSession ?: return source(null)
        val lease = sessions.value
        return sessions.flatMapLatest { current ->
            if (lease != null && current == lease) source(lease).map { if (valid(lease)) it else empty }
            else flowOf(empty)
        }
    }

    private fun <T> scopedDeck(deckId: String, empty: T, source: () -> Flow<T>): Flow<T> =
        scoped(empty) { lease ->
            deckDao.observeById(deckId).flatMapLatest { deck ->
                if (deck != null && owns(deck.userId, lease)) source() else flowOf(empty)
            }
        }

    private inline fun <T> safeCall(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        Result.failure(t)
    }
}
