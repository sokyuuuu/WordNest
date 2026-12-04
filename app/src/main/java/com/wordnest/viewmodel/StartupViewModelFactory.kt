package com.wordnest.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.wordnest.data.auth.AppSessionRepository

class StartupViewModelFactory(private val sessions: AppSessionRepository) : ViewModelProvider.Factory {
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        require(modelClass.isAssignableFrom(StartupViewModel::class.java))
        @Suppress("UNCHECKED_CAST")
        return StartupViewModel(sessions) as T
    }
}
