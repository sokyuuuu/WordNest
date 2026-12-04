package com.wordnest.ui.decks

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.CreationExtras
import com.wordnest.di.AppContainer

/**
 * Factory DI thủ công tạo [PresetDeckViewModel] gắn vòng đời `NavBackStackEntry` của `deck/new`,
 * nhận [androidx.lifecycle.SavedStateHandle] từ [CreationExtras].
 */
class PresetDeckViewModelFactory(
    private val container: AppContainer,
) : ViewModelProvider.Factory {

    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
        if (modelClass.isAssignableFrom(PresetDeckViewModel::class.java)) {
            return PresetDeckViewModel(
                catalogRepository = container.officialDeckCatalogRepository,
                cloner = container.presetDeckCloneRepository,
                activeSession = container.activeSession,
                savedStateHandle = extras.createSavedStateHandle(),
                clock = container.clock,
                zoneIdProvider = { container.zoneId },
            ) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
    }
}
