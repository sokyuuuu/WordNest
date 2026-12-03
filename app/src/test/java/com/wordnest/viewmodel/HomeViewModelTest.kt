package com.wordnest.viewmodel

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.cash.turbine.test
import com.wordnest.BaseDbTest
import com.wordnest.data.local.entity.Deck
import com.wordnest.data.local.entity.User
import com.wordnest.data.local.entity.Word
import com.wordnest.data.repository.DeckRepository
import com.wordnest.data.repository.WordRepository
import com.wordnest.data.study.RoomStudyWordSource
import com.wordnest.data.study.SystemStudyClock
import com.wordnest.util.WordStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class HomeViewModelTest : BaseDbTest() {

    private val testDispatcher = UnconfinedTestDispatcher()
    private val today = LocalDate.of(2026, 4, 20)
    private var currentInstant = Instant.parse("2026-04-20T10:00:00Z")
    private lateinit var app: Application
    private lateinit var clock: SystemStudyClock
    private lateinit var currentUserId: MutableStateFlow<String>
    private lateinit var deckRepo: DeckRepository
    private lateinit var wordSource: RoomStudyWordSource

    @Before
    fun setUpVm() {
        Dispatchers.setMain(testDispatcher)
        app = ApplicationProvider.getApplicationContext()
        currentInstant = Instant.parse("2026-04-20T10:00:00Z")
        clock = SystemStudyClock(
            instantProvider = { currentInstant },
            zoneProvider = { ZoneOffset.UTC },
        )
        currentUserId = MutableStateFlow(testUserId)
        deckRepo = DeckRepository(
            deckDao = db.deckDao(),
            database = db,
            nowProvider = { currentInstant.toString() },
            todayProvider = { clock.today().toString() },
            dayFlow = clock.currentDay,
        )
        wordSource = RoomStudyWordSource(
            wordDao = db.wordDao(),
            currentUserId = currentUserId,
            zoneProvider = clock::zoneId,
        )
    }

    @After
    fun tearDownVm() {
        Dispatchers.resetMain()
    }

    private fun createViewModel(studyDays: Set<LocalDate> = emptySet()) = HomeViewModel(
        application = app,
        studyDays = flowOf(studyDays),
        source = wordSource,
        deckRepository = deckRepo,
        currentUserId = currentUserId,
        studyClock = clock,
    )

    @Test
    fun emptyDatabase_emitsZeroCountsEmptyTopDecksAndHasDecksFalse() = runTest {
        val vm = createViewModel()

        vm.dueCount.test {
            assertEquals(0, awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
        vm.flockCounts.test {
            assertTrue(awaitItem().isEmpty())
            cancelAndIgnoreRemainingEvents()
        }
        vm.topDecks.test {
            assertTrue(awaitItem().isEmpty())
            cancelAndIgnoreRemainingEvents()
        }
        vm.hasDecks.test {
            assertFalse(awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun dueCountFollowsSrsTruthTable_includesNewAndOverdueBird_excludesFutureEgg_andMatchesSumOfDecks() = runTest {
        db.deckDao().insertAll(
            listOf(
                Deck("d1", testUserId, "Cũ nhất", createAt = "2026-04-18T08:00:00Z"),
                Deck("d2", testUserId, "Thứ hai", createAt = "2026-04-19T08:00:00Z"),
                Deck("d3", testUserId, "Mới nhất", createAt = "2026-04-20T08:00:00Z"),
            ),
        )
        db.wordDao().insertAll(
            listOf(
                // d3: 2 từ mới (DUE) + 1 EGG đã học hẹn tương lai (NOT DUE) => d3 due = 2
                Word("w1", "d3", "airport", "Sân bay", status = WordStatus.EGG.storage, createAt = "2026-04-20T08:00:01Z"),
                Word("w2", "d3", "apple", "Quả táo", status = WordStatus.EGG.storage, nextReviewAt = "2026-04-25", lastReviewedAt = null, createAt = "2026-04-20T08:00:02Z"),
                Word("w3", "d3", "book", "Cuốn sách", status = WordStatus.EGG.storage, nextReviewAt = "2026-04-21", lastReviewedAt = "2026-04-20T07:00:00Z", createAt = "2026-04-20T08:00:03Z"),
                // d2: 1 CHICK đến hạn hôm nay (DUE) + 1 CHICK hẹn ngày mai (NOT DUE) => d2 due = 1
                Word("w4", "d2", "computer", "Máy tính", status = WordStatus.CHICK.storage, nextReviewAt = "2026-04-20", lastReviewedAt = "2026-04-14T08:00:00Z", createAt = "2026-04-20T08:00:04Z"),
                Word("w5", "d2", "hospital", "Bệnh viện", status = WordStatus.CHICK.storage, nextReviewAt = "2026-04-21", lastReviewedAt = "2026-04-15T08:00:00Z", createAt = "2026-04-20T08:00:05Z"),
                // d1: 1 BIRD quá hạn (DUE!) + 1 BIRD hẹn tương lai (NOT DUE) => d1 due = 1
                Word("w6", "d1", "television", "Tivi", status = WordStatus.BIRD.storage, nextReviewAt = "2026-04-18", lastReviewedAt = "2026-03-28T08:00:00Z", createAt = "2026-04-20T08:00:06Z"),
                Word("w7", "d1", "clock", "Đồng hồ", status = WordStatus.BIRD.storage, nextReviewAt = "2026-04-30", lastReviewedAt = "2026-04-01T08:00:00Z", createAt = "2026-04-20T08:00:07Z"),
            ),
        )

        val vm = createViewModel(studyDays = setOf(today.minusDays(1), today))

        assertEquals(2, awaitReal { vm.eggDay.first { it == 2 } })
        // Tổng due ngày 2026-04-20: w1, w2, w4, w6 = 4 (gồm BIRD quá hạn w6, loại EGG tương lai w3!)
        assertEquals(4, awaitReal { vm.dueCount.first { it == 4 } })
        val allDecksToday = awaitReal { deckRepo.observeDecksWithStats(testUserId).first { it.size == 3 } }
        assertEquals(4, allDecksToday.sumOf { it.dueCount })

        val flock = awaitReal { vm.flockCounts.first { it.values.sum() == 7 } }
        assertEquals(3, flock[WordStatus.EGG])
        assertEquals(2, flock[WordStatus.CHICK])
        assertEquals(2, flock[WordStatus.BIRD])

        // Qua nửa đêm sang 2026-04-21 -> w3 và w5 cùng trở thành đến hạn => dueCount tăng 4 -> 6!
        currentInstant = Instant.parse("2026-04-21T00:01:00Z")
        vm.refreshDay()
        assertEquals(6, awaitReal { vm.dueCount.first { it == 6 } })
        val allDecksTomorrow = awaitReal {
            deckRepo.observeDecksWithStats(testUserId).first { list -> list.sumOf { it.dueCount } == 6 }
        }
        assertEquals(6, allDecksTomorrow.sumOf { it.dueCount })

        // Xóa mềm Tổ d3 (3 từ đều đang due ở ngày 21) -> dueCount giảm từ 6 xuống 3
        deckRepo.deleteDeck("d3")
        assertEquals(3, awaitReal { vm.dueCount.first { it == 3 } })
    }

    @Test
    fun userSwitch_updatesHomeDueCountFlockCountsAndTopDecksForNewAccount() = runTest {
        val otherUser = "user-home-2"
        db.userDao().insert(User(otherUser, "home2@wordnest.local", createAt = "2026-04-20T00:00:00Z"))
        db.deckDao().insertAll(
            listOf(
                Deck("d-u1", testUserId, "Tổ 1", createAt = "2026-04-20T08:00:00Z"),
                Deck("d-u2", otherUser, "Tổ 2", createAt = "2026-04-20T08:00:00Z"),
            ),
        )
        db.wordDao().insertAll(
            listOf(
                Word("w-u1-1", "d-u1", "nest", "tổ chim", createAt = "2026-04-20T08:00:01Z"),
                Word("w-u1-2", "d-u1", "egg", "trứng", createAt = "2026-04-20T08:00:02Z"),
                Word("w-u2-1", "d-u2", "wing", "cánh", createAt = "2026-04-20T08:00:01Z"),
            ),
        )

        val vm = createViewModel()
        assertEquals(2, awaitReal { vm.dueCount.first { it == 2 } })
        assertEquals(listOf("Tổ 1"), awaitReal { vm.topDecks.first { it.size == 1 } }.map { it.deck.nameDeck })

        currentUserId.value = otherUser
        assertEquals(1, awaitReal { vm.dueCount.first { it == 1 } })
        assertEquals(listOf("Tổ 2"), awaitReal { vm.topDecks.first { it.singleOrNull()?.deck?.deckId == "d-u2" } }.map { it.deck.nameDeck })
    }

    @Test
    fun addingReviewingAndDeletingAllDecks_syncsHomeDueCountFlockCountsAndHasDecks() = runTest {
        var tick = 0
        val nowProvider = {
            tick++
            "2026-04-20T10:00:%02dZ".format(tick)
        }
        val localDeckRepo = DeckRepository(db.deckDao(), db, nowProvider, { "2026-04-20" }, dayFlow = clock.currentDay)
        val localWordRepo = WordRepository(db.wordDao(), db.deckDao(), nowProvider, { "2026-04-20" })
        val vm = HomeViewModel(
            application = app,
            studyDays = flowOf(emptySet()),
            source = wordSource,
            deckRepository = localDeckRepo,
            currentUserId = currentUserId,
            studyClock = clock,
        )

        val d1 = localDeckRepo.createDeck(testUserId, "Tổ 1").getOrThrow()
        val d2 = localDeckRepo.createDeck(testUserId, "Tổ 2").getOrThrow()
        val d3 = localDeckRepo.createDeck(testUserId, "Tổ 3").getOrThrow()

        val w1 = localWordRepo.addWord(d3.deckId, "airport", "Sân bay").getOrThrow()
        localWordRepo.addWord(d2.deckId, "book", "Cuốn sách").getOrThrow()

        assertTrue(awaitReal { vm.hasDecks.first { it } })
        assertEquals(2, awaitReal { vm.dueCount.first { it == 2 } })

        // Sau khi ôn w1 và hẹn ngày mai (2026-04-21), w1 không còn due hôm nay -> dueCount giảm từ 2 xuống 1
        db.wordDao().updateSrsReviewProgress(
            wordId = w1.wordId,
            userId = testUserId,
            status = WordStatus.EGG.storage,
            correctStreak = 1,
            wrongCount = 0,
            intervalDays = 1,
            nextReviewAt = "2026-04-21",
            lastReviewedAt = "2026-04-20T10:05:00Z",
            easeFactor = 2.5,
            updatedAt = "2026-04-20T10:05:00Z",
        )
        assertEquals(1, awaitReal { vm.dueCount.first { it == 1 } })

        // Xóa hết Tổ -> hasDecks = false, dueCount = 0
        localDeckRepo.deleteDeck(d1.deckId)
        localDeckRepo.deleteDeck(d2.deckId)
        localDeckRepo.deleteDeck(d3.deckId)
        assertFalse(awaitReal { vm.hasDecks.first { !it } })
        assertEquals(0, awaitReal { vm.dueCount.first { it == 0 } })
    }
}
