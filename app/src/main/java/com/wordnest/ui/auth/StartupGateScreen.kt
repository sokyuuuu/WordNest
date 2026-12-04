package com.wordnest.ui.auth

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.wordnest.data.auth.SessionAdmission
import com.wordnest.data.auth.SessionErrorStage
import com.wordnest.ui.components.WnCard
import com.wordnest.ui.components.WnGhostButton
import com.wordnest.ui.components.WnHeader
import com.wordnest.ui.components.WnPrimaryButton

@Composable
fun StartupGateScreen(
    state: SessionAdmission,
    onRetry: () -> Unit,
    onMerge: () -> Unit,
    onKeepSeparate: () -> Unit,
    onCancel: () -> Unit,
    onReview: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        when (state) {
            is SessionAdmission.AwaitGuestDecision -> {
                WnHeader(title = "Dữ liệu trên thiết bị", onBack = onCancel)
                Text(
                    text = "Bạn muốn đưa dữ liệu cũ vào tài khoản này hay giữ riêng trên thiết bị?",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.fillMaxWidth(),
                )
                WnCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "${state.plan.deckCount} Tổ · ${state.plan.wordCount} từ · ${state.plan.historyCount} lượt học",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                        if (state.plan.hasCustomSettings) {
                            Text(
                                text = "Bao gồm cài đặt cá nhân đã lưu trên thiết bị.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (state.plan.renames.isNotEmpty()) {
                            Text(
                                text = "Các Tổ trùng tên sẽ được đổi tên khi gộp:",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onBackground,
                            )
                            state.plan.renames.forEach { rename ->
                                Text(
                                    text = "${rename.oldName} → ${rename.newName}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                Text(
                    text = "Gộp sẽ giữ nguyên Tổ, từ vựng và tiến độ học. Giữ riêng sẽ bảo toàn dữ liệu cũ trên thiết bị; dữ liệu đó không hiện trong tài khoản này và không tự đồng bộ lên Cloud.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                )
                WnPrimaryButton(text = "Gộp vào tài khoản", onClick = onMerge)
                WnGhostButton(text = "Giữ riêng trên thiết bị", onClick = onKeepSeparate)
            }

            is SessionAdmission.Error -> {
                WnHeader(title = "WordNest")
                WnCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = state.message,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                        if (state.stage == SessionErrorStage.RECOVERY) {
                            Text(
                                text = "Bạn có thể xem lại dữ liệu trước khi gộp, hoặc tiếp tục với dữ liệu hiện có của tài khoản và giữ riêng phần còn lại trên thiết bị.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                if (state.stage == SessionErrorStage.RECOVERY) {
                    WnPrimaryButton(text = "Xem lại dữ liệu", onClick = onReview)
                    WnGhostButton(text = "Giữ dữ liệu hiện có", onClick = onKeepSeparate)
                    WnGhostButton(text = "Thử lại", onClick = onRetry)
                    WnGhostButton(text = "Quay lại đăng nhập", onClick = onCancel)
                } else {
                    WnPrimaryButton(text = "Thử lại", onClick = onRetry)
                    if (state.stage != SessionErrorStage.RESTORE) {
                        WnGhostButton(text = "Quay lại đăng nhập", onClick = onCancel)
                    }
                }
            }

            else -> {
                WnHeader(title = "WordNest")
                Spacer(Modifier.height(24.dp))
                CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                val statusMessage = when (state) {
                    is SessionAdmission.MergingLocal -> "Đang gộp dữ liệu trên thiết bị…"
                    is SessionAdmission.PreparingLocal -> "Đang chuẩn bị dữ liệu của bạn…"
                    else -> "Đang kiểm tra phiên đăng nhập…"
                }
                Text(
                    text = statusMessage,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                if (state is SessionAdmission.PreparingLocal || state is SessionAdmission.MergingLocal) {
                    WnGhostButton(text = "Hủy", onClick = onCancel)
                }
            }
        }
    }
}
