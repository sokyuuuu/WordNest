package com.wordnest.data.auth

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.wordnest.data.repository.ImportIntent
import com.wordnest.data.wordNestDataStore
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64

/** Decisions are recovery metadata; they never authenticate a user. */
interface GuestImportDecisionStore {
    suspend fun observedAnonymousUids(): Set<String>
    suspend fun rememberObservedAnonymousUid(uid: String)
    suspend fun keptSeparateSources(targetUid: String): Set<String>
    suspend fun keepSeparate(targetUid: String, sourceUids: Set<String>)
    suspend fun pendingIntent(targetUid: String): ImportIntent?
    suspend fun saveIntent(intent: ImportIntent)
    suspend fun clearIntent(targetUid: String)
}

class DataStoreGuestImportDecisionStore(
    private val dataStore: DataStore<Preferences>,
) : GuestImportDecisionStore {
    constructor(context: Context) : this(context.applicationContext.wordNestDataStore)

    override suspend fun observedAnonymousUids(): Set<String> =
        dataStore.data.first()[ANONYMOUS_UIDS].orEmpty()

    override suspend fun rememberObservedAnonymousUid(uid: String) {
        require(uid.isNotBlank() && uid != AuthRepository.DEFAULT_USER_ID)
        dataStore.edit { it[ANONYMOUS_UIDS] = it[ANONYMOUS_UIDS].orEmpty() + uid }
    }

    override suspend fun keptSeparateSources(targetUid: String): Set<String> =
        dataStore.data.first()[separateKey(targetUid)].orEmpty()

    override suspend fun keepSeparate(targetUid: String, sourceUids: Set<String>) {
        require(targetUid.isNotBlank() && targetUid !in sourceUids)
        dataStore.edit {
            it[separateKey(targetUid)] = it[separateKey(targetUid)].orEmpty() + sourceUids
        }
    }

    override suspend fun pendingIntent(targetUid: String): ImportIntent? {
        val json = dataStore.data.first()[intentKey(targetUid)] ?: return null
        // A corrupt marker must close the gate, not silently become "no pending import".
        return ImportIntent.fromJson(JSONObject(json)).also { require(it.targetUid == targetUid) }
    }

    override suspend fun saveIntent(intent: ImportIntent) {
        dataStore.edit { it[intentKey(intent.targetUid)] = intent.toJson().toString() }
    }

    override suspend fun clearIntent(targetUid: String) {
        dataStore.edit { it.remove(intentKey(targetUid)) }
    }

    private fun suffix(uid: String): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(uid.toByteArray(Charsets.UTF_8))

    private fun separateKey(uid: String) = stringSetPreferencesKey("startup_separate_${suffix(uid)}")
    private fun intentKey(uid: String) = stringPreferencesKey("startup_import_${suffix(uid)}")

    companion object {
        private val ANONYMOUS_UIDS = stringSetPreferencesKey("startup_observed_anonymous_uids")
    }
}

internal fun JSONArray.strings(): List<String> = (0 until length()).map(::getString)
