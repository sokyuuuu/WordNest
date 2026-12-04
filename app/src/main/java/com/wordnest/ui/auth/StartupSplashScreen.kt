package com.wordnest.ui.auth

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.tooling.preview.Preview
import com.wordnest.ui.components.WordNestBrand
import com.wordnest.ui.theme.WordNestTheme

/** Brand-only introduction; finishing it never grants an authenticated session. */
@Composable
internal fun StartupSplashScreen() {
    Surface(
        modifier = Modifier.fillMaxSize().testTag("startup_splash"),
        color = MaterialTheme.colorScheme.background,
    ) {
        Box(
            modifier = Modifier.fillMaxSize().padding(24.dp),
            contentAlignment = Alignment.Center,
        ) {
            WordNestBrand(mascotSize = 156.dp)
        }
    }
}

@Preview(showBackground = true, widthDp = 360, heightDp = 780)
@Composable
private fun StartupSplashPreview() {
    WordNestTheme(darkTheme = false) { StartupSplashScreen() }
}
