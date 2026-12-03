package com.wordnest.reminder

import android.content.Context
import com.google.firebase.FirebaseApp
import com.wordnest.data.AppSettings
import com.wordnest.data.auth.ReadySession
import com.wordnest.di.AppContainer
import java.time.LocalTime
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

private data class ReminderSchedule(
    val session: ReadySession?,
    val enabled: Boolean,
    val time: LocalTime,
    val useCloud: Boolean = false,
)

@OptIn(ExperimentalCoroutinesApi::class)
internal suspend fun observeStudyReminders(context: Context, container: AppContainer) {
    if (FirebaseApp.getApps(context).isEmpty()) return
    observeStudyReminders(
        sessions = container.activeSession,
        settingsForUser = container.settingsRepository::settingsForUser,
        cloudRemindersEnabled = container.appConfig.values.map { it.cloudRemindersEnabled },
        isCurrent = container.appSessionRepository::isCurrent,
        onCancelAll = {
            ReminderScheduler.cancel(context)
            ReminderRegistrationWorker.cancel(context)
        },
        onCancelSchedule = { ReminderScheduler.cancel(context) },
        onSchedule = { lease, time, useCloud ->
            ReminderScheduler.schedule(context, lease.uid, time, useCloud, lease.generation)
        },
        onEnqueueRegistration = { lease ->
            ReminderRegistrationWorker.enqueue(context, lease)
        },
    )
}

@OptIn(ExperimentalCoroutinesApi::class)
internal suspend fun observeStudyReminders(
    sessions: StateFlow<ReadySession?>,
    settingsForUser: (String) -> Flow<AppSettings>,
    cloudRemindersEnabled: Flow<Boolean>,
    isCurrent: (ReadySession) -> Boolean,
    onCancelAll: () -> Unit,
    onCancelSchedule: () -> Unit,
    onSchedule: (ReadySession, LocalTime, Boolean) -> Unit,
    onEnqueueRegistration: (ReadySession) -> Unit,
) {
    val schedules = sessions.flatMapLatest { session ->
        if (session == null) flowOf(ReminderSchedule(null, false, LocalTime.of(20, 0)))
        else settingsForUser(session.uid).map {
            ReminderSchedule(session, it.reminderEnabled, it.reminderTime)
        }
    }
    combine(schedules, cloudRemindersEnabled) { schedule, cloudEnabled ->
        schedule.copy(
            useCloud = cloudEnabled && schedule.session != null,
        )
    }.distinctUntilChanged().collectLatest { schedule ->
        val lease = schedule.session
        if (lease == null || !isCurrent(lease)) {
            onCancelAll()
        } else {
            if (schedule.enabled) onSchedule(lease, schedule.time, schedule.useCloud)
            else onCancelSchedule()
            onEnqueueRegistration(lease)
        }
    }
}

/** A queued notification always belongs to the session that scheduled it. */
internal fun matchesReminderSession(
    session: ReadySession?, requestedUid: String?, requestedGeneration: Long?, sdkUid: String?,
): Boolean = session != null && session.uid == sdkUid &&
    (requestedUid == null || requestedUid == session.uid) &&
    (requestedGeneration == null || requestedGeneration == session.generation)
