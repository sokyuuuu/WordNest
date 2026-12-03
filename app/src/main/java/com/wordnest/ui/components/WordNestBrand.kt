package com.wordnest.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.wordnest.R

/** The supplied mascot is shared unchanged by startup and sign-in. */
@Composable
fun WordNestMascot(modifier: Modifier = Modifier) {
    Image(
        painter = painterResource(R.drawable.wordnest_mascot),
        contentDescription = null,
        contentScale = ContentScale.Fit,
        modifier = modifier.testTag("wordnest_mascot"),
    )
}

@Composable
fun WordNestBrand(
    modifier: Modifier = Modifier,
    mascotSize: Dp = 156.dp,
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        WordNestMascot(modifier = Modifier.size(mascotSize))
        Text(
            text = "WordNest",
            style = MaterialTheme.typography.displayLarge,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center,
        )
        Text(
            text = "Nuôi lớn vốn từ mỗi ngày",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}
