package com.wordnest.reminder

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.installations.FirebaseInstallations
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.remoteconfig.FirebaseRemoteConfig
import com.wordnest.data.config.AppConfigRepository
import com.wordnest.di.appContainer
import com.wordnest.util.nextZonedReminder
import java.time.ZonedDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.tasks.await

class ReminderRegistrationWorker(context: Context, params: WorkerParameters) :
    CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val context = applicationContext
        val auth = FirebaseAuth.getInstance()
        val userId = auth.currentUser?.uid ?: return Result.success()
        val settings = (context as android.app.Application)
            .appContainer().settingsRepository.settingsForUser(userId).first()
        val useCloud = FirebaseRemoteConfig.getInstance().getBoolean(AppConfigRepository.CLOUD_REMINDERS)
        val prefs = context.getSharedPreferences("reminder_registrations", Context.MODE_PRIVATE)
        val registered = prefs.getBoolean(userId, false)
        if ((!useCloud || !settings.reminderEnabled) && !registered) return Result.success()

        return try {
            val installId = FirebaseInstallations.getInstance().id.await()
            val document = FirebaseFirestore.getInstance().collection("reminderRegistrations")
                .document(userId).collection("reminderDevices").document(installId)
            if (auth.currentUser?.uid != userId) return Result.success()
            if (!useCloud || !settings.reminderEnabled) {
                document.delete().await()
                prefs.edit().remove(userId).apply()
            } else {
                val token = FirebaseMessaging.getInstance().token.await()
                if (auth.currentUser?.uid != userId) return Result.success()
                val now = ZonedDateTime.now()
                val time = settings.reminderTime
                val next = nextZonedReminder(now, time)
                document.set(
                    mapOf(
                        "token" to token,
                        "timeZone" to now.zone.id,
                        "hour" to time.hour,
                        "minute" to time.minute,
                        "nextReminderAt" to next.toInstant().toEpochMilli(),
                        "registeredAt" to now.toInstant().toEpochMilli(),
                    ),
                ).await()
                prefs.edit().putBoolean(userId, true).apply()
            }
            Result.success()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            if (runAttemptCount >= 5) Result.failure() else Result.retry()
        }
    }

    companion object {
        fun enqueue(context: Context) {
            val request = OneTimeWorkRequestBuilder<ReminderRegistrationWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                "register_cloud_reminder",
                ExistingWorkPolicy.REPLACE,
                request,
            )
        }
    }
}
