package de.finnbusse.betternotes.feature.widget

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureScreenRoboImage
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.appContainer
import de.finnbusse.betternotes.core.model.AccentColor
import de.finnbusse.betternotes.core.model.ThemeMode
import de.finnbusse.betternotes.core.ui.theme.BetterNotesTheme
import de.finnbusse.betternotes.feature.editor.canvas.resetSettings
import de.finnbusse.betternotes.feature.editor.canvas.warmUpNativeGraphics
import de.finnbusse.betternotes.feature.library.components.LocalLibraryClock
import de.finnbusse.betternotes.testing.waitFor
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** Choosing what a widget shows (`widget_chooser_*.png`). */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = WidgetPicturesTest.PHONE)
class WidgetChooserTest {
    @get:Rule
    val compose = createEmptyComposeRule()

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
    }

    private fun settle() {
        repeat(40) {
            compose.waitForIdle()
            Thread.sleep(30)
            ShadowLooper.idleMainLooper(30, TimeUnit.MILLISECONDS)
        }
        compose.waitForIdle()
    }

    private fun picture(name: String, night: Boolean = false, kind: WidgetKind = WidgetKind.NOTEBOOK) {
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.enableEdgeToEdge()
                activity.setContent {
                    AndroidView({ HomeScreen.Wallpaper(it, night) }, Modifier.fillMaxSize())
                    BetterNotesTheme(if (night) ThemeMode.DARK else ThemeMode.LIGHT, dynamicColor = false, accent = AccentColor.INK) {
                        CompositionLocalProvider(LocalAppContainer provides app, LocalLibraryClock provides Clock.fixed(Instant.ofEpochMilli(WidgetTestLibrary.NOW), ZoneOffset.UTC)) {
                            WidgetChooser(kind, kind.source, onChoose = {}, onDismiss = {})
                        }
                    }
                }
            }
            settle()
            captureScreenRoboImage("build/outputs/roborazzi/$name.png")
        }
    }

    @Test
    fun picturePhone() {
        library.seed()
        picture("widget_chooser")
    }

    @Test
    @Config(qualifiers = "+night")
    fun picturePhoneDark() {
        library.seed()
        picture("widget_chooser_dark", night = true)
    }

    @Test
    @Config(qualifiers = "de-w1280dp-h800dp-land-mdpi")
    fun pictureTablet() {
        library.seed()
        picture("widget_chooser_tablet")
    }

    @Test
    fun pictureOfAnEmptyLibrary() = picture("widget_chooser_empty")

    @Test
    fun pictureOfTheShelves() {
        library.seed()
        library.folder("Schule", 6)
        library.folder("Projekt mit einem langen Namen", 1)
        picture("widget_chooser_shelf", kind = WidgetKind.RECENT)
    }

    private fun open(id: Int): ActivityScenario<WidgetChooserActivity> =
        ActivityScenario.launchActivityForResult(WidgetChooserActivity.intent(context, id))

    @Test
    fun oneTapChoosesAndIsDone() {
        val docId = library.add("Physik", 5)
        library.add("Mathe", 6)
        val id = launcher.place(WidgetKind.NOTEBOOK)
        open(id).use { scenario ->
            compose.waitFor("the notebooks") { compose.onAllNodesWithText("Physik").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Physik").performClick()
            compose.waitFor("the end") { scenario.state == Lifecycle.State.DESTROYED || app.widgets.sourceOf(id, WidgetKind.NOTEBOOK) != null }
            settle()
            assertEquals(Activity.RESULT_OK, scenario.result.resultCode)
            assertEquals(id, scenario.result.resultData.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0))
        }
        assertEquals(WidgetSource.Notebook(docId), app.widgets.sourceOf(id, WidgetKind.NOTEBOOK))
        assertEquals("Physik", launcher.draw(id, WidgetSize(176, 196)).texts().first())
    }

    /** A new user places a widget: the first notebook is made right there, and only one however often one taps. */
    @Test
    fun withoutANotebookTheFirstOneIsMadeHere() {
        val id = launcher.place(WidgetKind.NOTEBOOK)
        open(id).use { scenario ->
            compose.waitFor("the button") { compose.onAllNodesWithText("Neues Heft").fetchSemanticsNodes().isNotEmpty() }
            val button = compose.onNodeWithText("Neues Heft")
            button.performTouchInput {
                click()
                advanceEventTime(60)
                click()
            }
            settle()
            assertEquals(Activity.RESULT_OK, scenario.result.resultCode)
        }
        val made = runBlocking { app.library.observeDocuments().first() }.single()
        assertEquals(WidgetSource.Notebook(made.id), app.widgets.sourceOf(id, WidgetKind.NOTEBOOK))
        assertEquals(made.title, launcher.draw(id, WidgetSize(176, 196)).texts().first())
    }

    @Test
    fun aShelfCanShowAFolderInstead() {
        library.folder("Physik")
        library.add("Optik", 5, folder = "Physik")
        library.add("Mathe", 6)
        val id = launcher.place(WidgetKind.RECENT)
        open(id).use { scenario ->
            compose.waitFor("the folders") { compose.onAllNodesWithText("Physik").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Physik").performClick()
            settle()
            assertEquals(Activity.RESULT_OK, scenario.result.resultCode)
        }
        assertEquals(WidgetSource.Folder(library.folders.getValue("Physik")), app.widgets.sourceOf(id, WidgetKind.RECENT))
        assertEquals(listOf("Optik"), launcher.draw(id, WidgetSize(176, 196)).texts())
    }

    @Test
    fun goingBackChoosesNothing() {
        library.add("Physik", 5)
        val id = launcher.place(WidgetKind.NOTEBOOK)
        open(id).use { scenario ->
            compose.waitFor("the notebooks") { compose.onAllNodesWithText("Physik").fetchSemanticsNodes().isNotEmpty() }
            scenario.onActivity { it.finish() }
            assertEquals(Activity.RESULT_CANCELED, scenario.result.resultCode)
        }
        assertNull(app.widgets.sourceOf(id, WidgetKind.NOTEBOOK))
    }

    @Test
    fun onlyOwnWidgetsCanBeChosenFor() {
        val foreign = launcher.place(ComponentName("some.other.app", "some.other.app.Widget"))
        for (id in listOf(foreign, 77, AppWidgetManager.INVALID_APPWIDGET_ID)) open(id).use { assertEquals(Activity.RESULT_CANCELED, it.result.resultCode) }
    }

    @Test
    fun manyNotebooksCanBeSearched() {
        repeat(14) { library.add("Heft $it", 10L + it) }
        val id = launcher.place(WidgetKind.NOTEBOOK)
        open(id).use {
            compose.waitFor("the search") { compose.onAllNodesWithText("Hefte suchen").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Hefte suchen").performTextInput("13")
            settle()
            assertEquals(1, compose.onAllNodesWithText("Heft 13").fetchSemanticsNodes().size)
            assertTrue(compose.onAllNodesWithText("Heft 1").fetchSemanticsNodes().isEmpty())
        }
    }
}
