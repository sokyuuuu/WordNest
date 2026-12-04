package com.wordnest.di

import android.app.Application
import android.content.Context
import com.wordnest.WordNestApplication
import com.wordnest.data.StudyHistoryRepository
import com.wordnest.data.SettingsRepository
import com.wordnest.data.auth.AuthRepository
import com.wordnest.data.auth.AppSessionRepository
import com.wordnest.data.auth.DataStoreGuestImportDecisionStore
import com.wordnest.data.repository.GuestDataImportRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import com.wordnest.data.catalog.FirestoreOfficialDeckCatalogSource
import com.wordnest.data.catalog.OfficialDeckCatalogSource
import com.wordnest.data.config.AppConfigRepository
import com.wordnest.data.sync.FirestoreSyncManager
import com.wordnest.data.dictionary.DictionaryRepository
import com.wordnest.data.dictionary.OnlineDictionaryRepository
import com.wordnest.data.local.AppDatabase
import com.wordnest.data.remote.AiAssistantRepository
import com.wordnest.data.remote.GeminiRepository
import com.wordnest.data.repository.CloneSessionValidator
import com.wordnest.data.repository.CloneUserProfile
import com.wordnest.data.repository.DeckRepository
import com.wordnest.data.repository.DefaultUserRepository
import com.wordnest.data.repository.OfficialDeckCatalogRepository
import com.wordnest.data.repository.PresetDeckCloneRepository
import com.wordnest.data.repository.StudyHistoryRoomRepository
import com.wordnest.data.repository.StudyReviewRepository
import com.wordnest.data.repository.StudySessionRepository
import com.wordnest.data.repository.UserRepository
import com.wordnest.data.repository.WordRepository
import com.wordnest.data.seed.SampleDataSeeder
import com.wordnest.data.study.DataStoreMixedStudyProgressStore
import com.wordnest.data.study.MixedStudyProgressStore
import com.wordnest.data.study.RoomStudyWordSource
import com.wordnest.data.study.SrsEngine
import com.wordnest.data.study.SrsSessionPlanner
import com.wordnest.data.study.StudyClock
import com.wordnest.data.study.StudyWordSource
import com.wordnest.data.study.SystemStudyClock
import com.wordnest.util.AndroidSpeaker
import com.wordnest.util.Speaker
import java.time.Clock
import java.time.ZoneId

/**
 * Container DI thủ công (không dùng Hilt): giữ 1 instance [AppDatabase] duy nhất
 * cùng các Repository, nguồn từ Room cho luồng học và [SampleDataSeeder].
 */
class AppContainer(context: Context) {
    private val appContext: Context = context.applicationContext
    private val sessionScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val appConfig = AppConfigRepository()

    val database: AppDatabase by lazy { AppDatabase.getInstance(appContext) }

    val userRepository: UserRepository by lazy {
        DefaultUserRepository(database.userDao(), database.settingDao())
    }

    /** Phiên đăng nhập dùng chung; `currentUserId` đổi theo đăng nhập/đăng xuất. */
    val authRepository: AuthRepository by lazy { AuthRepository(appContext) }
    val guestImportDecisionStore by lazy { DataStoreGuestImportDecisionStore(appContext) }
    val guestDataImportRepository by lazy { GuestDataImportRepository(database, guestImportDecisionStore) }
    val appSessionRepository by lazy {
        AppSessionRepository(authRepository, guestDataImportRepository, guestImportDecisionStore, sessionScope)
    }
    val activeSession get() = appSessionRepository.activeSession
    val appCurrentUserId get() = appSessionRepository.appCurrentUserId

    val syncManager: FirestoreSyncManager by lazy {
        FirestoreSyncManager(appContext, database, activeSession = activeSession)
    }

    /** Cài đặt theo tài khoản đang đăng nhập (đồng bộ với Cloud). */
    val settingsRepository: SettingsRepository by lazy {
        SettingsRepository(database.settingDao(), appCurrentUserId, activeSession = activeSession, database = database)
    }

    val clock: Clock = Clock.systemUTC()
    val zoneId: ZoneId get() = ZoneId.systemDefault()

    val studyClock: StudyClock by lazy {
        SystemStudyClock(
            instantProvider = clock::instant,
            zoneProvider = ZoneId::systemDefault,
        )
    }

    val srsEngine: SrsEngine by lazy { SrsEngine() }

    val srsSessionPlanner: SrsSessionPlanner by lazy { SrsSessionPlanner() }

