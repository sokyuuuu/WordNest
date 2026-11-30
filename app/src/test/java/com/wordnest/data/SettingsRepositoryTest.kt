package com.wordnest.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.wordnest.BaseDbTest
import com.wordnest.data.local.AppDatabase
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
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.LocalTime

/** Kiểm thử cài đặt theo tài khoản trên Room và việc đổi tài khoản. */
@RunWith(RobolectricTestRunner::class)
class SettingsRepositoryTest : BaseDbTest() {

    private var now = "2026-05-01T00:00:00Z"
    private lateinit var currentUserId: MutableStateFlow<String>
    private lateinit var repository: SettingsRepository

    @Before
    fun setUpRepository() {
        now = "2026-05-01T00:00:00Z"
        currentUserId = MutableStateFlow(testUserId)
        repository = SettingsRepository(
            settingDao = db.settingDao(),
            currentUserId = currentUserId,
            nowProvider = { now },
        )
    }

    @Test
    fun defaults_whenNoRowExists() = runBlocking {
        assertEquals(AppSettings(), repository.settings.first())
    }

    @Test
    fun guestTheme_savesWhenExistingDatabaseHasNoGuest() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "guest-theme.db"
        val guestId = MutableStateFlow(Constants.DEFAULT_USER_ID)
        try {
            val previous = Room.databaseBuilder(context, AppDatabase::class.java, name).build()
            try {
                assertNull(previous.userDao().getById(guestId.value))
            } finally {
                previous.close()
            }

            val current = AppDatabase.open(context, name)
            try {
                val guestSettings = SettingsRepository(current.settingDao(), guestId)
                guestSettings.setDarkMode(true)
                assertEquals(AppSettings(darkMode = true), guestSettings.settings.first())
            } finally {
                current.close()
            }

            val reopened = AppDatabase.open(context, name)
            try {
                val guestSettings = SettingsRepository(reopened.settingDao(), guestId)
                assertTrue(guestSettings.settings.first().darkMode)
                guestSettings.setDarkMode(false)
                assertEquals(AppSettings(), guestSettings.settings.first())
            } finally {
                reopened.close()
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test
    fun setters_persistToRoomAndBumpUpdatedAt() = runBlocking {
        repository.setDarkMode(true)
        now = "2026-05-02T00:00:00Z"
        repository.setReminderEnabled(true)
        repository.setReminderTime(LocalTime.of(7, 30))

        val row = db.settingDao().getByUserId(testUserId)!!
        assertTrue(row.darkMode)
        assertTrue(row.reminderEnable)
        assertEquals("07:30", row.reminderTime)
        assertEquals("2026-05-02T00:00:00Z", row.updatedAt)

        assertEquals(
            AppSettings(
                reminderEnabled = true,
                reminderTime = LocalTime.of(7, 30),
                darkMode = true,
            ),
            repository.settings.first(),
        )
    }

    @Test
    fun settings_followCurrentUser() = runBlocking {
        insertGuestWithSettings(darkMode = true, reminderTime = "08:15")
        // Đang là tài khoản test: chưa có cài đặt riêng -> mặc định.
        assertEquals(AppSettings(), repository.settings.first())

        currentUserId.value = Constants.DEFAULT_USER_ID

        val guest = repository.settings.first()
        assertTrue(guest.darkMode)
        assertEquals(LocalTime.of(8, 15), guest.reminderTime)
    }

    @Test
    fun guestAndAccountSettings_areIsolated() = runBlocking {
        insertGuestWithSettings(darkMode = true)
        repository.setDarkMode(false)

        assertTrue(db.settingDao().getByUserId(Constants.DEFAULT_USER_ID)!!.darkMode)
        assertFalse(db.settingDao().getByUserId(testUserId)!!.darkMode)
    }

    @Test
    fun invalidReminderTime_fallsBackToDefault() = runBlocking {
        db.settingDao().upsert(Setting(userId = testUserId, reminderTime = "không-phải-giờ"))

        assertEquals(LocalTime.of(20, 0), repository.settings.first().reminderTime)
    }

    @Test
    fun setReminderTime_withoutExistingRow_createsRow() = runBlocking {
        assertNull(db.settingDao().getByUserId(testUserId))

        repository.setReminderTime(LocalTime.of(6, 5))

        assertEquals("06:05", db.settingDao().getByUserId(testUserId)!!.reminderTime)
    }

    private suspend fun insertGuestWithSettings(
        darkMode: Boolean,
        reminderTime: String = "20:00",
    ) {
        db.userDao().insert(
            User(
                userId = Constants.DEFAULT_USER_ID,
                email = "guest@wordnest.local",
                createAt = "2026-01-01T00:00:00Z",
            )
        )
        db.settingDao().upsert(
            Setting(
                userId = Constants.DEFAULT_USER_ID,
                darkMode = darkMode,
                reminderTime = reminderTime,
            )
        )
    }
}
