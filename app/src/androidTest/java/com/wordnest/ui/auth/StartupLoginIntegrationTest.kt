package com.wordnest.ui.auth

import android.content.Context
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.graphics.asAndroidBitmap
import android.graphics.Bitmap
import java.io.File
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.wordnest.data.auth.AppSessionRepository
import com.wordnest.data.auth.AuthProvider
import com.wordnest.data.auth.GuestImportDecisionStore
import com.wordnest.data.auth.RawAuthIdentity
import com.wordnest.data.auth.ReadySession
import com.wordnest.data.auth.SessionAccount
import com.wordnest.data.auth.SessionAdmission
import com.wordnest.data.auth.SessionAuthSource
import com.wordnest.data.auth.SessionProfile
import com.wordnest.data.local.AppDatabase
import com.wordnest.data.local.entity.Deck
import com.wordnest.data.local.entity.User
import com.wordnest.data.local.entity.Word
import com.wordnest.data.repository.GuestDataImportRepository
import com.wordnest.data.repository.ImportIntent
import com.wordnest.ui.theme.WordNestTheme
import com.wordnest.util.Constants
import com.wordnest.viewmodel.StartupViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * T021, T027, T037: Kiểm thử tích hợp UI cho [AppEntryHostContent], [LoginScreen],
 * [StartupGateScreen] và [SessionContentHost] với provider fake & Room in-memory.
 */
class StartupLoginIntegrationTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var db: AppDatabase
    private val scopes = mutableListOf<CoroutineScope>()

    class Draft : ViewModel() {
        var cleared = false
        override fun onCleared() {
            cleared = true
        }
    }

    private class FakeAuthSource : SessionAuthSource {
        override val identity = MutableStateFlow(RawAuthIdentity())
        private var current: SessionAccount? = null
        var nextAccount: SessionAccount? = null
        var exchangeCount = 0

        fun emit(account: SessionAccount?) {
            current = account
            identity.value = RawAuthIdentity(initialized = true, account = account)
        }

        override fun currentAccount(): SessionAccount? = current

        override suspend fun authenticate(
            provider: AuthProvider,
            token: String,
            stillValid: () -> Boolean,
        ): SessionAccount {
            check(stillValid())
            exchangeCount++
            val account = nextAccount ?: error("Missing fake account")
            emit(account)
            return account
        }

        override fun signOutIfCurrent(expectedUid: String?) {
            if (expectedUid != null && current?.uid == expectedUid) emit(null)
        }
    }

    private class FakeDecisions : GuestImportDecisionStore {
        val anonymous = mutableSetOf<String>()
        val keptByTarget = mutableMapOf<String, MutableSet<String>>()
        val intents = mutableMapOf<String, ImportIntent>()
        override suspend fun observedAnonymousUids() = anonymous.toSet()
        override suspend fun rememberObservedAnonymousUid(uid: String) {
            anonymous += uid
        }
        override suspend fun keptSeparateSources(targetUid: String) = keptByTarget[targetUid]?.toSet().orEmpty()
        override suspend fun keepSeparate(targetUid: String, sourceUids: Set<String>) {
            keptByTarget.getOrPut(targetUid) { mutableSetOf() } += sourceUids
        }
        override suspend fun pendingIntent(targetUid: String) = intents[targetUid]
        override suspend fun saveIntent(intent: ImportIntent) {
            intents[intent.targetUid] = intent
        }
        override suspend fun clearIntent(targetUid: String) {
            intents.remove(targetUid)
        }
    }

    private fun newScope(): CoroutineScope =
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).also { scopes += it }

    private fun capturePreview(name: String) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val directory = context.getExternalFilesDir("ui-previews")!!
        directory.mkdirs()
        File(directory, "$name.png").outputStream().use { output ->
            compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, output)
        }
    }

    @Before
    fun setupDb() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            AppDatabase::class.java,
        ).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() {
        scopes.forEach { it.cancel() }
        db.close()
    }

    @Test
    fun brandSplashPrecedesLoginAndLoginUsesSuppliedMascotWithoutBack() {
        val auth = FakeAuthSource().apply { emit(null) }
        val decisions = FakeDecisions()
        val importer = GuestDataImportRepository(db, decisions) { "2026-12-03T10:00:00Z" }
        val sessions = AppSessionRepository(auth, importer, decisions, newScope())
        val startup = StartupViewModel(sessions)
        compose.setContent {
            WordNestTheme(darkTheme = false) {
                AppEntryHostContent(
                    startup = startup,
                    onExit = {},
                    googleSignInAction = { startup.cancelSignIn(it) },
                    webClientIdProvider = { "fixture-client-id" },
                ) { Text("Nội dung chính") }
            }
        }
        compose.onNodeWithTag("startup_splash").assertIsDisplayed()
        compose.onNodeWithText("Nội dung chính").assertDoesNotExist()
        capturePreview("startup-splash")
        compose.waitUntil(timeoutMillis = 5_000L) { !startup.showSplash.value }
        compose.onNodeWithText("Đăng nhập").assertIsDisplayed()
        compose.onNodeWithContentDescription("Quay lại").assertDoesNotExist()
        compose.onNodeWithText("Đăng nhập với Google").assertIsDisplayed()
        compose.onNodeWithText("Đăng nhập với Facebook").assertIsDisplayed()
        compose.onNodeWithText("Nội dung chính").assertDoesNotExist()
        capturePreview("login-light")
    }

    @Test
    fun restoredAccountOpensHomeAfterSplashAndLogoutReturnsToLoginWithoutSplash() {
        val auth = FakeAuthSource().apply { emit(SessionAccount("ready-account")) }
        val decisions = FakeDecisions()
        val importer = GuestDataImportRepository(db, decisions) { "2026-12-03T10:00:00Z" }
        val sessions = AppSessionRepository(auth, importer, decisions, newScope())
        val startup = StartupViewModel(sessions)
        compose.setContent {
            WordNestTheme {
                AppEntryHostContent(
                    startup = startup,
                    onExit = {},
                    webClientIdProvider = { "fixture-client-id" },
                ) { Text("Trang chủ đã khôi phục") }
            }
        }
        compose.onNodeWithTag("startup_splash").assertIsDisplayed()
        compose.onNodeWithText("Trang chủ đã khôi phục").assertDoesNotExist()
        compose.waitUntil(timeoutMillis = 5_000L) {
            !startup.showSplash.value && sessions.admission.value is SessionAdmission.Ready
        }
        compose.onNodeWithText("Trang chủ đã khôi phục").assertIsDisplayed()
        compose.onNodeWithText("Đăng nhập").assertDoesNotExist()
        compose.runOnIdle { sessions.signOut() }
        compose.onNodeWithText("Đăng nhập").assertIsDisplayed()
        compose.onNodeWithTag("startup_splash").assertDoesNotExist()
        compose.onNodeWithText("Trang chủ đã khôi phục").assertDoesNotExist()
    }

    @Test
    fun gateNeverCreatesContentAndLogoutDestroysItsViewModels() {
        val session = mutableStateOf<ReadySession?>(null)
        val models = mutableListOf<Draft>()
        compose.setContent {
            WordNestTheme {
                SessionContentHost(session.value, gate = { Text("Đăng nhập") }) {
                    val draft: Draft = viewModel()
                    if (models.lastOrNull() !== draft) models.add(draft)
                    Text("Nội dung ${session.value?.uid}")
                }
            }
        }
        compose.onNodeWithText("Đăng nhập").assertExists()
        compose.runOnIdle { assertTrue(models.isEmpty()); session.value = ReadySession("A", 1) }
        compose.onNodeWithText("Nội dung A").assertExists()
        compose.runOnIdle { assertEquals(1, models.size); session.value = null }
        compose.onNodeWithText("Nội dung A").assertDoesNotExist()
        compose.runOnIdle { assertTrue(models[0].cleared); session.value = ReadySession("B", 2) }
        compose.onNodeWithText("Nội dung B").assertExists()
        compose.runOnIdle { assertEquals(2, models.size); assertNotSame(models[0], models[1]) }
    }

    @Test
    fun unauthenticatedAndAnonymousAndCancelKeepGateClosedWithoutGuestBypass() {
        val auth = FakeAuthSource()
        val decisions = FakeDecisions()
        val importer = GuestDataImportRepository(db, decisions) { "2026-12-03T10:00:00Z" }
        val sessions = AppSessionRepository(auth, importer, decisions, newScope())
        val viewModel = StartupViewModel(sessions)
        var exitCount = 0
        var mountedContentCount = 0

        compose.setContent {
            WordNestTheme {
                AppEntryHostContent(
                    startup = viewModel,
                    onExit = { exitCount++ },
                    showStartupSplash = false,
                    googleSignInAction = { attempt -> viewModel.cancelSignIn(attempt) },
                    webClientIdProvider = { "fixture-client-id" },
                ) {
                    mountedContentCount++
                    Text("Nội dung chính")
                }
            }
        }

        // Chưa khởi tạo: chỉ màn loading, chưa dựng nội dung.
        compose.onNodeWithText("Nội dung chính").assertDoesNotExist()
        assertEquals(0, mountedContentCount)

        // Phiên ẩn danh: chuyển về Đăng nhập, KHÔNG có nút Tiếp tục không tài khoản.
        compose.runOnIdle { auth.emit(SessionAccount("anon-uid", isAnonymous = true)) }
        compose.onNodeWithText("Đăng nhập").assertIsDisplayed()
        compose.onNodeWithText("Tiếp tục không tài khoản").assertDoesNotExist()
        compose.onNodeWithText("Nội dung chính").assertDoesNotExist()

        // Bấm đăng nhập rồi hủy picker: vẫn ở Đăng nhập.
        compose.onNodeWithText("Đăng nhập với Google").performClick()
        compose.onNodeWithText("Đăng nhập").assertIsDisplayed()
        compose.onNodeWithText("Nội dung chính").assertDoesNotExist()

        // Login không có Back giao diện và vẫn không mở nội dung khi chưa xác thực.
        compose.onNodeWithContentDescription("Quay lại").assertDoesNotExist()
        assertEquals(0, exitCount)
        assertEquals(0, mountedContentCount)
    }

    @Test
    fun missingGoogleConfigShowsSafeRetryMessageAndNeverExposesGuestBypass() {
        val auth = FakeAuthSource().apply { emit(null) }
        val decisions = FakeDecisions()
        val importer = GuestDataImportRepository(db, decisions) { "2026-12-03T10:00:00Z" }
        val sessions = AppSessionRepository(auth, importer, decisions, newScope())
        val viewModel = StartupViewModel(sessions)

        compose.setContent {
            WordNestTheme {
                AppEntryHostContent(
                    startup = viewModel,
                    onExit = {},
                    showStartupSplash = false,
                    googleSignInAction = null,
                    webClientIdProvider = { null },
                ) {
                    Text("Nội dung chính")
                }
            }
        }

        compose.onNodeWithText("Đăng nhập với Google").assertIsNotEnabled()
        compose.onNodeWithText("Thử lại").assertIsDisplayed()
        compose.onNodeWithText("Tiếp tục không tài khoản").assertDoesNotExist()
        compose.onNodeWithText("Nội dung chính").assertDoesNotExist()
    }

    @Test
    fun offlineRestoreOpensContentDirectlyAndCancelAtGuestDecisionPreservesGuestData() = runBlocking {
        db.userDao().insertIfAbsent(User(Constants.DEFAULT_USER_ID, "guest@test.local", "Guest", createAt = "2026-12-03T00:00:00Z"))
        db.deckDao().insert(Deck("deck-guest", Constants.DEFAULT_USER_ID, "Tổ cũ", createAt = "2026-12-03T00:00:00Z", updatedAt = "2026-12-03T00:00:00Z"))
        db.wordDao().insert(Word("word-guest", "deck-guest", "owl", "chim cú", createAt = "2026-12-03T00:00:00Z", updatedAt = "2026-12-03T00:00:00Z"))

        val auth = FakeAuthSource()
        val decisions = FakeDecisions()
        val importer = GuestDataImportRepository(db, decisions) { "2026-12-03T10:00:00Z" }
        val sessions = AppSessionRepository(auth, importer, decisions, newScope())
        val viewModel = StartupViewModel(sessions)

        compose.setContent {
            WordNestTheme {
                AppEntryHostContent(
                    startup = viewModel,
                    onExit = {},
                    showStartupSplash = false,
                    googleSignInAction = { attempt -> viewModel.submitGoogleIdToken(attempt, "fake-token") },
                    webClientIdProvider = { "fixture-client-id" },
                ) {
                    Text("Trang chủ Ready ${viewModel.activeSession.value?.uid}")
                }
            }
        }

        // Khôi phục tài khoản thật A khi có dữ liệu khách: mở hộp thoại chọn, chưa dựng nội dung.
        compose.runOnIdle { auth.emit(SessionAccount("account-A", profile = SessionProfile(displayName = "An"))) }
        compose.waitUntil(timeoutMillis = 5_000L) {
            sessions.admission.value is SessionAdmission.AwaitGuestDecision
        }
        compose.onNodeWithText("Dữ liệu trên thiết bị").assertIsDisplayed()
        compose.onNodeWithText("Trang chủ Ready account-A").assertDoesNotExist()

        // Hủy quyết định bằng nút Back: về Đăng nhập, giữ nguyên dữ liệu khách, không tự gộp hay giữ riêng.
        compose.onNodeWithContentDescription("Quay lại").performClick()
        compose.waitUntil(timeoutMillis = 5_000L) {
            sessions.admission.value is SessionAdmission.NeedsLogin
        }
        assertNull(sessions.activeSession.value)
        assertEquals(Constants.DEFAULT_USER_ID, db.deckDao().getById("deck-guest")?.userId)
        assertTrue(decisions.keptSeparateSources("account-A").isEmpty())

        // Đăng nhập lại và chọn Gộp vào tài khoản -> mở nội dung đúng 1 lần, không gọi mạng ngoài fake provider.
        auth.nextAccount = SessionAccount("account-A", profile = SessionProfile(displayName = "An"))
        compose.onNodeWithText("Đăng nhập với Google").performClick()
        compose.waitUntil(timeoutMillis = 5_000L) {
            sessions.admission.value is SessionAdmission.AwaitGuestDecision
        }
        compose.onNodeWithText("Gộp vào tài khoản").performClick()
        compose.waitUntil(timeoutMillis = 5_000L) {
            sessions.admission.value is SessionAdmission.Ready
        }
        compose.onNodeWithText("Trang chủ Ready account-A").assertIsDisplayed()
        assertEquals("account-A", db.deckDao().getById("deck-guest")?.userId)
        assertEquals(1, auth.exchangeCount)
    }
}
