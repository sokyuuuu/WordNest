package com.wordnest.data.repository

import android.util.Log
import androidx.room.withTransaction
import com.wordnest.data.catalog.OfficialDeckCatalogContract
import com.wordnest.data.catalog.OfficialDeckCatalogValidator
import com.wordnest.data.catalog.OfficialDeckDto
import com.wordnest.data.catalog.OfficialDeckValidationResult
import com.wordnest.data.catalog.OfficialDeckWordDto
import com.wordnest.data.local.AppDatabase
import com.wordnest.data.local.entity.Deck
import com.wordnest.data.local.entity.User
import com.wordnest.data.local.entity.Word
import com.wordnest.util.Constants
import com.wordnest.util.Validation
import com.wordnest.util.WordStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

data class CloneWordPlan(
    val wordId: String,
    val word: OfficialDeckWordDto,
)

/**
 * Ảnh chụp bất biến của một lần xác nhận thêm Bộ Tổ mẫu (contracts/clone-transaction.md).
 * Toàn bộ UUID, uid, epoch, thời điểm UTC và ngày địa phương được chụp cố định lúc người dùng xác nhận.
 */
data class CloneRequest(
    val plannedDeckId: String,
    val userId: String,
    val authEpoch: Long,
    val createdAtUtc: String,
    val todayLocalDate: String,
    val deckName: String,
    val snapshot: OfficialDeckDto,
    val wordPlans: List<CloneWordPlan>,
)

/**
 * Tham chiếu nhỏ lưu trong SavedStateHandle để đối chiếu kết quả đã commit sau khi dựng lại màn hình.
 * Không chứa credential, token hoặc payload danh sách từ lớn.
 */
data class PendingCloneReference(
    val plannedDeckId: String,
    val userId: String,
    val createdAtUtc: String,
)

data class CloneUserProfile(
    val email: String? = null,
    val displayName: String? = null,
)

fun interface CloneSessionValidator {
    fun isSessionValid(expectedUserId: String, expectedEpoch: Long): Boolean
}

/** Giao diện nhỏ giúp ViewModel dễ kiểm thử bằng cloner giả có barrier (T018/T032). */
interface PresetDeckCloner {
    fun buildRequest(
        snapshot: OfficialDeckDto,
        requestedName: String,
        userId: String,
        authEpoch: Long,
        confirmedAt: Instant,
        zoneId: ZoneId,
    ): CloneRequest

    suspend fun clone(request: CloneRequest): CloneResult

    suspend fun lookupCommittedPending(reference: PendingCloneReference): String?
}

sealed interface CloneResult {
    data class Created(val deckId: String) : CloneResult
    data class AlreadyCreated(val deckId: String) : CloneResult
    data class NameConflict(val message: String = NAME_CONFLICT_MESSAGE) : CloneResult
    data object AccountChanged : CloneResult
    data class InvalidCatalog(val message: String = INVALID_CATALOG_MESSAGE) : CloneResult
    data class StorageFailure(val code: String, val message: String = STORAGE_FAILURE_MESSAGE) : CloneResult

    companion object {
        const val NAME_CONFLICT_MESSAGE =
            "Bạn đã có Tổ mang tên này. Hãy đổi tên rồi thêm lại."
        const val INVALID_CATALOG_MESSAGE =
            "Bộ Tổ này chưa dùng được. Hãy chọn bộ khác hoặc thử tải lại."
        const val EMPTY_CATALOG_MESSAGE =
            "Bộ Tổ này chưa có từ để thêm."
        const val STORAGE_FAILURE_MESSAGE =
            "Chưa thêm được Tổ. Hãy thử lại."
    }
}

/**
 * Repository sao chép Bộ Tổ mẫu vào dữ liệu cá nhân trong một transaction Room nguyên tử (D3–D5):
 * - Chỉ ghi Room, không nhận Firebase client và không gọi Cloud trong transaction.
 * - Ensure User row bằng `insertIfAbsent` (không REPLACE User).
 * - Kiểm tên trùng (`existsByName`) và chèn Tổ + toàn bộ từ bằng ABORT trong cùng transaction.
 * - Mọi từ mới bắt đầu ở `egg`, counters = 0, `nextReviewAt = today`, `lastReviewedAt = null`; không tạo StudyHistory.
 */
