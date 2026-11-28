package com.wordnest.ui.decks

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wordnest.ui.components.WnHeader
import com.wordnest.ui.components.WnPrimaryButton
import com.wordnest.viewmodel.DeckViewModel

/** Màn thêm 1 thẻ từ vào tủ (chỉ cho người dùng đã đăng nhập). */
@Composable
fun AddCardScreen(viewModel: DeckViewModel, deckId: String, onBack: () -> Unit) {
    val error by viewModel.error.collectAsStateWithLifecycle()
    val isLoading by viewModel.isLoading.collectAsStateWithLifecycle()
    var term by remember { mutableStateOf("") }
    var meaning by remember { mutableStateOf("") }
    var phonetic by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        WnHeader(title = "Thêm thẻ", onBack = onBack)

        if (!viewModel.isLoggedIn) {
            Text(
                text = "Hãy đăng nhập trong mục Cài đặt để thêm thẻ vào tủ.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            return@Column
        }

        OutlinedTextField(
            value = term,
            onValueChange = { term = it },
            label = { Text("Từ tiếng Anh") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = meaning,
            onValueChange = { meaning = it },
            label = { Text("Nghĩa") },
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = phonetic,
            onValueChange = { phonetic = it },
            label = { Text("Phiên âm (không bắt buộc)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        WnPrimaryButton(
            text = if (isLoading) "Đang lưu..." else "Lưu thẻ",
            onClick = {
                viewModel.addCard(
                    deckId = deckId,
                    term = term.trim(),
                    meaning = meaning.trim(),
                    phonetic = phonetic.trim(),
                    onSuccess = {
                        term = ""
                        meaning = ""
                        phonetic = ""
                    },
                )
            },
            enabled = term.isNotBlank() && meaning.isNotBlank() && !isLoading,
            modifier = Modifier.fillMaxWidth(),
        )

        val errorText = error
        if (!errorText.isNullOrEmpty()) {
            Text(
                text = errorText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}
