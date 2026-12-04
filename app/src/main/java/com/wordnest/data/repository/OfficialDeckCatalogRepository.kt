package com.wordnest.data.repository

import android.util.Log
import com.google.firebase.firestore.FirebaseFirestoreException
import com.wordnest.data.catalog.CatalogFallbackReason
import com.wordnest.data.catalog.CatalogSnapshot
import com.wordnest.data.catalog.CatalogSource
import com.wordnest.data.catalog.OfficialDeckCatalogContract
import com.wordnest.data.catalog.OfficialDeckCatalogSource
import com.wordnest.data.catalog.OfficialDeckCatalogValidator
import com.wordnest.data.catalog.OfficialDeckDto
import com.wordnest.data.catalog.OfficialDeckValidationResult
import com.wordnest.data.seed.BundledOfficialDeckCatalog
import com.wordnest.util.Constants
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Clock

/**
 * Repository đọc danh mục Bộ Tổ có sẵn (D1):
 * - Tài khoản đã xác thực: ưu tiên nguồn trực tuyến [remoteSource] với giới hạn chờ [remoteTimeoutMs] (5 giây).
 * - Khách / chưa xác thực / lỗi quyền / lỗi mạng / timeout / danh mục trực tuyến rỗng hoặc toàn bộ lỗi:
 *   trả nguồn tích hợp [bundledDecksProvider] kèm lý do và thông báo dễ hiểu.
 * - Không trộn bộ trực tuyến với bộ tích hợp; ném tiếp [CancellationException].
 */
