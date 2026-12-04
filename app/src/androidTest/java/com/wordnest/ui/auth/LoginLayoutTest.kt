package com.wordnest.ui.auth

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.wordnest.ui.theme.WnColor
import com.wordnest.ui.theme.WordNestTheme
import java.io.File
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Real Compose layout and rendering, with provider actions stubbed to avoid network or SDK UI. */
class LoginLayoutTest {
    @get:Rule
    val compose = createComposeRule()

    private var googleClicks = 0
    private var facebookClicks = 0

    private fun renderLogin(dark: Boolean = false, compact: Boolean = false) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = if (compact) 1.5f else 1f),
            ) {
                WordNestTheme(darkTheme = dark) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                        Box(
                            modifier = if (compact) Modifier.width(320.dp).height(500.dp)
                            else Modifier.fillMaxSize(),
                        ) {
                            LoginScreenContent(
                                busy = false,
                                googleAvailable = true,
                                reason = null,
                                onGoogleSignIn = { googleClicks++ },
                                onRetryConfig = {},
                                facebookButton = {
                                    SignInProviderButton(
                                        text = "Đăng nhập với Facebook",
                                        onClick = { facebookClicks++ },
                                        modifier = Modifier.testTag("login_facebook_button"),
                                    )
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    @Test
    fun lightLogin_centersTitleAndEnlargedMascotAboveUsableProviderActions() {
        renderLogin()

        val screen = compose.onNodeWithTag("login_screen").getUnclippedBoundsInRoot()
        val title = compose.onNodeWithTag("login_title").getUnclippedBoundsInRoot()
        val mascot = compose.onNodeWithTag("wordnest_mascot").getUnclippedBoundsInRoot()
        val google = compose.onNodeWithTag("login_google_button").getUnclippedBoundsInRoot()
        val facebook = compose.onNodeWithTag("login_facebook_button").getUnclippedBoundsInRoot()

        val titleCenter = (title.left.value + title.right.value) / 2f
        val screenCenter = (screen.left.value + screen.right.value) / 2f
        assertTrue("Login title must be centered", abs(titleCenter - screenCenter) < 4f)
        val mascotWidth = mascot.right - mascot.left
        val mascotHeight = mascot.bottom - mascot.top
        assertTrue("Mascot must be larger than its 156dp splash size", mascotWidth > 156.dp)
        assertTrue("Mascot must keep its square proportions", abs(mascotWidth.value - mascotHeight.value) < 1f)
        assertTrue("Google must follow the mascot", google.top >= mascot.bottom)
        assertTrue("Facebook must follow Google", facebook.top >= google.bottom)
        compose.onNodeWithContentDescription("Quay lại").assertDoesNotExist()
        compose.onNodeWithTag("login_google_button").assertIsDisplayed().assertIsEnabled().performClick()
        compose.onNodeWithTag("login_facebook_button").assertIsDisplayed().assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(1, googleClicks)
            assertEquals(1, facebookClicks)
        }

        val bitmap = capture("login-layout-light.png")
        assertEquals("Light login keeps the cream background", WnColor.Cream.toArgb(), bitmap.getPixel(1, 1))
    }

    @Test
    fun darkLogin_rendersThemeAndKeepsBothProvidersAvailable() {
        renderLogin(dark = true)

        compose.onNodeWithTag("login_title").assertIsDisplayed()
        compose.onNodeWithTag("wordnest_mascot").assertIsDisplayed()
        compose.onNodeWithTag("login_google_button").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithTag("login_facebook_button").assertIsDisplayed().assertIsEnabled()
        val bitmap = capture("login-layout-dark.png")
        assertEquals("Dark login follows the app theme", WnColor.CreamDark.toArgb(), bitmap.getPixel(1, 1))
    }

    @Test
    fun smallLogin_largeTextCanScrollToAndUseBothProviders() {
        renderLogin(compact = true)

        compose.onNodeWithTag("login_title").assertIsDisplayed()
        compose.onNodeWithContentDescription("Quay lại").assertDoesNotExist()
        compose.onNodeWithTag("login_google_button")
            .performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
        compose.onNodeWithTag("login_facebook_button")
            .performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals("Google remains usable with larger text", 1, googleClicks)
            assertEquals("Facebook remains usable with larger text", 1, facebookClicks)
        }
        capture("login-layout-small.png")
    }

    private fun capture(name: String): Bitmap {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val directory = checkNotNull(context.getExternalFilesDir("ui-previews"))
        check(directory.isDirectory || directory.mkdirs())
        val bitmap = compose.onNodeWithTag("login_screen").captureToImage().asAndroidBitmap()
        File(directory, name).outputStream().use { output ->
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
        }
        return bitmap
    }
}
