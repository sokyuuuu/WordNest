package com.wordnest

import android.app.Application
import android.util.Log
import com.google.firebase.FirebaseApp
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.playintegrity.PlayIntegrityAppCheckProviderFactory
import com.wordnest.data.analytics.AnalyticsLogger
import com.wordnest.data.study.SystemStudyClock
import com.wordnest.di.AppContainer
import com.wordnest.reminder.observeStudyReminders
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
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
        (container.studyClock as? SystemStudyClock)?.registerSystemTimeReceiver(this)
        AnalyticsLogger.init(this)
        applicationScope.launch { container.appConfig.observeUpdates(this@WordNestApplication) }
        applicationScope.launch { observeStudyReminders(this@WordNestApplication, container) }
        // Đối soát ngày học per-user từ Room study_history khi phiên sẵn sàng (T023 / FR-007), không ghi progress.
        applicationScope.launch {
            if (FirebaseApp.getApps(this@WordNestApplication).isEmpty()) return@launch
            try {
                container.activeSession.collectLatest { session ->
                    val lease = session ?: return@collectLatest
                    if (lease.uid.isNotBlank() && container.appSessionRepository.isCurrent(lease)) {
                        try {
                            container.studyDayRepository.reconcileStudyDays(lease.uid)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            Log.w("WordNestApplication", "Không đối soát được ngày học cho ${lease.uid}", error)
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w("WordNestApplication", "Không khởi động được đối soát ngày học", error)
            }
        }
        // Tắt seeder dữ liệu mẫu để app bắt đầu trống hoàn toàn
        // applicationScope.launch {
        //     container.seeder.seedIfEmpty()
        // }
        applicationScope.launch {
            runCatching {
                container.syncManager.runAutoSync(container.activeSession)
            }.onFailure { Log.e("WordNestApplication", "Không khởi động được đồng bộ tự động", it) }
        }
    }
}
