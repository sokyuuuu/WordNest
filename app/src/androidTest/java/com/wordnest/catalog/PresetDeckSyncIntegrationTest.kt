package com.wordnest.catalog

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Source
import com.wordnest.data.auth.ReadySession
import com.wordnest.data.catalog.FirestoreOfficialDeckCatalogSource
import com.wordnest.data.local.AppDatabase
import com.wordnest.data.repository.CloneResult
import com.wordnest.data.repository.CloneSessionValidator
import com.wordnest.data.repository.PresetDeckCloneRepository
import com.wordnest.data.seed.BundledOfficialDeckCatalog
import com.wordnest.data.sync.FirestoreRemoteDataSource
import com.wordnest.data.sync.FirestoreSyncManager
import com.wordnest.util.WordStatus
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/**
 * Kiểm thử tích hợp 005 trên Firebase Auth + Firestore Emulator (cấu hình DI, không chạy production):
 * - T030: Đọc `officialDecks` theo quy tắc thật `firestore.rules` (chỉ đọc visible=true, chặn ghi từ Android).
 * - T035: Clone Tổ "Du lịch" (10 từ) trên thiết bị 1 → auto-sync đẩy đủ Deck/Word lên `users/{uid}/decks`
 *   và `users/{uid}/words`, không ghi `officialDecks`, không mất dữ liệu local khi lỗi mạng, thiết bị 2 nhận đủ.
 *
 * Chạy kèm harness emulator 004 (`firebase.catalog.test.json`, project `demo-wordnest`):
 *   .\gradlew.bat connectedDebugAndroidTest '-Pandroid.testInstrumentationRunnerArguments.class=com.wordnest.catalog.PresetDeckSyncIntegrationTest'
 */
