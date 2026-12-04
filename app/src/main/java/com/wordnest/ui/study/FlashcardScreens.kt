package com.wordnest.ui.study

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wordnest.data.remote.AiChatRole
import com.wordnest.data.study.StudyScope
import com.wordnest.data.study.StudyUiPhase
import com.wordnest.ui.LocalWordNestConfig
import com.wordnest.ui.components.WnCard
import com.wordnest.ui.components.WnGhostButton
import com.wordnest.ui.components.WnHeader
import com.wordnest.ui.components.WnPrimaryButton
import com.wordnest.ui.components.WnProgressBar
import com.wordnest.ui.components.WnResultBanner
import com.wordnest.ui.components.WnStatCard
import com.wordnest.ui.components.WnSuccessButton
import com.wordnest.ui.components.WnTextLink
import com.wordnest.viewmodel.FlashcardAiUiState
import com.wordnest.viewmodel.StudyViewModel

/**
 * Thẻ flashcard (F08): mặt trước từ + phiên âm, chạm để lật mặt nghĩa (F09),
 * hai nút "Đã thuộc" xanh / "Chưa thuộc" viền.
 */
@Composable
fun FlashcardScreen(viewModel: StudyViewModel, onExit: () -> Unit) {
    val context = LocalContext.current
    LaunchedEffect(viewModel, context) {
        viewModel.speakerErrorEvents.collect { message ->
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }
    DisposableEffect(viewModel) {
        onDispose { viewModel.shutdownSpeaker() }
    }

    val aiEnabled = LocalWordNestConfig.current.aiEnabled
    LaunchedEffect(viewModel, aiEnabled) {
        viewModel.setAiEnabled(aiEnabled)
    }

    val words by viewModel.words.collectAsStateWithLifecycle()
    val index by viewModel.cardIndex.collectAsStateWithLifecycle()
    val isFlipped by viewModel.isFlipped.collectAsStateWithLifecycle()
    val uiPhase by viewModel.uiPhase.collectAsStateWithLifecycle()
    val saveError by viewModel.saveError.collectAsStateWithLifecycle()
    val noticeMessage by viewModel.noticeMessage.collectAsStateWithLifecycle()
    val studyContext by viewModel.studyContext.collectAsStateWithLifecycle()
    val flashcardAiState by viewModel.flashcardAiState.collectAsStateWithLifecycle()
    val contextSubtitle = studyContextSubtitle(studyContext)
    val isSaving = uiPhase == StudyUiPhase.AnswerSaving
    val knownCount = viewModel.knownCount
    val sessionSize = viewModel.sessionSize
    val isMixed = viewModel.isMixedSession

    val word = viewModel.currentCard
    var showAiDialog by remember(index, word?.id, word?.term, word?.meaning) { mutableStateOf(false) }
    LaunchedEffect(aiEnabled) {
        if (!aiEnabled) showAiDialog = false
    }
    if (word == null) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            WnHeader(title = "Flashcard", subtitle = contextSubtitle, onBack = onExit)
            if (words.isEmpty()) {
                Text(
                    text = "Chưa có từ vựng nào để học. Hãy thêm từ vào Tổ trước nhé!",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        return
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        WnHeader(
            title = "Flashcard",
            subtitle = contextSubtitle,
            onBack = onExit,
            trailing = { WnTextLink("Thống kê", onClick = viewModel::showStatistics) },
        )

        // Tiến độ phiên học
        Column {
            Row(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "Tiến độ",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = if (isMixed) "Câu ${index + 1}/$sessionSize" else "Thẻ ${index + 1}/$sessionSize",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(6.dp))
            WnProgressBar(progress = if (sessionSize > 0) (index + 1f) / sessionSize else 0f)
        }

        // Thẻ từ: chạm để lật
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .height(300.dp)
                .clickable { viewModel.flipCard() },
            shape = MaterialTheme.shapes.large,
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        ) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (!isFlipped) {
                    IconButton(
                        onClick = viewModel::speakCurrentWord,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                            contentDescription = "Phát âm ${word.term}",
                            tint = MaterialTheme.colorScheme.tertiary,
                        )
                    }
                }
                Column(
                    modifier = Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (isFlipped) {
                        Text(
                            text = word.term,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        word.phonetic?.let {
                            Text(
                                text = it,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(
                            text = word.meaning,
                            style = MaterialTheme.typography.displaySmall,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                    } else {
                        Text(
                            text = word.term,
                            style = MaterialTheme.typography.displayMedium,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                        word.phonetic?.let {
                            Text(
                                text = it,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = "Chạm để xem nghĩa",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        // Đánh giá thẻ (khóa thao tác khi đang lưu để chống nhấn đúp — FR-006, FR-015)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            WnGhostButton(
                text = "Chưa thuộc",
                onClick = { viewModel.markCard(false) },
                enabled = !isSaving,
                modifier = Modifier.weight(1f),
            )
            WnSuccessButton(
                text = "Đã thuộc",
                onClick = { viewModel.markCard(true) },
                enabled = !isSaving,
                modifier = Modifier.weight(1f),
            )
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
                    text = "Đang lưu tiến độ...",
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
        Text(
            text = if (isMixed) {
                "Đã đúng: ${viewModel.committedCorrectCount}/$sessionSize"
            } else {
                "Đã thuộc: $knownCount/$sessionSize"
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.align(Alignment.CenterHorizontally),
        )
        if (aiEnabled) Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            SmallFloatingActionButton(
                onClick = { showAiDialog = true },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ) {
                Icon(
                    imageVector = Icons.Filled.AutoAwesome,
                    contentDescription = "AI hỗ trợ từ đang học",
                )
            }
        }

        if (aiEnabled && showAiDialog) {
            key(index, word.id, word.term, word.meaning) {
                FlashcardAiDialog(
                    word = word.term,
                    aiState = flashcardAiState,
                    onAsk = viewModel::askFlashcardAi,
                    onRetry = viewModel::retryFlashcardAi,
                    onCancel = viewModel::cancelFlashcardAi,
                    onResetConversation = viewModel::resetFlashcardAi,
                    onDismiss = {
                        viewModel.cancelFlashcardAi()
                        showAiDialog = false
                    },
                )
            }
        }
    }
}

@Composable
private fun FlashcardAiDialog(
    word: String,
    aiState: FlashcardAiUiState,
    onAsk: (String) -> Unit,
    onRetry: () -> Unit,
    onCancel: () -> Unit,
    onResetConversation: () -> Unit,
    onDismiss: () -> Unit,
) {
    var question by remember(word) { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(24.dp),
        containerColor = MaterialTheme.colorScheme.background,
        titleContentColor = MaterialTheme.colorScheme.onBackground,
        textContentColor = MaterialTheme.colorScheme.onBackground,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Filled.AutoAwesome,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("WordNest AI")
                }
                if (aiState.turns.isNotEmpty() && !aiState.isLoading) {
                    TextButton(
                        onClick = onResetConversation,
                        modifier = Modifier.testTag("flashcard_ai_reset_button"),
                    ) {
                        Text("Hội thoại mới")
                    }
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 440.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(text = "Bạn đang học từ", style = MaterialTheme.typography.bodySmall)
                Text(
                    text = word,
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(text = "Bạn cần mình hỗ trợ gì?", style = MaterialTheme.typography.bodyMedium)

                OutlinedButton(
                    onClick = { onAsk("Tạo 2 câu ví dụ đơn giản.") },
                    enabled = !aiState.isLoading,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Tạo câu ví dụ") }

                OutlinedButton(
                    onClick = { onAsk("Giải thích cách sử dụng từ này.") },
                    enabled = !aiState.isLoading,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Giải thích cách dùng") }

                OutlinedButton(
                    onClick = { onAsk("Cho 3 từ vựng liên quan.") },
                    enabled = !aiState.isLoading,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Từ vựng liên quan") }

                aiState.turns.forEach { turn ->
                    val isUserTurn = turn.role == AiChatRole.USER
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = if (isUserTurn) {
                                MaterialTheme.colorScheme.secondaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            },
                        ),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = if (isUserTurn) "Bạn" else "WordNest AI",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = turn.text,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }

                if (aiState.isLoading) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("AI đang trả lời...")
                        }
                        TextButton(
                            onClick = onCancel,
                            modifier = Modifier.testTag("flashcard_ai_cancel_button"),
                        ) {
                            Text("Hủy")
                        }
                    }
                }

                aiState.error?.let { aiError ->
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("flashcard_ai_error_card"),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                        ),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = aiError.message,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                            if (aiState.canRetry) {
                                OutlinedButton(
                                    onClick = onRetry,
                                    modifier = Modifier.testTag("flashcard_ai_retry_button"),
                                ) {
                                    Text("Thử lại")
                                }
                            }
                        }
                    }
                }

                HorizontalDivider()

                OutlinedTextField(
                    value = question,
                    onValueChange = { question = it },
                    placeholder = { Text("Hỏi thêm về từ $word...") },
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 3,
                )

                Button(
                    onClick = {
                        val request = question.trim()
                        if (request.isNotBlank()) {
                            question = ""
                            onAsk(request)
                        }
                    },
                    enabled = question.isNotBlank() && !aiState.isLoading,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Gửi câu hỏi") }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Tiếp tục học") }
        },
    )
}

/**
 * Kết quả buổi học (F10): banner hoàn thành, tiến độ, hai ô thống kê
 * "Đã thuộc / Chưa thuộc", nút học lại từ chưa thuộc (US10) và đi tiếp
 * trắc nghiệm/điền từ.
 */
@Composable
fun FlashcardResultScreen(viewModel: StudyViewModel, onHome: () -> Unit = {}) {
    val result by viewModel.result.collectAsStateWithLifecycle()
    val remaining by viewModel.remainingCounts.collectAsStateWithLifecycle()
    val studyContext by viewModel.studyContext.collectAsStateWithLifecycle()
    val contextSubtitle = studyContextSubtitle(studyContext)
    val exitButtonLabel = studyExitLabel(studyContext.origin, isResultScreen = true)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        result?.let { r ->
            val isAllScope = r.sessionScope == StudyScope.ALL
            val hasMoreInScope = if (isAllScope) {
                (remaining?.remainingAllCount ?: 0) > 0
            } else {
                (remaining?.dueCount ?: 0) > 0
            }
            val remainingSummary = when {
                isAllScope && studyContext.isDeckScoped && hasMoreInScope ->
                    "Còn ${remaining?.remainingAllCount ?: 0} từ trong Tổ chưa học ở lượt này."
                isAllScope && studyContext.isDeckScoped ->
                    "Bạn đã đi qua toàn bộ từ trong Tổ này!"
                isAllScope && hasMoreInScope ->
                    "Còn ${remaining?.remainingAllCount ?: 0} từ trong lượt ôn toàn bộ."
                isAllScope ->
                    "Bạn đã xem hết lượt ôn toàn bộ!"
                hasMoreInScope ->
                    "Còn ${remaining?.dueCount ?: 0} từ cần học hôm nay."
                else ->
                    "Bạn đã hoàn thành hết từ cần học hôm nay!"
            }

            WnHeader(
                title = "Kết quả buổi học",
                subtitle = contextSubtitle,
                onBack = onHome,
            )

            WnResultBanner(
                title = if (!hasMoreInScope) {
                    when {
                        isAllScope && studyContext.isDeckScoped -> "Hoàn thành lượt học Tổ!"
                        isAllScope -> "Hoàn thành lượt ôn toàn bộ!"
                        else -> "Hoàn thành mục tiêu hôm nay!"
                    }
                } else {
                    "Hoàn thành phiên học!"
                },
                subtitle = "Flashcard • Bạn đã hoàn tất ${r.totalCount} từ • $remainingSummary",
            )

            WnProgressBar(
                progress = if (r.totalCount > 0) r.correctCount.toFloat() / r.totalCount else 0f,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                WnStatCard(
                    value = r.correctCount.toString(),
                    label = "Đã thuộc",
                    icon = "✓",
                    modifier = Modifier.weight(1f),
                )
                WnStatCard(
                    value = (r.totalCount - r.correctCount).toString(),
                    label = "Chưa thuộc",
                    icon = "↺",
                    modifier = Modifier.weight(1f),
                )
            }

            // Một nút chính duy nhất theo ngữ cảnh (FR-011, FR-012, T036):
            // Còn từ trong phạm vi -> "Học tiếp phiên mới"; đã hết -> "Ôn thêm tự do".
            if (hasMoreInScope) {
                WnPrimaryButton(
                    text = "Học tiếp phiên mới",
                    onClick = viewModel::continueSession,
                )
            } else {
                WnPrimaryButton(
                    text = if (studyContext.isDeckScoped) "Học lại Tổ này" else "Ôn thêm tự do",
                    onClick = { viewModel.startFreeReview() },
                )
            }

            // US10 + 007 T025: hành động làm lại từ chưa thuộc.
            if (viewModel.hasUnknownWordsToReview) {
                WnGhostButton(
                    text = if (studyContext.isDeckScoped) {
                        "Ôn lại ${r.wrongWords.size} từ chưa thuộc"
                    } else {
                        "Ôn tự do ${r.wrongWords.size} từ chưa thuộc"
                    },
                    onClick = viewModel::reviewUnknown,
                )
            }

            val switchScope = if (!hasMoreInScope && !isAllScope) StudyScope.ALL else r.sessionScope
            val switchSuffix = if (switchScope == StudyScope.ALL && !isAllScope) " (ôn tự do)" else ""

            if (viewModel.canStartQuiz) {
                WnGhostButton(
                    text = "Làm trắc nghiệm$switchSuffix",
                    onClick = { viewModel.startQuiz(scopeOverride = switchScope) },
                )
            } else {
                Text(
                    text = "Cần ít nhất 4 từ có nghĩa khác nhau để học Trắc nghiệm. Bạn vẫn có thể học Điền từ hoặc thêm từ vào Tổ.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            WnGhostButton(
                text = "Điền từ$switchSuffix",
                onClick = { viewModel.startTypeIn(scopeOverride = switchScope) },
            )

            WnGhostButton(text = "Xem thống kê", onClick = viewModel::showStatistics)
            WnTextLink(
                text = exitButtonLabel,
                onClick = onHome,
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )
        }
    }
}
