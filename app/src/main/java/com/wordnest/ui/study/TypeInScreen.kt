package com.wordnest.ui.study

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wordnest.data.study.StudyUiPhase
import com.wordnest.ui.LocalWordNestConfig
import com.wordnest.ui.components.WnCard
import com.wordnest.ui.components.WnHeader
import com.wordnest.ui.components.WnPrimaryButton
import com.wordnest.ui.components.WnProgressBar
import com.wordnest.viewmodel.StudyViewModel

/**
 * Điền từ (F14 + 009):
 * - Hiện nghĩa của từ (và câu ví dụ có chỗ trống `___` từ Room hoặc AI đã lưu).
 * - Khi từ chưa có ví dụ trong Room và AI được bật, phát hành động sang [StudyViewModel.generateTypeInClozeExample];
 *   không khởi tạo repository hay chạy request AI trực tiếp trong Composable.
 * - Hiển thị bản dịch tiếng Việt của câu AI vừa sinh sau khi người học đã trả lời trong phiên tạo câu.
 * - AI lỗi/tắt/ngoại tuyến vẫn cho làm bài, chấm bài và lưu SRS bình thường.
 */
@Composable
fun TypeInScreen(
    viewModel: StudyViewModel,
    onExit: () -> Unit = viewModel::requestExit,
) {
    val aiEnabled = LocalWordNestConfig.current.aiEnabled
    LaunchedEffect(viewModel, aiEnabled) {
        viewModel.setAiEnabled(aiEnabled)
    }

    val index by viewModel.typeIndex.collectAsStateWithLifecycle()
    val typedCorrect by viewModel.typedCorrect.collectAsStateWithLifecycle()
    val exampleWithHole by viewModel.currentTypeExample.collectAsStateWithLifecycle()
    val typeInAiState by viewModel.typeInAiState.collectAsStateWithLifecycle()
    val uiPhase by viewModel.uiPhase.collectAsStateWithLifecycle()
    val saveError by viewModel.saveError.collectAsStateWithLifecycle()
    val noticeMessage by viewModel.noticeMessage.collectAsStateWithLifecycle()
    val studyContext by viewModel.studyContext.collectAsStateWithLifecycle()
    val isSaving = uiPhase == StudyUiPhase.AnswerSaving
    var input by remember(index) { mutableStateOf("") }

    val word = viewModel.currentTypeWord ?: return
    // Trong phiên "Bắt đầu học" ôn tập tổng hợp không sinh ví dụ bằng AI.
    val allowAiCloze = aiEnabled && !viewModel.isMixedSession
    val aiMatchesCurrentWord = typeInAiState.wordId == word.id
    val sessionCloze = typeInAiState.clozeExample?.takeIf { aiMatchesCurrentWord && allowAiCloze }
    val displayedExample = exampleWithHole ?: sessionCloze?.example
    val aiLoading = aiMatchesCurrentWord && typeInAiState.isLoading && allowAiCloze
    val aiError = typeInAiState.error?.takeIf { aiMatchesCurrentWord && allowAiCloze }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        WnHeader(
            title = "Điền từ",
            subtitle = studyContextSubtitle(studyContext),
            onBack = onExit,
        )

        // Tiến độ bài làm
        Column {
            Row(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "Tiến độ",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = if (viewModel.isMixedSession) {
                        "Câu ${index + 1}/${viewModel.typeTotal}"
                    } else {
                        "Từ ${index + 1}/${viewModel.typeTotal}"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(6.dp))
            val answered = if (typedCorrect != null) 1f else 0f
            WnProgressBar(
                progress = if (viewModel.typeTotal > 0) (index + answered) / viewModel.typeTotal else 0f,
            )
        }

        Text(
            text = "Điền từ còn thiếu vào chỗ trống.",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onBackground,
        )

        // Thẻ nghĩa của từ phải điền
        WnCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = "Nghĩa của từ",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = word.meaning,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                )
            }
        }

        // Câu ví dụ có chỗ trống ___ (ưu tiên câu đã lưu trong Room; hiển thị thêm bản dịch AI sau khi trả lời trong phiên tạo câu)
        if (displayedExample != null) {
            WnCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (sessionCloze != null) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Filled.AutoAwesome,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "Câu ví dụ (WordNest AI)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    } else {
                        Text(
                            text = "Câu ví dụ",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        text = displayedExample,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    if (typedCorrect != null && sessionCloze != null) {
                        Text(
                            text = sessionCloze.translation,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("type_in_ai_translation"),
                        )
                    }
                }
            }
        } else if (allowAiCloze && typedCorrect == null) {
            if (aiLoading) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "Đang tạo câu ví dụ...",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(
                        onClick = viewModel::cancelTypeInClozeExample,
                        modifier = Modifier.testTag("type_in_ai_cancel_button"),
                    ) {
                        Text("Hủy")
                    }
                }
            } else {
                OutlinedButton(
                    onClick = viewModel::generateTypeInClozeExample,
                    enabled = aiError == null || typeInAiState.canRetry,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("type_in_ai_generate_button"),
                ) {
                    Text(if (aiError != null) "Thử lại" else "Tạo câu ví dụ bằng AI")
                }
            }

            if (aiError != null) {
                Text(
                    text = aiError.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("type_in_ai_error_text"),
                )
            }
        }

        Text(
            text = "Đáp án của bạn",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
            value = input,
            onValueChange = { input = it },
            singleLine = true,
            enabled = typedCorrect == null && !isSaving,
            modifier = Modifier.fillMaxWidth(),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = MaterialTheme.colorScheme.secondary,
                unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                disabledBorderColor = when (typedCorrect) {
                    true -> MaterialTheme.colorScheme.secondary
                    false -> MaterialTheme.colorScheme.error
                    null -> MaterialTheme.colorScheme.outline
                },
                disabledTextColor = MaterialTheme.colorScheme.onBackground,
            ),
        )

        when (typedCorrect) {
            true -> Text(
                text = "🌱 Chính xác! Tiếp tục duy trì nhé.",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.secondary,
            )
            false -> Text(
                text = "😢 Chưa chính xác! Đáp án đúng: ${word.term}",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.error,
            )
            null -> {}
        }

        if (isSaving) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Đang lưu kết quả...",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        saveError?.let { err ->
            WnCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                    WnPrimaryButton(
                        text = "Thử lại",
                        onClick = viewModel::retryPendingAnswer,
                        enabled = !isSaving,
                    )
                }
            }
        }

        noticeMessage?.let { notice ->
            Text(
                text = notice,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        when (typedCorrect) {
            null -> WnPrimaryButton(
                text = "Kiểm tra",
                onClick = { viewModel.submitTyped(input) },
                enabled = input.isNotBlank() && !isSaving,
            )
            else -> WnPrimaryButton(
                text = if (index < viewModel.typeTotal - 1) "Câu tiếp theo" else "Xem kết quả",
                onClick = {
                    input = ""
                    viewModel.nextTypeWord()
                },
                enabled = !isSaving,
            )
        }
    }
}
