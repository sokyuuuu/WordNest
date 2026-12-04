package com.wordnest.viewmodel

import com.wordnest.data.auth.AppSessionRepository
import com.wordnest.data.auth.SessionAdmission
import com.wordnest.data.auth.StartupFixtures
import com.wordnest.data.auth.StartupTestAuth
import com.wordnest.data.auth.StartupTestDecisions
import com.wordnest.data.auth.StartupTestLocal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StartupSplashTest {
    @Test
    fun `splash lasts one second while valid account restores independently`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val auth = StartupTestAuth()
            val sessions = AppSessionRepository(auth, StartupTestLocal(), StartupTestDecisions(), backgroundScope)
            val startup = StartupViewModel(sessions)
            // Merely creating the screen model does not start the visible interval.
            advanceTimeBy(250)
            startup.onSplashShown()
            auth.observe(StartupFixtures.accountA)
            runCurrent()
            assertTrue(startup.showSplash.value)
            assertEquals(StartupFixtures.A, startup.activeSession.value?.uid)
            advanceTimeBy(999)
            runCurrent()
            assertTrue(startup.showSplash.value)
            advanceTimeBy(1)
            runCurrent()
            assertFalse(startup.showSplash.value)
            assertEquals(StartupFixtures.A, startup.activeSession.value?.uid)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `repeat display does not restart timer and logout does not replay splash`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val auth = StartupTestAuth()
            val sessions = AppSessionRepository(auth, StartupTestLocal(), StartupTestDecisions(), backgroundScope)
            val startup = StartupViewModel(sessions)
            auth.observe(StartupFixtures.accountA)
            startup.onSplashShown()
            runCurrent()
            advanceTimeBy(500)
            startup.onSplashShown()
            advanceTimeBy(500)
            runCurrent()
            assertFalse(startup.showSplash.value)
            startup.signOut()
            startup.onSplashShown()
            runCurrent()
            assertFalse(startup.showSplash.value)
            assertTrue(startup.admission.value is SessionAdmission.NeedsLogin)
            assertNull(startup.activeSession.value)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `finishing splash cannot admit an account while restore is pending`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val sessions = AppSessionRepository(StartupTestAuth(), StartupTestLocal(), StartupTestDecisions(), backgroundScope)
            val startup = StartupViewModel(sessions)
            startup.onSplashShown()
            runCurrent()
            advanceTimeBy(1_000)
            runCurrent()
            assertFalse(startup.showSplash.value)
            assertTrue(startup.admission.value is SessionAdmission.Restoring)
            assertNull(startup.activeSession.value)
        } finally {
            Dispatchers.resetMain()
        }
    }
}
