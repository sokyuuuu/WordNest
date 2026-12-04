package com.wordnest.ui.study

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wordnest.data.study.StudyScope
import com.wordnest.data.study.StudySessionMode
import com.wordnest.data.study.StudyUiPhase
import com.wordnest.ui.components.WnCard
import com.wordnest.ui.components.WnGhostButton
import com.wordnest.ui.components.WnHeader
import com.wordnest.ui.components.WnPrimaryButton
import com.wordnest.ui.components.WnResultBanner
import com.wordnest.ui.components.WnTextLink
import com.wordnest.ui.navigation.StudyOrigin
import com.wordnest.viewmodel.StudyContext
import com.wordnest.viewmodel.StudyExitTarget
import com.wordnest.viewmodel.StudyMode
import com.wordnest.viewmodel.StudyViewModel

internal fun studyModeDisplayName(mode: StudySessionMode): String = when (mode) {
    StudySessionMode.FLASHCARD -> "Flashcard"
    StudySessionMode.QUIZ -> "Trắc nghiệm"
    StudySessionMode.TYPE_IN -> "Điền từ"
    StudySessionMode.MIXED -> "Ôn tập tổng hợp"
}

internal fun studyScopeDisplayName(scope: StudyScope, isDeckScoped: Boolean): String = when (scope) {
    StudyScope.DUE -> if (isDeckScoped) "Ôn theo SRS của Tổ" else "Ôn theo SRS"
    StudyScope.ALL -> if (isDeckScoped) "Ôn toàn bộ Tổ" else "Ôn toàn bộ"
}

internal fun studyContextSubtitle(context: StudyContext): String {
    return when {
        !context.deckName.isNullOrBlank() -> "Tổ: ${context.deckName}"
        context.isDeckScoped -> "Học theo Tổ"
        context.mode == StudySessionMode.MIXED && context.isRetryWrongOnly ->
            "Ôn lại từ sai • Đạt trên 70% để mở phiên mới"
        context.mode == StudySessionMode.MIXED -> "Tất cả Tổ • Trộn 2 cách học (SRS)"
        else -> "Tất cả Tổ • ${studyScopeDisplayName(context.scope, false)}"
    }
}

internal fun studyExitLabel(
    origin: StudyOrigin,
    isResultScreen: Boolean = false,
): String = when (origin) {
    StudyOrigin.DECK_DETAIL -> "Về Tổ"
    StudyOrigin.HOME -> if (isResultScreen) "Về Trang chủ" else "Về trang chủ"
}

/**
 * Màn hình trung tâm của luồng học (006 + 007):
 * - Điều phối máy trạng thái [StudyUiPhase] và [StudyMode] cho cả phiên toàn cục và phiên theo Tổ.
 * - Truyền thống nhất [StudyViewModel.requestExit] cho Header Back, Back hệ thống ([BackHandler])
 *   và nút rời màn kết quả; tuyệt đối không gọi `showStatistics` khi thoát.
 * - Khi đang ở `AnswerSaving`, hoãn thoát tới khi giao dịch Room kết thúc rồi mới gọi [onExit]/[onExitToDeckList].
 */
