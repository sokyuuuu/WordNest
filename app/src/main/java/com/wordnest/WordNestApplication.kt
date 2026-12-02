package com.wordnest

import android.app.Application
import android.util.Log
import com.google.firebase.FirebaseApp
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.playintegrity.PlayIntegrityAppCheckProviderFactory
import com.wordnest.data.analytics.AnalyticsLogger
import com.wordnest.di.AppContainer
import com.wordnest.reminder.observeStudyReminders
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Application gốc của WordNest: khởi tạo [AppContainer] dùng chung và nạp dữ liệu mẫu
 * lần đầu (idempotent) trên [Dispatchers.IO].
 */
class WordNestApplication : Application() {

    lateinit var container: AppContainer
        private set

    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        if (FirebaseApp.getApps(this).isNotEmpty()) {
            FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
                PlayIntegrityAppCheckProviderFactory.getInstance(),
            )
        }
        container = AppContainer(this)
        AnalyticsLogger.init(this)
        applicationScope.launch { container.appConfig.observeUpdates(this@WordNestApplication) }
        applicationScope.launch { observeStudyReminders(this@WordNestApplication, container) }
        // Tắt seeder dữ liệu mẫu để app bắt đầu trống hoàn toàn
        // applicationScope.launch {
        //     container.seeder.seedIfEmpty()
        // }
        applicationScope.launch {
            runCatching {
                container.syncManager.runAutoSync(container.authRepository.currentUserId)
            }.onFailure { Log.e("WordNestApplication", "Không khởi động được đồng bộ tự động", it) }
        }
    }
}
