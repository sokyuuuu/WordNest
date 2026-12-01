package com.wordnest.reminder

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.remoteconfig.FirebaseRemoteConfig
import com.wordnest.MainActivity
import com.wordnest.data.config.AppConfigRepository
import com.wordnest.di.appContainer
import com.wordnest.util.Constants
import com.wordnest.util.mostRecentReminderDate
import java.time.ZonedDateTime
import kotlinx.coroutines.flow.first

class ReminderWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val context = applicationContext
        val userId = FirebaseAuth.getInstance().currentUser?.uid ?: Constants.DEFAULT_USER_ID
        val settings = (context as android.app.Application)
            .appContainer().settingsRepository.settingsForUser(userId).first()
        if (!settings.reminderEnabled) return Result.success()
        val requestedUser = inputData.getString(USER_ID)
        val requestedTime = inputData.getString(REMINDER_TIME)
        if (requestedUser != null && requestedUser != userId) return Result.success()
        if (requestedTime != null && requestedTime != settings.reminderTime.toString()) {
            return Result.success()
        }

        val now = ZonedDateTime.now()
        val delay = inputData.getLong(LOCAL_DELAY_MINUTES, 0L)
        val day = mostRecentReminderDate(now, settings.reminderTime, delay).toString()
        val cloudDate = inputData.getString(CLOUD_DATE)
        if (cloudDate == null) {
            ReminderScheduler.reschedule(context, id, userId, settings.reminderTime, delay)
        } else if (userId == Constants.DEFAULT_USER_ID || cloudDate != day ||
            !FirebaseRemoteConfig.getInstance().getBoolean(AppConfigRepository.CLOUD_REMINDERS)
        ) {
            return Result.success()
        }
        if (!canPostNotifications()) return Result.success()

        synchronized(notificationLock) {
            val delivered = context.getSharedPreferences("study_reminder_delivery", Context.MODE_PRIVATE)
            if (delivered.getString(userId, null) != day) {
                postNotification()
                delivered.edit().putString(userId, day).apply()
            }
        }
        return Result.success()
    }

    private fun postNotification() {
        createChannel()

        val openApp = PendingIntent.getActivity(
            applicationContext,
            0,
            Intent(applicationContext, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle("Đến giờ học rồi!")
            .setContentText("Đàn chim của bạn đang chờ được ăn. Học vài từ hôm nay nhé.")
            .setContentIntent(openApp)
            .setAutoCancel(true)
            .build()

        NotificationManagerCompat.from(applicationContext).notify(NOTIFICATION_ID, notification)
    }

    private fun canPostNotifications(): Boolean {
        if (!NotificationManagerCompat.from(applicationContext).areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            applicationContext,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun createChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Nhắc học hằng ngày",
            NotificationManager.IMPORTANCE_DEFAULT,
        )
        applicationContext.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(channel)
    }

    companion object {
        const val USER_ID = "user_id"
        const val CLOUD_DATE = "cloud_date"
        const val REMINDER_TIME = "reminder_time"
        const val LOCAL_DELAY_MINUTES = "local_delay_minutes"
        private val notificationLock = Any()
        const val CHANNEL_ID = "daily_reminder_channel"
        private const val NOTIFICATION_ID = 1001
    }
}
