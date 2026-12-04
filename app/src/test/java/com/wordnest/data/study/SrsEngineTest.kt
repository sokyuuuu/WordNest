package com.wordnest.data.study

import com.wordnest.util.WordStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

class SrsEngineTest {

    private val engine = SrsEngine()
    private val today = SrsFixtures.TODAY
    private val reviewedAt = SrsFixtures.NOW_INSTANT
    private val zone = SrsFixtures.ZONE_UTC

    @Test
    fun standardContractTable_all12CasesMatchExpectedOutputs() {
        val cases = SrsFixtures.engineStandardCases(today)
        assertEquals(12, cases.size)

        for (case in cases) {
            val input = SrsProgress(
                status = case.beforeStatus,
                correctStreak = case.beforeStreak,
                wrongCount = case.beforeWrongCount,
                intervalDays = case.beforeInterval,
                nextReviewAt = case.beforeNextReviewAt,
                lastReviewedInstant = case.beforeLastReviewed,
                easeFactor = case.beforeEaseFactor,
            )
            val outcome = if (case.isCorrect) AnswerOutcome.CORRECT else AnswerOutcome.WRONG
            val output = engine.review(input, outcome, reviewedAt, today, zone)

            assertEquals("${case.name}: status", case.expectedStatus, output.progress.status)
            assertEquals("${case.name}: streak", case.expectedStreak, output.progress.correctStreak)
            assertEquals("${case.name}: wrongCount", case.expectedWrongCount, output.progress.wrongCount)
            assertEquals("${case.name}: intervalDays", case.expectedInterval, output.progress.intervalDays)
            assertEquals("${case.name}: nextReviewAt", case.expectedNextReviewAt, output.progress.nextReviewAt)
            assertEquals("${case.name}: easeFactor", case.expectedEaseFactor, output.progress.easeFactor, 0.0001)
            assertEquals("${case.name}: lastReviewedInstant", reviewedAt, output.progress.lastReviewedInstant)
            assertEquals("${case.name}: schedulingApplied", case.expectedSchedulingApplied, output.schedulingApplied)
        }
    }

    @Test
    fun progressionChain_day1Day2Day8Day23_reachesIntervals1_6_15_38_andPromotesToBird() {
        var progress = SrsProgress(status = WordStatus.EGG)

        // Ngày 1 (D)
        val d1 = LocalDate.of(2026, 5, 1)
        val t1 = Instant.parse("2026-05-01T10:00:00Z")
        progress = engine.review(progress, AnswerOutcome.CORRECT, t1, d1, zone).progress
        assertEquals(1, progress.correctStreak)
        assertEquals(1, progress.intervalDays)
        assertEquals(d1.plusDays(1), progress.nextReviewAt)
        assertEquals(WordStatus.EGG, progress.status)

        // Ngày 2 (D+1)
        val d2 = d1.plusDays(1)
        val t2 = Instant.parse("2026-05-02T10:00:00Z")
        progress = engine.review(progress, AnswerOutcome.CORRECT, t2, d2, zone).progress
        assertEquals(2, progress.correctStreak)
        assertEquals(6, progress.intervalDays)
        assertEquals(d2.plusDays(6), progress.nextReviewAt)
        assertEquals(WordStatus.CHICK, progress.status)

        // Ngày 8 (D+7)
        val d8 = d2.plusDays(6)
        val t8 = Instant.parse("2026-05-08T10:00:00Z")
        progress = engine.review(progress, AnswerOutcome.CORRECT, t8, d8, zone).progress
        assertEquals(3, progress.correctStreak)
        assertEquals(15, progress.intervalDays)
        assertEquals(d8.plusDays(15), progress.nextReviewAt)
        assertEquals(WordStatus.CHICK, progress.status)

        // Ngày 23 (D+22) -> 15 * 2.5 = 37.5 -> roundHalfUp = 38 -> BIRD
        val d23 = d8.plusDays(15)
        val t23 = Instant.parse("2026-05-23T10:00:00Z")
        progress = engine.review(progress, AnswerOutcome.CORRECT, t23, d23, zone).progress
        assertEquals(4, progress.correctStreak)
        assertEquals(38, progress.intervalDays)
        assertEquals(d23.plusDays(38), progress.nextReviewAt)
        assertEquals(WordStatus.BIRD, progress.status)
    }

    @Test
    fun legacyReviewedTodayWithDueTodayOrPast_schedulesOnceThenPracticeOnSecondCorrect() {
        val legacyToday = SrsProgress(
            status = WordStatus.CHICK,
            correctStreak = 2,
            wrongCount = 0,
            intervalDays = 6,
            nextReviewAt = today,
            lastReviewedInstant = Instant.parse("2026-05-10T01:00:00Z"),
            easeFactor = 2.5,
        )

        val first = engine.review(legacyToday, AnswerOutcome.CORRECT, Instant.parse("2026-05-10T08:00:00Z"), today, zone)
        assertTrue(first.schedulingApplied)
        assertEquals(3, first.progress.correctStreak)
        assertEquals(15, first.progress.intervalDays)
        assertEquals(today.plusDays(15), first.progress.nextReviewAt)

        // Lần đúng thứ 2 cùng ngày: lịch đã ở tương lai -> chỉ practice
        val second = engine.review(first.progress, AnswerOutcome.CORRECT, Instant.parse("2026-05-10T09:00:00Z"), today, zone)
        assertFalse(second.schedulingApplied)
        assertEquals(3, second.progress.correctStreak)
        assertEquals(15, second.progress.intervalDays)
        assertEquals(today.plusDays(15), second.progress.nextReviewAt)
        assertEquals(Instant.parse("2026-05-10T09:00:00Z"), second.progress.lastReviewedInstant)
    }

