package com.wordnest.data.repository

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.wordnest.BaseDbTest
import com.wordnest.data.StudyHistoryRepository
import com.wordnest.data.auth.InMemoryGuestImportDecisionStore
import com.wordnest.data.auth.ReadySession
import com.wordnest.data.auth.StartupFixtures
import com.wordnest.data.auth.StartupFixtures.A
import com.wordnest.data.auth.StartupFixtures.ANONYMOUS
import com.wordnest.data.auth.StartupFixtures.B
import com.wordnest.data.auth.StartupFixtures.GUEST
import com.wordnest.data.auth.StartupFixtures.NOW
import com.wordnest.data.local.entity.Deck
import com.wordnest.data.local.entity.Setting
import com.wordnest.data.local.entity.User
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.LocalDate
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
class GuestDataImportRepositoryTest : BaseDbTest() {
    @get:Rule val tempFolder = TemporaryFolder()
    private val dsScopes = mutableListOf<CoroutineScope>()
    private lateinit var decisions: InMemoryGuestImportDecisionStore
    private lateinit var importer: GuestDataImportRepository

    @Before fun setupImporter() {
        decisions = InMemoryGuestImportDecisionStore()
        importer = GuestDataImportRepository(db, decisions) { NOW }
    }

    @After fun cleanupScopes() {
        dsScopes.forEach { it.cancel() }
    }

    @Test fun syntheticUserAndUnchangedDefaultSettingsDoNotPrompt() = runTest {
        importer.ensureAccount(GUEST)
        db.settingDao().upsert(Setting(userId = GUEST, reminderEnable = true))
        assertNull(importer.prepare(A, setOf(GUEST)))
        db.settingDao().upsert(Setting(userId = GUEST, darkMode = true))
        assertNotNull(importer.prepare(A, setOf(GUEST)))
    }

    @Test fun mergePreservesIdsProgressHistoryTombstonesAndOtherAccount() = runTest {
        StartupFixtures.seed(db)
        decisions.rememberObservedAnonymousUid(ANONYMOUS)
        val wordBefore = db.wordDao().getByIdIncludingDeleted("word-guest")
        val anonBefore = db.wordDao().getByIdIncludingDeleted("word-anon")
        val otherBefore = db.deckDao().getById("deck-b")
        val plan = importer.prepare(A, setOf(GUEST, ANONYMOUS))!!
        assertEquals(2, plan.deckCount)
        assertEquals(2, plan.wordCount)
        assertEquals(1, plan.historyCount)
        assertEquals("ielts (từ thiết bị)", plan.renames.single().newName)
        decisions.saveIntent(plan.intent)
        assertEquals(ImportResult.Committed, importer.apply(plan) { true })
        assertEquals(wordBefore, db.wordDao().getByIdIncludingDeleted("word-guest"))
        assertEquals(anonBefore, db.wordDao().getByIdIncludingDeleted("word-anon"))
        assertEquals(A, db.deckDao().getByIdIncludingDeleted("deck-anon")!!.userId)
        assertEquals(otherBefore, db.deckDao().getById("deck-b"))
        assertEquals("history-guest", db.studyHistoryDao().getAllHistoryByUser(A).single().entryId)
        assertTrue(db.settingDao().getByUserId(A)!!.darkMode)
        assertNull(db.settingDao().getByUserId(GUEST))
    }

    @Test fun realAccountCannotBeUsedAsLegacySource() = runTest {
        StartupFixtures.seed(db)
        assertTrue(runCatching { importer.prepare(A, setOf(B)) }.isFailure)
        assertEquals(B, db.deckDao().getById("deck-b")!!.userId)
    }

    @Test fun noPersistedConsentMeansNoWrite() = runTest {
        StartupFixtures.seed(db)
        val plan = importer.prepare(A, setOf(GUEST))!!
        assertEquals(ImportResult.RecoveryRequired, importer.apply(plan) { true })
        assertEquals(GUEST, db.deckDao().getById("deck-guest")!!.userId)
    }

    @Test fun changedPlanAndExpiredLeaseDoNotMoveData() = runTest {
        StartupFixtures.seed(db)
        val plan = importer.prepare(A, setOf(GUEST))!!
        decisions.saveIntent(plan.intent)
        assertEquals(ImportResult.UserChanged, importer.apply(plan) { false })
        db.deckDao().update(db.deckDao().getById("deck-guest")!!.copy(nameDeck = "Changed"))
        assertEquals(ImportResult.PlanChanged, importer.apply(plan) { true })
        assertEquals(GUEST, db.deckDao().getById("deck-guest")!!.userId)
    }

