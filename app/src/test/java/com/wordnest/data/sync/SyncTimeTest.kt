package com.wordnest.data.sync

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncTimeTest {

    @Test
    fun remoteNewer_whenLaterInstant() {
        assertTrue(isRemoteNewer("2026-04-20T08:00:00Z", "2026-04-19T08:00:00Z"))
    }

    @Test
    fun remoteNotNewer_whenEarlierOrEqual() {
        assertFalse(isRemoteNewer("2026-04-19T08:00:00Z", "2026-04-20T08:00:00Z"))
        assertFalse(isRemoteNewer("2026-04-20T08:00:00Z", "2026-04-20T08:00:00Z"))
    }

    @Test
    fun compareByInstant_notByString() {
        // Cùng thời điểm nhưng khác định dạng (có phần nano / offset khác): không được coi là mới hơn.
        assertFalse(isRemoteNewer("2026-04-20T08:00:00.000Z", "2026-04-20T08:00:00Z"))
        // Lệch múi giờ: 15:00+07:00 = 08:00Z, không mới hơn 08:00Z.
        assertFalse(isRemoteNewer("2026-04-20T15:00:00+07:00", "2026-04-20T08:00:00Z"))
        // 09:00Z thực sự mới hơn 08:00Z dù chuỗi "09..." so với "15..." thì khác thứ tự.
        assertTrue(isRemoteNewer("2026-04-20T09:00:00Z", "2026-04-20T15:00:00+07:00"))
    }

    @Test
    fun fallsBackToStringCompare_whenUnparseable() {
        assertTrue(isRemoteNewer("b", "a"))
        assertFalse(isRemoteNewer("a", "b"))
    }
}
