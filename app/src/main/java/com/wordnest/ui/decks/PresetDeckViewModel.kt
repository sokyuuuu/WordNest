package com.wordnest.ui.decks

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.wordnest.data.auth.ReadySession
import com.wordnest.data.catalog.CatalogSnapshot
import com.wordnest.data.catalog.CatalogSource
import com.wordnest.data.catalog.OfficialDeckCatalogContract
import com.wordnest.data.catalog.OfficialDeckDto
import com.wordnest.data.repository.CloneResult
import com.wordnest.data.repository.OfficialDeckCatalogRepository
import com.wordnest.data.repository.PendingCloneReference
import com.wordnest.data.repository.PresetDeckCloner
import com.wordnest.util.Constants
import com.wordnest.util.Validation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Clock
import java.time.ZoneId

enum class DeckCreateTab {
    MANUAL,
    PRESET,
}

sealed interface CatalogLoadStatus {
    data object Loading : CatalogLoadStatus
    data class Ready(val snapshot: CatalogSnapshot) : CatalogLoadStatus
    data class Error(val message: String) : CatalogLoadStatus
}

data class PreviewState(
    val deck: OfficialDeckDto,
    val source: CatalogSource,
    val draftName: String,
    val nameError: String? = null,
)

sealed interface AddUiState {
    data object Idle : AddUiState
    data object Adding : AddUiState
    data class Added(
        val deckId: String,
        val ownerUid: String,
        val ownerEpoch: Long,
    ) : AddUiState
    data class Error(val message: String) : AddUiState
}

data class PresetDeckUiState(
    val selectedTab: DeckCreateTab = DeckCreateTab.MANUAL,
    val catalogStatus: CatalogLoadStatus = CatalogLoadStatus.Loading,
    val isRefreshing: Boolean = false,
    val selectedCategory: String? = null,
    val availableCategories: List<String> = OfficialDeckCatalogContract.CATEGORIES,
    val filteredDecks: List<OfficialDeckDto> = emptyList(),
    val preview: PreviewState? = null,
    val addState: AddUiState = AddUiState.Idle,
)

/**
 * ViewModel gắn vòng đời entry `deck/new` cho luồng Bộ Tổ có sẵn (005):
 * - Quan sát [activeSession] qua `collectLatest`: đổi uid hoặc đóng gate sẽ hủy tác vụ cũ, xóa preview/lọc/pending.
 * - Đặt [AddUiState.Adding] đồng bộ TRƯỚC khi launch coroutine để chặn nhấn đúp.
 * - Lưu định danh nhỏ (filter, selectedDeckId/version, draftName, pending reference) vào [SavedStateHandle];
 *   sau khôi phục chỉ tra kết quả đã commit, không bao giờ tự chạy lại clone.
 */