    @Test fun expiredLeaseInsideTransactionRollsBackEveryRow() = runTest {
        StartupFixtures.seed(db)
        val plan = importer.prepare(A, setOf(GUEST))!!
        decisions.saveIntent(plan.intent)
        var checks = 0
        assertEquals(ImportResult.UserChanged, importer.apply(plan) { ++checks < 4 })
        assertEquals(GUEST, db.deckDao().getById("deck-guest")!!.userId)
        assertNotNull(db.settingDao().getByUserId(GUEST))
        assertNull(db.settingDao().getByUserId(A))
    }

    @Test fun recoveryUsesBothImagesForSettingsOnlyAndMultipleSources() = runTest {
        StartupFixtures.seed(db)
        decisions.rememberObservedAnonymousUid(ANONYMOUS)
        val plan = importer.prepare(A, setOf(GUEST, ANONYMOUS))!!
        decisions.saveIntent(plan.intent)
        assertEquals(ImportResult.Committed, importer.recover(plan.intent) { true })
        assertEquals(ImportResult.AlreadyApplied, importer.recover(plan.intent) { true })
        // Empty source alone does not prove success when the target has since changed.
        db.deckDao().update(db.deckDao().getById("deck-a")!!.copy(nameDeck = "New name"))
        assertEquals(ImportResult.RecoveryRequired, importer.recover(plan.intent) { true })
    }

    @Test fun settingsOnlyRecoveryRemainsIdempotentAcrossMarkerFailure() = runTest {
        importer.ensureAccount(GUEST)
        importer.ensureAccount(A)
        db.settingDao().upsert(Setting(userId = GUEST, darkMode = true, updatedAt = NOW))
        val plan = importer.prepare(A, setOf(GUEST))!!
        decisions.saveIntent(plan.intent)
        assertEquals(0, plan.deckCount)
        assertEquals(ImportResult.Committed, importer.apply(plan) { true })
        assertEquals(ImportResult.AlreadyApplied, importer.recover(plan.intent) { true })
        assertTrue(db.settingDao().getByUserId(A)!!.darkMode)
    }

    @Test fun renameIsBoundedAndDeterministicAndTargetSettingsWinNewerLww() = runTest {
        StartupFixtures.seed(db)
        val longName = "A".repeat(100)
        db.deckDao().update(db.deckDao().getById("deck-a")!!.copy(nameDeck = longName))
        db.deckDao().update(db.deckDao().getById("deck-guest")!!.copy(nameDeck = longName))
        db.settingDao().upsert(Setting(userId = A, darkMode = false, updatedAt = "2026-12-04T00:00:00Z"))
        val plan = importer.prepare(A, setOf(GUEST))!!
        assertTrue(plan.renames.single().newName.length <= 100)
        decisions.saveIntent(plan.intent)
        assertEquals(ImportResult.Committed, importer.apply(plan) { true })
        assertFalse(db.settingDao().getByUserId(A)!!.darkMode)
    }

    @Test fun ensureAccountDoesNotReplaceExistingUserAndCascadeDeletePayload() = runTest {
        StartupFixtures.seed(db)
        importer.ensureAccount(A, displayName = "Changed", email = "new@test.local")
        assertNotNull(db.deckDao().getById("deck-a"))
        assertEquals("$A@test.local", db.userDao().getById(A)!!.email)
        db.userDao().insertIfAbsent(User(userId = "same-email", email = "same@test.local", createAt = NOW))
        importer.ensureAccount("new-uid", email = "same@test.local")
        assertNotNull(db.userDao().getById("new-uid"))
    }

