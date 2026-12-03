package com.wordnest.reminder

import com.wordnest.data.AppSettings
import com.wordnest.data.auth.ReadySession
import java.time.LocalTime
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SessionReminderTest {
    @Test
    fun closedGateAndMismatchedSdkNeverPermitNotifications() {
        val a = ReadySession("a", 1L)
        assertFalse(matchesReminderSession(null, "a", 1L, "a"))
        assertFalse(matchesReminderSession(a, "a", 1L, null))
        assertFalse(matchesReminderSession(a, "a", 1L, "b"))
        assertTrue(matchesReminderSession(a, "a", 1L, "a"))
    }

    @Test
    fun queuedOldAccountAndGenerationAreRejected() {
        val b = ReadySession("b", 3L)
        assertFalse(matchesReminderSession(b, "a", 1L, "b"))
        assertFalse(matchesReminderSession(b, "b", 2L, "b"))
        assertTrue(matchesReminderSession(b, "b", 3L, "b"))
    }

    @Test
    fun closingGateCancelsSchedulesAndAccountSwitchReschedulesWithNewGeneration() = runTest {
        val sessions = MutableStateFlow<ReadySession?>(null)
        val settingsByUser = mapOf(
            "a" to MutableStateFlow(AppSettings(reminderEnabled = true, reminderTime = LocalTime.of(9, 30))),
            "b" to MutableStateFlow(AppSettings(reminderEnabled = true, reminderTime = LocalTime.of(21, 0))),
        )
        val cloudEnabled = MutableStateFlow(true)
        var validLease: ReadySession? = null

        val events = mutableListOf<String>()
        val job = backgroundScope.launch {
            observeStudyReminders(
                sessions = sessions,
                settingsForUser = { uid -> settingsByUser.getValue(uid) },
                cloudRemindersEnabled = cloudEnabled,
                isCurrent = { lease -> validLease == lease },
                onCancelAll = { events += "cancel_all" },
                onCancelSchedule = { events += "cancel_schedule" },
                onSchedule = { lease, time, cloud -> events += "schedule:${lease.uid}:${lease.generation}:$time:$cloud" },
                onEnqueueRegistration = { lease -> events += "register:${lease.uid}:${lease.generation}" },
            )
        }
        try {
            runCurrent()
            // Khi gate đóng (null): hủy lịch & đăng ký, không bao giờ lập lịch cho user_default.
            assertEquals(listOf("cancel_all"), events)

            val sessionA = ReadySession("a", 1L)
            validLease = sessionA
            sessions.value = sessionA
            runCurrent()
            assertEquals(
                listOf("cancel_all", "schedule:a:1:09:30:true", "register:a:1"),
                events,
            )

            // Đăng xuất A -> null: hủy ngay lập tức không chờ B.
            validLease = null
            sessions.value = null
            runCurrent()
            assertEquals("cancel_all", events.last())

            // Đăng nhập B: lập lịch đúng giờ và generation mới của B.
            val sessionB = ReadySession("b", 2L)
            validLease = sessionB
            sessions.value = sessionB
            runCurrent()
            assertEquals(
                listOf("schedule:b:2:21:00:true", "register:b:2"),
                events.takeLast(2),
            )

            // Tắt nhắc học của B: hủy lịch local nhưng vẫn enqueue đăng ký để xóa thiết bị trên Cloud.
            settingsByUser.getValue("b").value = AppSettings(reminderEnabled = false, reminderTime = LocalTime.of(21, 0))
            runCurrent()
            assertEquals(
                listOf("cancel_schedule", "register:b:2"),
                events.takeLast(2),
            )
        } finally {
            job.cancel()
        }
    }

    @Test
    fun staleLeaseAtObserverEmitCancelsInsteadOfScheduling() = runTest {
        val sessionA = ReadySession("a", 1L)
        val sessions = MutableStateFlow<ReadySession?>(sessionA)
        val events = mutableListOf<String>()
        val job = backgroundScope.launch {
            observeStudyReminders(
                sessions = sessions,
                settingsForUser = { MutableStateFlow(AppSettings(reminderEnabled = true)) },
                cloudRemindersEnabled = MutableStateFlow(false),
                isCurrent = { false }, // Lease đã mất hiệu lực trước khi thực thi.
                onCancelAll = { events += "cancel_all" },
                onCancelSchedule = { events += "cancel_schedule" },
                onSchedule = { lease, _, _ -> events += "schedule:${lease.uid}" },
                onEnqueueRegistration = { lease -> events += "register:${lease.uid}" },
            )
        }
        try {
            runCurrent()
            assertEquals(listOf("cancel_all"), events)
        } finally {
            job.cancel()
        }
    }
}