class PresetDeckCloneRepository internal constructor(
    private val database: AppDatabase,
    private val sessionValidator: CloneSessionValidator,
    private val userProfileProvider: (String) -> CloneUserProfile? = { null },
    private val uuidGenerator: () -> String = { UUID.randomUUID().toString() },
    private val beforeInsertWordsHook: (suspend () -> Unit)? = null,
    private val beforeCommitHook: (suspend () -> Unit)? = null,
    private val wordInsertOverride: (suspend (List<Word>) -> Unit)? = null,
) : PresetDeckCloner {
    constructor(
        database: AppDatabase,
        sessionValidator: CloneSessionValidator,
        userProfileProvider: (String) -> CloneUserProfile? = { null },
        uuidGenerator: () -> String = { UUID.randomUUID().toString() },
    ) : this(
        database = database,
        sessionValidator = sessionValidator,
        userProfileProvider = userProfileProvider,
        uuidGenerator = uuidGenerator,
        beforeInsertWordsHook = null,
        beforeCommitHook = null,
        wordInsertOverride = null,
    )

    private val deckDao = database.deckDao()
    private val wordDao = database.wordDao()
    private val userDao = database.userDao()

    private val lockRegistryMutex = Mutex()
    private val requestLocks = mutableMapOf<String, Mutex>()

    override fun buildRequest(
        snapshot: OfficialDeckDto,
        requestedName: String,
        userId: String,
        authEpoch: Long,
        confirmedAt: Instant,
        zoneId: ZoneId,
    ): CloneRequest {
        val plannedDeckId = generateSafeUuid()
        val createdAtUtc = confirmedAt.toString()
        val todayLocalDate = confirmedAt.atZone(zoneId).toLocalDate().format(DateTimeFormatter.ISO_LOCAL_DATE)
        val wordPlans = snapshot.words.map { word ->
            CloneWordPlan(
                wordId = generateSafeUuid(),
                word = word,
            )
        }
        return CloneRequest(
            plannedDeckId = plannedDeckId,
            userId = userId,
            authEpoch = authEpoch,
            createdAtUtc = createdAtUtc,
            todayLocalDate = todayLocalDate,
            deckName = requestedName.trim(),
            snapshot = snapshot,
            wordPlans = wordPlans,
        )
    }

    /**
     * Tra cứu thuần chỉ đọc (không ghi/không khôi phục Tổ đã xóa mềm) cho pending reference sau khi restore màn hình.
     */
    override suspend fun lookupCommittedPending(reference: PendingCloneReference): String? {
        if (reference.plannedDeckId.isBlank() || reference.userId.isBlank() || reference.createdAtUtc.isBlank()) {
            return null
        }
        val existing = deckDao.getByIdIncludingDeleted(reference.plannedDeckId) ?: return null
        if (existing.deleted) return null
        return if (existing.userId == reference.userId && existing.createAt == reference.createdAtUtc) {
            existing.deckId
        } else {
            null
        }
    }

    override suspend fun clone(request: CloneRequest): CloneResult {
        currentCoroutineContext().ensureActive()

        if (!sessionValidator.isSessionValid(request.userId, request.authEpoch)) {
            return CloneResult.AccountChanged
        }

        val validationError = preValidateRequest(request)
        if (validationError != null) {
            return validationError
        }

        val requestMutex = lockRegistryMutex.withLock {
            requestLocks.getOrPut(request.plannedDeckId) { Mutex() }
        }

        return try {
            requestMutex.withLock {
                executeCloneTransaction(request)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: AccountChangedAbort) {
            CloneResult.AccountChanged
        } catch (t: Throwable) {
            val code = classifyStorageError(t)
            runCatching { Log.e(TAG, "Clone thất bại (code=$code, deckId=${request.plannedDeckId})", t) }
            CloneResult.StorageFailure(code = code)
        }
    }

    private suspend fun executeCloneTransaction(request: CloneRequest): CloneResult {
        val cleanName = request.deckName.trim()
        val cleanDescription = request.snapshot.description.trim().ifEmpty { null }

        return database.withTransaction {
            currentCoroutineContext().ensureActive()
            if (!sessionValidator.isSessionValid(request.userId, request.authEpoch)) {
                throw AccountChangedAbort()
            }

            // Kiểm đối chiếu idempotence theo plannedDeckId trước mọi thao tác ghi; tuyệt đối không REPLACE.
            val existing = deckDao.getByIdIncludingDeleted(request.plannedDeckId)
            if (existing != null) {
                if (!existing.deleted &&
                    existing.userId == request.userId &&
                    existing.createAt == request.createdAtUtc
                ) {
                    return@withTransaction CloneResult.AlreadyCreated(existing.deckId)
                }
                return@withTransaction CloneResult.StorageFailure(code = "PK_CONFLICT")
            }

            // Bảo đảm dòng User cho đúng uid bằng insertIfAbsent (không REPLACE User).
            ensureUserRow(request.userId, request.createdAtUtc)

            // Kiểm tên trùng trong các Tổ đang hoạt động của cùng uid (trim + ignoreCase).
            if (deckDao.existsByName(request.userId, cleanName, excludeId = null)) {
                return@withTransaction CloneResult.NameConflict()
            }

            val newDeck = Deck(
                deckId = request.plannedDeckId,
                userId = request.userId,
                nameDeck = cleanName,
                description = cleanDescription,
                createAt = request.createdAtUtc,
                icon = request.snapshot.icon,
                color = request.snapshot.color,
                updatedAt = request.createdAtUtc,
                deleted = false,
            )

            val newWords = request.wordPlans.map { plan ->
                Word(
                    wordId = plan.wordId,
                    deckId = request.plannedDeckId,
                    term = plan.word.term.trim(),
                    meaning = plan.word.meaning.trim(),
                    phonetic = plan.word.phonetic?.trim()?.ifEmpty { null },
                    example = plan.word.example?.trim()?.ifEmpty { null },
                    note = plan.word.note?.trim()?.ifEmpty { null },
                    status = WordStatus.EGG.storage,
                    correctStreak = 0,
                    wrongCount = 0,
                    intervalDays = 0,
                    nextReviewAt = request.todayLocalDate,
                    lastReviewedAt = null,
                    createAt = request.createdAtUtc,
                    updatedAt = request.createdAtUtc,
                    deleted = false,
                )
            }

            deckDao.insertNewDeck(newDeck)
            beforeInsertWordsHook?.invoke()
            if (wordInsertOverride != null) {
                wordInsertOverride.invoke(newWords)
            } else {
                wordDao.insertNewWords(newWords)
            }

            beforeCommitHook?.invoke()
            currentCoroutineContext().ensureActive()
            if (!sessionValidator.isSessionValid(request.userId, request.authEpoch)) {
                throw AccountChangedAbort()
            }

            CloneResult.Created(newDeck.deckId)
        }
    }

    private suspend fun ensureUserRow(userId: String, createdAtUtc: String) {
        if (userDao.getById(userId) != null) return
        val profile = userProfileProvider(userId)
        val preferredEmail = profile?.email?.trim()?.takeIf { it.isNotEmpty() && userDao.getByEmail(it) == null }
        val fallbackEmail = if (userId == Constants.DEFAULT_USER_ID) {
            "guest@wordnest.local"
        } else {
            "$userId@wordnest.local"
        }
        val finalEmail = preferredEmail
            ?: if (userDao.getByEmail(fallbackEmail) == null) fallbackEmail else "${UUID.randomUUID()}@wordnest.local"
        val displayName = profile?.displayName?.trim()?.takeIf { it.isNotEmpty() }
            ?: if (userId == Constants.DEFAULT_USER_ID) "Khách" else null

        userDao.insertIfAbsent(
            User(
                userId = userId,
                email = finalEmail,
                displayName = displayName,
                isActive = true,
                createAt = createdAtUtc,
            ),
        )
    }

    private fun preValidateRequest(request: CloneRequest): CloneResult? {
        if (request.userId.isBlank()) {
            return CloneResult.AccountChanged
        }
        if (request.plannedDeckId.isBlank() ||
            request.plannedDeckId.startsWith(OfficialDeckCatalogContract.BUNDLED_ID_PREFIX) ||
            request.plannedDeckId in OfficialDeckCatalogContract.SEED_DECK_IDS
        ) {
            return CloneResult.InvalidCatalog()
        }
        if (Validation.validateDeckName(request.deckName) != null) {
            return CloneResult.InvalidCatalog()
        }
        if (runCatching { Instant.parse(request.createdAtUtc) }.isFailure) {
            return CloneResult.InvalidCatalog()
        }
        if (runCatching { LocalDate.parse(request.todayLocalDate, DateTimeFormatter.ISO_LOCAL_DATE) }.isFailure) {
            return CloneResult.InvalidCatalog()
        }

        val validatedSnapshot = OfficialDeckCatalogValidator.validateDto(
            deck = request.snapshot,
            requireVisibleTrue = true,
        )
        if (validatedSnapshot !is OfficialDeckValidationResult.Valid) {
            return CloneResult.InvalidCatalog()
        }
        if (request.snapshot.words.isEmpty()) {
            return CloneResult.InvalidCatalog(CloneResult.EMPTY_CATALOG_MESSAGE)
        }
        if (request.wordPlans.size != request.snapshot.words.size) {
            return CloneResult.InvalidCatalog()
        }

        val seenWordIds = HashSet<String>(request.wordPlans.size)
        for (plan in request.wordPlans) {
            if (plan.wordId.isBlank() ||
                plan.wordId in OfficialDeckCatalogContract.SEED_BASIC_WORD_IDS ||
                plan.wordId == request.plannedDeckId ||
                !seenWordIds.add(plan.wordId)
            ) {
                return CloneResult.InvalidCatalog()
            }
        }
        return null
    }

    private fun generateSafeUuid(): String {
        var candidate = uuidGenerator()
        while (candidate.isBlank() ||
            candidate.startsWith(OfficialDeckCatalogContract.BUNDLED_ID_PREFIX) ||
            candidate in OfficialDeckCatalogContract.SEED_DECK_IDS ||
            candidate in OfficialDeckCatalogContract.SEED_BASIC_WORD_IDS
        ) {
            candidate = UUID.randomUUID().toString()
        }
        return candidate
    }

    private fun classifyStorageError(error: Throwable): String {
        val name = error::class.java.simpleName
        return when {
            name.contains("SQLiteConstraint", ignoreCase = true) -> "SQLITE_CONSTRAINT"
            name.contains("SQLite", ignoreCase = true) -> "SQLITE_ERROR"
            else -> "STORAGE_ERROR"
        }
    }

    private class AccountChangedAbort : RuntimeException("Session epoch changed before commit")

    private companion object {
        const val TAG = "PresetDeckCloneRepo"
    }
}
