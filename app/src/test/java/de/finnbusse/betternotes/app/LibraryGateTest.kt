package de.finnbusse.betternotes.app

import android.app.Application
import android.content.Context
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.data.db.AppDatabase
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.core.ui.theme.BetterNotesTheme
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * After an interrupted restore nothing of the library is shown until files and database fit together
 * again, and never before the settings are known.
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, qualifiers = "en-w1280dp-h800dp-land-mdpi")
class LibraryGateTest {
    @get:Rule
    val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val filesDir: File get() = context.filesDir
    private val app by lazy { AppContainer(context, AppDatabase.inMemory(context)) }

    @After
    fun tearDown() = app.db.close()

    private fun show() = compose.setContent { BetterNotesTheme(AppSettings()) { LibraryGate(app) { Text("The library") } } }

    @Test
    fun anOrdinaryStartShowsTheLibraryAtOnce() {
        show()
        compose.waitUntil(20_000) { app.settings.isRead.value }
        compose.onNodeWithText("The library").assertIsDisplayed()
        assertEquals(LibraryState.READY, app.libraryState.value)
    }

    /** The app is started again: whatever is shown first already lies as it was left, like the page panel. */
    @Test
    fun theSettingsAreThoseOfTheLastTimeFromTheFirstFrameOn() {
        val before = AppContainer(context, app.db)
        runBlocking { before.settings.update { AppSettings(pagePanelOpen = true) } }
        val seen = ArrayList<Boolean>()
        compose.setContent {
            BetterNotesTheme(AppSettings()) {
                LibraryGate(app) {
                    val settings by app.settings.settings.collectAsState()
                    seen += settings.pagePanelOpen
                }
            }
        }
        compose.waitUntil(20_000) { seen.isNotEmpty() }
        compose.waitForIdle()
        assertEquals(setOf(true), seen.toSet())
    }

    @Test
    fun afterAnInterruptedRestoreItWaitsAndCanBeTriedAgain() {
        File(filesDir, "docs/restored").mkdirs()
        File(filesDir, "docs.bak/mine").mkdirs()
        File(filesDir, "docs.bak/mine/page.bnp").writeText("mine")
        File(filesDir, "restore.journal").writeText("{\"token\":\"never-committed\"}")
        show()
        compose.onNodeWithText("The library").assertDoesNotExist()

        compose.runOnIdle { app.libraryState.value = LibraryState.BLOCKED }
        compose.onNodeWithText("The library").assertDoesNotExist()
        compose.onNodeWithText("Your notes are safe").assertIsDisplayed()
        compose.onNodeWithText("Try again").performClick()
        compose.waitUntil(20_000) { app.libraryState.value == LibraryState.READY }
        compose.onNodeWithText("The library").assertIsDisplayed()
        assertTrue(File(filesDir, "docs/mine/page.bnp").exists())
        assertFalse(File(filesDir, "docs/restored").exists())
    }
}
