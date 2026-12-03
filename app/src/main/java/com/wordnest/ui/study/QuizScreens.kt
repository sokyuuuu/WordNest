package com.wordnest.ui.study

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wordnest.data.study.StudyScope
import com.wordnest.data.study.StudySessionMode
import com.wordnest.data.study.StudyUiPhase
import com.wordnest.ui.components.WnCard
import com.wordnest.ui.components.WnHeader
import com.wordnest.ui.components.WnOptionButton
import com.wordnest.ui.components.WnOptionState
import com.wordnest.ui.components.WnPrimaryButton
import com.wordnest.ui.components.WnProgressBar
import com.wordnest.ui.components.WnResultBanner
import com.wordnest.ui.components.WnStatCard
import com.wordnest.ui.components.WnTextLink
import com.wordnest.viewmodel.StudyViewModel

/**
 * Trắc nghiệm (F12): mục tiêu "Chọn nghĩa đúng của từ sau.", thẻ từ kèm
 * phiên âm, 4 ô đáp án 2×2; báo đúng (✓ xanh) / sai (⊗ đỏ) ngay khi chọn.
 */
@Composable
fun QuizScreen(
    viewModel: StudyViewModel,
    onExit: () -> Unit = viewModel::requestExit,
) {
    val context = LocalContext.current
    LaunchedEffect(viewModel, context) {
        viewModel.speakerErrorEvents.collect { message ->
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }
    DisposableEffect(viewModel) {
        onDispose { viewModel.shutdownSpeaker() }
    }

    val quizIndex by viewModel.quizIndex.collectAsStateWithLifecycle()
    val selected by viewModel.selected.collectAsStateWithLifecycle()
    val uiPhase by viewModel.uiPhase.collectAsStateWithLifecycle()
    val saveError by viewModel.saveError.collectAsStateWithLifecycle()
    val noticeMessage by viewModel.noticeMessage.collectAsStateWithLifecycle()
    val studyContext by viewModel.studyContext.collectAsStateWithLifecycle()
    val isSaving = uiPhase == StudyUiPhase.AnswerSaving

    val question = viewModel.currentQuestion ?: return

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        WnHeader(
            title = "Trắc nghiệm",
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
                    text = "Câu ${quizIndex + 1}/${viewModel.quizTotal}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(6.dp))
            val answered = if (selected != null) 1f else 0f
            WnProgressBar(
                progress = if (viewModel.quizTotal > 0) (quizIndex + answered) / viewModel.quizTotal else 0f,
            )
        }

        Text(
            text = "Chọn nghĩa đúng của từ sau.",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onBackground,
        )

        // Thẻ từ cần chọn nghĩa
        WnCard(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = question.word.term,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    question.word.phonetic?.let {
                        Text(
                            text = it,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                IconButton(onClick = viewModel::speakCurrentWord) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                        contentDescription = "Phát âm ${question.word.term}",
                        tint = MaterialTheme.colorScheme.tertiary,
                    )
                }
            }
        }

        // Ô đáp án 2×2 (dùng vị trí thật thay vì indexOf để tránh va nghĩa trùng)
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            question.options.withIndex().toList().chunked(2).forEach { rowOptions ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    rowOptions.forEach { (optionIndex, optionLabel) ->
                        val state = when {
                            selected == null -> WnOptionState.Normal
                            optionIndex == question.correctIndex -> WnOptionState.Correct
                            optionIndex == selected -> WnOptionState.Wrong
                            else -> WnOptionState.Normal
                        }
                        WnOptionButton(
                            text = optionLabel,
                            state = state,
                            onClick = { viewModel.answerQuestion(optionIndex) },
                            enabled = selected == null && !isSaving,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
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

        val answered = selected != null
        if (answered) {
            val isCorrect = selected == question.correctIndex
            Text(
                text = if (isCorrect) "🎉 Chính xác!" else "😢 Chưa chính xác!",
                style = MaterialTheme.typography.titleMedium,
                color = if (isCorrect) {
                    MaterialTheme.colorScheme.secondary
                } else {
                    MaterialTheme.colorScheme.error
                },
            )
            if (!isCorrect) {
                Text(
                    text = "Đáp án đúng: ${question.word.meaning}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            WnPrimaryButton(
                text = if (quizIndex < viewModel.quizTotal - 1) "Câu tiếp theo" else "Xem kết quả",
                onClick = viewModel::nextQuizQuestion,
            )
        }
    }
}

/**
 * Kết quả bài kiểm tra / bài điền từ (F13): điểm số, hai ô "Câu đúng /
 * Câu sai", danh sách "Từ cần ôn lại" và nút làm lại.
 */
@Composable
fun QuizResultScreen(viewModel: StudyViewModel, onHome: () -> Unit = {}) {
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
            val isMixedResult = r.sessionMode == StudySessionMode.MIXED
            val isMixedFailedGate = isMixedResult && !r.passedThreshold
            val isTypeInResult = r.sessionMode == StudySessionMode.TYPE_IN ||
                r.title.contains("điền", ignoreCase = true)
            val isAllScope = r.sessionScope == StudyScope.ALL
            val hasMoreInScope = when {
                isMixedResult -> (remaining?.totalActiveCount ?: 0) > 0
                isAllScope -> (remaining?.remainingAllCount ?: 0) > 0
                else -> (remaining?.dueCount ?: 0) > 0
            }
            val remainingSummary = when {
                isMixedFailedGate ->
                    "Đã ghi nhận hoàn thành ngày ấp hôm nay. Cần đúng trên 70% để mở phiên từ mới — hãy ôn lại ${r.wrongWords.size} từ làm sai (SRS cũng đã xếp lịch sớm hơn)."
                isMixedResult -> buildString {
                    append("Đạt ${r.accuracyPercent}% (> 70%) — đã ghi nhận hoàn thành ngày ấp hôm nay. ")
                    val dueLeft = remaining?.dueCount ?: 0
                    if (dueLeft > 0) {
                        append("Còn $dueLeft từ cần học hôm nay theo SRS.")
                    } else {
                        append("Đã hoàn thành từ đến hạn hôm nay.")
                    }
                    if (r.wrongWords.isNotEmpty()) {
                        append(" ${r.wrongWords.size} từ làm sai sẽ được ưu tiên ôn sớm ở phiên tới.")
                    }
                }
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
                title = r.title,
                subtitle = contextSubtitle,
                onBack = onHome,
            )

            WnResultBanner(
                title = when {
                    isMixedFailedGate -> "Chưa đạt trên 70% (${r.accuracyPercent}%)"
                    isMixedResult -> "Hoàn thành phiên học! (${r.accuracyPercent}%)"
                    isTypeInResult -> "Hoàn thành bài điền từ!"
                    else -> "Hoàn thành bài kiểm tra!"
                },
                subtitle = "${studyModeDisplayName(r.sessionMode)} • $remainingSummary",
            )

            Text(
                text = "${r.correctCount} / ${r.totalCount}",
                style = MaterialTheme.typography.displayLarge,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Text(
                text = "Điểm số",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                    label = "Câu đúng",
                    icon = "✓",
                    modifier = Modifier.weight(1f),
                )
                WnStatCard(
                    value = (r.totalCount - r.correctCount).toString(),
                    label = "Câu sai",
                    icon = "↺",
                    modifier = Modifier.weight(1f),
                )
            }

            if (r.wrongWords.isEmpty()) {
                Text(
                    text = "Bạn đã làm đúng hết, tiếp tục duy trì nhé! 🌱",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = "Từ cần ôn lại",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.align(Alignment.Start),
                    )
                    r.wrongWords.forEach { word ->
                        WnCard(modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(16.dp)) {
                                Text(
                                    text = word.term,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onBackground,
                                )
                                Text(
                                    text = word.meaning,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }

            // Một nút chính duy nhất theo ngữ cảnh (FR-011, FR-012, T036 + ngưỡng >70% ở phiên trộn).
            if (isMixedFailedGate && r.wrongWords.isNotEmpty()) {
                WnPrimaryButton(
                    text = "Ôn lại ${r.wrongWords.size} từ vừa sai",
                    onClick = viewModel::continueSession,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("mixed_retry_wrong_button"),
                )
            } else if (hasMoreInScope) {
                WnPrimaryButton(
                    text = "Học tiếp phiên mới",
                    onClick = viewModel::continueSession,
                )
            } else {
                WnPrimaryButton(
                    text = if (studyContext.isDeckScoped) "Học lại Tổ này" else "Ôn thêm tự do",
                    onClick = {
                        viewModel.startFreeReview(
                            modeOverride = if (isTypeInResult) StudySessionMode.TYPE_IN else StudySessionMode.QUIZ,
                        )
                    },
                )
            }
            WnTextLink(
                text = exitButtonLabel,
                onClick = onHome,
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )
        }
    }
}
