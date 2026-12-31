package de.finnbusse.betternotes.core.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import de.finnbusse.betternotes.core.model.AccentColor
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.core.model.ThemeMode
import de.finnbusse.betternotes.core.model.Tool
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Going through the first steps once more changes nothing that is stored. */
class SettingsRehearsalTest {
    @get:Rule val folder = TemporaryFolder()

    /** A start of the app with the settings in [file]. */
    private fun start(file: File, act: suspend SettingsRepository.() -> Unit) = runBlocking {
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val settings = SettingsRepository(PreferenceDataStoreFactory.create(scope = scope) { file }, scope)
        withTimeout(10_000) {
            settings.isRead.first { it }
            settings.act()
        }
        scope.coroutineContext.job.cancelAndJoin()
    }

    private suspend fun SettingsRepository.shows(what: (AppSettings) -> Boolean) = settings.first(what)

    @Test
    fun whatIsChosenInItShowsAndIsForgotten() = start(File(folder.root, "a.preferences_pb")) {
        update { it.copy(displayName = "Mia", accent = AccentColor.FOREST, themeMode = ThemeMode.DARK) }
        shows { it.displayName == "Mia" }
        rehearse()
        update { it.copy(displayName = "Somebody", themeMode = ThemeMode.LIGHT) }
        updateToolState { it.copy(active = Tool.PAN) }
        // At once: what is chosen is seen in the next picture.
        assertEquals("Somebody", settings.value.displayName)
        assertEquals(ThemeMode.LIGHT, settings.value.themeMode)
        assertEquals(AccentColor.FOREST, settings.value.accent)
        assertEquals(Tool.PAN, toolState.value.active)
        assertEquals("Mia", loaded().displayName)
        endRehearsal()
        assertEquals("Mia", settings.value.displayName)
        assertEquals(ThemeMode.DARK, settings.value.themeMode)
        assertEquals(stored().second, toolState.value)
        update { it.copy(accent = AccentColor.INK) }
        shows { it.accent == AccentColor.INK && it.displayName == "Mia" }
    }

    @Test
    fun anAppThatEndsInTheMiddleOfItHasItsSettingsAgain() {
        val file = File(folder.root, "b.preferences_pb")
        start(file) {
            update { it.copy(displayName = "Mia") }
            shows { it.displayName == "Mia" }
            rehearse()
            update { it.copy(displayName = "Somebody") }
        }
        start(file) { assertEquals("Mia", settings.value.displayName) }
    }
}
