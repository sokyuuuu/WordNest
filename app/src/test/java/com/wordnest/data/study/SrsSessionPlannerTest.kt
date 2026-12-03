package com.wordnest.data.study

import com.wordnest.util.WordStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

class SrsSessionPlannerTest {

    private val planner = SrsSessionPlanner()
    private val today = LocalDate.of(2026, 5, 10)

    private fun reviewedWord(
        id: String,
        deckId: String = "d1",
        nextReviewAt: LocalDate?,
        lastReviewedInstant: Instant = Instant.parse("2026-05-01T10:00:00Z"),
        status: WordStatus = WordStatus.CHICK,
        createAt: String = "2026-04-01T00:00:00Z",
    ) = StudyWord(
        id = id,
        term = "term-$id",
        meaning = "nghĩa-$id",
        status = status,
        deckId = deckId,
        nextReviewAt = nextReviewAt,
        lastReviewedInstant = lastReviewedInstant,
        lastReviewedAt = lastReviewedInstant.atZone(ZoneOffset.UTC).toLocalDate(),
        createAt = createAt,
    )

    private fun newWord(
        id: String,
        deckId: String = "d1",
        createAt: String = "2026-05-01T00:00:00Z",
        status: WordStatus = WordStatus.EGG,
        nextReviewAt: LocalDate? = null,
    ) = StudyWord(
        id = id,
        term = "new-$id",
        meaning = "nghĩa-mới-$id",
        status = status,
        deckId = deckId,
        nextReviewAt = nextReviewAt,
        lastReviewedInstant = null,
        lastReviewedAt = null,
        createAt = createAt,
    )

    private fun buildPool(reviewedDueCount: Int, newCount: Int, futureCount: Int): List<StudyWord> {
        val list = ArrayList<StudyWord>(reviewedDueCount + newCount + futureCount)
        repeat(reviewedDueCount) { i ->
            list.add(
                reviewedWord(
                    id = "r-%03d".format(i),
                    nextReviewAt = today.minusDays((reviewedDueCount - i).toLong()),
                    lastReviewedInstant = Instant.parse("2026-04-01T00:00:00Z").plusSeconds(i.toLong()),
                ),
            )
        }
        repeat(newCount) { i ->
            list.add(
                newWord(
                    id = "n-%03d".format(i),
                    createAt = "2026-05-01T00:%02d:%02dZ".format(i / 60, i % 60),
                ),
            )
        }
        repeat(futureCount) { i ->
            list.add(
                reviewedWord(
                    id = "f-%03d".format(i),
                    nextReviewAt = today.plusDays((i + 1).toLong()),
                    status = WordStatus.EGG,
                ),
            )
        }
        return list
    }

    @Test
    fun dueSessionTable_all6ContractScenariosMatchExactCountsAndNoFuturePadding() {
        val request = StudyRequest.globalDefault(userId = "u1")

        // 1. 25 reviewedDue + 30 new + 50 future -> 20 targets (20 reviewed, 0 new)
        val c1 = planner.plan(buildPool(25, 30, 50), request, today)
        assertEquals(20, c1.targets.size)
        assertEquals(20, c1.reviewedDueSelectedCount)
        assertEquals(0, c1.newSelectedCount)
        assertEquals(55, c1.totalDueCount)

        // 2. 18 reviewedDue + 30 new + 50 future -> 20 targets (18 reviewed, 2 new)
        val c2 = planner.plan(buildPool(18, 30, 50), request, today)
        assertEquals(20, c2.targets.size)
        assertEquals(18, c2.reviewedDueSelectedCount)
        assertEquals(2, c2.newSelectedCount)
        assertEquals(48, c2.totalDueCount)

        // 3. 12 reviewedDue + 30 new + 50 future -> 17 targets (12 reviewed, 5 new)
        val c3 = planner.plan(buildPool(12, 30, 50), request, today)
        assertEquals(17, c3.targets.size)
        assertEquals(12, c3.reviewedDueSelectedCount)
        assertEquals(5, c3.newSelectedCount)
        assertEquals(42, c3.totalDueCount)

        // 4. 0 reviewedDue + 30 new + 50 future -> 5 targets (0 reviewed, 5 new; không điền đủ 20)
        val c4 = planner.plan(buildPool(0, 30, 50), request, today)
        assertEquals(5, c4.targets.size)
        assertEquals(0, c4.reviewedDueSelectedCount)
        assertEquals(5, c4.newSelectedCount)
        assertEquals(30, c4.totalDueCount)

        // 5. 2 reviewedDue + 0 new + 50 future -> 2 targets (0 new, không lấy future)
        val c5 = planner.plan(buildPool(2, 0, 50), request, today)
        assertEquals(2, c5.targets.size)
        assertEquals(2, c5.reviewedDueSelectedCount)
        assertEquals(0, c5.newSelectedCount)
        assertTrue(c5.targets.none { it.id.startsWith("f-") })

        // 6. 0 reviewedDue + 0 new + 50 future -> 0 targets
        val c6 = planner.plan(buildPool(0, 0, 50), request, today)
        assertEquals(0, c6.targets.size)
        assertEquals(0, c6.totalDueCount)
        assertEquals(50, c6.totalActiveCount)
    }

