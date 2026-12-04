package com.wordnest

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wordnest.data.AppSettings
import com.wordnest.di.appContainer
import com.wordnest.ui.LocalWordNestConfig
import com.wordnest.ui.auth.AppEntryHost
import com.wordnest.ui.theme.WordNestTheme

class MainActivity : ComponentActivity() {

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { _ ->
        // Trạng thái quyền được kiểm tra lại tự động ở SettingsScreen khi ON_RESUME.
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (shouldRequestStartupNotificationPermission(
                sdkInt = Build.VERSION.SDK_INT,
                isGranted = isNotificationPermissionGranted(),
                isInitialCreate = savedInstanceState == null,
            )
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        setContent {
            val repository = remember { application.appContainer().settingsRepository }
            val settings by repository.settings.collectAsStateWithLifecycle(initialValue = AppSettings())

            val config by application.appContainer().appConfig.values.collectAsStateWithLifecycle()
            CompositionLocalProvider(LocalWordNestConfig provides config) {
                WordNestTheme(darkTheme = settings.darkMode) {
                    AppEntryHost(onExit = ::finish)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        application.appContainer().studyClock.refresh()
    }

    private fun isNotificationPermissionGranted(): Boolean =
        ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED

    companion object {
        /** Xin quyền thông báo ngay khi mới mở app trên Android 13+ (API 33+) nếu chưa được cấp. */
        internal fun shouldRequestStartupNotificationPermission(
            sdkInt: Int,
            isGranted: Boolean,
            isInitialCreate: Boolean,
        ): Boolean = isInitialCreate &&
            sdkInt >= Build.VERSION_CODES.TIRAMISU &&
            !isGranted
    }
}
