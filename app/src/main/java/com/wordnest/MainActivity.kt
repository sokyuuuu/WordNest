package com.wordnest

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wordnest.data.AppSettings
import com.wordnest.di.appContainer
import com.wordnest.reminder.ReminderScheduler
import com.wordnest.ui.WordNestApp
import com.wordnest.ui.theme.WordNestTheme

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val repository = remember { application.appContainer().settingsRepository }
            val settings by repository.settings.collectAsStateWithLifecycle(initialValue = AppSettings())

            // Áp dụng nhắc học theo cài đặt hiện tại (kể cả khi vừa kéo về từ Cloud).
            LaunchedEffect(settings.reminderEnabled, settings.reminderTime) {
                if (settings.reminderEnabled) {
                    ReminderScheduler.schedule(applicationContext, settings.reminderTime)
                } else {
                    ReminderScheduler.cancel(applicationContext)
                }
            }

            WordNestTheme(darkTheme = settings.darkMode) {
                WordNestApp()
            }
        }
    }
}
