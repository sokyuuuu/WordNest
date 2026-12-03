package com.wordnest.ui.decks.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.wordnest.data.catalog.CatalogSource
import com.wordnest.data.catalog.OfficialDeckCatalogContract
import com.wordnest.data.catalog.OfficialDeckWordDto
import com.wordnest.ui.components.WnCard
import com.wordnest.ui.components.WnPrimaryButton
import com.wordnest.ui.decks.PreviewState
import com.wordnest.ui.theme.wnDeckColorForKey
import com.wordnest.util.Constants

/**
 * Trang xem trước nội dung một Bộ Tổ mẫu trước khi thêm vào Tổ cá nhân (005):
 * - Đọc toàn bộ từ từ snapshot bất biến [preview.deck] qua [LazyColumn] cuộn lười.
 * - Cho phép đổi tên bản sao với lỗi tên tại chỗ (không tự thêm hậu tố).
 * - Khóa nút xác nhận lặp khi [isAdding] = true; vô hiệu hóa nút khi bộ có 0 từ.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PresetDeckPreviewSheet(
    preview: PreviewState,
    isAdding: Boolean,
    onDraftNameChange: (String) -> Unit,
    onConfirmAdd: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val deck = preview.deck
    val sourceLabel = if (preview.source == CatalogSource.REMOTE) {
        OfficialDeckCatalogContract.SOURCE_REMOTE_LABEL
    } else {
        OfficialDeckCatalogContract.SOURCE_BUNDLED_LABEL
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

    ModalBottomSheet(
        onDismissRequest = {
            if (!isAdding) onDismiss()
        },
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.9f)
                .imePadding()
                .navigationBarsPadding(),
        ) {
            // Header metadata & nút đóng (>= 48dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(wnDeckColorForKey(deck.color)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = deckIconVector(deck.icon),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.size(24.dp),
                    )
                }

                Spacer(modifier = Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = deck.name,
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "${deck.category} • ${deck.wordCount} từ • ${deck.version}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                IconButton(
                    onClick = onDismiss,
                    enabled = !isAdding,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "Đóng bản xem trước",
                        tint = MaterialTheme.colorScheme.onBackground,
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outline)

            // Danh sách cuộn lười: thông tin Tổ + tên bản sao + toàn bộ từ mẫu
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item(key = "meta_summary") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer,
                        ) {
                            Text(
                                text = sourceLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                        if (deck.description.isNotBlank()) {
                            Text(
                                text = deck.description,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                item(key = "copy_name_input") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "Tên bản sao Tổ *",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                        OutlinedTextField(
                            value = preview.draftName,
                            onValueChange = onDraftNameChange,
                            enabled = !isAdding,
                            singleLine = true,
                            isError = preview.nameError != null,
                            shape = MaterialTheme.shapes.small,
                            colors = fieldColors,
                            placeholder = {
                                Text(
                                    text = "Nhập tên cho Tổ cá nhân của bạn",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            },
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(
                                onDone = {
                                    if (!isAdding && deck.canClone) onConfirmAdd()
                                },
                            ),
                            supportingText = {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = preview.nameError.orEmpty(),
                                        color = MaterialTheme.colorScheme.error,
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        text = "${preview.draftName.trim().length}/${Constants.MAX_DECK_NAME_LENGTH}",
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                item(key = "words_header") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Danh sách từ (${deck.wordCount} từ)",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                        if (deck.canClone) {
                            Text(
                                text = "Tất cả bắt đầu ở Trứng",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.secondary,
                            )
                        }
                    }
                }

                if (deck.isEmptyDeck) {
                    item(key = "empty_words_notice") {
                        WnCard(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = OfficialDeckCatalogContract.EMPTY_DECK_NOTE,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(16.dp),
                            )
                        }
                    }
                } else {
                    itemsIndexed(
                        items = deck.words,
                        key = { index, word -> "${index}_${word.term}" },
                    ) { index, word ->
                        PreviewWordItemCard(index = index + 1, word = word)
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outline)

            // Khu vực nút hành động cố định ở đáy sheet
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.background)
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (!deck.canClone) {
                    Text(
                        text = OfficialDeckCatalogContract.EMPTY_DECK_NOTE,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                WnPrimaryButton(
                    text = if (isAdding) "Đang thêm Tổ..." else "Thêm vào Tổ của tôi",
                    enabled = deck.canClone && !isAdding,
                    onClick = onConfirmAdd,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics {
                            stateDescription = when {
                                isAdding -> "Đang lưu Tổ vào thiết bị"
                                !deck.canClone -> OfficialDeckCatalogContract.EMPTY_DECK_NOTE
                                else -> "Sẵn sàng thêm ${deck.wordCount} từ vào Tổ cá nhân"
                            }
                        },
                )
            }
        }
    }
}

@Composable
private fun PreviewWordItemCard(
    index: Int,
    word: OfficialDeckWordDto,
) {
    WnCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "$index. ${word.term}",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.weight(1f),
                )
                if (!word.phonetic.isNullOrBlank()) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = word.phonetic,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Text(
                text = word.meaning,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onBackground,
            )

            if (!word.example.isNullOrBlank()) {
                Text(
                    text = "Ví dụ: ${word.example}",
                    style = MaterialTheme.typography.bodySmall,
                    fontStyle = FontStyle.Italic,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (!word.note.isNullOrBlank()) {
                Text(
                    text = "Ghi chú: ${word.note}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary,
                )
            }
        }
    }
}