class OfficialDeckCatalogRepository(
    private val remoteSource: OfficialDeckCatalogSource? = null,
    private val bundledDecksProvider: () -> List<OfficialDeckDto> = BundledOfficialDeckCatalog::catalogDecks,
    private val isAuthenticatedProvider: (String) -> Boolean = { uid ->
        uid.isNotBlank() && uid != Constants.DEFAULT_USER_ID
    },
    private val clock: Clock = Clock.systemUTC(),
    private val remoteTimeoutMs: Long = OfficialDeckCatalogContract.REMOTE_TIMEOUT_MS,
) {

    suspend fun load(userId: String, forceRefresh: Boolean = false): CatalogSnapshot {
        val now = clock.instant()
        if (userId.isBlank() ||
            userId == Constants.DEFAULT_USER_ID ||
            !isAuthenticatedProvider(userId) ||
            remoteSource == null
        ) {
            return bundledSnapshot(
                loadedAt = now,
                reason = CatalogFallbackReason.GUEST_OR_UNAUTHENTICATED,
                warningMessage = OfficialDeckCatalogContract.BUNDLED_FALLBACK_WARNING,
            )
        }

        val outcome = try {
            val fetched = withTimeoutOrNull(remoteTimeoutMs) {
                remoteSource.fetchVisible()
            }
            if (fetched == null) {
                RemoteOutcome.Timeout
            } else {
                RemoteOutcome.Success(fetched.decks, fetched.droppedInvalidCount)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val reason = mapFailureReason(t)
            logDiagnostic("load(forceRefresh=$forceRefresh) fallback=$reason", t)
            RemoteOutcome.Error(reason)
        }

        return when (outcome) {
            RemoteOutcome.Timeout -> {
                logDiagnostic("load(forceRefresh=$forceRefresh) timeout=${remoteTimeoutMs}ms", null)
                bundledSnapshot(
                    loadedAt = clock.instant(),
                    reason = CatalogFallbackReason.TIMEOUT,
                    warningMessage = OfficialDeckCatalogContract.BUNDLED_FALLBACK_WARNING,
                )
            }

            is RemoteOutcome.Error -> bundledSnapshot(
                loadedAt = clock.instant(),
                reason = outcome.reason,
                warningMessage = OfficialDeckCatalogContract.BUNDLED_FALLBACK_WARNING,
            )

            is RemoteOutcome.Success -> {
                var dropped = outcome.droppedInvalidCount
                val validRemoteDecks = buildList {
                    for (deck in outcome.decks) {
                        when (val checked = OfficialDeckCatalogValidator.validateDto(deck, requireVisibleTrue = true)) {
                            is OfficialDeckValidationResult.Valid -> add(checked.deck)
                            is OfficialDeckValidationResult.Invalid -> {
                                dropped++
                                logDiagnostic("Loại bộ remote lỗi deckId=${checked.deckId}: ${checked.reason}", null)
                            }
                        }
                    }
                }
                val sorted = OfficialDeckCatalogValidator.sortDecks(validRemoteDecks)
                if (sorted.isNotEmpty()) {
                    CatalogSnapshot(
                        source = CatalogSource.REMOTE,
                        decks = sorted,
                        loadedAt = clock.instant(),
                        warningMessage = null,
                        fallbackReason = null,
                        droppedInvalidCount = dropped,
                    )
                } else {
                    val reason = if (dropped > 0) {
                        CatalogFallbackReason.ALL_INVALID_REMOTE
                    } else {
                        CatalogFallbackReason.EMPTY_REMOTE
                    }
                    bundledSnapshot(
                        loadedAt = clock.instant(),
                        reason = reason,
                        warningMessage = OfficialDeckCatalogContract.BUNDLED_FALLBACK_WARNING,
                        droppedInvalidCount = dropped,
                    )
                }
            }
        }
    }

    private fun bundledSnapshot(
        loadedAt: java.time.Instant,
        reason: CatalogFallbackReason,
        warningMessage: String?,
        droppedInvalidCount: Int = 0,
    ): CatalogSnapshot {
        val validBundled = bundledDecksProvider().mapNotNull { deck ->
            when (val res = OfficialDeckCatalogValidator.validateDto(deck, requireVisibleTrue = true)) {
                is OfficialDeckValidationResult.Valid -> res.deck
                is OfficialDeckValidationResult.Invalid -> {
                    logDiagnostic("Bộ bundled lỗi deckId=${res.deckId}: ${res.reason}", null)
                    null
                }
            }
        }
        return CatalogSnapshot(
            source = CatalogSource.BUNDLED,
            decks = OfficialDeckCatalogValidator.sortDecks(validBundled),
            loadedAt = loadedAt,
            warningMessage = warningMessage,
            fallbackReason = reason,
            droppedInvalidCount = droppedInvalidCount,
        )
    }

    private fun mapFailureReason(t: Throwable): CatalogFallbackReason {
        val firestoreEx = t as? FirebaseFirestoreException ?: t.cause as? FirebaseFirestoreException
        if (firestoreEx != null) {
            return when (firestoreEx.code) {
                FirebaseFirestoreException.Code.PERMISSION_DENIED -> CatalogFallbackReason.PERMISSION_DENIED
                FirebaseFirestoreException.Code.UNAUTHENTICATED -> CatalogFallbackReason.GUEST_OR_UNAUTHENTICATED
                FirebaseFirestoreException.Code.FAILED_PRECONDITION -> CatalogFallbackReason.INDEX_OR_PRECONDITION
                FirebaseFirestoreException.Code.UNAVAILABLE,
                FirebaseFirestoreException.Code.DEADLINE_EXCEEDED -> CatalogFallbackReason.NETWORK_UNAVAILABLE
                else -> CatalogFallbackReason.UNKNOWN_ERROR
            }
        }
        return CatalogFallbackReason.UNKNOWN_ERROR
    }

    private fun logDiagnostic(message: String, error: Throwable?) {
        runCatching {
            if (error != null) Log.w(TAG, message, error) else Log.w(TAG, message)
        }
    }

    private sealed interface RemoteOutcome {
        data class Success(
            val decks: List<OfficialDeckDto>,
            val droppedInvalidCount: Int,
        ) : RemoteOutcome

        data object Timeout : RemoteOutcome
        data class Error(val reason: CatalogFallbackReason) : RemoteOutcome
    }

    private companion object {
        const val TAG = "OfficialDeckCatalogRepo"
    }
}