    val studyReviewRepository: StudyReviewRepository by lazy {
        StudyReviewRepository(
            database = database,
            srsEngine = srsEngine,
            currentUserId = appCurrentUserId,
            activeSession = activeSession,
        )
    }

    val studySessionRepository: StudySessionRepository by lazy {
        StudySessionRepository(
            database = database,
            planner = srsSessionPlanner,
            clock = studyClock,
            currentUserId = appCurrentUserId,
            activeSession = activeSession,
        )
    }

    val deckRepository: DeckRepository by lazy {
        DeckRepository(
            deckDao = database.deckDao(),
            database = database,
            activeSession = activeSession,
            dayFlow = studyClock.currentDay,
        )
    }

    val officialDeckCatalogSource: OfficialDeckCatalogSource by lazy {
        FirestoreOfficialDeckCatalogSource()
    }

    val officialDeckCatalogRepository: OfficialDeckCatalogRepository by lazy {
        OfficialDeckCatalogRepository(
            remoteSource = officialDeckCatalogSource,
            isAuthenticatedProvider = { uid ->
                val session = activeSession.value
                val authAccount = runCatching { authRepository.currentAccount() }.getOrNull()
                session != null &&
                    session.uid == uid &&
                    authAccount != null &&
                    !authAccount.isAnonymous &&
                    authAccount.uid == uid
            },
            clock = clock,
        )
    }

    val presetDeckCloneRepository: PresetDeckCloneRepository by lazy {
        PresetDeckCloneRepository(
            database = database,
            sessionValidator = CloneSessionValidator { expectedUid, expectedEpoch ->
                val session = activeSession.value
                session != null && session.uid == expectedUid && session.generation == expectedEpoch
            },
            userProfileProvider = { uid ->
                activeSession.value?.takeIf { it.uid == uid }?.profile?.let {
                    CloneUserProfile(email = it.email, displayName = it.displayName)
                }
            },
        )
    }

    val wordRepository: WordRepository by lazy {
        WordRepository(
            wordDao = database.wordDao(),
            deckDao = database.deckDao(),
            activeSession = activeSession,
            database = database,
        )
    }

    /** Trợ lý AI WordNest dùng chung cho màn trò chuyện, Flashcard và Điền từ (009 — T014). */
    val aiAssistantRepository: AiAssistantRepository by lazy {
        GeminiRepository()
    }

    val studyHistoryRoomRepository: StudyHistoryRoomRepository by lazy {
        StudyHistoryRoomRepository(database.studyHistoryDao(), appCurrentUserId, activeSession, database = database)
    }

    /** Kho lưu tiến trình học dở và từ sai cho luồng "Bắt đầu học" ôn tập tổng hợp. */
    val mixedStudyProgressStore: MixedStudyProgressStore by lazy {
        DataStoreMixedStudyProgressStore(appContext)
    }

    /** Lịch sử ngày học (DataStore per-user + đối soát Room) phục vụ bộ đếm "N ngày ấp" (F15). */
    val studyDayRepository: StudyHistoryRepository by lazy {
        StudyHistoryRepository(
            context = appContext,
            currentUserId = appCurrentUserId,
            historyDao = database.studyHistoryDao(),
            activeSession = activeSession,
            zoneProvider = studyClock::zoneId,
        )
    }

    val roomStudyWordSource: StudyWordSource by lazy {
        RoomStudyWordSource(
            wordDao = database.wordDao(),
            currentUserId = appCurrentUserId,
            zoneProvider = studyClock::zoneId,
            activeSession = activeSession,
            database = database,
        )
    }

    val seeder: SampleDataSeeder by lazy {
        SampleDataSeeder(database)
    }

    /** Bộ phát âm tiếng Anh dùng chung (khởi tạo lười TextToSpeech — F19). */
    val speaker: Speaker by lazy {
        AndroidSpeaker(appContext)
    }

    /** Tra cứu từ điển (IPA, câu ví dụ) & dịch nghĩa tiếng Việt kiểu Quizlet (F04, F05). */
    val dictionaryRepository: DictionaryRepository by lazy {
        OnlineDictionaryRepository()
    }
}

/**
 * Lấy [AppContainer] dùng chung từ [WordNestApplication].
 * Khi chạy trong môi trường test không khởi tạo [WordNestApplication], tự tạo container theo context.
 */
fun Application.appContainer(): AppContainer =
    (this as? WordNestApplication)?.container ?: AppContainer(this)

