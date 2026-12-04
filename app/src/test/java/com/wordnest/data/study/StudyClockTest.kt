package com.wordnest.data.study

import app.cash.turbine.test
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class StudyClockTest {

    @Test
    fun refresh_updatesDayFlowAcrossMidnightAndTimezoneChange() = runTest {
        var currentInstant = Instant.parse("2026-05-10T16:59:59Z")
        var currentZone = ZoneId.of("Asia/Ho_Chi_Minh") // UTC+7 -> 2026-05-10 23:59:59

        val clock = SystemStudyClock(
            instantProvider = { currentInstant },
            zoneProvider = { currentZone },
        )

        clock.currentDay.test {
            assertEquals(LocalDate.of(2026, 5, 10), awaitItem())

            // Qua nửa đêm theo múi giờ Việt Nam (17:00:01Z -> 00:00:01 ngày 11/05)
            currentInstant = Instant.parse("2026-05-10T17:00:01Z")
            assertEquals(LocalDate.of(2026, 5, 11), clock.refresh())
            assertEquals(LocalDate.of(2026, 5, 11), awaitItem())

            // Đổi múi giờ sang UTC-5 (17:00:01Z -> 12:00:01 ngày 10/05)
            currentZone = ZoneId.of("America/New_York")
            assertEquals(LocalDate.of(2026, 5, 10), clock.today())
            assertEquals(LocalDate.of(2026, 5, 10), awaitItem())

            // Refresh lại cùng ngày không phát trùng sự kiện
            assertEquals(LocalDate.of(2026, 5, 10), clock.refresh())
            expectNoEvents()

            cancelAndIgnoreRemainingEvents()
        }
    }
}
