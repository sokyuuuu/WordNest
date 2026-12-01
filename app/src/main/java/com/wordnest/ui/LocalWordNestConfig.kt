package com.wordnest.ui

import androidx.compose.runtime.staticCompositionLocalOf
import com.wordnest.data.config.WordNestConfig

val LocalWordNestConfig = staticCompositionLocalOf { WordNestConfig() }
