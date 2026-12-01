package com.wordnest.data

import com.wordnest.data.local.dao.SettingDao
import com.wordnest.data.local.entity.Setting
import com.wordnest.util.DateTimeUtil
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalTime

/** Cài đặt hiển thị cho giao diện, tách khỏi chi tiết lưu trữ trong bảng `setting`. */
data class AppSettings(
    val reminderEnabled: Boolean = false,
    val reminderTime: LocalTime = LocalTime.of(20, 0),
    val darkMode: Boolean = false,
)

/**
 * Cài đặt theo tài khoản đang đăng nhập, lưu trong Room (`setting`) và được đồng bộ lên Cloud.
 * Đổi tài khoản thì [settings] tự chuyển sang cài đặt của tài khoản đó.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SettingsRepository(
    private val settingDao: SettingDao,
    private val currentUserId: StateFlow<String>,
    private val nowProvider: () -> String = DateTimeUtil::nowIso,
) {
    /** Ghi tuần tự để hai thao tác liên tiếp không ghi đè lẫn nhau. */
    private val writeMutex = Mutex()

    val settings: Flow<AppSettings> = currentUserId.flatMapLatest(::settingsForUser)

    internal fun settingsForUser(userId: String): Flow<AppSettings> =
        settingDao.observeByUserId(userId).map { it?.toAppSettings() ?: AppSettings() }

    suspend fun setReminderEnabled(enabled: Boolean) = update { it.copy(reminderEnable = enabled) }

    suspend fun setReminderTime(time: LocalTime) =
        update { it.copy(reminderTime = "%02d:%02d".format(time.hour, time.minute)) }

    suspend fun setDarkMode(enabled: Boolean) = update { it.copy(darkMode = enabled) }

    private suspend fun update(transform: (Setting) -> Setting) = writeMutex.withLock {
        val userId = currentUserId.value
        val existing = settingDao.getByUserId(userId)
        val base = existing ?: Setting(userId = userId)
        settingDao.upsert(
            transform(base).copy(
                userId = userId,
                updatedAt = nowProvider(),
            )
        )
    }

    private fun Setting.toAppSettings() = AppSettings(
        reminderEnabled = reminderEnable,
        reminderTime = parseTime(reminderTime),
        darkMode = darkMode,
    )

    private fun parseTime(value: String?): LocalTime =
        runCatching { LocalTime.parse(value ?: DEFAULT_REMINDER_TIME) }
            .getOrDefault(LocalTime.parse(DEFAULT_REMINDER_TIME))

    private companion object {
        const val DEFAULT_REMINDER_TIME = "20:00"
    }
}