    @Test
    fun dueSession_ordersReviewedDueNullFirstThenOverdueThenLastReviewedThenId_andNewByCreateAtThenId() {
        val words = listOf(
            // New words (không theo thứ tự)
            newWord("n-b", createAt = "2026-05-02T00:00:00Z"),
            newWord("n-a2", createAt = "2026-05-01T00:00:00Z"),
            newWord("n-a1", createAt = "2026-05-01T00:00:00Z"),
            // Reviewed due words
            reviewedWord("r-today", nextReviewAt = today, lastReviewedInstant = Instant.parse("2026-05-05T00:00:00Z")),
            reviewedWord("r-overdue-newer", nextReviewAt = today.minusDays(2), lastReviewedInstant = Instant.parse("2026-05-03T00:00:00Z")),
            reviewedWord("r-overdue-older-b", nextReviewAt = today.minusDays(2), lastReviewedInstant = Instant.parse("2026-05-01T00:00:00Z")),
            reviewedWord("r-overdue-older-a", nextReviewAt = today.minusDays(2), lastReviewedInstant = Instant.parse("2026-05-01T00:00:00Z")),
            reviewedWord("r-null-due", nextReviewAt = null, lastReviewedInstant = Instant.parse("2026-05-09T00:00:00Z")),
            // Future BIRD & EGG -> bị loại khỏi DUE
            reviewedWord("f-egg", nextReviewAt = today.plusDays(1), status = WordStatus.EGG),
        )

        val plan = planner.plan(words, StudyRequest.globalDefault("u1"), today)
        assertEquals(
            listOf(
                "r-null-due",
                "r-overdue-older-a",
                "r-overdue-older-b",
                "r-overdue-newer",
                "r-today",
                "n-a1",
                "n-a2",
                "n-b",
            ),
            plan.targets.map { it.id },
        )
    }

    @Test
    fun allScope_capsAt20Without5NewLimit_andChainedExclusionSkipsAnsweredUntilReset() {
        val pool = buildPool(reviewedDueCount = 0, newCount = 25, futureCount = 10)
        val req = StudyRequest.globalDefault("u1", scope = StudyScope.ALL)

        // Lượt 1: lấy tối đa 20 từ, KHÔNG bị chặn ở 5 từ mới (SC-002)
        val pass1 = planner.plan(pool, req, today)
        assertEquals(20, pass1.targets.size)
        assertEquals(35, pass1.remainingAllBeforeSession)
        assertTrue("ALL scope must allow more than 5 new words", pass1.newSelectedCount > 5)

        // Lượt 2: loại 20 từ đã trả lời trong chuỗi -> còn 15 từ không trùng lặp
        val excluded = pass1.targets.map { it.id }.toSet()
        val pass2 = planner.plan(pool, req, today, excludedWordIds = excluded)
        assertEquals(15, pass2.targets.size)
        assertEquals(15, pass2.remainingAllBeforeSession)
        assertTrue(pass2.targets.none { it.id in excluded })

        // Lượt 3: đã hết chuỗi -> 0 targets
        val allAnswered = excluded + pass2.targets.map { it.id }
        val pass3 = planner.plan(pool, req, today, excludedWordIds = allAnswered)
        assertEquals(0, pass3.targets.size)
        assertEquals(0, pass3.remainingAllBeforeSession)

        // Reset tập loại trừ -> bắt đầu lượt mới có đủ lại 20 từ
        val freshPass = planner.plan(pool, req, today, excludedWordIds = emptySet())
        assertEquals(20, freshPass.targets.size)
    }

