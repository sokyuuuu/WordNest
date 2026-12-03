package com.wordnest.ui.settings

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.espresso.Espresso.pressBack
import androidx.test.platform.app.InstrumentationRegistry
import com.wordnest.data.auth.ReadySession
import com.wordnest.ui.theme.WordNestTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class SignOutActionTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun cancelAndBackDismissConfirmationWithoutSigningOut() {
        val confirmed = mutableListOf<ReadySession>()
        compose.setContent {
            WordNestTheme { SignOutAction(ReadySession("A", 1), confirmed::add) }
        }

        compose.onNodeWithText("Đăng xuất").performClick()
        compose.onNodeWithText("Đăng xuất?").assertIsDisplayed()
        compose.runOnIdle { assertTrue(confirmed.isEmpty()) }
        compose.onNodeWithText("Hủy").performClick()
        compose.onNodeWithText("Đăng xuất?").assertDoesNotExist()
        compose.runOnIdle { assertTrue(confirmed.isEmpty()) }

        compose.onNodeWithText("Đăng xuất").performClick()
        compose.onNodeWithText("Đăng xuất?").assertIsDisplayed()
        pressBack()
        compose.onNodeWithText("Đăng xuất?").assertDoesNotExist()
        compose.runOnIdle { assertTrue(confirmed.isEmpty()) }
    }

    @Test
    fun rapidConfirmationDispatchesOnlyOnceForCapturedSession() {
        val expectedSession = ReadySession("A", 1)
        val confirmed = mutableListOf<ReadySession>()
        compose.setContent {
            WordNestTheme { SignOutAction(expectedSession, confirmed::add) }
        }
        compose.onNodeWithText("Đăng xuất").performClick()
        val confirm = compose.onNode(hasText("Đăng xuất") and hasAnyAncestor(isDialog()))
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action!!

        // Exercise two taps delivered before Compose removes the dialog.
        compose.runOnIdle {
            confirm()
            confirm()
            assertEquals(listOf(expectedSession), confirmed)
        }
        compose.onNodeWithText("Đăng xuất?").assertDoesNotExist()
    }

    @Test
    fun tappingOutsideDialogKeepsSession() {
        val confirmed = mutableListOf<ReadySession>()
        compose.setContent {
            WordNestTheme { SignOutAction(ReadySession("A", 1), confirmed::add) }
        }
        compose.onNodeWithText("Đăng xuất").performClick()
        compose.onNodeWithText("Đăng xuất?").assertIsDisplayed()

        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val downTime = SystemClock.uptimeMillis()
        val y = instrumentation.targetContext.resources.displayMetrics.heightPixels / 2f
        // Material dialogs have a horizontal margin; this tap is outside their window.
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, 1f, y, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try {
                assertTrue(instrumentation.uiAutomation.injectInputEvent(event, true))
            } finally {
                event.recycle()
            }
        }

        compose.onNodeWithText("Đăng xuất?").assertDoesNotExist()
        compose.runOnIdle { assertTrue(confirmed.isEmpty()) }
    }

    @Test
    fun accountOrGenerationChangeDiscardsOldConfirmation() {
        val session = mutableStateOf(ReadySession("A", 1))
        val confirmed = mutableListOf<ReadySession>()
        compose.setContent {
            WordNestTheme { SignOutAction(session.value, confirmed::add) }
        }
        for (newSession in listOf(ReadySession("A", 2), ReadySession("B", 3))) {
            compose.onNodeWithText("Đăng xuất").performClick()
            compose.onNodeWithText("Đăng xuất?").assertIsDisplayed()
            compose.runOnIdle { session.value = newSession }
            compose.onNodeWithText("Đăng xuất?").assertDoesNotExist()
            compose.runOnIdle { assertTrue(confirmed.isEmpty()) }
        }

        compose.onNodeWithText("Đăng xuất").performClick()
        compose.onNode(hasText("Đăng xuất") and hasAnyAncestor(isDialog())).performClick()
        compose.runOnIdle { assertEquals(listOf(ReadySession("B", 3)), confirmed) }
    }
}
