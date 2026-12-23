package de.finnbusse.betternotes.feature.library

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureScreenRoboImage
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.model.AccentColor
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.LibraryLayout
import de.finnbusse.betternotes.feature.library.components.LocalLibraryClock
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

private const val TABLET_DE = "de-w1280dp-h800dp-land-mdpi"
private const val TABLET_EN = "en-w1280dp-h800dp-land-mdpi"
private const val PORTRAIT_DE = "de-w800dp-h1280dp-port-mdpi"
private const val SPLIT_DE = "de-w640dp-h800dp-port-mdpi"
private const val PHONE_DE = "de-w412dp-h915dp-port-xhdpi"

/**
 * Renders the library shell with a seeded library to `build/outputs/roborazzi/library_*.png`
 * (tablet, portrait, split screen and phone; light and dark; German and English).
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = TABLET_DE)
class LibraryScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private lateinit var ids: LibraryTestData.Ids

    private fun seeded(): AppContainer = testContainer().also { ids = LibraryTestData.seed(it) }

    private fun show(
        container: AppContainer,
        nav: LibraryNavigator = LibraryNavigator(),
        dark: Boolean = false,
        accent: AccentColor = AccentColor.INK,
    ) {
        compose.setContent { Shell(container, nav, dark, accent) }
        settle()
    }

    @Composable
    private fun Shell(container: AppContainer, nav: LibraryNavigator, dark: Boolean, accent: AccentColor) {
        TestApp(container, dark, accent) {
            CompositionLocalProvider(LocalLibraryClock provides LibraryTestData.clock) {
                LibraryShell(nav = nav, onOpenDocument = { _, _ -> })
            }
        }
    }

    /**
     * Lets Room, the settings store and thumbnail rendering deliver (real time, background
     * threads) and advances the main looper's clock so delayed work such as the search debounce
     * runs, then lets Compose settle.
     */
    private fun settle() {
        repeat(12) {
            compose.waitForIdle()
            Thread.sleep(40)
            ShadowLooper.idleMainLooper(40, TimeUnit.MILLISECONDS)
        }
        compose.waitForIdle()
    }

    private fun capture(name: String) {
        settle()
        captureScreenRoboImage("build/outputs/roborazzi/$name.png")
    }

    private fun section(section: LibrarySection, folderId: String? = null) =
        LibraryNavigator(section).apply { if (folderId != null) openFolder(folderId) }

    // ------------------------------------------------------------------- tablet

    @Test
    fun start() {
        show(seeded())
        capture("library_start")
    }

    @Test
    fun startDark() {
        show(seeded(), dark = true)
        capture("library_start_dark")
    }

    @Test
    fun startAccent() {
        show(seeded(), accent = AccentColor.OCEAN)
        capture("library_start_accent")
    }

    @Test
    @Config(qualifiers = TABLET_EN)
    fun startEnglish() {
        show(seeded())
        capture("library_start_en")
    }

    @Test
    fun startFirstRun() {
        show(testContainer().also { c -> runBlocking { runCatching { c.settings.update { it.copy(displayName = "Finn") } } } })
        capture("library_start_empty")
    }

    @Test
    fun startCollapsedNavigation() {
        show(seeded())
        compose.onNodeWithContentDescription("Seitenleiste einklappen").performClick()
        capture("library_start_collapsed")
    }

    @Test
    fun notes() {
        show(seeded(), section(LibrarySection.NOTES))
        capture("library_notes")
    }

    @Test
    fun notesDark() {
        show(seeded(), section(LibrarySection.NOTES), dark = true)
        capture("library_notes_dark")
    }

    @Test
    fun notesFolder() {
        val container = seeded()
        show(container, section(LibrarySection.NOTES, ids.analysis))
        capture("library_notes_folder")
    }

    @Test
    fun notesList() {
        val container = seeded()
        runBlocking { container.settings.update { it.copy(libraryLayout = LibraryLayout.LIST) } }
        show(container, section(LibrarySection.NOTES, ids.analysis))
        capture("library_notes_list")
        runBlocking { container.settings.update { it.copy(libraryLayout = LibraryLayout.GRID) } }
    }

    @Test
    fun notesFiltered() {
        val nav = section(LibrarySection.NOTES).apply { filter = DocumentFilter(type = DocumentType.PDF) }
        show(seeded(), nav)
        capture("library_notes_filtered")
    }

    @Test
    fun notesSelection() {
        show(seeded(), section(LibrarySection.NOTES))
        compose.onNodeWithContentDescription("Auswählen").performClick()
        compose.onNodeWithText("Biologie LK").performClick()
        compose.onNodeWithText("Einkaufsliste").performClick()
        capture("library_notes_selection")
    }

    @Test
    fun notesContextMenu() {
        show(seeded(), section(LibrarySection.NOTES))
        compose.onNodeWithText("Biologie LK").performTouchInput { longClick() }
        capture("library_notes_menu")
    }

    @Test
    fun notesCreateMenu() {
        show(seeded(), section(LibrarySection.NOTES))
        compose.onNodeWithContentDescription("Neu erstellen").performClick()
        capture("library_notes_fab")
    }

    @Test
    fun newNotebookSheet() {
        show(seeded())
        compose.onNodeWithText("Neues Notizheft").performClick()
        capture("library_new_notebook")
    }

    @Test
    fun newWhiteboardSheet() {
        show(seeded())
        compose.onNodeWithText("Whiteboard").performClick()
        capture("library_new_whiteboard")
    }

    @Test
    fun tagManager() {
        show(seeded(), section(LibrarySection.NOTES))
        compose.onAllNodesWithContentDescription("Tags verwalten").onFirst().performClick()
        capture("library_tags")
    }

    @Test
    fun moveSheet() {
        show(seeded(), section(LibrarySection.NOTES))
        compose.onNodeWithText("Biologie LK").performTouchInput { longClick() }
        settle()
        compose.onNodeWithText("Verschieben").performClick()
        capture("library_move")
    }

    @Test
    fun favorites() {
        show(seeded(), section(LibrarySection.FAVORITES))
        capture("library_favorites")
    }

    @Test
    fun trash() {
        show(seeded(), section(LibrarySection.TRASH))
        capture("library_trash")
    }

    @Test
    fun searchIdle() {
        show(seeded(), section(LibrarySection.SEARCH))
        capture("library_search_idle")
    }

    @Test
    fun searchResults() {
        show(seeded(), section(LibrarySection.SEARCH))
        compose.onNodeWithText("Titel, Text und Handschrift durchsuchen").performTextInput("Ableitung")
        capture("library_search_results")
    }

    @Test
    fun searchResultsDark() {
        show(seeded(), section(LibrarySection.SEARCH), dark = true)
        compose.onNodeWithText("Titel, Text und Handschrift durchsuchen").performTextInput("Ableitung")
        capture("library_search_results_dark")
    }

    @Test
    fun searchNoResults() {
        show(seeded(), section(LibrarySection.SEARCH))
        compose.onNodeWithText("Titel, Text und Handschrift durchsuchen").performTextInput("Quantenfeld")
        capture("library_search_none")
    }

    @Test
    fun settings() {
        show(seeded(), section(LibrarySection.SETTINGS))
        capture("library_settings")
    }

    @Test
    fun settingsData() {
        show(seeded(), section(LibrarySection.SETTINGS))
        compose.onNodeWithText("Aus GoodNotes importieren").performScrollTo()
        capture("library_settings_data")
    }

    @Test
    fun settingsDataDark() {
        show(seeded(), section(LibrarySection.SETTINGS), dark = true)
        compose.onNodeWithText("Aus GoodNotes importieren").performScrollTo()
        capture("library_settings_data_dark")
    }

    @Test
    fun settingsDark() {
        show(seeded(), section(LibrarySection.SETTINGS), dark = true)
        capture("library_settings_dark")
    }

    // -------------------------------------------------------- other form factors

    @Test
    @Config(qualifiers = PORTRAIT_DE)
    fun portraitNotes() {
        show(seeded(), section(LibrarySection.NOTES))
        capture("library_notes_portrait")
    }

    @Test
    @Config(qualifiers = SPLIT_DE)
    fun splitStart() {
        show(seeded())
        capture("library_start_split")
    }

    @Test
    @Config(qualifiers = SPLIT_DE)
    fun splitNotes() {
        show(seeded(), section(LibrarySection.NOTES))
        capture("library_notes_split")
    }

    @Test
    @Config(qualifiers = PHONE_DE)
    fun phoneStart() {
        show(seeded())
        capture("library_start_phone")
    }

    @Test
    @Config(qualifiers = PHONE_DE)
    fun phoneNotes() {
        show(seeded(), section(LibrarySection.NOTES))
        capture("library_notes_phone")
    }

    @Test
    @Config(qualifiers = PHONE_DE)
    fun phoneDrawer() {
        show(seeded())
        compose.onNodeWithContentDescription("Navigation öffnen").performClick()
        capture("library_drawer_phone")
    }

    @Test
    @Config(qualifiers = PHONE_DE)
    fun phoneSearch() {
        show(seeded(), section(LibrarySection.SEARCH))
        compose.onNodeWithText("Titel, Text und Handschrift durchsuchen").performTextInput("Ableitung")
        capture("library_search_phone")
    }

    @Test
    @Config(qualifiers = PHONE_DE)
    fun phoneSettings() {
        show(seeded(), section(LibrarySection.SETTINGS))
        capture("library_settings_phone")
    }

    @Test
    fun startFirstRunDark() {
        show(testContainer(), dark = true)
        capture("library_start_empty_dark")
    }

    /** The empty library leads to the notebooks of an earlier installation, straight at the folder to show. */
    @Test
    fun bringBackFromTheEmptyLibrary() {
        show(testContainer())
        compose.onNodeWithText("Hefte aus einer früheren Installation zurückholen").performClick()
        settle()
        compose.onNodeWithText("Ordner wählen").assertExists()
        capture("library_bring_back")
    }

    @Test
    @Config(qualifiers = PHONE_DE)
    fun phoneFirstRun() {
        show(testContainer())
        capture("library_start_empty_phone")
    }

}
