package com.wordnest.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.wordnest.ui.LocalWordNestConfig
import com.wordnest.ui.components.WnCard
import com.wordnest.ui.components.WnPrimaryButton
import com.wordnest.ui.components.WnStatCard
import com.wordnest.ui.components.WnTextLink
import com.wordnest.util.WordStatus
import com.wordnest.viewmodel.HomeViewModel

/**
 * Trang chủ (Figma: "Trang chủ" — NOI1 / F15 / 006 SRS):
 * - Lời chào, huy hiệu số ngày ấp, thẻ "Cần học hôm nay" đồng nhất bảng chân trị SRS.
 * - Tự làm mới ngày địa phương khi trở lại màn hình (qua nửa đêm / đổi múi giờ — FR-015).
 * - Mục "Các Tổ của bạn" hiển thị tối đa 2 Tổ thật mới nhất và thống kê "Đàn chim".
 */
@Composable
fun HomeScreen(
    viewModel: HomeViewModel = viewModel(),
    onStudyClick: () -> Unit = {},
    onFreeReviewClick: () -> Unit = onStudyClick,
    onSeeAllDecks: () -> Unit = {},
    onOpenDeck: (String) -> Unit = {},
    onCreateDeck: () -> Unit = {},
    userName: String? = null,
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshDay()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val config = LocalWordNestConfig.current
    val eggDay by viewModel.eggDay.collectAsStateWithLifecycle()
    val dueCount by viewModel.dueCount.collectAsStateWithLifecycle()
    val totalWordCount by viewModel.totalWordCount.collectAsStateWithLifecycle()
    val mixedSummary by viewModel.mixedReviewSummary.collectAsStateWithLifecycle()
    val flockCounts by viewModel.flockCounts.collectAsStateWithLifecycle()
    val topDecks by viewModel.topDecks.collectAsStateWithLifecycle()
    val hasDecks by viewModel.hasDecks.collectAsStateWithLifecycle()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // Lời chào
        Column {
            Text(
                text = if (userName != null && userName.isNotBlank()) "Chào $userName 👋" else "Chào bạn 👋",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Text(
                text = config.encouragement,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        // Huy hiệu "N ngày ấp" trong pill xanh nhạt
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(percent = 50))
                .background(MaterialTheme.colorScheme.secondaryContainer)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text = if (eggDay >= config.eggGoalDays) WordStatus.CHICK.emoji else WordStatus.EGG.emoji)
            Spacer(Modifier.width(6.dp))
            Text(
                text = "$eggDay/${config.eggGoalDays} ngày ấp",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }

        // Thẻ "Cần học hôm nay" (đồng bộ cùng định nghĩa SRS với từng Tổ & bộ lập phiên)
        WnCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "Cần học hôm nay",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Text(
                    text = "$dueCount từ",
                    style = MaterialTheme.typography.displayMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                when {
                    totalWordCount == 0 -> {
                        Text(
                            text = "Chưa có từ vựng nào. Hãy thêm từ vào Tổ để bắt đầu hành trình học nhé!",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(2.dp))
                        WnPrimaryButton(
                            text = if (hasDecks) "Mở Các Tổ" else "Tạo Tổ mới",
                            onClick = if (hasDecks) onSeeAllDecks else onCreateDeck,
                        )
                    }

                    else -> {
                        val sessionSummaryText = when {
                            mixedSummary.hasInProgress ->
                                "Đang học dở: ${mixedSummary.inProgressAnsweredCount}/${mixedSummary.inProgressTotalCount} câu (còn ${mixedSummary.inProgressRemainingCount} câu). Bấm Bắt đầu học để tiếp tục."
                            mixedSummary.hasPendingRetry ->
                                "Cần ôn lại ${mixedSummary.pendingRetryCount} từ làm sai (đạt trên 70% để mở phiên từ mới)."
                            dueCount == 0 ->
                                "Đã xong từ đến hạn hôm nay • Phiên ôn củng cố: ${mixedSummary.nextSessionWordCount} từ (Trắc nghiệm & Điền từ theo SRS)."
                            else ->
                                "Phiên học này: ${mixedSummary.nextSessionWordCount} từ • Trộn Trắc nghiệm & Điền từ theo SRS (đạt trên 70% để mở phiên mới)."
                        }
                        Text(
                            text = sessionSummaryText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("home_mixed_summary_text"),
                        )
                        Spacer(Modifier.height(2.dp))
                        WnPrimaryButton(
                            text = "Bắt đầu học",
                            onClick = onStudyClick,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("home_start_study_button"),
                        )
                    }
                }
            }
        }

        // Các Tổ của bạn (dữ liệu Room thật — NOI1)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Các Tổ của bạn",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.weight(1f),
            )
            WnTextLink(text = "Xem tất cả", onClick = onSeeAllDecks)
        }

        if (!hasDecks || topDecks.isEmpty()) {
            WnCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "🪺 Chưa có Tổ nào",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    Text(
                        text = "Hãy tạo Tổ đầu tiên để thêm từ vựng và bắt đầu hành trình ấp trứng!",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    WnPrimaryButton(
                        text = "Tạo Tổ mới",
                        onClick = onCreateDeck,
                    )
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                topDecks.forEach { deckWithStats ->
                    WnCard(modifier = Modifier.weight(1f)) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onOpenDeck(deckWithStats.deck.deckId) }
                                .padding(16.dp),
                        ) {
                            Text(
                                text = deckWithStats.deck.nameDeck,
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onBackground,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = buildString {
                                    append("${deckWithStats.wordCount} từ")
                                    if (deckWithStats.dueCount > 0) {
                                        append(" • ${deckWithStats.dueCount} cần học")
                                    }
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }

        // Đàn chim (dùng chung WordStatus.emoji với tab Các Tổ)
        Text(
            text = "Đàn chim",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            WnStatCard(
                value = (flockCounts[WordStatus.EGG] ?: 0).toString(),
                label = WordStatus.EGG.label,
                icon = WordStatus.EGG.emoji,
                modifier = Modifier.weight(1f),
            )
            WnStatCard(
                value = (flockCounts[WordStatus.CHICK] ?: 0).toString(),
                label = WordStatus.CHICK.label,
                icon = WordStatus.CHICK.emoji,
                modifier = Modifier.weight(1f),
            )
            WnStatCard(
                value = (flockCounts[WordStatus.BIRD] ?: 0).toString(),
                label = WordStatus.BIRD.label,
                icon = WordStatus.BIRD.emoji,
                modifier = Modifier.weight(1f),
            )
        }
    }
}
