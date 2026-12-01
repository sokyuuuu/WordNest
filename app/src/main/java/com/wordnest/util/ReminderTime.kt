package com.wordnest.util

import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZonedDateTime

/**
 * Thời điểm nhắc học kế tiếp sau [now].
 *
 * Nếu đúng giờ nhắc (không còn sau đó) thì lần nhắc là ngày mai.
 */
fun nextReminderAt(now: LocalDateTime, reminderTime: LocalTime): LocalDateTime {
    val todayAtReminder = now.toLocalDate().atTime(reminderTime)
    return if (now.isBefore(todayAtReminder)) todayAtReminder else todayAtReminder.plusDays(1)
}

fun delayUntilNextReminder(now: LocalDateTime, reminderTime: LocalTime): Duration =
    Duration.between(now, nextReminderAt(now, reminderTime))

internal fun mostRecentReminderDate(
    now: ZonedDateTime,
    reminderTime: LocalTime,
    delayMinutes: Long = 0,
): LocalDate {
    val today = now.toLocalDate()
    val todayDue = today.atTime(reminderTime).atZone(now.zone).plusMinutes(delayMinutes)
    return if (now.isBefore(todayDue)) today.minusDays(1) else today
}

internal fun nextZonedReminder(
    now: ZonedDateTime,
    reminderTime: LocalTime,
    delayMinutes: Long = 0,
): ZonedDateTime =
    mostRecentReminderDate(now, reminderTime, delayMinutes)
        .plusDays(1).atTime(reminderTime).atZone(now.zone).plusMinutes(delayMinutes)
