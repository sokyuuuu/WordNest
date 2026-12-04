package com.wordnest.data.study

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Nguồn thời gian & ngày địa phương động cho SRS (FR-015, data-model.md):
 * - Cung cấp [now], [zoneId], [today] và [currentDay] (`StateFlow<LocalDate>`).
 * - [refresh] cập nhật ngay khi resume màn hình, đổi ngày qua nửa đêm, đổi múi giờ hoặc trước mọi thao tác học.
 */
interface StudyClock {
    fun now(): Instant
    fun zoneId(): ZoneId
    fun today(): LocalDate
    val currentDay: StateFlow<LocalDate>

    /** Đọc lại ngày hiện tại theo clock/zone mới nhất và phát ra [currentDay] nếu đổi ngày. */
    fun refresh(): LocalDate
}

class SystemStudyClock(
    private val instantProvider: () -> Instant = Instant::now,
    private val zoneProvider: () -> ZoneId = ZoneId::systemDefault,
) : StudyClock {

    constructor(
        clock: Clock,
        zoneProvider: () -> ZoneId = clock::getZone,
    ) : this(
        instantProvider = clock::instant,
        zoneProvider = zoneProvider,
    )

    private val _currentDay = MutableStateFlow(computeToday())
    override val currentDay: StateFlow<LocalDate> = _currentDay.asStateFlow()

    override fun now(): Instant = instantProvider()

    override fun zoneId(): ZoneId = zoneProvider()

    override fun today(): LocalDate = refresh()

    override fun refresh(): LocalDate {
        val latest = computeToday()
        if (_currentDay.value != latest) {
            _currentDay.value = latest
        }
        return latest
    }

    private fun computeToday(): LocalDate =
        instantProvider().atZone(zoneProvider()).toLocalDate()

    /**
     * Đăng ký lắng nghe sự kiện đổi ngày / đổi giờ / đổi múi giờ của hệ thống Android.
     * Trả về lambda để hủy đăng ký khi cần.
     */
    fun registerSystemTimeReceiver(context: Context): () -> Unit {
        val appContext = context.applicationContext
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                refresh()
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_DATE_CHANGED)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        ContextCompat.registerReceiver(
            appContext,
            receiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        return {
            runCatching { appContext.unregisterReceiver(receiver) }
        }
    }
}
