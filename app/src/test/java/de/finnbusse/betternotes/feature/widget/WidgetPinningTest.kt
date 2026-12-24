package de.finnbusse.betternotes.feature.widget

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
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
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.waitFor
import org.junit.Assert.assertEquals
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

/** Bringing something to the home screen from inside the app (`widget_menu_*.png`). */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-" + Devices.TABLET)
class WidgetPinningTest {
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
        repeat(20) {
            compose.waitForIdle()
            Thread.sleep(30)
            ShadowLooper.idleMainLooper(30, TimeUnit.MILLISECONDS)
        }
        compose.waitForIdle()
    }

    private fun show(section: LibrarySection, dark: Boolean = false) {
        compose.setContent {
            TestApp(app, dark) {
                CompositionLocalProvider(LocalLibraryClock provides Clock.fixed(Instant.ofEpochMilli(WidgetTestLibrary.NOW), ZoneOffset.UTC)) {
                    LibraryShell(nav = LibraryNavigator(section), onOpenDocument = { _, _ -> })
                }
            }
        }
        settle()
    }

    private fun menuOf(name: String) {
        compose.onAllNodesWithText(name).onLast().performTouchInput { longClick() }
        settle()
    }

    private fun capture(name: String) = captureScreenRoboImage("build/outputs/roborazzi/$name.png")

    @Test
    fun aNotebookGoesToTheHomeScreenFromItsMenu() {
        library.seed()
        show(LibrarySection.NOTES)
        menuOf(WidgetTestLibrary.BIOLOGY)
        capture("widget_menu_notebook")
        compose.onNodeWithText("Auf den Startbildschirm").performClick()
        compose.waitFor("the widget") { launcher.ids(WidgetKind.NOTEBOOK).any { launcher.sent(it) != null } }
        val id = launcher.ids(WidgetKind.NOTEBOOK).single()
        assertEquals(WidgetSource.Notebook(library.id(WidgetTestLibrary.BIOLOGY)), app.widgets.sourceOf(id, WidgetKind.NOTEBOOK))
        assertEquals(listOf(WidgetTestLibrary.BIOLOGY, "Seite 5 von 12"), launcher.draw(id, WidgetSize(176, 196)).texts())
    }

    @Test
    fun aFolderGoesToTheHomeScreenFromItsMenu() {
        library.seed()
        show(LibrarySection.NOTES)
        menuOf("Physik")
        capture("widget_menu_folder")
        compose.onNodeWithText("Auf den Startbildschirm").performClick()
        compose.waitFor("the widget") { launcher.ids(WidgetKind.FOLDER).any { launcher.sent(it) != null } }
        val id = launcher.ids(WidgetKind.FOLDER).single()
        assertEquals(WidgetSource.Folder(library.folders.getValue("Physik")), app.widgets.sourceOf(id, WidgetKind.FOLDER))
        assertEquals(listOf(WidgetTestLibrary.PHYSICS, WidgetTestLibrary.SCRIPT), launcher.draw(id, WidgetSize(176, 196)).texts())
    }

    @Test
    fun withoutSupportOfTheLauncherThereIsNoRow() {
        launcher.shadow.setRequestPinAppWidgetSupported(false)
        library.seed()
        show(LibrarySection.NOTES)
        menuOf(WidgetTestLibrary.BIOLOGY)
        compose.onNodeWithText("Duplizieren").assertExists()
        compose.onAllNodesWithText("Auf den Startbildschirm").assertCountEquals(0)
    }

    @Test
    fun norInTheMenuOfAFolder() {
        launcher.shadow.setRequestPinAppWidgetSupported(false)
        library.seed()
        show(LibrarySection.NOTES)
        menuOf("Physik")
        compose.onNodeWithText("Löschen").assertExists()
        compose.onAllNodesWithText("Auf den Startbildschirm").assertCountEquals(0)
    }
}
