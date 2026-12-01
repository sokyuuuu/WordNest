package com.wordnest.data.config

import android.content.Context
import android.util.Log
import com.google.firebase.FirebaseApp
import com.google.firebase.remoteconfig.ConfigUpdate
import com.google.firebase.remoteconfig.ConfigUpdateListener
import com.google.firebase.remoteconfig.FirebaseRemoteConfig
import com.google.firebase.remoteconfig.FirebaseRemoteConfigException
import com.google.firebase.remoteconfig.FirebaseRemoteConfigSettings
import com.wordnest.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await

data class WordNestConfig(
    val aiEnabled: Boolean = true,
    val eggGoalDays: Int = 7,
    val encouragement: String = "Hôm nay học gì nào?",
    val cloudRemindersEnabled: Boolean = false,
)

class AppConfigRepository {
    private val defaults = WordNestConfig()
    private val _values = MutableStateFlow(defaults)
    val values = _values.asStateFlow()

    suspend fun observeUpdates(context: Context) {
        if (FirebaseApp.getApps(context).isEmpty()) return
        val remote = FirebaseRemoteConfig.getInstance()
        safely {
            remote.setDefaultsAsync(
                mapOf(
                    AI_ENABLED to defaults.aiEnabled,
                    EGG_GOAL to defaults.eggGoalDays.toLong(),
                    ENCOURAGEMENT to defaults.encouragement,
                    CLOUD_REMINDERS to defaults.cloudRemindersEnabled,
                ),
            ).await()
            remote.setConfigSettingsAsync(
                FirebaseRemoteConfigSettings.Builder()
                    .setMinimumFetchIntervalInSeconds(if (BuildConfig.DEBUG) 60 else 3_600)
                    .build(),
            ).await()
        }
        readActiveValues(remote)
        safely { remote.fetchAndActivate().await() }
        readActiveValues(remote)

        callbackFlow {
            val registration = remote.addOnConfigUpdateListener(object : ConfigUpdateListener {
                override fun onUpdate(configUpdate: ConfigUpdate) {
                    trySend(Unit)
                }

                override fun onError(error: FirebaseRemoteConfigException) {
                    Log.w(TAG, "Không nhận được cập nhật cấu hình", error)
                }
            })
            awaitClose { registration.remove() }
        }.collect {
            safely {
                remote.activate().await()
                readActiveValues(remote)
            }
        }
    }

    private fun readActiveValues(remote: FirebaseRemoteConfig) {
        _values.value = readWordNestConfig(remote)
    }

    private suspend fun safely(action: suspend () -> Unit) {
        try {
            action()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.w(TAG, "Dùng cấu hình hiện có", error)
        }
    }

    companion object {
        const val CLOUD_REMINDERS = "cloud_reminders_enabled"
        internal const val AI_ENABLED = "study_assistant_enabled"
        internal const val EGG_GOAL = "egg_goal_days"
        internal const val ENCOURAGEMENT = "home_encouragement"
        private const val TAG = "WordNestRemoteConfig"
    }
}

internal fun readWordNestConfig(remote: FirebaseRemoteConfig): WordNestConfig {
    val defaults = WordNestConfig()
    return WordNestConfig(
        aiEnabled = remote.getValue(AppConfigRepository.AI_ENABLED).let {
            if (it.source == FirebaseRemoteConfig.VALUE_SOURCE_STATIC) defaults.aiEnabled
            else remote.getBoolean(AppConfigRepository.AI_ENABLED)
        },
        eggGoalDays = remote.getLong(AppConfigRepository.EGG_GOAL).takeIf { it in 1..365 }?.toInt()
            ?: defaults.eggGoalDays,
        encouragement = remote.getString(AppConfigRepository.ENCOURAGEMENT).trim()
            .takeIf { it.length in 1..140 } ?: defaults.encouragement,
        cloudRemindersEnabled = remote.getBoolean(AppConfigRepository.CLOUD_REMINDERS),
    )
}
