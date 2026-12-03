package com.wordnest.data.study

import java.time.LocalDate

/** Kết quả đầu ra thuần từ [SrsSessionPlanner.plan]. */
data class PlannedSession(
    val targets: List<StudyWord>,
    val reviewedDueSelectedCount: Int,
    val newSelectedCount: Int,
    val totalDueCount: Int,
    val totalReviewedDueCount: Int,
    val totalNewCount: Int,
    val totalActiveCount: Int,
    val remainingAllBeforeSession: Int,
)

/**
 * Bộ lập phiên học thuần, xác định (không IO, không đọc đồng hồ hệ thống) theo `contracts/study-session.md`:
 * - Scope [StudyScope.DUE]:
 *   1. Ưu tiên từ đã học đến hạn (`reviewedDue`): `nextReviewAt == null` trước (coi là cần ôn lâu nhất),
 *      rồi `nextReviewAt` tăng dần, rồi `lastReviewedInstant` cũ hơn trước, rồi `wordId` tăng dần.
 *   2. Lấy tối đa `sessionSize` (mặc định 20) từ `reviewedDue`.
 *   3. Nếu còn chỗ trống, bổ sung tối đa `min(chỗ trống, maxNewPerSession, newCount)` từ mới (`lastReviewedInstant == null`)
 *      theo `createAt` tăng dần rồi `wordId` tăng dần.
 *   4. Không bao giờ lấy từ chưa đến hạn (`nextReviewAt > today`) để lấp đầy phiên.
 * - Scope [StudyScope.ALL]:
 *   1. Chọn trong toàn bộ [activeWords] thuộc phạm vi, loại các ID trong [excludedWordIds] của chuỗi hiện tại.
 *   2. Sắp ổn định theo `createAt` tăng dần rồi `wordId` tăng dần.
 *   3. Giới hạn tối đa `sessionSize` (20), KHÔNG áp trần `maxNewPerSession` (5 từ mới).
 */
class SrsSessionPlanner {

    fun plan(
        activeWords: List<StudyWord>,
        request: StudyRequest,
        today: LocalDate,
        excludedWordIds: Set<String> = emptySet(),
        priorityWordIds: List<String> = emptyList(),
    ): PlannedSession {
        val uniqueWords = activeWords.distinctBy { it.id }

        val reviewedDueAll = ArrayList<StudyWord>()
        val newAll = ArrayList<StudyWord>()
        for (word in uniqueWords) {
            if (SrsDuePolicy.isNew(word.lastReviewedInstant)) {
                newAll.add(word)
            } else if (SrsDuePolicy.isReviewDue(word.lastReviewedInstant, word.nextReviewAt, today)) {
                reviewedDueAll.add(word)
            }
        }

        val totalReviewedDue = reviewedDueAll.size
        val totalNew = newAll.size
        val totalDue = totalReviewedDue + totalNew
        val totalActive = uniqueWords.size

        return when {
            request.mode == StudySessionMode.MIXED -> {
                planSrsMixedSession(
                    uniqueWords = uniqueWords,
                    reviewedDueAll = reviewedDueAll,
                    newAll = newAll,
                    totalDue = totalDue,
                    totalReviewedDue = totalReviewedDue,
                    totalNew = totalNew,
                    totalActive = totalActive,
                    today = today,
                    excludedWordIds = excludedWordIds,
                    priorityWordIds = priorityWordIds,
                )
            }

            request.scope == StudyScope.DUE -> {
                val sortedReviewed = reviewedDueAll.sortedWith(REVIEWED_DUE_COMPARATOR)
                val sortedNew = newAll.sortedWith(NEW_WORD_COMPARATOR)

                val selectedReviewed = sortedReviewed.take(request.sessionSize)
                val remainingSlots = (request.sessionSize - selectedReviewed.size).coerceAtLeast(0)
                val newQuota = minOf(remainingSlots, request.maxNewPerSession)
                val selectedNew = sortedNew.take(newQuota)

                PlannedSession(
                    targets = selectedReviewed + selectedNew,
                    reviewedDueSelectedCount = selectedReviewed.size,
                    newSelectedCount = selectedNew.size,
                    totalDueCount = totalDue,
                    totalReviewedDueCount = totalReviewedDue,
                    totalNewCount = totalNew,
                    totalActiveCount = totalActive,
                    remainingAllBeforeSession = totalActive,
                )
            }

            else -> {
                val eligible = uniqueWords
                    .filter { it.id !in excludedWordIds }
                    .sortedWith(NEW_WORD_COMPARATOR)
                val targets = eligible.take(request.sessionSize)
                val selectedNewCount = targets.count { SrsDuePolicy.isNew(it.lastReviewedInstant) }
                val selectedReviewedDueCount = targets.count {
                    SrsDuePolicy.isReviewDue(it.lastReviewedInstant, it.nextReviewAt, today)
                }

                PlannedSession(
                    targets = targets,
                    reviewedDueSelectedCount = selectedReviewedDueCount,
                    newSelectedCount = selectedNewCount,
                    totalDueCount = totalDue,
                    totalReviewedDueCount = totalReviewedDue,
                    totalNewCount = totalNew,
                    totalActiveCount = totalActive,
                    remainingAllBeforeSession = eligible.size,
                )
            }
        }
    }

