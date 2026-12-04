package com.wordnest.ui.study

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wordnest.data.study.StudyRequest
import com.wordnest.data.study.StudyScope
import com.wordnest.data.study.StudySessionMode
import com.wordnest.ui.components.WnCard
import com.wordnest.ui.components.WnGhostButton
import com.wordnest.ui.components.WnHeader
import com.wordnest.ui.components.WnPrimaryButton
import com.wordnest.ui.components.WnResultBanner
import com.wordnest.ui.components.WnSectionLabel
import com.wordnest.viewmodel.StudyReadyEvent
import com.wordnest.viewmodel.StudyReadyPhase
import com.wordnest.viewmodel.StudyReadyViewModel

internal fun studyModeShortDescription(mode: StudySessionMode): String = when (mode) {
    StudySessionMode.FLASHCARD -> "Lật thẻ để tự kiểm tra từ vựng và đánh dấu mức độ ghi nhớ."
    StudySessionMode.QUIZ -> "Chọn 1 nghĩa tiếng Việt đúng trong 4 đáp án thuộc Tổ này."
    StudySessionMode.TYPE_IN -> "Xem nghĩa và câu ví dụ để gõ lại đúng từ tiếng Anh."
    StudySessionMode.MIXED -> "Trộn ngẫu nhiên 2 cách học (Trắc nghiệm, Điền từ) theo SRS."
}

/**
 * Trang chuẩn bị học cho một Tổ (009 — T006, T007):
 * - Nút Back góc trái trên ([WnHeader]) và Back hệ thống quay về đúng Chi tiết Tổ.
 * - Nội dung cuộn được (tôn trọng cỡ chữ lớn), hiển thị tên Tổ, cách học, mô tả ngắn, phạm vi,
 *   số từ dự kiến cùng lời "Bạn đã sẵn sàng?".
 * - Vùng hành động phía dưới chứa nút "Bắt đầu", tôn trọng thanh hệ thống (`navigationBarsPadding`).
 * - Chỉ xem trước dữ liệu, không tạo phiên hay ghi SRS trước khi bấm "Bắt đầu".
 */