@Composable
fun StudyFlowScreen(
    viewModel: StudyViewModel,
    onExit: () -> Unit,
    onExitToDeckList: () -> Unit = onExit,
) {
    LaunchedEffect(viewModel) {
        viewModel.ensureSessionStarted()
    }

    LaunchedEffect(viewModel) {
        viewModel.exitEvents.collect { target ->
            when (target) {
                StudyExitTarget.ORIGIN -> onExit()
                StudyExitTarget.DECK_LIST -> onExitToDeckList()
            }
        }
    }

    val mode by viewModel.mode.collectAsStateWithLifecycle()
    val uiPhase by viewModel.uiPhase.collectAsStateWithLifecycle()
    val activeRequest by viewModel.activeRequest.collectAsStateWithLifecycle()
    val studyContext by viewModel.studyContext.collectAsStateWithLifecycle()

    BackHandler(enabled = true) {
        if (mode == StudyMode.STATISTICS) {
            viewModel.backFromStatistics()
        } else {
            viewModel.requestExit()
        }
    }

    if (mode == StudyMode.STATISTICS) {
        StatisticsScreen(viewModel)
        return
    }

    val exitLabel = studyExitLabel(studyContext.origin, isResultScreen = false)
    val contextSubtitle = studyContextSubtitle(studyContext)

    when (val phase = uiPhase) {
        StudyUiPhase.Idle,
        StudyUiPhase.Loading,
        -> {
            StudyLoadingScreen(
                title = studyModeDisplayName(studyContext.mode),
                subtitle = contextSubtitle,
                onExit = viewModel::requestExit,
            )
        }

        StudyUiPhase.EmptyVocabulary -> {
            StudyStatusScreen(
                headerTitle = studyModeDisplayName(studyContext.mode),
                headerSubtitle = contextSubtitle,
                title = "Chưa có từ vựng nào để học",
                message = if (studyContext.isDeckScoped) {
                    "Tổ này chưa có từ nào. Hãy quay lại Tổ để thêm từ trước khi bắt đầu phiên học."
                } else {
                    "Hãy thêm từ vào Tổ trước để bắt đầu phiên học đầu tiên nhé."
                },
                primaryButtonText = exitLabel,
                onPrimaryClick = viewModel::requestExit,
                onBack = viewModel::requestExit,
            )
        }

        is StudyUiPhase.EmptyDue -> {
            val isAllScope = activeRequest?.scope == StudyScope.ALL
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                WnHeader(
                    title = studyModeDisplayName(studyContext.mode),
                    subtitle = contextSubtitle,
                    onBack = viewModel::requestExit,
                )
                WnResultBanner(
                    title = if (isAllScope) {
                        "Đã xem hết lượt ôn toàn bộ!"
                    } else {
                        "Đã hoàn thành từ cần học hôm nay!"
                    },
                    subtitle = if (isAllScope) {
                        "Bạn đã đi qua toàn bộ ${phase.totalVocabularyCount} từ trong lượt này."
                    } else if (studyContext.isDeckScoped) {
                        "Không còn từ đến hạn hôm nay trong Tổ này. Bạn có thể chọn ôn thêm tự do nếu muốn luyện tiếp."
                    } else {
                        "Không còn từ đến hạn hôm nay. Nếu muốn luyện thêm, bạn có thể chọn ôn tự do."
                    },
                )
                WnPrimaryButton(
                    text = "Ôn thêm tự do",
                    onClick = { viewModel.startFreeReview() },
                )
                WnTextLink(
                    text = exitLabel,
                    onClick = viewModel::requestExit,
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                )
            }
        }

        is StudyUiPhase.InvalidVocabulary -> {
            StudyStatusScreen(
                headerTitle = "Cần sửa dữ liệu từ",
                headerSubtitle = contextSubtitle,
                title = "Phát hiện ${phase.invalidCount} từ bị thiếu nội dung",
                message = "Có ${phase.invalidCount} từ đang trống phần từ hoặc nghĩa nên chưa thể lập phiên học. Hãy quay lại Tổ để chỉnh sửa các từ này rồi thử lại.",
                primaryButtonText = exitLabel,
                onPrimaryClick = viewModel::requestExit,
                secondaryButtonText = "Thử lại",
                onSecondaryClick = viewModel::retryLoadSession,
                onBack = viewModel::requestExit,
            )
        }

        is StudyUiPhase.NotEnoughDistinctMeanings -> {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                WnHeader(
                    title = "Trắc nghiệm",
                    subtitle = contextSubtitle,
                    onBack = viewModel::requestExit,
                )
                WnCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "Chưa đủ nghĩa khác nhau",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                        Text(
                            text = "Cần ít nhất ${phase.requiredCount} từ có nghĩa khác nhau để học Trắc nghiệm (hiện có ${phase.distinctMeaningCount}). Bạn có thể chuyển sang Flashcard, Điền từ hoặc thêm từ mới.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                WnPrimaryButton(
                    text = "Học bằng Flashcard",
                    onClick = {
                        val req = activeRequest
                        if (req != null) {
                            viewModel.startSession(req.copy(mode = StudySessionMode.FLASHCARD))
                        } else {
                            viewModel.startDefaultGlobalSession(mode = StudySessionMode.FLASHCARD)
                        }
                    },
                )
                WnGhostButton(
                    text = "Học bằng Điền từ",
                    onClick = {
                        val req = activeRequest
                        if (req != null) {
                            viewModel.startSession(req.copy(mode = StudySessionMode.TYPE_IN))
                        } else {
                            viewModel.startDefaultGlobalSession(mode = StudySessionMode.TYPE_IN)
                        }
                    },
                )
                WnTextLink(
                    text = exitLabel,
                    onClick = viewModel::requestExit,
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                )
            }
        }

        is StudyUiPhase.MissingOrForbiddenDeck -> {
            StudyStatusScreen(
                headerTitle = "Học từ vựng",
                title = "Không thể mở Tổ này",
                message = phase.message,
                primaryButtonText = "Về danh sách Tổ",
                onPrimaryClick = viewModel::requestExit,
                onBack = viewModel::requestExit,
            )
        }

        is StudyUiPhase.InvalidRequest -> {
            StudyStatusScreen(
                headerTitle = "Học từ vựng",
                title = "Yêu cầu học không hợp lệ",
                message = phase.message,
                primaryButtonText = "Quay lại",
                onPrimaryClick = viewModel::requestExit,
                onBack = viewModel::requestExit,
            )
        }

        StudyUiPhase.CancelledUserChanged -> {
            StudyStatusScreen(
                headerTitle = "Phiên học đã đóng",
                title = "Tài khoản đã thay đổi",
                message = "Phiên học trước đã kết thúc để bảo vệ dữ liệu của từng tài khoản.",
                primaryButtonText = "Về trang chủ",
                onPrimaryClick = viewModel::requestExit,
                onBack = viewModel::requestExit,
            )
        }

        is StudyUiPhase.Error -> {
            StudyStatusScreen(
                headerTitle = studyModeDisplayName(studyContext.mode),
                headerSubtitle = contextSubtitle,
                title = "Chưa mở được phiên học",
                message = phase.message,
                primaryButtonText = "Thử lại",
                onPrimaryClick = viewModel::retryLoadSession,
                secondaryButtonText = exitLabel,
                onSecondaryClick = viewModel::requestExit,
                onBack = viewModel::requestExit,
            )
        }

        StudyUiPhase.Ready,
        StudyUiPhase.AnswerSaving,
        StudyUiPhase.Result,
        -> {
            when (mode) {
                StudyMode.FLASHCARD -> FlashcardScreen(viewModel, onExit = viewModel::requestExit)
                StudyMode.FLASHCARD_RESULT -> FlashcardResultScreen(viewModel, onHome = viewModel::requestExit)
                StudyMode.QUIZ -> QuizScreen(viewModel, onExit = viewModel::requestExit)
                StudyMode.QUIZ_RESULT -> QuizResultScreen(viewModel, onHome = viewModel::requestExit)
                StudyMode.TYPE_IN -> TypeInScreen(viewModel, onExit = viewModel::requestExit)
                StudyMode.STATISTICS -> StatisticsScreen(viewModel)
            }
        }
    }
}

@Composable
private fun StudyLoadingScreen(
    title: String,
    subtitle: String?,
    onExit: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        WnHeader(title = title, subtitle = subtitle, onBack = onExit)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                Text(
                    text = "Đang chuẩn bị phiên học.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun StudyStatusScreen(
    headerTitle: String,
    title: String,
    message: String,
    primaryButtonText: String,
    onPrimaryClick: () -> Unit,
    headerSubtitle: String? = null,
    secondaryButtonText: String? = null,
    onSecondaryClick: (() -> Unit)? = null,
    onBack: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        WnHeader(title = headerTitle, subtitle = headerSubtitle, onBack = onBack)
        WnCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        WnPrimaryButton(text = primaryButtonText, onClick = onPrimaryClick)
        if (secondaryButtonText != null && onSecondaryClick != null) {
            WnGhostButton(text = secondaryButtonText, onClick = onSecondaryClick)
        }
    }
}
