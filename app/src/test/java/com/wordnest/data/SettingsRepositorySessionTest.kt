package com.wordnest.data

import com.wordnest.BaseDbTest
import com.wordnest.data.auth.ReadySession
import com.wordnest.data.local.dao.SettingDao
import com.wordnest.data.local.entity.Setting
import com.wordnest.data.local.entity.User
import com.wordnest.util.Constants
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SettingsRepositorySessionTest : BaseDbTest() {
    @Test
    fun closingGateDuringReadDiscardsPendingWrite() = runBlocking {
        val uid = MutableStateFlow(testUserId)
        val sessions = MutableStateFlow<ReadySession?>(ReadySession(testUserId, 1L))
        val dao = object : SettingDao by db.settingDao() {
            override suspend fun getByUserId(userId: String): Setting? {
                val row = db.settingDao().getByUserId(userId)
                sessions.value = null
                uid.value = Constants.DEFAULT_USER_ID
                return row
            }
        }
        val repository = SettingsRepository(dao, uid, activeSession = sessions)

        repository.setDarkMode(true)

        assertNull(db.settingDao().getByUserId(testUserId))
        assertNull(db.settingDao().getByUserId(Constants.DEFAULT_USER_ID))
        assertEquals(AppSettings(), repository.settings.first())
    }

    @Test
    fun aNewGenerationOfSameAccountCannotCommitOldAction() = runBlocking {
        val uid = MutableStateFlow(testUserId)
        val sessions = MutableStateFlow<ReadySession?>(ReadySession(testUserId, 1L))
        val repository = SettingsRepository(
            db.settingDao(), uid,
            nowProvider = {
                sessions.value = ReadySession(testUserId, 2L)
                "2026-12-03T00:00:00Z"
            },
            activeSession = sessions,
        )

        repository.setReminderEnabled(true)

        assertNull(db.settingDao().getByUserId(testUserId))
    }

    @Test
    fun noSettingsWriteIsAllowedWhileAdmissionIsClosed() = runBlocking {
        val sessions = MutableStateFlow<ReadySession?>(null)
        val repository = SettingsRepository(
            db.settingDao(), MutableStateFlow(Constants.DEFAULT_USER_ID), activeSession = sessions,
        )
        repository.setDarkMode(true)
        assertNull(db.settingDao().getByUserId(Constants.DEFAULT_USER_ID))
    }

    @Test
    fun closingGateAfterInsertBeforeCommitRollsBackTransaction() = runBlocking {
        val sessions = MutableStateFlow<ReadySession?>(ReadySession(testUserId, 1L))
        val dao = object : SettingDao by db.settingDao() {
            override suspend fun upsert(setting: Setting): Long {
                val result = db.settingDao().upsert(setting)
                sessions.value = null
                return result
            }
        }
        val repository = SettingsRepository(
            dao, MutableStateFlow(testUserId), activeSession = sessions, database = db,
        )
        repository.setDarkMode(true)
        assertNull(db.settingDao().getByUserId(testUserId))
    }

    @Test
    fun accountSwitchAtoBPreventsLateWriteFromEnteringBWhileKeepingCommittedWriteInA() = runBlocking {
        val userB = "user-b-settings"
        db.userDao().insertIfAbsent(User(userId = userB, email = "b@test.local", createAt = "2026-12-03T00:00:00Z"))
        val uid = MutableStateFlow(testUserId)
        val sessions = MutableStateFlow<ReadySession?>(ReadySession(testUserId, 1L))
        val repository = SettingsRepository(db.settingDao(), uid, activeSession = sessions, database = db)

        // Ghi đã commit thuộc A vẫn ở lại với A sau khi chuyển sang B.
        repository.setDarkMode(true)
        assertTrue(db.settingDao().getByUserId(testUserId)!!.darkMode)

        // Một thao tác chậm của A xảy ra đúng lúc đổi sang B không được ghi vào B.
        val lateDao = object : SettingDao by db.settingDao() {
            override suspend fun getByUserId(userId: String): Setting? {
                val row = db.settingDao().getByUserId(userId)
                uid.value = userB
                sessions.value = ReadySession(userB, 2L)
                return row
            }
        }
        val switchingRepo = SettingsRepository(lateDao, uid, activeSession = sessions, database = db)
        switchingRepo.setReminderEnabled(true)

        assertTrue(db.settingDao().getByUserId(testUserId)!!.darkMode)
        assertFalse(db.settingDao().getByUserId(testUserId)!!.reminderEnable)
        assertNull(db.settingDao().getByUserId(userB))
        assertEquals(AppSettings(), repository.settings.first())
    }
}
