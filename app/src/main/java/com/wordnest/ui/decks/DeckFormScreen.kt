package com.wordnest.ui.decks

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wordnest.data.local.entity.DeckStyle
import com.wordnest.ui.components.WnHeader
import com.wordnest.ui.components.WnPrimaryButton
import com.wordnest.ui.decks.components.ColorPicker
import com.wordnest.ui.decks.components.ConfirmDialog
import com.wordnest.ui.decks.components.IconPicker
import com.wordnest.ui.decks.components.PresetDeckCatalogContent
import com.wordnest.ui.decks.components.PresetDeckPreviewSheet
import com.wordnest.util.Constants
import com.wordnest.util.Validation

/**
 * Form Tạo mới & Chỉnh sửa Tổ từ vựng dùng chung (F01, F02, 005):
 * - Chỉ khi tạo mới (`deckId == null`) và có [presetViewModel] mới hiển thị hai tab
 *   **Tự tạo Tổ** và **Bộ Tổ có sẵn** (FR-001).
 * - Màn sửa (`deckId != null`) giữ nguyên form chỉnh sửa thông thường, không có danh mục mẫu.
 * - Hỗ trợ bàn phím mềm (`ImeAction.Done`, `imePadding`), Back và chế độ sáng/tối.
 */
@Composable
fun DeckFormScreen(
    deckId: String?,
    viewModel: DeckViewModel,
    onNavigateBack: () -> Unit,
    presetViewModel: PresetDeckViewModel? = null,
    onPresetDeckAdded: ((String) -> Unit)? = null,
) {
    val isEditMode = !deckId.isNullOrBlank()
    val showCreateTabs = !isEditMode && presetViewModel != null
    val isSaving by viewModel.isSaving.collectAsStateWithLifecycle()

    val presetUiState: PresetDeckUiState? = if (showCreateTabs) {
        presetViewModel!!.uiState.collectAsStateWithLifecycle().value
    } else {
        null
    }
    val activeTab = if (showCreateTabs) {
        presetUiState?.selectedTab ?: DeckCreateTab.MANUAL
    } else {
        DeckCreateTab.MANUAL
    }
    val isPresetAdding = presetUiState?.addState is AddUiState.Adding

    val deckLoadStateFlow = remember(deckId, viewModel) {
        if (isEditMode) viewModel.observeDeckLoadState(deckId!!) else null
    }
    val deckLoadState: DeckLoadState = if (deckLoadStateFlow != null) {
        deckLoadStateFlow.collectAsStateWithLifecycle(initialValue = DeckLoadState.Loading).value
    } else {
        DeckLoadState.Loading
    }

    var name by rememberSaveable(deckId) { mutableStateOf("") }
    var description by rememberSaveable(deckId) { mutableStateOf("") }
    var selectedIcon by rememberSaveable(deckId) { mutableStateOf(DeckStyle.DEFAULT_ICON) }
    var selectedColor by rememberSaveable(deckId) { mutableStateOf(DeckStyle.DEFAULT_COLOR) }
    var initialized by rememberSaveable(deckId) { mutableStateOf(false) }
    var nameError by rememberSaveable(deckId) { mutableStateOf<String?>(null) }
    var descError by rememberSaveable(deckId) { mutableStateOf<String?>(null) }
    var showDeleteConfirm by rememberSaveable(deckId) { mutableStateOf(false) }
    var didPopOnMissing by remember(deckId) { mutableStateOf(false) }

    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(deckLoadState) {
        if (!isEditMode) return@LaunchedEffect
        when (val state = deckLoadState) {
            is DeckLoadState.Found -> {
                if (!initialized) {
                    name = state.deck.nameDeck
                    description = state.deck.description.orEmpty()
                    selectedIcon = state.deck.icon
                    selectedColor = state.deck.color
                    initialized = true
                }
            }

            DeckLoadState.Missing -> {
                if (!didPopOnMissing) {
                    didPopOnMissing = true
                    onNavigateBack()
                }
            }

            DeckLoadState.Loading -> Unit
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            if (event is DeckEvent.ShowMessage && event.isError) {
                if (event.message.contains("đã tồn tại", ignoreCase = true)) {
                    nameError = event.message
                }
                snackbarHostState.showSnackbar(event.message)
            }
        }
    }

    // Xử lý sự kiện thêm Tổ mẫu thành công (một lần duy nhất) hoặc lỗi lưu (005)
    LaunchedEffect(presetUiState?.addState, presetViewModel) {
        if (!showCreateTabs) return@LaunchedEffect
        val presetVm = presetViewModel ?: return@LaunchedEffect
        when (val addState = presetUiState?.addState) {
            is AddUiState.Added -> {
                if (presetVm.consumeAddedEvent(addState.deckId)) {
                    onPresetDeckAdded?.invoke(addState.deckId)
                }
            }

            is AddUiState.Error -> {
                snackbarHostState.showSnackbar(addState.message)
                presetVm.clearAddError()
            }

            else -> Unit
        }
    }

    // Nút Back hệ thống ưu tiên đóng bản xem trước khi đang mở (không thoát form khi đang lưu)
    BackHandler(enabled = showCreateTabs && (presetUiState?.preview != null || isPresetAdding)) {
        if (!isPresetAdding) {
            presetViewModel?.dismissPreview()
        }
    }

    fun handleHeaderBack() {
        if (isPresetAdding) return
        if (showCreateTabs && activeTab == DeckCreateTab.PRESET && presetUiState?.preview != null) {
            presetViewModel?.dismissPreview()
        } else {
            onNavigateBack()
        }
    }

    fun submit() {
        val validatedNameError = Validation.validateDeckName(name)
        val validatedDescError = Validation.validateDeckDescription(description)
        nameError = validatedNameError
        descError = validatedDescError
        if (validatedNameError != null || validatedDescError != null) return

        val descOrNull = description.trim().ifEmpty { null }
        if (isEditMode) {
            viewModel.updateDeck(
                deckId = deckId!!,
                newName = name.trim(),
                newDescription = descOrNull,
                newIcon = selectedIcon,
                newColor = selectedColor,
                onSuccess = onNavigateBack,
            )
        } else {
            viewModel.createDeck(
                name = name.trim(),
                description = descOrNull,
                icon = selectedIcon,
                color = selectedColor,
                onSuccess = { onNavigateBack() },
            )
        }
    }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedContainerColor = MaterialTheme.colorScheme.surface,
        unfocusedContainerColor = MaterialTheme.colorScheme.surface,
        errorContainerColor = MaterialTheme.colorScheme.surface,
        focusedBorderColor = MaterialTheme.colorScheme.secondary,
        unfocusedBorderColor = MaterialTheme.colorScheme.outline,
        errorBorderColor = MaterialTheme.colorScheme.error,
        focusedTextColor = MaterialTheme.colorScheme.onBackground,
        unfocusedTextColor = MaterialTheme.colorScheme.onBackground,
    )

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                WnHeader(
                    title = if (isEditMode) "Sửa Tổ" else "Tạo Tổ mới",
                    onBack = ::handleHeaderBack,
                )

                if (showCreateTabs) {
                    CreateDeckModeTabs(
                        selectedTab = activeTab,
                        enabled = !isPresetAdding && !isSaving,
                        onSelectTab = presetViewModel::selectTab,
                    )
                }
            }

            if (showCreateTabs && activeTab == DeckCreateTab.PRESET && presetUiState != null) {
                PresetDeckCatalogContent(
                    uiState = presetUiState,
                    onSelectCategory = presetViewModel::selectCategory,
                    onClearFilter = presetViewModel::clearCategoryFilter,
                    onRetryLoad = presetViewModel::retryLoadCatalog,
                    onSelectDeck = presetViewModel::openPreview,
                    modifier = Modifier.weight(1f),
                )
            } else {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 24.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    // Tên Tổ (bắt buộc, ≤ 100 ký tự)
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "Tên Tổ *",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                        OutlinedTextField(
                            value = name,
                            onValueChange = { input ->
                                if (input.length <= Constants.MAX_DECK_NAME_LENGTH) {
                                    name = input
                                    nameError = null
                                } else {
                                    name = input.take(Constants.MAX_DECK_NAME_LENGTH)
                                    nameError = "Tên Tổ tối đa ${Constants.MAX_DECK_NAME_LENGTH} ký tự. Hãy rút ngắn rồi lưu lại."
                                }
                            },
                            placeholder = {
                                Text(
                                    text = "Ví dụ: IELTS, Giao tiếp công sở...",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            },
                            singleLine = true,
                            isError = nameError != null,
                            shape = MaterialTheme.shapes.small,
                            colors = fieldColors,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { submit() }),
                            supportingText = {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = nameError.orEmpty(),
                                        color = MaterialTheme.colorScheme.error,
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        text = "${name.trim().length}/${Constants.MAX_DECK_NAME_LENGTH}",
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    // Mô tả (tùy chọn, ≤ 500 ký tự)
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "Mô tả",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                        OutlinedTextField(
                            value = description,
                            onValueChange = { input ->
                                if (input.length <= Constants.MAX_DECK_DESC_LENGTH) {
                                    description = input
                                    descError = null
                                } else {
                                    description = input.take(Constants.MAX_DECK_DESC_LENGTH)
                                    descError = "Mô tả Tổ tối đa ${Constants.MAX_DECK_DESC_LENGTH} ký tự. Hãy rút ngắn rồi lưu lại."
                                }
                            },
                            placeholder = {
                                Text(
                                    text = "Mô tả ngắn về chủ đề của Tổ này (tùy chọn)",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            },
                            minLines = 3,
                            maxLines = 5,
                            isError = descError != null,
                            shape = MaterialTheme.shapes.small,
                            colors = fieldColors,
                            supportingText = {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = descError.orEmpty(),
                                        color = MaterialTheme.colorScheme.error,
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        text = "${description.trim().length}/${Constants.MAX_DECK_DESC_LENGTH}",
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Biểu tượng",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                        IconPicker(
                            selectedIcon = selectedIcon,
                            onIconSelected = { selectedIcon = it },
                        )
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Màu sắc",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                        ColorPicker(
                            selectedColor = selectedColor,
                            onColorSelected = { selectedColor = it },
                        )
                    }

                    Spacer(modifier = Modifier.height(4.dp))

                    WnPrimaryButton(
                        text = if (isEditMode) "Lưu thay đổi" else "Tạo Tổ",
                        enabled = !isSaving,
                        onClick = ::submit,
                    )

                    if (isEditMode) {
                        OutlinedButton(
                            onClick = { showDeleteConfirm = true },
                            enabled = !isSaving,
                            shape = MaterialTheme.shapes.extraLarge,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = MaterialTheme.colorScheme.surface,
                                contentColor = MaterialTheme.colorScheme.error,
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(52.dp),
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(
                                    imageVector = Icons.Filled.DeleteOutline,
                                    contentDescription = null,
                                )
                                Text(
                                    text = "Xóa Tổ này",
                                    style = MaterialTheme.typography.labelLarge,
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))
                }
            }
        }
    }

    if (showCreateTabs && activeTab == DeckCreateTab.PRESET && presetUiState?.preview != null) {
        PresetDeckPreviewSheet(
            preview = presetUiState.preview,
            isAdding = isPresetAdding,
            onDraftNameChange = presetViewModel::updateDraftName,
            onConfirmAdd = presetViewModel::confirmAddSelectedDeck,
            onDismiss = presetViewModel::dismissPreview,
        )
    }

    if (showDeleteConfirm && deckId != null) {
        ConfirmDialog(
            title = "Xóa Tổ từ vựng?",
            message = if (name.isNotBlank()) {
                "Xóa Tổ “${name.trim()}”? Toàn bộ từ bên trong cũng sẽ bị xóa. Hành động này không thể hoàn tác."
            } else {
                "Xóa Tổ này? Toàn bộ từ bên trong cũng sẽ bị xóa. Hành động này không thể hoàn tác."
            },
            confirmText = "Xóa",
            dismissText = "Hủy",
            onConfirm = {
                showDeleteConfirm = false
                didPopOnMissing = true
                viewModel.deleteDeck(deckId, onSuccess = onNavigateBack)
            },
            onDismiss = { showDeleteConfirm = false },
        )
    }
}

