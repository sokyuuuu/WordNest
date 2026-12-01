package com.wordnest.data.analytics

import android.content.Context
import android.os.Bundle
import android.util.Log
import com.google.firebase.FirebaseApp
import com.google.firebase.analytics.FirebaseAnalytics
import com.wordnest.data.repository.HistoryMode

internal object AnalyticsLogger {
    @Volatile
    private var analytics: FirebaseAnalytics? = null

    fun init(context: Context) {
        if (FirebaseApp.getApps(context).isEmpty()) return
        analytics = runCatching { FirebaseAnalytics.getInstance(context.applicationContext) }
            .onFailure { Log.w("WordNestAnalytics", "Không khởi tạo được Analytics", it) }
            .getOrNull()
    }

    fun signIn(provider: String) = log("dang_nhap") { putString("phuong_thuc", provider) }

    fun deckCreated() = log("tao_to")

    fun aiExampleGenerated() = log("sinh_cau_vi_du_ai")

    fun studyCompleted(mode: HistoryMode, wordCount: Int, correctCount: Int) =
        log("hoc_xong_buoi") {
            putString("che_do", mode.storage)
            putInt("so_tu", wordCount)
            putInt("so_dung", correctCount)
            putInt("so_sai", wordCount - correctCount)
        }

    private fun log(name: String, parameters: (Bundle.() -> Unit)? = null) {
        val instance = analytics ?: return
        runCatching { instance.logEvent(name, parameters?.let { Bundle().apply(it) }) }
            .onFailure { Log.w("WordNestAnalytics", "Không ghi được sự kiện $name", it) }
    }
}
