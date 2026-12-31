package de.finnbusse.betternotes.feature.widget

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureScreenRoboImage
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.appContainer
import de.finnbusse.betternotes.feature.editor.canvas.resetSettings
import de.finnbusse.betternotes.feature.editor.canvas.warmUpNativeGraphics
import de.finnbusse.betternotes.feature.library.LibraryNavigator
import de.finnbusse.betternotes.feature.library.LibrarySection
import de.finnbusse.betternotes.feature.library.LibraryShell
import de.finnbusse.betternotes.feature.library.components.LocalLibraryClock
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.waitFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit

/** Settings › Widgets: the widgets there are, one tap from the home screen (`widget_settings*.png`). */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = WidgetPicturesTest.PHONE)
class WidgetsSheetTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var app: AppContainer
    private lateinit var library: WidgetTestLibrary
    private lateinit var launcher: Launcher

    @Before
    fun setUp() {
        warmUpNativeGraphics()
        app = context.appContainer
        resetSettings(app)
        library = WidgetTestLibrary(app)
        launcher = Launcher(context)
        launcher.shadow.setRequestPinAppWidgetSupported(true)
    }

    private fun settle() {
        repeat(30) {
            compose.waitForIdle()
            Thread.sleep(30)
            ShadowLooper.idleMainLooper(30, TimeUnit.MILLISECONDS)
        }
        compose.waitForIdle()
    }

    private fun showSettings(dark: Boolean = false) {
        compose.setContent {
            TestApp(app, dark) {
                CompositionLocalProvider(LocalLibraryClock provides Clock.fixed(Instant.ofEpochMilli(WidgetTestLibrary.NOW), ZoneOffset.UTC)) {
                    LibraryShell(nav = LibraryNavigator(LibrarySection.SETTINGS), onOpenDocument = { _, _ -> })
                }
            }
        }
        settle()
    }

    private fun openSheet(dark: Boolean = false) {
        showSettings(dark)
        compose.onNodeWithText("Widgets").performScrollTo().performClick()
        settle()
    }

    private fun capture(name: String) = captureScreenRoboImage("build/outputs/roborazzi/$name.png")

    @Test
    fun pictures() {
        library.seed()
        showSettings()
        compose.onNodeWithText("Widgets").performScrollTo()
        settle()
        capture("widget_settings_row")
        compose.onNodeWithText("Widgets").performClick()
        settle()
        capture("widget_settings")
    }

    @Test
    @Config(qualifiers = "+night")
    fun pictureDark() {
        library.seed()
        openSheet(dark = true)
        capture("widget_settings_dark")
    }

    @Test
    @Config(qualifiers = WidgetPicturesTest.TABLET)
    fun pictureTablet() {
        library.seed()
        openSheet()
        capture("widget_settings_tablet")
    }

    @Test
    fun pictureOfAnEmptyLibrary() {
        openSheet()
        capture("widget_settings_empty")
    }

    @Test
    fun aTapPlacesAWidgetAndTheSheetStays() {
        library.add("Physik", 5)
        openSheet()
        compose.onNodeWithText("Schnellzugriff").performScrollTo().performClick()
        compose.waitFor("the quick access") { launcher.ids(WidgetKind.QUICK).isNotEmpty() }
        settle()
        compose.onNodeWithText("Zuletzt geöffnet").performScrollTo().performClick()
        compose.waitFor("the shelf") { launcher.ids(WidgetKind.RECENT).any { launcher.sent(it) != null } }
        assertEquals(listOf("Physik"), launcher.draw(launcher.ids(WidgetKind.RECENT).single(), WidgetSize(372, 196)).texts())
    }

    @Test
    fun forOneNotebookItAsksWhich() {
        val docId = library.add("Physik", 5)
        library.add("Mathe", 6)
        openSheet()
        compose.onNodeWithText("Heft").performClick()
        settle()
        assertTrue(launcher.ids(WidgetKind.NOTEBOOK).isEmpty())
        compose.onNodeWithText("Welches Heft?").assertExists()
        compose.onNodeWithContentDescription("Zurück").performClick()
        settle()
        compose.onNodeWithText("Auf den Startbildschirm").assertExists()
        compose.onNodeWithText("Heft").performClick()
        settle()
        compose.onAllNodesWithText("Physik").onLast().performClick()
        compose.waitFor("the notebook") { launcher.ids(WidgetKind.NOTEBOOK).any { launcher.sent(it) != null } }
        assertEquals(WidgetSource.Notebook(docId), app.widgets.sourceOf(launcher.ids(WidgetKind.NOTEBOOK).single(), WidgetKind.NOTEBOOK))
        settle()
        compose.onNodeWithText("Schnellzugriff").assertExists()
    }

    @Test
    fun forAFolderItAsksWhichFolder() {
        library.folder("Physik")
        library.add("Optik", 5, folder = "Physik")
        openSheet()
        // The navigation behind the sheet has the word too.
        compose.onAllNodesWithText("Ordner").onLast().performClick()
        settle()
        compose.onNodeWithText("Welcher Ordner?").assertExists()
        compose.onAllNodesWithText("Angepinnt").assertCountEquals(0)
        compose.onAllNodesWithText("Physik").onLast().performClick()
        compose.waitFor("the folder") { launcher.ids(WidgetKind.FOLDER).any { launcher.sent(it) != null } }
        assertEquals(WidgetSource.Folder(library.folders.getValue("Physik")), app.widgets.sourceOf(launcher.ids(WidgetKind.FOLDER).single(), WidgetKind.FOLDER))
    }

    @Test
    fun withoutAFolderNoWidgetForOneIsOffered() {
        library.add("Physik", 5)
        openSheet()
        compose.onNodeWithText("Heft").assertExists()
        compose.onAllNodes(hasText("Ordner") and hasClickAction()).assertCountEquals(0)
    }

    @Test
    fun withoutSupportOfTheLauncherThereIsNoRow() {
        launcher.shadow.setRequestPinAppWidgetSupported(false)
        showSettings()
        compose.onNodeWithText("Darstellung").assertExists()
        compose.onAllNodesWithText("Widgets").assertCountEquals(0)
    }
}