@Composable
private fun CreateDeckModeTabs(
    selectedTab: DeckCreateTab,
    enabled: Boolean,
    onSelectTab: (DeckCreateTab) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.surface)
            .border(1.dp, MaterialTheme.colorScheme.outline, MaterialTheme.shapes.medium)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        CreateTabPill(
            label = "Tự tạo Tổ",
            isSelected = selectedTab == DeckCreateTab.MANUAL,
            enabled = enabled,
            onClick = { onSelectTab(DeckCreateTab.MANUAL) },
            modifier = Modifier.weight(1f),
        )
        CreateTabPill(
            label = "Bộ Tổ có sẵn",
            isSelected = selectedTab == DeckCreateTab.PRESET,
            enabled = enabled,
            onClick = { onSelectTab(DeckCreateTab.PRESET) },
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun CreateTabPill(
    label: String,
    isSelected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val container = if (isSelected) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.surface
    }
    val content = if (isSelected) {
        MaterialTheme.colorScheme.onPrimary
    } else {
        MaterialTheme.colorScheme.onBackground
    }

    Box(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(MaterialTheme.shapes.small)
            .background(container)
            .clickable(
                enabled = enabled,
                role = Role.Tab,
                onClick = onClick,
            )
            .semantics { selected = isSelected }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = content,
        )
    }
}
