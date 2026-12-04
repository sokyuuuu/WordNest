package com.wordnest.reminder

import android.os.Build
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.wordnest.di.appContainer

class ReminderMessagingService : FirebaseMessagingService() {
    override fun onNewToken(token: String) {
        ReminderRegistrationWorker.enqueue(applicationContext)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        if (message.data["type"] != "study_reminder") return
        val userId = message.data["uid"]?.takeIf { it.isNotBlank() } ?: return
        val lease = (applicationContext as android.app.Application).appContainer().activeSession.value
            ?.takeIf { it.uid == userId } ?: return
        val date = message.data["date"] ?: return
        val time = message.data["time"] ?: return
        val request = OneTimeWorkRequestBuilder<ReminderWorker>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            request.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
        }
        request.setInputData(
            workDataOf(
                ReminderWorker.USER_ID to userId,
                ReminderWorker.SESSION_GENERATION to lease.generation,
                ReminderWorker.CLOUD_DATE to date,
                ReminderWorker.REMINDER_TIME to time,
            ),
        )
        WorkManager.getInstance(applicationContext).enqueue(request.build())
    }
}
