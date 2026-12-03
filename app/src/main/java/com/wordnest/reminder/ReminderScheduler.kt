package com.wordnest.reminder

import android.content.Context
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.wordnest.util.nextZonedReminder
import java.time.LocalTime
import java.time.ZonedDateTime
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

object ReminderScheduler {

    private const val WORK_NAME = "daily_reminder"
    private const val CLOUD_FALLBACK_MINUTES = 6L

    fun schedule(context: Context, userId: String, reminderTime: LocalTime, useCloud: Boolean, generation: Long? = null) {
        val fallbackMinutes = if (useCloud) CLOUD_FALLBACK_MINUTES else 0L
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request(userId, reminderTime, fallbackMinutes, generation).build(),
        )
    }

    internal suspend fun reschedule(
        context: Context,
        workId: UUID,
        userId: String,
        reminderTime: LocalTime,
        fallbackMinutes: Long,
        generation: Long? = null,
    ) {
        val update = request(userId, reminderTime, fallbackMinutes, generation).setId(workId).build()
        runInterruptible(Dispatchers.IO) { WorkManager.getInstance(context).updateWork(update).get() }
    }

    private fun request(userId: String, reminderTime: LocalTime, fallbackMinutes: Long, generation: Long?) =
        PeriodicWorkRequestBuilder<ReminderWorker>(24, TimeUnit.HOURS)
            .setInputData(
                workDataOf(
                    ReminderWorker.USER_ID to userId,
                    ReminderWorker.REMINDER_TIME to reminderTime.toString(),
                    ReminderWorker.LOCAL_DELAY_MINUTES to fallbackMinutes,
                    ReminderWorker.SESSION_GENERATION to (generation ?: -1L),
                ),
            )
            .setNextScheduleTimeOverride(
                nextZonedReminder(ZonedDateTime.now(), reminderTime, fallbackMinutes)
                    .toInstant().toEpochMilli(),
            )

    fun cancel(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
    }
}