    @Test
    fun largeScaleFixture_10000WordsAcross100Decks_staysBoundedAndDeterministic() {
        val words = ArrayList<StudyWord>(10_000)
        for (deckIdx in 0 until 100) {
            val deckId = "deck-%03d".format(deckIdx)
            for (wordIdx in 0 until 100) {
                val id = "w-%03d-%03d".format(deckIdx, wordIdx)
                val w = when (wordIdx % 3) {
                    0 -> reviewedWord(id, deckId, nextReviewAt = today.minusDays((wordIdx % 10).toLong()))
                    1 -> newWord(id, deckId, createAt = "2026-05-01T00:00:00Z")
                    else -> reviewedWord(id, deckId, nextReviewAt = today.plusDays(5))
                }
                words.add(w)
            }
        }

        val duePlan = planner.plan(words, StudyRequest.globalDefault("u1", scope = StudyScope.DUE), today)
        assertEquals(20, duePlan.targets.size)
        assertEquals(duePlan.targets.size, duePlan.targets.map { it.id }.toSet().size)
        assertTrue(duePlan.newSelectedCount <= 5)

        val allPlan = planner.plan(words, StudyRequest.globalDefault("u1", scope = StudyScope.ALL), today)
        assertEquals(20, allPlan.targets.size)
        assertEquals(allPlan.targets.size, allPlan.targets.map { it.id }.toSet().size)
    }

    @Test
    fun mixedSrsSession_smallVaultUpTo20Words_capsAt10Questions() {
        val req = StudyRequest.globalSrsMixed("u1")

        // 6 từ mới -> đúng 6 câu
        val small6 = planner.plan(buildPool(reviewedDueCount = 0, newCount = 6, futureCount = 0), req, today)
        assertEquals(6, small6.targets.size)

        // 15 từ mới (<= 20 từ) -> tối đa 10 câu
        val small15 = planner.plan(buildPool(reviewedDueCount = 0, newCount = 15, futureCount = 0), req, today)
        assertEquals(10, small15.targets.size)
        assertEquals(10, small15.newSelectedCount)

        // Đúng ngưỡng 20 từ (4 đã ôn đến hạn + 16 mới) -> 10 câu (4 ôn + 6 mới)
        val boundary20 = planner.plan(buildPool(reviewedDueCount = 4, newCount = 16, futureCount = 0), req, today)
        assertEquals(10, boundary20.targets.size)
        assertEquals(4, boundary20.reviewedDueSelectedCount)
        assertEquals(6, boundary20.newSelectedCount)
    }

    @Test
    fun mixedSrsSession_vaultOver20Words_capsAt20_andPrioritizesReviewedDueThenNewWithoutFuture() {
        val req = StudyRequest.globalSrsMixed("u1")

        // 21 từ (> 20 từ): 12 đã ôn đến hạn + 30 mới + 50 tương lai -> 20 câu (12 ôn + 8 mới, 0 tương lai)
        val largePlan = planner.plan(buildPool(reviewedDueCount = 12, newCount = 30, futureCount = 50), req, today)
        assertEquals(20, largePlan.targets.size)
        assertEquals(12, largePlan.reviewedDueSelectedCount)
        assertEquals(8, largePlan.newSelectedCount)
        assertTrue(largePlan.targets.none { it.id.startsWith("f-") })

        // 25 đã ôn đến hạn + 10 mới -> 20 câu toàn bộ là đã ôn đến hạn
        val reviewHeavy = planner.plan(buildPool(reviewedDueCount = 25, newCount = 10, futureCount = 10), req, today)
        assertEquals(20, reviewHeavy.targets.size)
        assertEquals(20, reviewHeavy.reviewedDueSelectedCount)
        assertEquals(0, reviewHeavy.newSelectedCount)
    }

