package de.finnbusse.betternotes.app

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.BetterNotesApp
import de.finnbusse.betternotes.appContainer
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProcessStartTest {
    /** The system starts the process for a backup, too: then there is nobody to tell what the library check finds. */
    @Test
    fun theLibraryIsCheckedOnceTheAppIsOnTheScreen() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<BetterNotesApp>()
        val container = app.appContainer
        withTimeout(30_000) { app.startUp.join() }
        delay(LibrarySafety.SETTLE_MS + 2_000)
        assertTrue("it waits", app.quietly.isActive)
        assertNull(container.libraryCheck.report.value)

        container.presence.shown()
        withTimeout(20_000) { app.quietly.join() }
        assertNotNull(container.libraryCheck.report.value)
    }
}