    /**
     * Lập phiên SRS tổng hợp từ Trang chủ (009):
     * - Kho <= 20 từ: tối đa 10 câu/phiên; kho > 20 từ: tối đa 20 câu/phiên.
     * - Nếu có [priorityWordIds] (từ làm sai từ phiên trước đạt > 70%): đưa lên đầu phiên kế tiếp để củng cố ngay.
     * - Phần slot còn lại:
     *   + Khi còn từ đến hạn/từ mới (`totalDue > 0`): ưu tiên từ đã học đến hạn (quá hạn/yếu hơn trước),
     *     sau đó bổ sung từ mới đến tối đa kích thước phiên; không kéo từ hẹn tương lai vào phiên.
     *   + Khi đã hết từ đến hạn hôm nay (`totalDue == 0`): chọn các từ sắp đến hạn / yếu nhất theo ưu tiên SRS
     *     (`nextReviewAt` gần nhất -> `easeFactor` thấp nhất -> `wrongCount` cao nhất -> `lastReviewedInstant` cũ nhất).
     */
    private fun planSrsMixedSession(
        uniqueWords: List<StudyWord>,
        reviewedDueAll: List<StudyWord>,
        newAll: List<StudyWord>,
        totalDue: Int,
        totalReviewedDue: Int,
        totalNew: Int,
        totalActive: Int,
        today: LocalDate,
        excludedWordIds: Set<String>,
        priorityWordIds: List<String>,
    ): PlannedSession {
        val adaptiveCap = adaptiveSessionLimitFor(totalActive)
        val uniqueById = uniqueWords.associateBy { it.id }
        val priorityTargets = priorityWordIds
            .distinct()
            .mapNotNull { uniqueById[it] }
            .take(adaptiveCap)
        val priorityIdSet = priorityTargets.map { it.id }.toSet()
        val remainingCap = (adaptiveCap - priorityTargets.size).coerceAtLeast(0)

        if (totalDue > 0) {
            val sortedReviewed = reviewedDueAll
                .filter { it.id !in priorityIdSet }
                .sortedWith(SRS_PRIORITY_COMPARATOR)
            val sortedNew = newAll
                .filter { it.id !in priorityIdSet }
                .sortedWith(NEW_WORD_COMPARATOR)

            val selectedReviewed = sortedReviewed.take(remainingCap)
            val slotsForNew = (remainingCap - selectedReviewed.size).coerceAtLeast(0)
            val selectedNew = sortedNew.take(slotsForNew)
            val targets = priorityTargets + selectedReviewed + selectedNew

            return PlannedSession(
                targets = targets,
                reviewedDueSelectedCount = targets.count {
                    SrsDuePolicy.isReviewDue(it.lastReviewedInstant, it.nextReviewAt, today)
                },
                newSelectedCount = targets.count { SrsDuePolicy.isNew(it.lastReviewedInstant) },
                totalDueCount = totalDue,
                totalReviewedDueCount = totalReviewedDue,
                totalNewCount = totalNew,
                totalActiveCount = totalActive,
                remainingAllBeforeSession = totalActive,
            )
        }

        // Hết từ đến hạn hôm nay -> ôn tiếp theo thứ tự ưu tiên SRS (sắp đến hạn / hay sai / lâu chưa ôn nhất).
        val nonPriorityWords = uniqueWords.filter { it.id !in priorityIdSet }
        val eligible = nonPriorityWords.filter { it.id !in excludedWordIds }
        val pool = if (eligible.isNotEmpty()) eligible else nonPriorityWords
        val fillTargets = pool
            .sortedWith(SRS_PRIORITY_COMPARATOR)
            .take(remainingCap)
        val targets = priorityTargets + fillTargets

        val selectedNewCount = targets.count { SrsDuePolicy.isNew(it.lastReviewedInstant) }
        val selectedReviewedDueCount = targets.count {
            SrsDuePolicy.isReviewDue(it.lastReviewedInstant, it.nextReviewAt, today)
        }

        return PlannedSession(
            targets = targets,
            reviewedDueSelectedCount = selectedReviewedDueCount,
            newSelectedCount = selectedNewCount,
            totalDueCount = totalDue,
            totalReviewedDueCount = totalReviewedDue,
            totalNewCount = totalNew,
            totalActiveCount = totalActive,
            remainingAllBeforeSession = pool.size + priorityTargets.size,
        )
    }

