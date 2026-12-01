package com.wordnest.reminder

import android.content.Context
import com.google.firebase.FirebaseApp
import com.wordnest.di.AppContainer
import com.wordnest.util.Constants
import java.time.LocalTime
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map

private data class ReminderSchedule(
    val userId: String,
    val enabled: Boolean,
    val time: LocalTime,
    val useCloud: Boolean = false,
)

@OptIn(ExperimentalCoroutinesApi::class)
internal suspend fun observeStudyReminders(context: Context, container: AppContainer) {
    if (FirebaseApp.getApps(context).isEmpty()) return
    val schedules = container.authRepository.currentUserId.flatMapLatest { userId ->
        container.settingsRepository.settingsForUser(userId).map {
            ReminderSchedule(userId, it.reminderEnabled, it.reminderTime)
        }
    }
    combine(schedules, container.appConfig.values) { schedule, config ->
        schedule.copy(
            useCloud = config.cloudRemindersEnabled && schedule.userId != Constants.DEFAULT_USER_ID,
        )
    }.distinctUntilChanged().collect { schedule ->
        if (schedule.enabled) ReminderScheduler.schedule(context, schedule.userId, schedule.time, schedule.useCloud)
        else ReminderScheduler.cancel(context)
        ReminderRegistrationWorker.enqueue(context)
    }
}
