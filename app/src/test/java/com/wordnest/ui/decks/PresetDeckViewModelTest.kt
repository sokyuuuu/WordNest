package com.wordnest.ui.decks

import androidx.lifecycle.SavedStateHandle
import com.wordnest.data.auth.ReadySession
import com.wordnest.data.catalog.CatalogSource
import com.wordnest.data.catalog.OfficialDeckCatalogSource
import com.wordnest.data.catalog.OfficialDeckDto
import com.wordnest.data.catalog.OfficialDeckWordDto
import com.wordnest.data.catalog.RemoteCatalogFetchResult
import com.wordnest.data.repository.CloneRequest
import com.wordnest.data.repository.CloneResult
import com.wordnest.data.repository.CloneWordPlan
import com.wordnest.data.repository.OfficialDeckCatalogRepository
import com.wordnest.data.repository.PendingCloneReference
import com.wordnest.data.repository.PresetDeckCloner
import com.wordnest.util.Constants
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

@OptIn(ExperimentalCoroutinesApi::class)
class PresetDeckViewModelTest {

    private val dispatcher = StandardTestDispatcher()
    private var nowInstant: Instant = Instant.parse("2026-12-03T10:00:00Z")
    private val mutableClock = object : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId?): Clock = this
        override fun instant(): Instant = nowInstant
    }

    private class FakeCloner : PresetDeckCloner {
        var buildCount = 0
        var cloneCalls = 0
        val receivedRequests = mutableListOf<CloneRequest>()
        var cloneHandler: suspend (CloneRequest) -> CloneResult = { req -> CloneResult.Created(req.plannedDeckId) }
        var lookupHandler: suspend (PendingCloneReference) -> String? = { null }

        override fun buildRequest(
            snapshot: OfficialDeckDto,
            requestedName: String,
            userId: String,
            authEpoch: Long,
            confirmedAt: Instant,
            zoneId: ZoneId,
        ): CloneRequest {
            buildCount++
            val deckId = "planned-deck-$buildCount"
            return CloneRequest(
                plannedDeckId = deckId,
                userId = userId,
                authEpoch = authEpoch,
                createdAtUtc = confirmedAt.toString(),
                todayLocalDate = confirmedAt.atZone(zoneId).toLocalDate().format(DateTimeFormatter.ISO_LOCAL_DATE),
                deckName = requestedName.trim(),
                snapshot = snapshot,
                wordPlans = snapshot.words.mapIndexed { idx, w ->
                    CloneWordPlan(wordId = "planned-word-$buildCount-$idx", word = w)
                },
            )
        }

        override suspend fun clone(request: CloneRequest): CloneResult {
            cloneCalls++
            receivedRequests.add(request)
            return cloneHandler(request)
        }

        override suspend fun lookupCommittedPending(reference: PendingCloneReference): String? =
            lookupHandler(reference)
    }

    private class FakeRemoteSource(
        var handler: suspend () -> RemoteCatalogFetchResult = { RemoteCatalogFetchResult(emptyList()) },
    ) : OfficialDeckCatalogSource {
        var fetchCalls = 0
        override suspend fun fetchVisible(): RemoteCatalogFetchResult {
            fetchCalls++
            return handler()
        }
    }

    private fun sampleRemoteDeck(
        id: String,
        name: String,
        category: String,
        order: Int,
        version: String = "v1",
        words: List<OfficialDeckWordDto> = listOf(
            OfficialDeckWordDto("invoice", "hóa đơn", "/ˈɪnvɔɪs/", "Send the invoice.", "Ghi chú", "egg"),
        ),
    ) = OfficialDeckDto(
        deckId = id,
        name = name,
        description = "Mô tả $name",
        category = category,
        icon = "briefcase",
        color = "mint",
        version = version,
        visible = true,
        order = order,
        wordCount = words.size,
        words = words,
        createdAt = Instant.parse("2026-12-01T00:00:00Z"),
        updatedAt = Instant.parse("2026-12-02T00:00:00Z"),
        createdBy = "admin",
        updatedBy = "admin",
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        nowInstant = Instant.parse("2026-12-03T10:00:00Z")
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun offlineGuest_loadsFiveBundledDecks_setsAddingSynchronouslyBeforeLaunch_andConsumesEventOnce() = runTest(dispatcher) {
        val sessions = MutableStateFlow<ReadySession?>(ReadySession(Constants.DEFAULT_USER_ID, 1L))
        val remoteSource = FakeRemoteSource { error("Must not call remote for guest") }
        val catalogRepo = OfficialDeckCatalogRepository(remoteSource = remoteSource, clock = mutableClock)
        val cloner = FakeCloner()
        val gate = CompletableDeferred<CloneResult>()
        cloner.cloneHandler = { gate.await() }

        val vm = PresetDeckViewModel(
            catalogRepository = catalogRepo,
            cloner = cloner,
            activeSession = sessions,
            savedStateHandle = SavedStateHandle(),
            clock = mutableClock,
            zoneIdProvider = { ZoneOffset.UTC },
        )
        advanceUntilIdle()

        val ready = vm.uiState.value.catalogStatus as CatalogLoadStatus.Ready
        assertEquals(CatalogSource.BUNDLED, ready.snapshot.source)
        assertEquals(5, ready.snapshot.decks.size)
        assertEquals(44, ready.snapshot.decks.sumOf { it.words.size })
        assertEquals(0, remoteSource.fetchCalls)

        vm.openPreview("bundled:deck-travel")
        assertEquals("Du lịch", vm.uiState.value.preview?.draftName)

        // Gọi confirm -> Adding PHẢI được đặt đồng bộ ngay trước khi coroutine chạy!
        vm.confirmAddSelectedDeck()
        assertEquals(AddUiState.Adding, vm.uiState.value.addState)
        assertEquals(0, cloner.cloneCalls) // coroutine chưa chạy tới cloner

        // Nhấn đúp trước khi coroutine đầu kịp chạy -> phải bị chặn hoàn toàn
        vm.confirmAddSelectedDeck()
        runCurrent()
        assertEquals(1, cloner.cloneCalls)

        val expectedDeckId = cloner.receivedRequests.single().plannedDeckId
        gate.complete(CloneResult.Created(expectedDeckId))
        advanceUntilIdle()

        val added = vm.uiState.value.addState as AddUiState.Added
        assertEquals(expectedDeckId, added.deckId)

        // Tiêu thụ sự kiện điều hướng chỉ thành công đúng 1 lần
        assertTrue(vm.consumeAddedEvent(expectedDeckId))
        assertFalse(vm.consumeAddedEvent(expectedDeckId))
        assertEquals(AddUiState.Idle, vm.uiState.value.addState)
        assertNull(vm.uiState.value.preview)
    }

    @Test
    fun filteringAndRetry_keepSnapshotOrder_zeroExtraRemoteCallsOnFilter_andNeverAutoAdd() = runTest(dispatcher) {
        val sessions = MutableStateFlow<ReadySession?>(ReadySession("user-1", 1L))
        var remoteOnline = false
        val remoteSource = FakeRemoteSource {
            if (!remoteOnline) throw RuntimeException("Offline")
            RemoteCatalogFetchResult(
                decks = listOf(
                    sampleRemoteDeck("r-toeic", "TOEIC 600", "TOEIC", order = 2),
                    sampleRemoteDeck("r-ielts", "IELTS Pro", "IELTS", order = 1),
                ),
            )
        }
        val catalogRepo = OfficialDeckCatalogRepository(remoteSource = remoteSource, clock = mutableClock)
        val cloner = FakeCloner()

        val vm = PresetDeckViewModel(
            catalogRepository = catalogRepo,
            cloner = cloner,
            activeSession = sessions,
            savedStateHandle = SavedStateHandle(),
            clock = mutableClock,
            zoneIdProvider = { ZoneOffset.UTC },
        )
        advanceUntilIdle()
        assertEquals(1, remoteSource.fetchCalls)
        assertEquals(CatalogSource.BUNDLED, (vm.uiState.value.catalogStatus as CatalogLoadStatus.Ready).snapshot.source)

        // Lọc TOEIC trên bộ bundled (không có TOEIC) -> danh sách lọc rỗng, không gọi mạng thêm
        vm.selectCategory("TOEIC")
        assertTrue(vm.uiState.value.filteredDecks.isEmpty())
        assertEquals(1, remoteSource.fetchCalls)

        // Bỏ lọc -> đủ 5 bộ bundled
        vm.clearCategoryFilter()
        assertEquals(5, vm.uiState.value.filteredDecks.size)
        assertEquals(1, remoteSource.fetchCalls)

        // Mở preview bộ bundled rồi mạng trở lại và bấm thử tải lại -> chuyển sang REMOTE, đóng preview cũ, không tự clone
        vm.openPreview("bundled:deck-travel")
        remoteOnline = true
        vm.retryLoadCatalog()
        advanceUntilIdle()

        assertEquals(2, remoteSource.fetchCalls)
        val newReady = vm.uiState.value.catalogStatus as CatalogLoadStatus.Ready
        assertEquals(CatalogSource.REMOTE, newReady.snapshot.source)
        assertEquals(listOf("r-ielts", "r-toeic"), vm.uiState.value.filteredDecks.map { it.deckId })
        assertNull("Preview from old source must be cleared when deck ID not in new snapshot", vm.uiState.value.preview)
        assertEquals(0, cloner.cloneCalls)

        // Lọc IELTS trên remote snapshot -> không gọi mạng thêm
        vm.selectCategory("IELTS")
        assertEquals(listOf("r-ielts"), vm.uiState.value.filteredDecks.map { it.deckId })
        assertEquals(2, remoteSource.fetchCalls)
    }

    @Test
    fun nameConflictAndEmptyDeck_showInlineOrTypedError_keepPreviewAndAllowRetry() = runTest(dispatcher) {
        val sessions = MutableStateFlow<ReadySession?>(ReadySession("user-1", 1L))
        val emptyDeck = sampleRemoteDeck("r-empty", "Bộ rỗng", "Cơ bản", order = 1, words = emptyList())
        val travelDeck = sampleRemoteDeck("r-travel", "Du lịch", "Chủ đề", order = 2)
        val remoteSource = FakeRemoteSource {
            RemoteCatalogFetchResult(listOf(emptyDeck, travelDeck))
        }
        val catalogRepo = OfficialDeckCatalogRepository(remoteSource = remoteSource, clock = mutableClock)
        val cloner = FakeCloner()
        cloner.cloneHandler = { req ->
            if (req.deckName.equals("Du lịch", ignoreCase = true)) {
                CloneResult.NameConflict()
            } else {
                CloneResult.Created(req.plannedDeckId)
            }
        }

        val vm = PresetDeckViewModel(
            catalogRepository = catalogRepo,
            cloner = cloner,
            activeSession = sessions,
            savedStateHandle = SavedStateHandle(),
            clock = mutableClock,
            zoneIdProvider = { ZoneOffset.UTC },
        )
        advanceUntilIdle()

        // Bộ 0 từ xem được nhưng không clone được
        vm.openPreview("r-empty")
        assertFalse(vm.uiState.value.preview!!.deck.canClone)
        vm.confirmAddSelectedDeck()
        advanceUntilIdle()
        assertEquals(0, cloner.cloneCalls)
        assertTrue(vm.uiState.value.addState is AddUiState.Error)
        vm.clearAddError()

        // Bộ Du lịch bị trùng tên -> giữ preview, báo lỗi tên tại chỗ
        vm.openPreview("r-travel")
        vm.updateDraftName(" du lịch ")
        vm.confirmAddSelectedDeck()
        advanceUntilIdle()

        assertNotNull(vm.uiState.value.preview)
        assertEquals(" du lịch ", vm.uiState.value.preview!!.draftName)
        assertEquals(CloneResult.NAME_CONFLICT_MESSAGE, vm.uiState.value.preview!!.nameError)
        assertEquals(AddUiState.Idle, vm.uiState.value.addState)

        // Đổi tên khác -> xóa lỗi và thêm thành công
        vm.updateDraftName("Du lịch mùa hè")
        assertNull(vm.uiState.value.preview!!.nameError)
        vm.confirmAddSelectedDeck()
        advanceUntilIdle()

        assertTrue(vm.uiState.value.addState is AddUiState.Added)
        assertEquals("Du lịch mùa hè", cloner.receivedRequests.last().deckName)
    }

    @Test
    fun savedStateRestore_sameUidRestoresFilterPreviewAndCommittedPendingWithoutReplayingClone() = runTest(dispatcher) {
        val sessions = MutableStateFlow<ReadySession?>(ReadySession("user-a", 1L))
        val catalogRepo = OfficialDeckCatalogRepository(remoteSource = null, clock = mutableClock)
        val cloner = FakeCloner()

        // Giả lập SavedStateHandle còn giữ filter + preview + draftName sau khi xoay/dựng lại
        val savedState = SavedStateHandle(
            mapOf(
                PresetDeckViewModel.KEY_OWNER_UID to "user-a",
                PresetDeckViewModel.KEY_SELECTED_TAB to DeckCreateTab.PRESET.name,
                PresetDeckViewModel.KEY_SELECTED_CATEGORY to "Chủ đề",
                PresetDeckViewModel.KEY_SELECTED_DECK_ID to "bundled:deck-travel",
                PresetDeckViewModel.KEY_SELECTED_DECK_VERSION to "v1",
                PresetDeckViewModel.KEY_DRAFT_NAME to "Du lịch mùa hè",
            ),
        )
        val vmRestored = PresetDeckViewModel(
            catalogRepository = catalogRepo,
            cloner = cloner,
            activeSession = sessions,
            savedStateHandle = savedState,
            clock = mutableClock,
            zoneIdProvider = { ZoneOffset.UTC },
        )
        advanceUntilIdle()

        assertEquals(DeckCreateTab.PRESET, vmRestored.uiState.value.selectedTab)
        assertEquals("Chủ đề", vmRestored.uiState.value.selectedCategory)
        assertEquals("bundled:deck-travel", vmRestored.uiState.value.preview?.deck?.deckId)
        assertEquals("Du lịch mùa hè", vmRestored.uiState.value.preview?.draftName)
        assertEquals(0, cloner.cloneCalls)

        // Giả lập khôi phục sau khi commit đã xong nhưng UI chưa kịp điều hướng -> chỉ tra DB, KHÔNG chạy lại clone!
        val pendingState = SavedStateHandle(
            mapOf(
                PresetDeckViewModel.KEY_OWNER_UID to "user-a",
                PresetDeckViewModel.KEY_PENDING_DECK_ID to "committed-uuid-99",
                PresetDeckViewModel.KEY_PENDING_USER_ID to "user-a",
                PresetDeckViewModel.KEY_PENDING_CREATED_AT to "2026-12-03T10:00:00Z",
            ),
        )
        val clonerWithCommitted = FakeCloner().apply {
            lookupHandler = { ref -> if (ref.plannedDeckId == "committed-uuid-99") "committed-uuid-99" else null }
        }
        val vmPending = PresetDeckViewModel(
            catalogRepository = catalogRepo,
            cloner = clonerWithCommitted,
            activeSession = sessions,
            savedStateHandle = pendingState,
            clock = mutableClock,
            zoneIdProvider = { ZoneOffset.UTC },
        )
        advanceUntilIdle()

        assertEquals(0, clonerWithCommitted.cloneCalls)
        val added = vmPending.uiState.value.addState as AddUiState.Added
        assertEquals("committed-uuid-99", added.deckId)
        assertTrue(vmPending.consumeAddedEvent("committed-uuid-99"))
        assertFalse(vmPending.consumeAddedEvent("committed-uuid-99"))
    }

    @Test
    fun accountSwitch_cancelsPendingAdd_clearsSavedState_andNeverLeaksOldResultToNewUid() = runTest(dispatcher) {
        val sessions = MutableStateFlow<ReadySession?>(ReadySession("user-a", 1L))
        val catalogRepo = OfficialDeckCatalogRepository(remoteSource = null, clock = mutableClock)
        val cloneStarted = CompletableDeferred<Unit>()
        val releaseClone = CompletableDeferred<CloneResult>()
        val cloner = FakeCloner().apply {
            cloneHandler = { req ->
                cloneStarted.complete(Unit)
                releaseClone.await()
            }
        }
        val savedState = SavedStateHandle()

        val vm = PresetDeckViewModel(
            catalogRepository = catalogRepo,
            cloner = cloner,
            activeSession = sessions,
            savedStateHandle = savedState,
            clock = mutableClock,
            zoneIdProvider = { ZoneOffset.UTC },
        )
        advanceUntilIdle()

        vm.selectTab(DeckCreateTab.PRESET)
        vm.selectCategory("IELTS")
        vm.openPreview("bundled:deck-ielts")
        vm.updateDraftName("IELTS riêng của A")
        vm.confirmAddSelectedDeck()
        runCurrent()
        cloneStarted.await()

        // Đổi sang user-b khi clone của user-a đang chạy (kể cả khi commit của A hoàn tất sau đó)
        sessions.value = ReadySession("user-b", 2L)
        releaseClone.complete(CloneResult.Created("deck-of-a"))
        advanceUntilIdle()

        assertEquals(DeckCreateTab.MANUAL, vm.uiState.value.selectedTab)
        assertNull(vm.uiState.value.selectedCategory)
        assertNull(vm.uiState.value.preview)
        assertEquals(AddUiState.Idle, vm.uiState.value.addState)
        assertFalse(vm.consumeAddedEvent("deck-of-a"))
        assertEquals("user-b", savedState.get<String>(PresetDeckViewModel.KEY_OWNER_UID))
        assertNull(savedState.get<String>(PresetDeckViewModel.KEY_DRAFT_NAME))
    }

    @Test
    fun midnightConfirmation_usesConfirmationTimeNotScreenOpenTime() = runTest(dispatcher) {
        nowInstant = Instant.parse("2026-12-03T16:59:50Z") // 23:59:50 ngày 03/12 giờ VN
        val sessions = MutableStateFlow<ReadySession?>(ReadySession("user-a", 1L))
        val catalogRepo = OfficialDeckCatalogRepository(remoteSource = null, clock = mutableClock)
        val cloner = FakeCloner()

        val vm = PresetDeckViewModel(
            catalogRepository = catalogRepo,
            cloner = cloner,
            activeSession = sessions,
            savedStateHandle = SavedStateHandle(),
            clock = mutableClock,
            zoneIdProvider = { ZoneId.of("Asia/Ho_Chi_Minh") },
        )
        advanceUntilIdle()

        vm.openPreview("bundled:deck-travel")
        // Người dùng chờ qua nửa đêm (00:00:05 ngày 04/12 giờ VN) rồi mới bấm Thêm
        nowInstant = Instant.parse("2026-12-03T17:00:05Z")
        vm.confirmAddSelectedDeck()
        advanceUntilIdle()

        val req = cloner.receivedRequests.single()
        assertEquals("2026-12-04", req.todayLocalDate)
        assertEquals("2026-12-03T17:00:05Z", req.createdAtUtc)
    }
}