    @Test
    fun mixedSrsSession_zeroDueWords_picksBySrsPriorityAndCyclesExcludedWords() {
        val req = StudyRequest.globalSrsMixed("u1")
        // 15 từ đều hẹn tương lai (<= 20 -> mỗi phiên 10 câu), khác ngày hẹn / easeFactor / wrongCount
        val words = listOf(
            reviewedWord("f-far", nextReviewAt = today.plusDays(10)).copy(easeFactor = 2.5, wrongCount = 0),
            reviewedWord("f-soon-easy", nextReviewAt = today.plusDays(1)).copy(easeFactor = 2.5, wrongCount = 0),
            reviewedWord("f-soon-hard-more-wrong", nextReviewAt = today.plusDays(1)).copy(easeFactor = 1.6, wrongCount = 4),
            reviewedWord("f-soon-hard-less-wrong", nextReviewAt = today.plusDays(1)).copy(easeFactor = 1.6, wrongCount = 1),
        ) + (1..11).map { i ->
            reviewedWord("f-mid-%02d".format(i), nextReviewAt = today.plusDays(3)).copy(easeFactor = 2.0 + i * 0.05)
        }

        val pass1 = planner.plan(words, req, today)
        assertEquals(0, pass1.totalDueCount)
        assertEquals(10, pass1.targets.size)
        assertEquals(
            listOf("f-soon-hard-more-wrong", "f-soon-hard-less-wrong", "f-soon-easy"),
            pass1.targets.take(3).map { it.id },
        )

        // Phiên tiếp theo loại 10 từ vừa ôn -> lấy 5 từ còn lại (không lặp)
        val excluded1 = pass1.targets.map { it.id }.toSet()
        val pass2 = planner.plan(words, req, today, excludedWordIds = excluded1)
        assertEquals(5, pass2.targets.size)
        assertTrue(pass2.targets.none { it.id in excluded1 })

        // Đã đi hết toàn kho -> tự quay vòng lại top 10 ưu tiên SRS
        val allIds = words.map { it.id }.toSet()
        val pass3 = planner.plan(words, req, today, excludedWordIds = allIds)
        assertEquals(10, pass3.targets.size)
        assertEquals(pass1.targets.map { it.id }, pass3.targets.map { it.id })
    }

    @Test
    fun mixedSrsSession_priorityWrongWords_placedFirstWithoutExceedingAdaptiveCap() {
        val req = StudyRequest.globalSrsMixed("u1")
        // 15 từ: 2 từ vừa làm sai hôm nay (đã bị SRS hẹn ngày mai D+1) + 13 từ mới
        val words = listOf(
            reviewedWord("wrong-1", nextReviewAt = today.plusDays(1)).copy(wrongCount = 1, easeFactor = 2.1),
            reviewedWord("wrong-2", nextReviewAt = today.plusDays(1)).copy(wrongCount = 2, easeFactor = 1.9),
        ) + (1..13).map { i -> newWord("n-%02d".format(i), createAt = "2026-05-01T00:%02d:00Z".format(i)) }

        val plan = planner.plan(
            activeWords = words,
            request = req,
            today = today,
            priorityWordIds = listOf("wrong-2", "wrong-1"),
        )
        // Kho <= 20 -> tối đa 10 câu; 2 từ sai ưu tiên đứng đầu + 8 từ mới
        assertEquals(10, plan.targets.size)
        assertEquals(listOf("wrong-2", "wrong-1"), plan.targets.take(2).map { it.id })
        assertEquals(8, plan.newSelectedCount)
    }
}
