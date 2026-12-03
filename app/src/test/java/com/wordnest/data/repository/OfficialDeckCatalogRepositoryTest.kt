package com.wordnest.data.repository

import com.google.firebase.firestore.FirebaseFirestoreException
import com.wordnest.data.catalog.CatalogFallbackReason
import com.wordnest.data.catalog.CatalogSource
import com.wordnest.data.catalog.OfficialDeckCatalogContract
import com.wordnest.data.catalog.OfficialDeckCatalogSource
import com.wordnest.data.catalog.OfficialDeckDto
import com.wordnest.data.catalog.OfficialDeckWordDto
import com.wordnest.data.catalog.RemoteCatalogFetchResult
import com.wordnest.util.Constants
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OfficialDeckCatalogRepositoryTest {

    private val fixedClock = Clock.fixed(Instant.parse("2026-12-03T10:00:00Z"), ZoneOffset.UTC)

    private fun remoteDeck(
        id: String = "remote-1",
        name: String = "TOEIC 600",
        category: String = "TOEIC",
        order: Int = 1,
        visible: Boolean = true,
        words: List<OfficialDeckWordDto> = listOf(
            OfficialDeckWordDto(term = "invoice", meaning = "hóa đơn", sampleStatus = "egg"),
        ),
        wordCount: Int = words.size,
    ) = OfficialDeckDto(
        deckId = id,
        name = name,
        description = "Bộ từ trực tuyến",
        category = category,
        icon = "briefcase",
        color = "mint",
        version = "v1",
        visible = visible,
        order = order,
        wordCount = wordCount,
        words = words,
        createdAt = Instant.parse("2026-12-01T00:00:00Z"),
        updatedAt = Instant.parse("2026-12-02T00:00:00Z"),
        createdBy = "admin",
        updatedBy = "admin",
    )

    @Test
    fun authenticatedUser_prefersRemoteAndDoesNotMixBundledDecks() = runTest {
        var remoteCalls = 0
        val source = object : OfficialDeckCatalogSource {
            override suspend fun fetchVisible(): RemoteCatalogFetchResult {
                remoteCalls++
                return RemoteCatalogFetchResult(
                    decks = listOf(
                        remoteDeck(id = "r-b", name = "Bộ B", order = 2),
                        remoteDeck(id = "r-a", name = "Bộ A", order = 1),
                    ),
                )
            }
        }
        val repo = OfficialDeckCatalogRepository(remoteSource = source, clock = fixedClock)

        val snapshot = repo.load("real-user-1")

        assertEquals(1, remoteCalls)
        assertEquals(CatalogSource.REMOTE, snapshot.source)
        assertNull(snapshot.warningMessage)
        assertNull(snapshot.fallbackReason)
        assertEquals(listOf("r-a", "r-b"), snapshot.decks.map { it.deckId })
        assertTrue(snapshot.decks.none { it.deckId.startsWith(OfficialDeckCatalogContract.BUNDLED_ID_PREFIX) })
    }

    @Test
    fun guestOrUnauthenticated_returnsBundledImmediatelyWithoutCallingRemote() = runTest {
        var remoteCalls = 0
        val source = object : OfficialDeckCatalogSource {
            override suspend fun fetchVisible(): RemoteCatalogFetchResult {
                remoteCalls++
                error("Remote must not be queried for guest")
            }
        }
        val repo = OfficialDeckCatalogRepository(
            remoteSource = source,
            isAuthenticatedProvider = { uid -> uid != Constants.DEFAULT_USER_ID && uid != "unauth" },
            clock = fixedClock,
        )

        val guestSnap = repo.load(Constants.DEFAULT_USER_ID)
        val unauthSnap = repo.load("unauth")

        assertEquals(0, remoteCalls)
        assertEquals(CatalogSource.BUNDLED, guestSnap.source)
        assertEquals(5, guestSnap.decks.size)
        assertEquals(44, guestSnap.decks.sumOf { it.words.size })
        assertEquals(CatalogFallbackReason.GUEST_OR_UNAUTHENTICATED, guestSnap.fallbackReason)

        assertEquals(CatalogSource.BUNDLED, unauthSnap.source)
        assertEquals(CatalogFallbackReason.GUEST_OR_UNAUTHENTICATED, unauthSnap.fallbackReason)
    }

    @Test
    fun remoteTimeout5s_fallsBackToBundledUsingVirtualClock() = runTest {
        val hangingSource = object : OfficialDeckCatalogSource {
            override suspend fun fetchVisible(): RemoteCatalogFetchResult {
                delay(10_000L)
                return RemoteCatalogFetchResult(listOf(remoteDeck()))
            }
        }
        val repo = OfficialDeckCatalogRepository(
            remoteSource = hangingSource,
            clock = fixedClock,
            remoteTimeoutMs = 5_000L,
        )

        val deferred = async { repo.load("real-user-1") }
        advanceTimeBy(4_999L)
        runCurrent()
        assertFalse("Should still be waiting before 5s timeout", deferred.isCompleted)

        advanceTimeBy(1L)
        runCurrent()
        assertTrue("Should complete with bundled fallback right at 5s", deferred.isCompleted)

        val snapshot = deferred.await()
        assertEquals(CatalogSource.BUNDLED, snapshot.source)
        assertEquals(CatalogFallbackReason.TIMEOUT, snapshot.fallbackReason)
        assertEquals(OfficialDeckCatalogContract.BUNDLED_FALLBACK_WARNING, snapshot.warningMessage)
        assertEquals(5, snapshot.decks.size)
        assertEquals(44, snapshot.decks.sumOf { it.words.size })
    }

    @Test
    fun permissionDeniedAndPreconditionErrors_fallbackToBundledWithTypedReason() = runTest {
        val permRepo = OfficialDeckCatalogRepository(
            remoteSource = object : OfficialDeckCatalogSource {
                override suspend fun fetchVisible(): RemoteCatalogFetchResult {
                    throw FirebaseFirestoreException("denied", FirebaseFirestoreException.Code.PERMISSION_DENIED)
                }
            },
            clock = fixedClock,
        )
        val permSnap = permRepo.load("real-user-1")
        assertEquals(CatalogSource.BUNDLED, permSnap.source)
        assertEquals(CatalogFallbackReason.PERMISSION_DENIED, permSnap.fallbackReason)
        assertNotNull(permSnap.warningMessage)
        assertFalse(permSnap.warningMessage!!.contains("PERMISSION_DENIED"))

        val indexRepo = OfficialDeckCatalogRepository(
            remoteSource = object : OfficialDeckCatalogSource {
                override suspend fun fetchVisible(): RemoteCatalogFetchResult {
                    throw FirebaseFirestoreException("missing index", FirebaseFirestoreException.Code.FAILED_PRECONDITION)
                }
            },
            clock = fixedClock,
        )
        val indexSnap = indexRepo.load("real-user-1")
        assertEquals(CatalogSource.BUNDLED, indexSnap.source)
        assertEquals(CatalogFallbackReason.INDEX_OR_PRECONDITION, indexSnap.fallbackReason)
        assertFalse(indexSnap.warningMessage!!.contains("firebase deploy"))
    }

    @Test
    fun emptyOrAllInvalidRemote_fallsBackToBundled() = runTest {
        val emptyRepo = OfficialDeckCatalogRepository(
            remoteSource = object : OfficialDeckCatalogSource {
                override suspend fun fetchVisible(): RemoteCatalogFetchResult =
                    RemoteCatalogFetchResult(emptyList(), droppedInvalidCount = 0)
            },
            clock = fixedClock,
        )
        val emptySnap = emptyRepo.load("real-user-1")
        assertEquals(CatalogSource.BUNDLED, emptySnap.source)
        assertEquals(CatalogFallbackReason.EMPTY_REMOTE, emptySnap.fallbackReason)
        assertEquals(5, emptySnap.decks.size)

        val allInvalidRepo = OfficialDeckCatalogRepository(
            remoteSource = object : OfficialDeckCatalogSource {
                override suspend fun fetchVisible(): RemoteCatalogFetchResult =
                    RemoteCatalogFetchResult(
                        decks = listOf(
                            remoteDeck(id = "hidden", visible = false),
                            remoteDeck(id = "bad-count", wordCount = 99),
                        ),
                        droppedInvalidCount = 1,
                    )
            },
            clock = fixedClock,
        )
        val invalidSnap = allInvalidRepo.load("real-user-1")
        assertEquals(CatalogSource.BUNDLED, invalidSnap.source)
        assertEquals(CatalogFallbackReason.ALL_INVALID_REMOTE, invalidSnap.fallbackReason)
        assertEquals(3, invalidSnap.droppedInvalidCount)
    }

    @Test
    fun externalCancellation_isRethrownAndNotConvertedToBundledFallback() = runTest {
        val started = CompletableDeferred<Unit>()
        val source = object : OfficialDeckCatalogSource {
            override suspend fun fetchVisible(): RemoteCatalogFetchResult {
                started.complete(Unit)
                CompletableDeferred<Unit>().await()
                return RemoteCatalogFetchResult(emptyList())
            }
        }
        val repo = OfficialDeckCatalogRepository(remoteSource = source, clock = fixedClock)

        var caughtCancellation = false
        val job = async {
            try {
                repo.load("real-user-1")
            } catch (ce: CancellationException) {
                caughtCancellation = true
                throw ce
            }
        }
        started.await()
        job.cancel()
        runCatching { job.await() }
        assertTrue(caughtCancellation)
    }
}