    @Test
    fun freeReviewWrongWhenFutureDue_stillAppliesPenaltyAndReschedulesTomorrow() {
        val futureBird = SrsProgress(
            status = WordStatus.BIRD,
            correctStreak = 5,
            wrongCount = 1,
            intervalDays = 40,
            nextReviewAt = today.plusDays(30),
            lastReviewedInstant = Instant.parse("2026-05-01T10:00:00Z"),
            easeFactor = 2.5,
        )

        val output = engine.review(futureBird, AnswerOutcome.WRONG, reviewedAt, today, zone)
        assertTrue(output.schedulingApplied)
        assertEquals(WordStatus.CHICK, output.progress.status)
        assertEquals(0, output.progress.correctStreak)
        assertEquals(2, output.progress.wrongCount)
        assertEquals(1, output.progress.intervalDays)
        assertEquals(today.plusDays(1), output.progress.nextReviewAt)
        assertEquals(1.96, output.progress.easeFactor, 0.0001)
    }

    @Test
    fun eggWrong_neverDemotesBelowEgg_andEaseFactorClampsAt13And25() {
        val eggLowEf = SrsProgress(
            status = WordStatus.EGG,
            correctStreak = 1,
            wrongCount = 4,
            intervalDays = 1,
            nextReviewAt = today,
            lastReviewedInstant = SrsFixtures.YESTERDAY_INSTANT,
            easeFactor = 1.3,
        )
        val wrong = engine.review(eggLowEf, AnswerOutcome.WRONG, reviewedAt, today, zone)
        assertEquals(WordStatus.EGG, wrong.progress.status)
        assertEquals(1.3, wrong.progress.easeFactor, 0.0001)
        assertEquals(5, wrong.progress.wrongCount)

        // EF > 2.5 bị clamp về 2.5 khi chạy engine
        val highEf = eggLowEf.copy(easeFactor = 4.0)
        val correct = engine.review(highEf, AnswerOutcome.CORRECT, reviewedAt, today, zone)
        assertEquals(2.5, correct.progress.easeFactor, 0.0001)
    }

    @Test
    fun lowEaseFactor_interval4Streak4Below21Days_staysChickUntil21Days() {
        // Với EF = 1.3: lần 1=1, lần 2=6, lần 3=roundHalfUp(6*1.3=7.8)=8, lần 4=roundHalfUp(8*1.3=10.4)=10 (<21 -> chưa lên BIRD)
        var p = SrsProgress(
            status = WordStatus.EGG,
            correctStreak = 2,
            wrongCount = 3,
            intervalDays = 6,
            nextReviewAt = today,
            lastReviewedInstant = SrsFixtures.YESTERDAY_INSTANT,
            easeFactor = 1.3,
        )
        p = engine.review(p, AnswerOutcome.CORRECT, reviewedAt, today, zone).progress
        assertEquals(3, p.correctStreak)
        assertEquals(8, p.intervalDays)
        assertEquals(WordStatus.CHICK, p.status)

        val nextDay = today.plusDays(8)
        p = engine.review(p, AnswerOutcome.CORRECT, nextDay.atStartOfDay(ZoneOffset.UTC).toInstant(), nextDay, zone).progress
        assertEquals(4, p.correctStreak)
        assertEquals(10, p.intervalDays)
        assertEquals("Interval 10 < 21 must not promote to BIRD yet", WordStatus.CHICK, p.status)
    }

    @Test
    fun hugeInterval_capsAt365WithoutOverflow() {
        val huge = SrsProgress(
            status = WordStatus.BIRD,
            correctStreak = 20,
            wrongCount = 0,
            intervalDays = Int.MAX_VALUE / 2,
            nextReviewAt = today,
            lastReviewedInstant = SrsFixtures.YESTERDAY_INSTANT,
            easeFactor = 2.5,
        )
        val out = engine.review(huge, AnswerOutcome.CORRECT, reviewedAt, today, zone)
        assertEquals(365, out.progress.intervalDays)
        assertEquals(today.plusDays(365), out.progress.nextReviewAt)
    }

    @Test
    fun invalidInputs_throwTypedInvalidSrsInputException() {
        val invalidCases = listOf(
            SrsProgress(correctStreak = -1),
            SrsProgress(wrongCount = -1),
            SrsProgress(intervalDays = -5),
            SrsProgress(easeFactor = Double.NaN),
            SrsProgress(easeFactor = Double.POSITIVE_INFINITY),
        )
        for (bad in invalidCases) {
            var threw = false
            try {
                engine.review(bad, AnswerOutcome.CORRECT, reviewedAt, today, zone)
            } catch (_: InvalidSrsInputException) {
                threw = true
            }
            assertTrue("Expected InvalidSrsInputException for $bad", threw)
        }
    }

    @Test
    fun normalizeEaseFactor_handlesNullNaNInfiniteAndBounds() {
        assertEquals(2.5, SrsEngine.normalizeEaseFactor(null), 0.0001)
        assertEquals(2.5, SrsEngine.normalizeEaseFactor(Double.NaN), 0.0001)
        assertEquals(2.5, SrsEngine.normalizeEaseFactor(Double.POSITIVE_INFINITY), 0.0001)
        assertEquals(2.5, SrsEngine.normalizeEaseFactor(Double.NEGATIVE_INFINITY), 0.0001)
        assertEquals(1.3, SrsEngine.normalizeEaseFactor(0.5), 0.0001)
        assertEquals(2.5, SrsEngine.normalizeEaseFactor(3.8), 0.0001)
        assertEquals(1.96, SrsEngine.normalizeEaseFactor(1.96), 0.0001)
    }
}