    companion object {
        fun adaptiveSessionLimitFor(totalActiveWords: Int): Int =
            if (totalActiveWords <= StudyRequest.SMALL_VAULT_WORD_THRESHOLD) {
                StudyRequest.SMALL_VAULT_SESSION_SIZE
            } else {
                StudyRequest.DEFAULT_SESSION_SIZE
            }

        private val REVIEWED_DUE_COMPARATOR = Comparator<StudyWord> { a, b ->
            val dateCmp = compareNullableLocalDateNullFirst(a.nextReviewAt, b.nextReviewAt)
            if (dateCmp != 0) return@Comparator dateCmp

            val instantCmp = compareNullableInstantNullFirst(a.lastReviewedInstant, b.lastReviewedInstant)
            if (instantCmp != 0) return@Comparator instantCmp

            a.id.compareTo(b.id)
        }

        /** Thứ tự ưu tiên SRS cho phiên tổng hợp Trang chủ: sắp/quá hạn sớm nhất -> khó hơn (EF thấp) -> sai nhiều -> ôn lâu nhất. */
        private val SRS_PRIORITY_COMPARATOR = Comparator<StudyWord> { a, b ->
            val dateCmp = compareNullableLocalDateNullFirst(a.nextReviewAt, b.nextReviewAt)
            if (dateCmp != 0) return@Comparator dateCmp

            val efCmp = a.easeFactor.compareTo(b.easeFactor)
            if (efCmp != 0) return@Comparator efCmp

            val wrongCmp = b.wrongCount.compareTo(a.wrongCount)
            if (wrongCmp != 0) return@Comparator wrongCmp

            val instantCmp = compareNullableInstantNullFirst(a.lastReviewedInstant, b.lastReviewedInstant)
            if (instantCmp != 0) return@Comparator instantCmp

            a.id.compareTo(b.id)
        }

        private val NEW_WORD_COMPARATOR = Comparator<StudyWord> { a, b ->
            val createCmp = a.createAt.compareTo(b.createAt)
            if (createCmp != 0) return@Comparator createCmp
            a.id.compareTo(b.id)
        }

        private fun compareNullableLocalDateNullFirst(a: LocalDate?, b: LocalDate?): Int = when {
            a == null && b == null -> 0
            a == null -> -1
            b == null -> 1
            else -> a.compareTo(b)
        }

        private fun compareNullableInstantNullFirst(
            a: java.time.Instant?,
            b: java.time.Instant?,
        ): Int = when {
            a == null && b == null -> 0
            a == null -> -1
            b == null -> 1
            else -> a.compareTo(b)
        }
    }
}
