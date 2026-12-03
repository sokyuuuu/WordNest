package com.wordnest.data.auth

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.wordnest.data.repository.DeckImportRename
import com.wordnest.data.repository.ImportIntent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Base64

@RunWith(RobolectricTestRunner::class)
class GuestImportDecisionStoreTest {
    @get:Rule val temporaryFolder = TemporaryFolder()
    private val scopes = mutableListOf<CoroutineScope>()

    private fun store(name: String = "decisions.preferences_pb"): Pair<DataStoreGuestImportDecisionStore, androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences>> {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }
        val dataStore = PreferenceDataStoreFactory.create(scope = scope) { temporaryFolder.root.resolve(name) }
        return DataStoreGuestImportDecisionStore(dataStore) to dataStore
    }

    @After fun closeScopes() { scopes.forEach { it.cancel() } }

    @Test fun keepSeparateIsScopedByRecipientAndSourceAndDoesNotImplyAuthentication() = runBlocking {
        val (store, _) = store()
        store.rememberObservedAnonymousUid("anonymous")
        store.keepSeparate("a", setOf("user_default", "anonymous"))
        assertEquals(setOf("anonymous"), store.observedAnonymousUids())
        assertEquals(setOf("user_default", "anonymous"), store.keptSeparateSources("a"))
        assertTrue(store.keptSeparateSources("b").isEmpty())
        assertNull(store.pendingIntent("a"))
    }

    @Test fun intentRoundTripPreservesBothFingerprintsAndSettingsOnlySources() = runBlocking {
        val (store, _) = store()
        val intent = ImportIntent(
            "a", setOf("user_default", "anonymous"), "2026-12-03T00:00:00Z",
            "pre-source", "pre-target", "post-source", "post-target", "plan",
            listOf(DeckImportRename("deck", "IELTS", "IELTS (từ thiết bị)")),
        )
        store.saveIntent(intent)
        assertEquals(intent, store.pendingIntent("a"))
        assertNull(store.pendingIntent("b"))
        store.clearIntent("a")
        assertNull(store.pendingIntent("a"))
    }

    @Test fun corruptedMarkerFailsClosedInsteadOfSkippingRecovery() = runBlocking {
        val (store, dataStore) = store()
        val keySuffix = Base64.getUrlEncoder().withoutPadding().encodeToString("a".toByteArray())
        dataStore.edit { it[stringPreferencesKey("startup_import_$keySuffix")] = "invalid-json" }
        assertTrue(runCatching { store.pendingIntent("a") }.isFailure)
    }

    @Test fun decisionsPersistAcrossStoreInstancesAndRejectInvalidSources() = runBlocking {
        val (firstStore, dataStore) = store("persist.preferences_pb")
        firstStore.rememberObservedAnonymousUid("anon-persist")
        firstStore.keepSeparate("account-a", setOf("user_default", "anon-persist"))

        val secondStore = DataStoreGuestImportDecisionStore(dataStore)
        assertEquals(setOf("anon-persist"), secondStore.observedAnonymousUids())
        assertEquals(setOf("user_default", "anon-persist"), secondStore.keptSeparateSources("account-a"))
        assertTrue(secondStore.keptSeparateSources("account-b").isEmpty())

        assertTrue(runCatching { secondStore.rememberObservedAnonymousUid("") }.isFailure)
        assertTrue(runCatching { secondStore.rememberObservedAnonymousUid("user_default") }.isFailure)
        assertTrue(runCatching { secondStore.keepSeparate("account-a", setOf("account-a")) }.isFailure)
    }
}