@RunWith(AndroidJUnit4::class)
class PresetDeckSyncIntegrationTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val args = InstrumentationRegistry.getArguments()
    private val emulatorHost = args.getString("emulatorHost") ?: "10.0.2.2"
    private val firestorePort = args.getString("firestoreEmulatorPort")?.toIntOrNull() ?: 8080
    private val authPort = args.getString("authEmulatorPort")?.toIntOrNull() ?: 9099
    private val projectId = args.getString("emulatorProjectId") ?: "demo-wordnest"

    private val appInstanceName = "preset-test-${UUID.randomUUID()}"
    private lateinit var firebaseApp: FirebaseApp
    private lateinit var auth: FirebaseAuth
    private lateinit var firestore: FirebaseFirestore
    private lateinit var firstDb: AppDatabase
    private lateinit var secondDb: AppDatabase

    @Before
    fun setup() = runBlocking {
        val options = FirebaseOptions.Builder()
            .setApplicationId("1:123456789:android:1234567890abcdef")
            .setApiKey("A00000000000000000000000000000000000000")
            .setProjectId(projectId)
            .build()
        firebaseApp = FirebaseApp.initializeApp(context, options, appInstanceName)
        auth = FirebaseAuth.getInstance(firebaseApp).apply {
            useEmulator(emulatorHost, authPort)
        }
        firestore = FirebaseFirestore.getInstance(firebaseApp).apply {
            useEmulator(emulatorHost, firestorePort)
        }
        firstDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        secondDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()

        // Tạo tài khoản thường trên Auth Emulator (không có claim admin)
        val email = "learner-${UUID.randomUUID()}@wordnest.test"
        auth.createUserWithEmailAndPassword(email, "Password123!").await()
    }

    @After
    fun teardown() = runBlocking<Unit> {
        firstDb.close()
        secondDb.close()
        runCatching { auth.signOut() }
        try {
            runCatching { firestore.terminate().await() }
        } finally {
            firebaseApp.delete()
        }
    }

    @Test
    fun regularUser_readsOnlyVisibleOfficialDecks_andCannotWriteOfficialDecks() = runBlocking {
        val catalogSource = FirestoreOfficialDeckCatalogSource(firestore)
        val fetched = catalogSource.fetchVisible()

        // Mọi bộ trả về phải đều có visible=true và sắp theo order tăng dần rồi deckId
        assertTrue(fetched.decks.all { it.visible })
        val expectedOrder = fetched.decks.sortedWith(compareBy({ it.order }, { it.deckId }))
        assertEquals(expectedOrder.map { it.deckId }, fetched.decks.map { it.deckId })

        // User thường tuyệt đối không được phép ghi vào officialDecks (Rules thật chặn PERMISSION_DENIED)
        var denied = false
        try {
            firestore.collection("officialDecks")
                .document("unauthorized-write-${UUID.randomUUID()}")
                .set(mapOf("name" to "Hack", "visible" to true))
                .await()
        } catch (ex: FirebaseFirestoreException) {
            denied = ex.code == FirebaseFirestoreException.Code.PERMISSION_DENIED
        }
        assertTrue("Regular Android user must receive PERMISSION_DENIED when writing officialDecks", denied)
    }

    @Test
    fun clonedTravelDeck_survivesOfflineError_andReachesSecondDeviceUnder60sOnReconnect() = runBlocking {
        val uid = requireNotNull(auth.currentUser?.uid)
        val sessions = MutableStateFlow<ReadySession?>(ReadySession(uid, 1L))
        val connectivity = MutableStateFlow(false)

        val remote = FirestoreRemoteDataSource(firestore = firestore)
        val firstSync = FirestoreSyncManager(
            appContext = context,
            database = firstDb,
            remote = remote,
            pushDebounceMs = 300L,
            pullDebounceMs = 300L,
            activeSession = sessions,
            authenticatedUid = { auth.currentUser?.uid },
        )
        val secondSync = FirestoreSyncManager(
            appContext = context,
            database = secondDb,
            remote = remote,
            pushDebounceMs = 300L,
            pullDebounceMs = 300L,
            activeSession = sessions,
            authenticatedUid = { auth.currentUser?.uid },
        )
        val cloner = PresetDeckCloneRepository(
            database = firstDb,
            sessionValidator = CloneSessionValidator { expectedUid, expectedEpoch ->
                sessions.value?.uid == expectedUid && sessions.value?.generation == expectedEpoch
            },
        )
        val travelPreset = BundledOfficialDeckCatalog.catalogDecks().first { it.name == "Du lịch" }
        val request = cloner.buildRequest(
            snapshot = travelPreset,
            requestedName = "Du lịch",
            userId = uid,
            authEpoch = 1L,
            confirmedAt = Instant.now(),
            zoneId = ZoneOffset.UTC,
        )

        firestore.disableNetwork().await()
        val autoSyncJob = launch { firstSync.runAutoSync(sessions, connectivity) }
        try {
            withTimeout(5_000L) { firstSync.isOffline.first { it } }

            // Clone offline trên thiết bị 1 -> đủ 10 từ local
            val result = cloner.clone(request)
            assertTrue(result is CloneResult.Created)
            val createdDeckId = (result as CloneResult.Created).deckId
            assertEquals(10, firstDb.wordDao().getWordsByDeck(createdDeckId).size)
            assertFalse(firstSync.syncWithCloud(uid))
            assertEquals(10, firstDb.wordDao().getWordsByDeck(createdDeckId).size)

            // Bật lại mạng & reconnect -> đợi đồng bộ tối đa 60 giây (SC-005)
            firestore.enableNetwork().await()
            connectivity.value = true

            val remoteDeckDoc = firestore.collection("users").document(uid).collection("decks").document(createdDeckId)
            withTimeout(60_000L) {
                while (!remoteDeckDoc.get(Source.SERVER).await().exists()) {
                    delay(250L)
                }
                while (
                    firestore.collection("users").document(uid).collection("words")
                        .whereEqualTo("deckId", createdDeckId)
                        .get(Source.SERVER)
                        .await()
                        .size() < 10
                ) {
                    delay(250L)
                }
            }

            // Thiết bị 2 kéo về đủ Tổ + 10 từ (mọi từ đều ở trạng thái egg, 0 history)
            assertTrue(secondSync.syncWithCloud(uid))
            val syncedDeck = secondDb.deckDao().getById(createdDeckId)
            assertNotNull(syncedDeck)
            assertEquals("Du lịch", syncedDeck!!.nameDeck)
            assertEquals(uid, syncedDeck.userId)
            val syncedWords = secondDb.wordDao().getWordsByDeck(createdDeckId)
            assertEquals(10, syncedWords.size)
            assertTrue(syncedWords.all { it.status == WordStatus.EGG.storage && it.lastReviewedAt == null })
            assertEquals(0, secondDb.studyHistoryDao().getAllHistoryByUser(uid).size)
        } finally {
            autoSyncJob.cancelAndJoin()
        }
    }
}
