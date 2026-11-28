package com.wordnest.ui.study

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wordnest.ui.components.WnGhostButton
import com.wordnest.ui.components.WnHeader
import com.wordnest.ui.components.WnPrimaryButton
import com.wordnest.viewmodel.StudyMode
import com.wordnest.viewmodel.StudyViewModel

/**
 * Màn hình trung tâm của luồng học, điều hướng nội bộ qua [StudyMode]
 * trong khi Navigation giữ route "study".
 */
@Composable
fun StudyFlowScreen(
    viewModel: StudyViewModel,
    onExit: () -> Unit,
    onAddCard: () -> Unit = {},
) {
    val mode by viewModel.mode.collectAsStateWithLifecycle()
    val words by viewModel.words.collectAsStateWithLifecycle()

    if (words.isEmpty() && mode != StudyMode.STATISTICS) {
        EmptyDeckScreen(onExit = onExit, onAddCard = onAddCard)
        return
    }

    when (mode) {
        StudyMode.FLASHCARD -> FlashcardScreen(viewModel, onExit)
        StudyMode.FLASHCARD_RESULT -> FlashcardResultScreen(viewModel, onHome = onExit)
        StudyMode.QUIZ -> QuizScreen(viewModel)
        StudyMode.QUIZ_RESULT -> QuizResultScreen(viewModel, onHome = onExit)
        StudyMode.TYPE_IN -> TypeInScreen(viewModel)
        StudyMode.STATISTICS -> StatisticsScreen(viewModel)
    }
}

@Composable
private fun EmptyDeckScreen(onExit: () -> Unit, onAddCard: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        WnHeader(title = "Tủ từ", onBack = onExit)
        Text(text = "🪺", style = MaterialTheme.typography.displayLarge)
        Text(
            text = "Tủ này chưa có thẻ nào.",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground,
        )
        WnPrimaryButton(text = "Thêm thẻ đầu tiên", onClick = onAddCard)
        WnGhostButton(text = "Quay lại", onClick = onExit)
    }
}