@Composable
fun StudyReadyScreen(
    viewModel: StudyReadyViewModel,
    onNavigateBack: () -> Unit,
    onExitToDeckList: () -> Unit = onNavigateBack,
    onLaunchStudy: (StudyRequest) -> Unit,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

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

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is StudyReadyEvent.LaunchStudy -> onLaunchStudy(event.request)
            }
        }
    }

    val handleBack = {
        when (uiState.phase) {
            is StudyReadyPhase.MissingOrForbiddenDeck -> onExitToDeckList()
            else -> onNavigateBack()
        }
    }

    BackHandler(enabled = true) {
        handleBack()
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Nội dung chính có thể cuộn để an toàn với cỡ chữ lớn và màn hình nhỏ.
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                WnHeader(
                    title = "Chuẩn bị học",
                    onBack = handleBack,
                )

                when (val phase = uiState.phase) {
                    StudyReadyPhase.Loading -> {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 48.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                                Text(
                                    text = "Đang kiểm tra dữ liệu phiên học.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }

                    is StudyReadyPhase.ReadyPreview -> {
                        ReadyPreviewContent(phase = phase)
                    }

                    is StudyReadyPhase.EmptyDue -> {
                        WnResultBanner(
                            title = "Đã hoàn thành từ cần học hôm nay!",
                            subtitle = "Không còn từ đến hạn trong Tổ “${phase.deckName}”. Bạn có thể chủ động chọn ôn toàn bộ Tổ nếu muốn luyện thêm.",
                        )
                        WnGhostButton(
                            text = "Ôn toàn bộ Tổ (${phase.totalVocabularyCount} từ)",
                            onClick = viewModel::switchToAllScope,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("study_ready_switch_all_button"),
                        )
                    }

                    is StudyReadyPhase.EmptyVocabulary -> {
                        StudyReadyNoticeCard(
                            title = "Tổ chưa có từ nào",
                            message = "Tổ “${phase.deckName}” hiện chưa có từ vựng nào. Hãy quay lại Tổ để thêm từ trước khi bắt đầu học.",
                        )
                    }

                    is StudyReadyPhase.NotEnoughDistinctMeanings -> {
                        StudyReadyNoticeCard(
                            title = "Chưa đủ nghĩa khác nhau",
                            message = "Cần ít nhất ${phase.requiredCount} từ có nghĩa khác nhau để học Trắc nghiệm trong Tổ “${phase.deckName}” (hiện có ${phase.distinctMeaningCount}). Hãy quay lại Tổ để chọn Flashcard, Điền từ hoặc thêm từ mới.",
                        )
                    }

                    is StudyReadyPhase.InvalidVocabulary -> {
                        StudyReadyNoticeCard(
                            title = "Cần sửa dữ liệu từ",
                            message = "Phát hiện ${phase.invalidCount} từ đang thiếu nội dung từ hoặc nghĩa trong Tổ “${phase.deckName}”. Hãy quay lại Tổ để chỉnh sửa trước khi học.",
                            isError = true,
                        )
                    }

                    is StudyReadyPhase.MissingOrForbiddenDeck -> {
                        StudyReadyNoticeCard(
                            title = "Không thể mở Tổ này",
                            message = phase.message,
                            isError = true,
                        )
                    }

                    is StudyReadyPhase.InvalidRequest -> {
                        StudyReadyNoticeCard(
                            title = "Yêu cầu học không hợp lệ",
                            message = phase.message,
                            isError = true,
                        )
                    }

                    StudyReadyPhase.CancelledUserChanged -> {
                        StudyReadyNoticeCard(
                            title = "Tài khoản đã thay đổi",
                            message = "Trang chuẩn bị trước đã đóng để bảo vệ dữ liệu của từng tài khoản.",
                        )
                    }

                    is StudyReadyPhase.Error -> {
                        StudyReadyNoticeCard(
                            title = "Chưa tải được dữ liệu chuẩn bị",
                            message = phase.message,
                            isError = true,
                        )
                        WnGhostButton(
                            text = "Thử lại",
                            onClick = viewModel::retryLoad,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }

            // Vùng hành động phía dưới tôn trọng thanh hệ thống.
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 24.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                when (uiState.phase) {
                    is StudyReadyPhase.MissingOrForbiddenDeck -> {
                        WnPrimaryButton(
                            text = "Về danh sách Tổ",
                            onClick = onExitToDeckList,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    is StudyReadyPhase.InvalidRequest,
                    StudyReadyPhase.CancelledUserChanged,
                    -> {
                        WnPrimaryButton(
                            text = "Quay lại",
                            onClick = onNavigateBack,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    is StudyReadyPhase.EmptyVocabulary,
                    is StudyReadyPhase.NotEnoughDistinctMeanings,
                    is StudyReadyPhase.InvalidVocabulary,
                    is StudyReadyPhase.Error,
                    -> {
                        WnPrimaryButton(
                            text = "Bắt đầu",
                            onClick = viewModel::onStartClicked,
                            enabled = false,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("study_ready_start_button"),
                        )
                        WnGhostButton(
                            text = "Về Tổ",
                            onClick = onNavigateBack,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    StudyReadyPhase.Loading,
                    is StudyReadyPhase.EmptyDue,
                    is StudyReadyPhase.ReadyPreview,
                    -> {
                        if (uiState.isStarting) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = "Đang chuẩn bị bài học.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        WnPrimaryButton(
                            text = "Bắt đầu",
                            onClick = viewModel::onStartClicked,
                            enabled = uiState.canStart,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("study_ready_start_button"),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ReadyPreviewContent(phase: StudyReadyPhase.ReadyPreview) {
    Text(
        text = "Bạn đã sẵn sàng?",
        style = MaterialTheme.typography.headlineSmall,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onBackground,
        modifier = Modifier.testTag("study_ready_prompt"),
    )

    Text(
        text = studyModeShortDescription(phase.mode),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    WnCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            WnSectionLabel(text = "Thông tin phiên học")

            StudyReadyInfoRow(label = "Tổ từ vựng", value = phase.deckName)
            StudyReadyInfoRow(label = "Cách học", value = studyModeDisplayName(phase.mode))
            StudyReadyInfoRow(
                label = "Số từ dự kiến",
                value = "${phase.expectedSessionCount} từ",
            )

            Spacer(Modifier.height(2.dp))
            Text(
                text = buildExpectedCountDetail(phase),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun buildExpectedCountDetail(phase: StudyReadyPhase.ReadyPreview): String =
    when (phase.scope) {
        StudyScope.DUE -> buildString {
            when {
                phase.reviewedDueCount > 0 && phase.newWordCount > 0 -> {
                    append("Gồm ${phase.reviewedDueCount} từ cần ôn và ${phase.newWordCount} từ mới")
                }
                phase.reviewedDueCount > 0 -> {
                    append("Ưu tiên ${phase.reviewedDueCount} từ đã học đến hạn")
                }
                else -> {
                    append("Gồm ${phase.newWordCount} từ mới (tối đa 5 từ mới mỗi phiên)")
                }
            }
            append(" trên tổng ${phase.totalScopeCount} từ đến hạn trong Tổ.")
        }

        StudyScope.ALL ->
            if (phase.totalVocabularyCount > phase.expectedSessionCount) {
                "Trên tổng ${phase.totalVocabularyCount} từ của Tổ, chia mỗi phiên tối đa 20 từ."
            } else {
                "Toàn bộ ${phase.totalVocabularyCount} từ trong Tổ này."
            }
    }

@Composable
private fun StudyReadyInfoRow(
    label: String,
    value: String,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground,
        )
    }
}

@Composable
private fun StudyReadyNoticeCard(
    title: String,
    message: String,
    isError: Boolean = false,
) {
    WnCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onBackground,
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
