package com.wordnest.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.wordnest.data.auth.ReadySession
import com.wordnest.ui.components.WnTextLink
import com.wordnest.ui.decks.components.ConfirmDialog

/** A confirmation is discarded as soon as the admitted account or generation changes. */
@Composable
internal fun SignOutAction(
    session: ReadySession,
    onSignOut: (ReadySession) -> Unit,
) {
    var confirmation by remember(session.uid, session.generation) {
        mutableStateOf<ReadySession?>(null)
    }

    WnTextLink(text = "Đăng xuất", onClick = { confirmation = session })

    confirmation?.let { expectedSession ->
        ConfirmDialog(
            title = "Đăng xuất?",
            message = "Bạn có muốn đăng xuất khỏi tài khoản này?",
            confirmText = "Đăng xuất",
            isDestructive = false,
            onConfirm = {
                // Clear synchronously so a second click cannot dispatch another coordinator call.
                if (confirmation == expectedSession) {
                    confirmation = null
                    onSignOut(expectedSession)
                }
            },
            onDismiss = { confirmation = null },
        )
    }
}