    @Test fun mergePreservesSrsEaseFactorTombstonesAndDetectsEaseFactorMutationInDigest() = runTest {
        StartupFixtures.seedWithSrsAndTombstones(db)
        decisions.rememberObservedAnonymousUid(ANONYMOUS)
        val srsWordBefore = db.wordDao().getByIdIncludingDeleted("word-guest-srs")!!
        val deletedWordBefore = db.wordDao().getByIdIncludingDeleted("word-guest-deleted")!!

        val plan = importer.prepare(A, setOf(GUEST, ANONYMOUS))!!
        assertEquals(3, plan.deckCount)
        assertEquals(4, plan.wordCount)
        assertEquals(2, plan.historyCount)
        assertTrue(plan.hasCustomSettings)
        decisions.saveIntent(plan.intent)

        // Sửa easeFactor trước khi commit phải bị digest phát hiện (PlanChanged).
        db.wordDao().update(srsWordBefore.copy(easeFactor = 1.9))
        assertEquals(ImportResult.PlanChanged, importer.apply(plan) { true })

        // Phục hồi easeFactor gốc -> commit thành công, bảo toàn 100% trường SRS/EF và tombstone.
        db.wordDao().update(srsWordBefore)
        assertEquals(ImportResult.Committed, importer.apply(plan) { true })

        val srsWordAfter = db.wordDao().getByIdIncludingDeleted("word-guest-srs")!!
        val deletedWordAfter = db.wordDao().getByIdIncludingDeleted("word-guest-deleted")!!
        val deletedDeckAfter = db.deckDao().getByIdIncludingDeleted("deck-guest-deleted")!!
        assertEquals(srsWordBefore, srsWordAfter)
        assertEquals(2.65, srsWordAfter.easeFactor, 0.0001)
        assertEquals("2026-12-03T09:00:00Z", srsWordAfter.updatedAt)
        assertEquals(deletedWordBefore, deletedWordAfter)
        assertTrue(deletedWordAfter.deleted)
        assertEquals(A, deletedDeckAfter.userId)
        assertTrue(deletedDeckAfter.deleted)
    }

    @Test fun sequentialNameCollisionsUseNumberedSuffixAndRespect100CharLimit() = runTest {
        StartupFixtures.seed(db)
        db.deckDao().insert(
            Deck(
                deckId = "deck-a-existing-suffix",
                userId = A,
                nameDeck = "IELTS (từ thiết bị)",
                createAt = NOW,
                updatedAt = NOW,
            ),
        )
        val plan = importer.prepare(A, setOf(GUEST))!!
        assertEquals("ielts (từ thiết bị 2)", plan.renames.single().newName)
        decisions.saveIntent(plan.intent)
        assertEquals(ImportResult.Committed, importer.apply(plan) { true })
        assertEquals("ielts (từ thiết bị 2)", db.deckDao().getById("deck-guest")!!.nameDeck)
        // Tên Tổ đích không bị thay đổi.
        assertEquals("IELTS", db.deckDao().getById("deck-a")!!.nameDeck)
    }

    @Test fun emptySourceWithoutExpectedTargetReturnsRecoveryRequiredInsteadOfSuccess() = runTest {
        StartupFixtures.seed(db)
        val plan = importer.prepare(A, setOf(GUEST))!!
        decisions.saveIntent(plan.intent)
        // Xóa sạch dữ liệu nguồn mà không chuyển vào A: nguồn rỗng nhưng đích thiếu -> RecoveryRequired!
        db.deckDao().deleteById("deck-guest")
        db.settingDao().deleteByUserId(GUEST)

        assertEquals(ImportResult.RecoveryRequired, importer.recover(plan.intent) { true })
    }

    @Test fun studyDayReconciliationAfterMergeUnionsRecipientHistoryWithoutCopyingLegacyKey() = runTest {
        StartupFixtures.seedWithSrsAndTombstones(db)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { dsScopes += it }
        val dataStore = PreferenceDataStoreFactory.create(scope = scope) {
            tempFolder.newFile("merge_study_days.preferences_pb")
        }
        // Khóa legacy `study_days` chung thiết bị KHÔNG bao giờ được chép mù vào tài khoản A hay B.
        dataStore.edit { it[stringSetPreferencesKey("study_days")] = setOf("2025-01-01") }

        val plan = importer.prepare(A, setOf(GUEST))!!
        decisions.saveIntent(plan.intent)
        assertEquals(ImportResult.Committed, importer.apply(plan) { true })

        val sessionFlow = MutableStateFlow<ReadySession?>(ReadySession(A, 1L))
        val dayRepo = StudyHistoryRepository.forDataStore(
            dataStore = dataStore,
            historyDao = db.studyHistoryDao(),
            activeSession = sessionFlow,
            zoneProvider = { ZoneOffset.UTC },
        )
        assertTrue(dayRepo.reconcileStudyDays(A))
        val aDays = awaitReal { dayRepo.studyDays.first() }
        assertTrue(LocalDate.of(2026, 12, 3) in aDays)
        assertTrue(LocalDate.of(2026, 12, 2) in aDays)
        assertFalse(LocalDate.of(2025, 1, 1) in aDays)

        // Đổi sang B: không thừa hưởng ngày học vừa gộp của A hay khóa legacy.
        sessionFlow.value = ReadySession(B, 2L)
        assertTrue(awaitReal { dayRepo.studyDays.first() }.isEmpty())
    }
}
