package com.wordnest.ui.navigation

import androidx.lifecycle.HasDefaultViewModelProviderFactory
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.CreationExtras
import org.junit.Assert.*
import org.junit.Test

class SessionViewModelStoreOwnerTest {
    private class Draft : ViewModel() {
        var cleared = false
        override fun onCleared() { cleared = true }
    }
    private val parent = object : HasDefaultViewModelProviderFactory {
        override val defaultViewModelProviderFactory = ViewModelProvider.NewInstanceFactory()
        override val defaultViewModelCreationExtras = CreationExtras.Empty
    }

    @Test fun closingSessionClearsDraftsAndNewOwnerCannotRestoreThem() {
        val old = SessionViewModelStoreOwner(parent)
        val draft = Draft()
        old.viewModelStore.put("draft", draft)
        old.clear()
        assertTrue(draft.cleared)
        assertNull(old.viewModelStore.get("draft"))
        val next = SessionViewModelStoreOwner(parent)
        assertNull(next.viewModelStore.get("draft"))
        assertSame(parent.defaultViewModelProviderFactory, next.defaultViewModelProviderFactory)
    }
}
