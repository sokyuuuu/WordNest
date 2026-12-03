package com.wordnest

import android.os.Build
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MainActivityNotificationPermissionTest {

    @Test
    fun android13Plus_initialCreate_whenDenied_requestsNotificationPermission() {
        assertTrue(
            MainActivity.shouldRequestStartupNotificationPermission(
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                isGranted = false,
                isInitialCreate = true,
            ),
        )
        assertTrue(
            MainActivity.shouldRequestStartupNotificationPermission(
                sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
                isGranted = false,
                isInitialCreate = true,
            ),
        )
    }

    @Test
    fun alreadyGranted_orBelowAndroid13_orRecreatedActivity_doesNotRequestPermission() {
        assertFalse(
            MainActivity.shouldRequestStartupNotificationPermission(
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                isGranted = true,
                isInitialCreate = true,
            ),
        )
        assertFalse(
            MainActivity.shouldRequestStartupNotificationPermission(
                sdkInt = Build.VERSION_CODES.S_V2,
                isGranted = false,
                isInitialCreate = true,
            ),
        )
        assertFalse(
            MainActivity.shouldRequestStartupNotificationPermission(
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                isGranted = false,
                isInitialCreate = false,
            ),
        )
    }
}