class PresetDeckViewModel(
    private val catalogRepository: OfficialDeckCatalogRepository,
    private val cloner: PresetDeckCloner,
    private val activeSession: StateFlow<ReadySession?>,
    private val savedStateHandle: SavedStateHandle,
    private val clock: Clock = Clock.systemUTC(),
    private val zoneIdProvider: () -> ZoneId = { ZoneId.systemDefault() },
) : ViewModel() {

    private val _uiState = MutableStateFlow(PresetDeckUiState())
    val uiState: StateFlow<PresetDeckUiState> = _uiState.asStateFlow()

    private var currentSession: ReadySession? = null
    private var addJob: Job? = null
    private var refreshJob: Job? = null

    init {
        viewModelScope.launch {
            activeSession.collectLatest { session ->
                handleSessionChanged(session)
            }
        }
    }

    private suspend fun handleSessionChanged(session: ReadySession?) {
        val previous = currentSession
        if (previous != null && previous != session) {
            addJob?.cancel()
            addJob = null
            refreshJob?.cancel()
            refreshJob = null
        }
        currentSession = session

        if (session == null) {
            clearSavedState()
            _uiState.value = PresetDeckUiState(
                catalogStatus = CatalogLoadStatus.Loading,
                addState = AddUiState.Idle,
            )
            return
        }

        val savedOwnerUid = savedStateHandle.get<String>(KEY_OWNER_UID)
        if (savedOwnerUid != null && savedOwnerUid != session.uid) {
            clearSavedState()
            savedStateHandle[KEY_OWNER_UID] = session.uid
            _uiState.value = PresetDeckUiState(
                catalogStatus = CatalogLoadStatus.Loading,
                addState = AddUiState.Idle,
            )
        } else {
            savedStateHandle[KEY_OWNER_UID] = session.uid
            val restoredTab = savedStateHandle.get<String>(KEY_SELECTED_TAB)
                ?.let { raw -> DeckCreateTab.entries.firstOrNull { it.name == raw } }
                ?: DeckCreateTab.MANUAL
            val restoredCategory = savedStateHandle.get<String>(KEY_SELECTED_CATEGORY)
                ?.takeIf { it in OfficialDeckCatalogContract.CATEGORIES }
            _uiState.update { state ->
                val clearedAdd = when (val add = state.addState) {
                    is AddUiState.Added -> if (add.ownerUid == session.uid && add.ownerEpoch == session.generation) add else AddUiState.Idle
                    AddUiState.Adding -> AddUiState.Idle
                    else -> AddUiState.Idle
                }
                state.copy(
                    selectedTab = restoredTab,
                    catalogStatus = CatalogLoadStatus.Loading,
                    isRefreshing = false,
                    selectedCategory = restoredCategory,
                    preview = null,
                    addState = clearedAdd,
                )
            }
            reconcilePendingCommit(session)
        }

        loadInitialCatalog(session)
    }

    private suspend fun reconcilePendingCommit(session: ReadySession) {
        val pendingDeckId = savedStateHandle.get<String>(KEY_PENDING_DECK_ID) ?: return
        val pendingUid = savedStateHandle.get<String>(KEY_PENDING_USER_ID)
        val pendingCreatedAt = savedStateHandle.get<String>(KEY_PENDING_CREATED_AT)
        val consumedDeckId = savedStateHandle.get<String>(KEY_CONSUMED_DECK_ID)

        if (pendingUid != session.uid || pendingCreatedAt.isNullOrBlank()) {
            clearPendingReference()
            return
        }

        val committedDeckId = try {
            cloner.lookupCommittedPending(
                PendingCloneReference(
                    plannedDeckId = pendingDeckId,
                    userId = pendingUid,
                    createdAtUtc = pendingCreatedAt,
                ),
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }

        clearPendingReference()

        if (activeSession.value != session) return

        if (committedDeckId != null && committedDeckId != consumedDeckId) {
            _uiState.update {
                it.copy(
                    preview = null,
                    addState = AddUiState.Added(
                        deckId = committedDeckId,
                        ownerUid = session.uid,
                        ownerEpoch = session.generation,
                    ),
                )
            }
        }
    }

    private suspend fun loadInitialCatalog(session: ReadySession) {
        val snapshot = try {
            catalogRepository.load(session.uid, forceRefresh = false)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            if (activeSession.value == session) {
                _uiState.update {
                    it.copy(
                        catalogStatus = CatalogLoadStatus.Error("Chưa tải được danh mục Bộ Tổ. Hãy thử tải lại."),
                        isRefreshing = false,
                        filteredDecks = emptyList(),
                    )
                }
            }
            return
        }

        if (activeSession.value != session) return

        val savedDeckId = savedStateHandle.get<String>(KEY_SELECTED_DECK_ID)
        val savedVersion = savedStateHandle.get<String>(KEY_SELECTED_DECK_VERSION)
        val savedDraftName = savedStateHandle.get<String>(KEY_DRAFT_NAME)

        _uiState.update { current ->
            val filtered = applyCategoryFilter(snapshot.decks, current.selectedCategory)
            val restoredPreview = if (current.addState is AddUiState.Added || savedDeckId == null) {
                null
            } else {
                val matched = snapshot.decks.firstOrNull { deck ->
                    deck.deckId == savedDeckId && (savedVersion == null || deck.version == savedVersion)
                }
                if (matched != null) {
                    PreviewState(
                        deck = matched,
                        source = snapshot.source,
                        draftName = savedDraftName ?: matched.name,
                        nameError = null,
                    )
                } else {
                    clearSavedPreviewSelection()
                    null
                }
            }

            current.copy(
                catalogStatus = CatalogLoadStatus.Ready(snapshot),
                isRefreshing = false,
                filteredDecks = filtered,
                preview = restoredPreview ?: current.preview,
            )
        }
    }

    fun selectTab(tab: DeckCreateTab) {
        if (_uiState.value.addState is AddUiState.Adding) return
        savedStateHandle[KEY_SELECTED_TAB] = tab.name
        _uiState.update { it.copy(selectedTab = tab) }
    }

    /** Lọc trên snapshot đã tải — tuyệt đối không truy vấn mạng theo từng lần chọn chủ đề (FR-005). */
    fun selectCategory(category: String?) {
        val normalized = category?.takeIf { it in OfficialDeckCatalogContract.CATEGORIES }
        savedStateHandle[KEY_SELECTED_CATEGORY] = normalized
        _uiState.update { current ->
            val allDecks = (current.catalogStatus as? CatalogLoadStatus.Ready)?.snapshot?.decks.orEmpty()
            current.copy(
                selectedCategory = normalized,
                filteredDecks = applyCategoryFilter(allDecks, normalized),
            )
        }
    }

    fun clearCategoryFilter() = selectCategory(null)

    fun openPreview(deckId: String) {
        val current = _uiState.value
        if (current.addState is AddUiState.Adding) return
        val snapshot = (current.catalogStatus as? CatalogLoadStatus.Ready)?.snapshot ?: return
        val deck = snapshot.decks.firstOrNull { it.deckId == deckId } ?: return

        savedStateHandle[KEY_SELECTED_DECK_ID] = deck.deckId
        savedStateHandle[KEY_SELECTED_DECK_VERSION] = deck.version
        savedStateHandle[KEY_DRAFT_NAME] = deck.name

        _uiState.update { state ->
            state.copy(
                preview = PreviewState(
                    deck = deck,
                    source = snapshot.source,
                    draftName = deck.name,
                    nameError = null,
                ),
                addState = if (state.addState is AddUiState.Error) AddUiState.Idle else state.addState,
            )
        }
    }

    fun dismissPreview() {
        val current = _uiState.value
        if (current.addState is AddUiState.Adding) return
        clearSavedPreviewSelection()
        _uiState.update { state ->
            state.copy(
                preview = null,
                addState = if (state.addState is AddUiState.Error) AddUiState.Idle else state.addState,
            )
        }
    }

    fun updateDraftName(input: String) {
        val currentPreview = _uiState.value.preview ?: return
        if (_uiState.value.addState is AddUiState.Adding) return

        val boundedName: String
        val inlineError: String?
        if (input.length <= Constants.MAX_DECK_NAME_LENGTH) {
            boundedName = input
            inlineError = null
        } else {
            boundedName = input.take(Constants.MAX_DECK_NAME_LENGTH)
            inlineError = "Tên Tổ tối đa ${Constants.MAX_DECK_NAME_LENGTH} ký tự. Hãy rút ngắn rồi lưu lại."
        }
        savedStateHandle[KEY_DRAFT_NAME] = boundedName
        _uiState.update { state ->
            val preview = state.preview ?: return@update state
            state.copy(
                preview = preview.copy(
                    draftName = boundedName,
                    nameError = inlineError,
                ),
            )
        }
    }

    /**
     * Chủ động thử tải lại danh mục trực tuyến:
     * - Giữ nguyên danh mục hiện có cho đến khi có kết quả mới.
     * - Không tự chọn hoặc tự thêm Tổ; không thay đổi snapshot đang trong quá trình clone.
     */
    fun retryLoadCatalog() {
        val session = activeSession.value ?: return
        val current = _uiState.value
        if (current.isRefreshing || current.catalogStatus is CatalogLoadStatus.Loading) return

        _uiState.update { it.copy(isRefreshing = true) }
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            try {
                val newSnapshot = catalogRepository.load(session.uid, forceRefresh = true)
                if (activeSession.value != session) return@launch

                _uiState.update { state ->
                    val filtered = applyCategoryFilter(newSnapshot.decks, state.selectedCategory)
                    val updatedPreview = reconcilePreviewAfterRefresh(state, newSnapshot)
                    state.copy(
                        catalogStatus = CatalogLoadStatus.Ready(newSnapshot),
                        isRefreshing = false,
                        filteredDecks = filtered,
                        preview = updatedPreview,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                if (activeSession.value == session) {
                    _uiState.update { it.copy(isRefreshing = false) }
                }
            }
        }
    }

    /**
     * Xác nhận thêm Tổ đang xem trước vào dữ liệu cá nhân:
     * - Đặt [AddUiState.Adding] đồng bộ TRƯỚC `launch` để khóa nhấn đúp (FR-012).
     * - Chụp uid, epoch, thời điểm UTC và ngày địa phương tại đúng lúc xác nhận (FR-008, FR-013).
     */
    fun confirmAddSelectedDeck() {
        val current = _uiState.value
        if (current.addState is AddUiState.Adding || current.addState is AddUiState.Added) return
        val preview = current.preview ?: return
        val session = activeSession.value ?: return

        if (!preview.deck.canClone) {
            _uiState.update { it.copy(addState = AddUiState.Error(CloneResult.EMPTY_CATALOG_MESSAGE)) }
            return
        }

        val nameError = Validation.validateDeckName(preview.draftName)
        if (nameError != null) {
            _uiState.update { state ->
                state.copy(preview = preview.copy(nameError = nameError))
            }
            return
        }

        val request = cloner.buildRequest(
            snapshot = preview.deck,
            requestedName = preview.draftName.trim(),
            userId = session.uid,
            authEpoch = session.generation,
            confirmedAt = clock.instant(),
            zoneId = zoneIdProvider(),
        )

        // Đặt Adding đồng bộ trước khi launch coroutine
        _uiState.update { state ->
            state.copy(
                preview = preview.copy(nameError = null),
                addState = AddUiState.Adding,
            )
        }

        savedStateHandle[KEY_PENDING_DECK_ID] = request.plannedDeckId
        savedStateHandle[KEY_PENDING_USER_ID] = request.userId
        savedStateHandle[KEY_PENDING_CREATED_AT] = request.createdAtUtc

        addJob = viewModelScope.launch {
            try {
                val result = cloner.clone(request)

                // Nếu phiên đã đổi sau khi commit hoặc trong lúc ghi -> tuyệt đối không phát sự kiện cho uid mới
                if (activeSession.value != session) return@launch

                clearPendingReference()

                when (result) {
                    is CloneResult.Created -> handleCloneSuccess(result.deckId, session)
                    is CloneResult.AlreadyCreated -> handleCloneSuccess(result.deckId, session)
                    is CloneResult.NameConflict -> {
                        _uiState.update { state ->
                            state.copy(
                                preview = (state.preview ?: preview).copy(nameError = result.message),
                                addState = AddUiState.Idle,
                            )
                        }
                    }

                    CloneResult.AccountChanged -> {
                        clearSavedPreviewSelection()
                        _uiState.update { state ->
                            state.copy(preview = null, addState = AddUiState.Idle)
                        }
                    }

                    is CloneResult.InvalidCatalog -> {
                        _uiState.update { state ->
                            state.copy(addState = AddUiState.Error(result.message))
                        }
                    }

                    is CloneResult.StorageFailure -> {
                        _uiState.update { state ->
                            state.copy(addState = AddUiState.Error(result.message))
                        }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                if (activeSession.value == session) {
                    clearPendingReference()
                    _uiState.update { state ->
                        state.copy(addState = AddUiState.Error(CloneResult.STORAGE_FAILURE_MESSAGE))
                    }
                }
            }
        }
    }

    /**
     * Tiêu thụ sự kiện điều hướng sau khi thêm Tổ đúng một lần trong cùng uid/epoch (FR-012, FR-013).
     * Trả `true` duy nhất lần đầu gọi; mọi lần dựng lại UI sau đó trả `false`.
     */
    fun consumeAddedEvent(deckId: String): Boolean {
        val state = _uiState.value
        val added = state.addState as? AddUiState.Added ?: return false
        val current = activeSession.value ?: return false
        if (added.deckId != deckId) return false
        if (added.ownerUid != current.uid || added.ownerEpoch != current.generation) return false
        if (savedStateHandle.get<String>(KEY_CONSUMED_DECK_ID) == deckId) return false

        savedStateHandle[KEY_CONSUMED_DECK_ID] = deckId
        clearSavedPreviewSelection()
        clearPendingReference()
        _uiState.update { it.copy(preview = null, addState = AddUiState.Idle) }
        return true
    }

    fun clearAddError() {
        _uiState.update { state ->
            if (state.addState is AddUiState.Error) state.copy(addState = AddUiState.Idle) else state
        }
    }

    private fun handleCloneSuccess(deckId: String, session: ReadySession) {
        val alreadyConsumed = savedStateHandle.get<String>(KEY_CONSUMED_DECK_ID) == deckId
        if (alreadyConsumed) {
            clearSavedPreviewSelection()
            _uiState.update { it.copy(preview = null, addState = AddUiState.Idle) }
            return
        }
        _uiState.update { state ->
            state.copy(
                addState = AddUiState.Added(
                    deckId = deckId,
                    ownerUid = session.uid,
                    ownerEpoch = session.generation,
                ),
            )
        }
    }

    private fun reconcilePreviewAfterRefresh(
        state: PresetDeckUiState,
        newSnapshot: CatalogSnapshot,
    ): PreviewState? {
        val currentPreview = state.preview ?: return null
        // Đang thêm Tổ -> giữ nguyên ảnh chụp preview bất biến cho request đang chạy
        if (state.addState is AddUiState.Adding) return currentPreview

        val match = newSnapshot.decks.firstOrNull {
            it.deckId == currentPreview.deck.deckId && it.version == currentPreview.deck.version
        }
        return if (match != null) {
            currentPreview.copy(deck = match, source = newSnapshot.source)
        } else {
            clearSavedPreviewSelection()
            null
        }
    }

    private fun applyCategoryFilter(
        decks: List<OfficialDeckDto>,
        selectedCategory: String?,
    ): List<OfficialDeckDto> = if (selectedCategory == null) {
        decks
    } else {
        decks.filter { it.category == selectedCategory }
    }

    private fun clearSavedPreviewSelection() {
        savedStateHandle.remove<String>(KEY_SELECTED_DECK_ID)
        savedStateHandle.remove<String>(KEY_SELECTED_DECK_VERSION)
        savedStateHandle.remove<String>(KEY_DRAFT_NAME)
    }

    private fun clearPendingReference() {
        savedStateHandle.remove<String>(KEY_PENDING_DECK_ID)
        savedStateHandle.remove<String>(KEY_PENDING_USER_ID)
        savedStateHandle.remove<String>(KEY_PENDING_CREATED_AT)
    }

    private fun clearSavedState() {
        savedStateHandle.remove<String>(KEY_OWNER_UID)
        savedStateHandle.remove<String>(KEY_SELECTED_TAB)
        savedStateHandle.remove<String>(KEY_SELECTED_CATEGORY)
        clearSavedPreviewSelection()
        clearPendingReference()
        savedStateHandle.remove<String>(KEY_CONSUMED_DECK_ID)
    }

    companion object {
        internal const val KEY_OWNER_UID = "preset_owner_uid"
        internal const val KEY_SELECTED_TAB = "preset_selected_tab"
        internal const val KEY_SELECTED_CATEGORY = "preset_selected_category"
        internal const val KEY_SELECTED_DECK_ID = "preset_selected_deck_id"
        internal const val KEY_SELECTED_DECK_VERSION = "preset_selected_deck_version"
        internal const val KEY_DRAFT_NAME = "preset_draft_name"
        internal const val KEY_PENDING_DECK_ID = "preset_pending_deck_id"
        internal const val KEY_PENDING_USER_ID = "preset_pending_user_id"
        internal const val KEY_PENDING_CREATED_AT = "preset_pending_created_at"
        internal const val KEY_CONSUMED_DECK_ID = "preset_consumed_deck_id"
    }
}
