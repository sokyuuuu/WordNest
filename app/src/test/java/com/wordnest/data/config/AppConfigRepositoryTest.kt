package com.wordnest.data.config

import com.google.firebase.remoteconfig.FirebaseRemoteConfig
import com.google.firebase.remoteconfig.FirebaseRemoteConfigValue
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.Mockito

class AppConfigRepositoryTest {
    private val remote = Mockito.mock(FirebaseRemoteConfig::class.java)
    private val ai = Mockito.mock(FirebaseRemoteConfigValue::class.java)

    init {
        Mockito.`when`(remote.getValue("study_assistant_enabled")).thenReturn(ai)
    }

    @Test
    fun missingAndInvalidValuesUseDefaults() {
        Mockito.`when`(ai.source).thenReturn(FirebaseRemoteConfig.VALUE_SOURCE_STATIC)
        Mockito.`when`(remote.getLong("egg_goal_days")).thenReturn(366L)
        Mockito.`when`(remote.getString("home_encouragement")).thenReturn(" ")
        assertEquals(WordNestConfig(), readWordNestConfig(remote))
    }

    @Test
    fun activatedValuesChangeAllFourSettings() {
        Mockito.`when`(ai.source).thenReturn(FirebaseRemoteConfig.VALUE_SOURCE_REMOTE)
        Mockito.`when`(remote.getBoolean("study_assistant_enabled")).thenReturn(false)
        Mockito.`when`(remote.getLong("egg_goal_days")).thenReturn(12L)
        Mockito.`when`(remote.getString("home_encouragement")).thenReturn("  Học tiếp nhé!  ")
        Mockito.`when`(remote.getBoolean("cloud_reminders_enabled")).thenReturn(true)
        assertEquals(
            WordNestConfig(false, 12, "Học tiếp nhé!", true),
            readWordNestConfig(remote),
        )
    }
}
