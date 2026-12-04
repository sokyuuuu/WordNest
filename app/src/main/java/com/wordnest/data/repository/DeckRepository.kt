package com.wordnest.data.repository

import androidx.room.withTransaction
import com.wordnest.data.analytics.AnalyticsLogger
import com.wordnest.data.auth.ReadySession
import com.wordnest.data.local.AppDatabase
import com.wordnest.data.local.dao.DeckDao
import com.wordnest.data.local.dao.DeckWithStats
import com.wordnest.data.local.dao.DeckWithWords
import com.wordnest.data.local.entity.Deck
import com.wordnest.data.local.entity.DeckStyle
import com.wordnest.data.study.SrsDuePolicy
import com.wordnest.util.DateTimeUtil
import com.wordnest.util.Validation
import com.wordnest.util.ValidationException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import java.time.LocalDate
import java.util.UUID

/**
 * Repository cho các nghiệp vụ Tổ từ:
 *  - F01: Tạo Tổ (kiểm tên + ghi nằm trong cùng transaction [database] để chống race với clone 005)
 *  - F02: Sửa, xóa mềm Tổ (kèm toàn bộ từ con)
 *  - F03: Xem danh sách Tổ kèm tổng từ & số từ đến hạn
 *  - F07 (phần Tổ): Tìm kiếm Tổ theo tên / mô tả
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DeckRepository(
    private val deckDao: DeckDao,
    private val database: AppDatabase,
    private val nowProvider: () -> String = DateTimeUtil::nowIso,
    private val todayProvider: () -> String = DateTimeUtil::todayDate,
    private val activeSession: StateFlow<ReadySession?>? = null,
    private val dayFlow: StateFlow<LocalDate>? = null,
) {

    private fun todayStringFlow(): Flow<String> =
        dayFlow?.map(SrsDuePolicy::formatLocalDate) ?: flowOf(todayProvider())

    /** F03: Danh sách Tổ kèm thống kê (tự cập nhật khi đổi ngày qua nửa đêm). */
    fun observeDecksWithStats(userId: String): Flow<List<DeckWithStats>> =
        scoped(emptyList()) { session ->
            if (owns(userId, session)) {
                todayStringFlow().flatMapLatest { today -> deckDao.observeDecksWithStats(userId, today) }
            } else {
                flowOf(emptyList())
            }
        }

    /** Thống kê chi tiết của 1 Tổ (tự cập nhật khi đổi ngày). */
    fun observeDeckWithStats(deckId: String): Flow<DeckWithStats?> =
        scoped(null) { session ->
            todayStringFlow().flatMapLatest { today ->
                deckDao.observeDeckWithStatsById(deckId, today).map { it?.takeIf { owns(it.deck.userId, session) } }
            }
        }

    fun observeDeckById(deckId: String): Flow<Deck?> =
        scoped(null) { session -> deckDao.observeById(deckId).map { it?.takeIf { owns(it.userId, session) } } }

    fun observeDeckWithWords(deckId: String): Flow<DeckWithWords?> =
        scoped(null) { session ->
            deckDao.observeDeckWithWords(deckId).map { it?.takeIf { owns(it.deck.userId, session) } }
        }

    suspend fun getDeckById(deckId: String): Deck? {
        val lease = activeSession?.value
        if (!valid(lease)) return null
        return deckDao.getById(deckId)?.takeIf { owns(it.userId, lease) }
    }

    /** F07: Tìm kiếm Tổ (nếu keyword rỗng trả về toàn bộ như F03; tự cập nhật theo ngày). */
    fun observeSearchDecks(userId: String, keyword: String): Flow<List<DeckWithStats>> {
        val trimmed = keyword.trim()
        return scoped(emptyList()) { session ->
            if (!owns(userId, session)) {
                flowOf(emptyList())
            } else if (trimmed.isEmpty()) {
                todayStringFlow().flatMapLatest { today -> deckDao.observeDecksWithStats(userId, today) }
            } else {
                todayStringFlow().flatMapLatest { today ->
                    deckDao.observeSearchDecks(userId, Validation.escapeLike(trimmed), today)
                }
            }
        }
    }

    /** F01: Tạo Tổ mới — kiểm tên và chèn nguyên tử trong transaction cùng [database] singleton. */
    suspend fun createDeck(
        userId: String,
        name: String,
        description: String? = null,
        icon: String = DeckStyle.DEFAULT_ICON,
        color: String = DeckStyle.DEFAULT_COLOR,
    ): Result<Deck> = safeCall {
        val lease = captureLease()
        requireAccess(userId, lease)
        Validation.validateDeckInput(name, description, icon, color)
        val cleanName = name.trim()
        val cleanDesc = description?.trim()?.takeIf { it.isNotEmpty() }

        val deck = database.withTransaction {
            requireAccess(userId, lease)
            if (deckDao.existsByName(userId, cleanName, excludeId = null)) {
                throw ValidationException("Tên Tổ “$cleanName” đã tồn tại. Hãy chọn tên khác rồi lưu lại.")
            }

            val now = nowProvider()
            val candidate = Deck(
                deckId = UUID.randomUUID().toString(),
                userId = userId,
                nameDeck = cleanName,
                description = cleanDesc,
                createAt = now,
                icon = icon,
                color = color,
                updatedAt = now,
                deleted = false,
            )
            requireAccess(userId, lease)
            deckDao.insertNewDeck(candidate)
            requireAccess(userId, lease)
            candidate
        }
        AnalyticsLogger.deckCreated()
        deck
    }

    /** F02: Sửa tên / mô tả / icon / color Tổ — kiểm tên và cập nhật nguyên tử trong transaction. */
    suspend fun updateDeck(
        deckId: String,
        userId: String,
        newName: String,
        newDescription: String?,
        newIcon: String? = null,
        newColor: String? = null,
    ): Result<Unit> = safeCall {
        val lease = captureLease()
        requireAccess(userId, lease)

        database.withTransaction {
            requireAccess(userId, lease)
            val existing = deckDao.getById(deckId)
                ?: throw NoSuchElementException("Không tìm thấy Tổ này. Hãy quay lại danh sách Tổ.")
            if (existing.userId != userId) throw IllegalStateException("Tổ này không thuộc tài khoản hiện tại.")
            requireAccess(existing.userId, lease)

            val resolvedIcon = newIcon ?: existing.icon
            val resolvedColor = newColor ?: existing.color
            Validation.validateDeckInput(newName, newDescription, resolvedIcon, resolvedColor)
            val cleanName = newName.trim()
            val cleanDesc = newDescription?.trim()?.takeIf { it.isNotEmpty() }

            if (deckDao.existsByName(userId, cleanName, excludeId = deckId)) {
                throw ValidationException("Tên Tổ “$cleanName” đã tồn tại. Hãy chọn tên khác rồi lưu lại.")
            }

            val updatedAt = nowProvider()
            requireAccess(existing.userId, lease)
            deckDao.updateInfo(deckId, cleanName, cleanDesc, resolvedIcon, resolvedColor, updatedAt)
            requireAccess(existing.userId, lease)
        }
    }

    /** F02: Xóa mềm Tổ và toàn bộ từ con (tuân thủ hợp đồng Firestore FB3) */
    suspend fun deleteDeck(deckId: String): Result<Unit> = safeCall {
        val lease = captureLease()
        val existing = deckDao.getById(deckId)
            ?: throw NoSuchElementException("Không tìm thấy Tổ này. Hãy quay lại danh sách Tổ.")
        val updatedAt = nowProvider()
        requireAccess(existing.userId, lease)
        deckDao.softDeleteWithWords(deckId, updatedAt)
    }

    private fun captureLease(): ReadySession? = activeSession?.value.also {
        check(valid(it)) { "Vui lòng đăng nhập lại để tiếp tục." }
    }

    private fun valid(lease: ReadySession?): Boolean = activeSession == null ||
        (lease != null && activeSession.value == lease)

    private fun owns(uid: String, lease: ReadySession?): Boolean = valid(lease) &&
        (activeSession == null || lease?.uid == uid)

    private fun requireAccess(uid: String, lease: ReadySession?) {
        check(owns(uid, lease)) { "Tài khoản đã thay đổi. Hãy mở lại Tổ." }
    }

    private fun <T> scoped(empty: T, source: (ReadySession?) -> Flow<T>): Flow<T> {
        val sessions = activeSession ?: return source(null)
        val lease = sessions.value
        return sessions.flatMapLatest { current ->
            if (lease != null && current == lease) source(lease).map { if (valid(lease)) it else empty }
            else flowOf(empty)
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
