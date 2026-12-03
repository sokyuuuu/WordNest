package com.wordnest.data.auth

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.wordnest.BaseDbTest
import com.wordnest.data.StudyHistoryRepository
import com.wordnest.data.catalog.CatalogSource
import com.wordnest.data.catalog.OfficialDeckCatalogSource
import com.wordnest.data.catalog.RemoteCatalogFetchResult
import com.wordnest.data.repository.CloneResult
import com.wordnest.data.repository.CloneSessionValidator
import com.wordnest.data.repository.GuestDataImportRepository
import com.wordnest.data.repository.ImportResult
import com.wordnest.data.repository.OfficialDeckCatalogRepository
import com.wordnest.data.repository.PresetDeckCloneRepository
import com.wordnest.data.repository.StudyReviewRepository
import com.wordnest.data.repository.StudySessionRepository
import com.wordnest.data.study.AnswerOutcome
import com.wordnest.data.study.ReviewAnswer
import com.wordnest.data.study.ReviewCommitResult
import com.wordnest.data.study.SrsSessionPlanner
import com.wordnest.data.study.StudyClock
import com.wordnest.data.study.StudyModeEligibility
import com.wordnest.data.study.StudyRequest
import com.wordnest.data.study.StudyScope
import com.wordnest.data.study.StudySessionMode
import com.wordnest.data.study.StudySessionPlanResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * T037 & T047:
 * - Kiểm định fault-injection chết tiến trình trên Room thật + DataStore thật + [AppSessionRepository] thật
 *   (trước commit, sau commit/trước xóa marker, nguồn rỗng nhưng đích thiếu, settings-only, nguồn hỗn hợp
 *   DEFAULT + anonymous, intent của UID khác).
 * - Kiểm hồi quy 005–007 gắn trực tiếp vào nguồn phiên [AppSessionRepository.activeSession].
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class AppSessionProcessDeathAndRegressionTest : BaseDbTest() {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val scopes = mutableListOf<CoroutineScope>()

    private fun newScope(): CoroutineScope =
        CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }

    private fun newDataStore(name: String) = PreferenceDataStoreFactory.create(
        scope = newScope(),
        produceFile = { tempFolder.root.resolve(name) },
    )

    @After
    fun tearDownScopes() {
        scopes.forEach { it.cancel() }
    }

    private suspend fun awaitState(
        sessions: AppSessionRepository,
        predicate: (SessionAdmission) -> Boolean,
    ): SessionAdmission {
        val deadline = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < deadline) {
            val value = sessions.admission.value
            if (predicate(value)) return value
            kotlinx.coroutines.delay(10L)
        }
        return sessions.admission.value
    }

    @Test
    fun processDeathBeforeRoomCommitResumesAgreedIntentAndPreservesSrsAndTombstones() = runBlocking {
        StartupFixtures.seedWithSrsAndTombstones(db)
        val dataStore = newDataStore("death_pre_commit.preferences_pb")
        val decisions = DataStoreGuestImportDecisionStore(dataStore)
        decisions.rememberObservedAnonymousUid(StartupFixtures.ANONYMOUS)
        val importer = GuestDataImportRepository(db, decisions) { StartupFixtures.NOW }

        val wordBefore = db.wordDao().getByIdIncludingDeleted("word-guest-srs")!!
        val plan = importer.prepare(StartupFixtures.A, setOf(StartupFixtures.GUEST, StartupFixtures.ANONYMOUS))!!
        // Giả lập tiến trình chết sau khi ghi ImportIntent nhưng TRƯỚC khi Room transaction chạy.
        decisions.saveIntent(plan.intent)

        // Khởi động lại với AppSessionRepository mới trên cùng Room & DataStore.
        val auth = StartupTestAuth().apply { observe(StartupFixtures.accountA) }
        val restarted = AppSessionRepository(auth, importer, decisions, newScope())
        val finalState = awaitState(restarted) { it is SessionAdmission.Ready }

        assertTrue(finalState is SessionAdmission.Ready)
        assertEquals(StartupFixtures.A, restarted.activeSession.value?.uid)
        assertNull(decisions.pendingIntent(StartupFixtures.A))
        assertEquals(wordBefore, db.wordDao().getByIdIncludingDeleted("word-guest-srs"))
        assertEquals(StartupFixtures.A, db.deckDao().getByIdIncludingDeleted("deck-guest")!!.userId)
        assertEquals(StartupFixtures.A, db.deckDao().getByIdIncludingDeleted("deck-anon")!!.userId)
        assertEquals(StartupFixtures.A, db.deckDao().getByIdIncludingDeleted("deck-guest-deleted")!!.userId)
        // Tài khoản thật B không bao giờ bị ảnh hưởng.
        assertEquals(StartupFixtures.B, db.deckDao().getById("deck-b")!!.userId)
    }

    @Test
    fun processDeathAfterRoomCommitBeforeMarkerClearReconcilesPostImageWithoutDoubleImport() = runBlocking {
        StartupFixtures.seedWithSrsAndTombstones(db)
        val dataStore = newDataStore("death_post_commit.preferences_pb")
        val decisions = DataStoreGuestImportDecisionStore(dataStore)
        decisions.rememberObservedAnonymousUid(StartupFixtures.ANONYMOUS)
        val importer = GuestDataImportRepository(db, decisions) { StartupFixtures.NOW }

        val plan = importer.prepare(StartupFixtures.A, setOf(StartupFixtures.GUEST, StartupFixtures.ANONYMOUS))!!
        decisions.saveIntent(plan.intent)
        assertEquals(ImportResult.Committed, importer.apply(plan) { true })
        // Marker cố tình chưa được xóa (mô phỏng tiến trình chết sau commit Room, trước clearIntent).
        assertNotNull(decisions.pendingIntent(StartupFixtures.A))

        // Nếu B mở app trước: intent của A không bao giờ áp vào B.
        val authB = StartupTestAuth().apply { observe(StartupFixtures.accountB) }
        val restartedB = AppSessionRepository(authB, importer, decisions, newScope())
        val stateB = awaitState(restartedB) { it is SessionAdmission.Ready }
        assertTrue(stateB is SessionAdmission.Ready)
        assertNotNull(decisions.pendingIntent(StartupFixtures.A))

        // A mở lại app: đối soát post-image khớp 100% -> AlreadyApplied -> dọn marker -> Ready.
        val authA = StartupTestAuth().apply { observe(StartupFixtures.accountA) }
        val restartedA = AppSessionRepository(authA, importer, decisions, newScope())
        val stateA = awaitState(restartedA) { it is SessionAdmission.Ready }
        assertTrue(stateA is SessionAdmission.Ready)
        assertNull(decisions.pendingIntent(StartupFixtures.A))
    }

    @Test
    fun processDeathWithEmptySourceAndMissingTargetHoldsGateInRecoveryRequired() = runBlocking {
        StartupFixtures.seed(db)
        val dataStore = newDataStore("death_mismatch.preferences_pb")
        val decisions = DataStoreGuestImportDecisionStore(dataStore)
        val importer = GuestDataImportRepository(db, decisions) { StartupFixtures.NOW }

        val plan = importer.prepare(StartupFixtures.A, setOf(StartupFixtures.GUEST))!!
        decisions.saveIntent(plan.intent)
        // Nguồn bị xóa nhưng đích không nhận được dữ liệu -> KHÔNG được đi nhánh không payload!
        db.deckDao().deleteById("deck-guest")
        db.settingDao().deleteByUserId(StartupFixtures.GUEST)

        val auth = StartupTestAuth().apply { observe(StartupFixtures.accountA) }
        val restarted = AppSessionRepository(auth, importer, decisions, newScope())
        val state = awaitState(restarted) { it is SessionAdmission.Error }
        assertTrue(state is SessionAdmission.Error)
        assertEquals(SessionErrorStage.RECOVERY, (state as SessionAdmission.Error).stage)
        assertNull(restarted.activeSession.value)

        // Chỉ khi người dùng chọn tường minh giữ dữ liệu hiện có mới mở Ready.
        restarted.keepGuestSeparate()
        val ready = awaitState(restarted) { it is SessionAdmission.Ready }
        assertTrue(ready is SessionAdmission.Ready)
        assertNull(decisions.pendingIntent(StartupFixtures.A))
    }

    @Test
    fun regression005To007WorksOfflineAfterRestoredReadyAndBlocksWhenGateClosed() = runBlocking {
        val dataStore = newDataStore("regression_005_007.preferences_pb")
        val decisions = DataStoreGuestImportDecisionStore(dataStore)
        val importer = GuestDataImportRepository(db, decisions) { StartupFixtures.NOW }
        val auth = StartupTestAuth()
        val sessions = AppSessionRepository(auth, importer, decisions, newScope())

        // Chưa đăng nhập: gate đóng.
        auth.observe(null)
        awaitState(sessions) { it is SessionAdmission.NeedsLogin }
        assertNull(sessions.activeSession.value)

        val fixedToday = LocalDate.of(2026, 12, 3)
        val fixedClock = object : StudyClock {
            override val currentDay: StateFlow<LocalDate> = MutableStateFlow(fixedToday)
            override fun now(): Instant = Instant.parse("2026-12-03T10:00:00Z")
            override fun zoneId(): ZoneId = ZoneOffset.UTC
            override fun today(): LocalDate = fixedToday
            override fun refresh(): LocalDate = fixedToday
        }
        val offlineCatalogSource = object : OfficialDeckCatalogSource {
            override suspend fun fetchVisible(): RemoteCatalogFetchResult =
                throw java.io.IOException("offline")
        }
        val catalogRepo = OfficialDeckCatalogRepository(
            remoteSource = offlineCatalogSource,
            isAuthenticatedProvider = { uid -> sessions.activeSession.value?.uid == uid },
        )
        val cloner = PresetDeckCloneRepository(
            database = db,
            sessionValidator = CloneSessionValidator { uid, gen ->
                val cur = sessions.activeSession.value
                cur != null && cur.uid == uid && cur.generation == gen
            },
        )
        val studySessionRepo = StudySessionRepository(
            database = db,
            planner = SrsSessionPlanner(),
            clock = fixedClock,
            currentUserId = sessions.appCurrentUserId,
            activeSession = sessions.activeSession,
        )
        val dayRepo = StudyHistoryRepository.forDataStore(
            dataStore = dataStore,
            currentUserId = sessions.appCurrentUserId,
            historyDao = db.studyHistoryDao(),
            activeSession = sessions.activeSession,
            zoneProvider = { ZoneOffset.UTC },
        )

        // Khi gate đóng: không thể clone 005, không thể lập phiên 006/007 hay ghi ngày học.
        val offlineCatalogBefore = catalogRepo.load(StartupFixtures.A)
        val samplePreset = offlineCatalogBefore.decks.first()
        val blockedRequest = cloner.buildRequest(
            snapshot = samplePreset,
            requestedName = samplePreset.name,
            userId = StartupFixtures.A,
            authEpoch = 0L,
            confirmedAt = fixedClock.now(),
            zoneId = ZoneOffset.UTC,
        )
        val blockedClone = cloner.clone(blockedRequest)
        assertTrue(blockedClone is CloneResult.AccountChanged)
        assertTrue(
            studySessionRepo.prepareSession(StudyRequest.globalDefault(StartupFixtures.A)) is StudySessionPlanResult.UserChanged,
        )
        assertTrue(awaitReal { dayRepo.studyDays.first() }.isEmpty())

        // Khôi phục tài khoản thật A khi mở app ngoại tuyến: không gọi mạng authenticate(), vào thẳng Ready.
        val restoredAuth = StartupTestAuth()
        val restoredSessions = AppSessionRepository(restoredAuth, importer, decisions, newScope())
        restoredAuth.observe(StartupFixtures.accountA)
        awaitState(restoredSessions) { it is SessionAdmission.Ready }
        val leaseA = restoredSessions.activeSession.value!!
        assertEquals(StartupFixtures.A, leaseA.uid)
        assertEquals(0, restoredAuth.exchanges)

        val restoredCatalogRepo = OfficialDeckCatalogRepository(
            remoteSource = offlineCatalogSource,
            isAuthenticatedProvider = { uid -> restoredSessions.activeSession.value?.uid == uid },
        )
        val restoredCloner = PresetDeckCloneRepository(
            database = db,
            sessionValidator = CloneSessionValidator { uid, gen ->
                val cur = restoredSessions.activeSession.value
                cur != null && cur.uid == uid && cur.generation == gen
            },
        )
        val restoredStudySessionRepo = StudySessionRepository(
            database = db,
            planner = SrsSessionPlanner(),
            clock = fixedClock,
            currentUserId = restoredSessions.appCurrentUserId,
            activeSession = restoredSessions.activeSession,
        )
        val restoredReviewRepo = StudyReviewRepository(
            database = db,
            currentUserId = restoredSessions.appCurrentUserId,
            activeSession = restoredSessions.activeSession,
        )
        val restoredDayRepo = StudyHistoryRepository.forDataStore(
            dataStore = dataStore,
            currentUserId = restoredSessions.appCurrentUserId,
            historyDao = db.studyHistoryDao(),
            activeSession = restoredSessions.activeSession,
            zoneProvider = { ZoneOffset.UTC },
        )

        // 005 sau Ready (ngoại tuyến): bundled catalog + clone nguyên tử đúng UID A.
        val catalogSnapshot = restoredCatalogRepo.load(leaseA.uid)
        assertEquals(CatalogSource.BUNDLED, catalogSnapshot.source)
        assertTrue(catalogSnapshot.decks.isNotEmpty())
        val preset = catalogSnapshot.decks.first()
        val cloneRequest = restoredCloner.buildRequest(
            snapshot = preset,
            requestedName = preset.name,
            userId = leaseA.uid,
            authEpoch = leaseA.generation,
            confirmedAt = fixedClock.now(),
            zoneId = ZoneOffset.UTC,
        )
        val cloneResult = restoredCloner.clone(cloneRequest)
        assertTrue(cloneResult is CloneResult.Created)
        val clonedDeckId = (cloneResult as CloneResult.Created).deckId
        assertEquals(leaseA.uid, db.deckDao().getById(clonedDeckId)?.userId)

        // 006 sau Ready: lập phiên toàn cục khớp dueCount và chấm câu nguyên tử.
        val globalPlan = restoredStudySessionRepo.prepareSession(
            request = StudyRequest.globalDefault(leaseA.uid),
            expectedGeneration = leaseA.generation,
        )
        assertTrue(globalPlan is StudySessionPlanResult.Ready)
        val readyPlan = globalPlan as StudySessionPlanResult.Ready
        val firstWord = readyPlan.targets.first()
        assertEquals(db.wordDao().countDueByUser(leaseA.uid, fixedToday.toString()), readyPlan.totalDueAtStart)

        val commit = restoredReviewRepo.recordAnswer(
            ReviewAnswer(
                sessionId = readyPlan.sessionId,
                wordId = firstWord.id,
                mode = StudySessionMode.FLASHCARD,
                result = AnswerOutcome.CORRECT,
                reviewedAt = fixedClock.now(),
                today = fixedToday,
                zoneId = ZoneOffset.UTC,
                userId = leaseA.uid,
                sessionGeneration = leaseA.generation,
            ),
        )
        assertTrue(commit is ReviewCommitResult.Committed)
        assertTrue(restoredDayRepo.reconcileStudyDays(leaseA.uid))
        assertEquals(setOf(fixedToday), awaitReal { restoredDayRepo.studyDays.first() })

        // 007 sau Ready: học theo từng Tổ (snapshot + eligibility + per-deck scope ALL).
        val deckSnapshot = restoredStudySessionRepo.loadDeckSnapshot(leaseA.uid, clonedDeckId, leaseA.generation)
        assertNotNull(deckSnapshot)
        val eligibility = StudyModeEligibility.evaluate(
            activeWords = deckSnapshot!!.activeWords,
            today = fixedToday,
            scope = StudyScope.ALL,
        )
        assertTrue(eligibility.availabilityFor(StudySessionMode.FLASHCARD).enabled)
        assertTrue(eligibility.availabilityFor(StudySessionMode.TYPE_IN).enabled)
        val perDeckPlan = restoredStudySessionRepo.prepareSession(
            request = StudyRequest(
                userId = leaseA.uid,
                deckId = clonedDeckId,
                mode = StudySessionMode.TYPE_IN,
                scope = StudyScope.ALL,
            ),
            expectedGeneration = leaseA.generation,
        )
        assertTrue(perDeckPlan is StudySessionPlanResult.Ready)

        // Đăng xuất: gate đóng ngay lập tức, mọi truy cập 006/007 bị chặn.
        restoredSessions.signOut()
        awaitState(restoredSessions) { it is SessionAdmission.NeedsLogin }
        assertNull(restoredSessions.activeSession.value)
        assertTrue(
            restoredStudySessionRepo.prepareSession(StudyRequest.globalDefault(leaseA.uid)) is StudySessionPlanResult.UserChanged,
        )
    }
}
