package de.finnbusse.betternotes.feature.widget

import android.content.Context
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.finnbusse.betternotes.MainActivity
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.appContainer
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.feature.editor.canvas.CanvasHostView
import de.finnbusse.betternotes.feature.editor.canvas.resetSettings
import de.finnbusse.betternotes.feature.editor.canvas.warmUpNativeGraphics
import de.finnbusse.betternotes.testing.waitFor
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/** What the app does when a widget is tapped, closed and while something else is open. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w800dp-h1280dp-port-mdpi")
class WidgetOpensAppTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var app: AppContainer
    private lateinit var library: WidgetTestLibrary

    @Before
    fun setUp() {
        warmUpNativeGraphics()
        app = context.appContainer
        resetSettings(app)
        library = WidgetTestLibrary(app)
    }

    private fun tap(action: String, docId: String? = null) =
        Intent(context, MainActivity::class.java).setAction(action).apply { if (docId != null) putExtra(MainActivity.EXTRA_DOC_ID, docId) }

    private fun ActivityScenario<MainActivity>.tapAgain(intent: Intent) =
        onActivity { InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(it, intent) }

    private fun ActivityScenario<MainActivity>.canvas(): CanvasHostView? {
        fun find(v: View): CanvasHostView? = when (v) {
            is CanvasHostView -> v
            is ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { find(v.getChildAt(it)) }
            else -> null
        }
        var host: CanvasHostView? = null
        onActivity { host = find(it.window.decorView) }
        return host
    }

    private fun ActivityScenario<MainActivity>.waitForEditor(docId: String) = compose.waitFor("the notebook") {
        canvas()?.controller?.let { it.docId == docId && it.slots.any { slot -> slot.engine != null } } == true
    }

    private fun settle() = repeat(15) {
        compose.waitForIdle()
        Thread.sleep(30)
        ShadowLooper.idleMainLooper(30, TimeUnit.MILLISECONDS)
    }

    private fun ActivityScenario<MainActivity>.waitForLibrary() = compose.waitFor("the library") {
        canvas() == null && compose.onAllNodesWithText("Neues Notizheft").fetchSemanticsNodes().isNotEmpty()
    }

    @Test
    fun opensExactlyThisNotebookAlsoWhenAnotherOneIsOpen() {
        val physics = library.add("Physik", 5)
        val maths = library.add("Mathe", 6)
        ActivityScenario.launch<MainActivity>(tap(MainActivity.ACTION_OPEN, physics)).use { activity ->
            activity.waitForEditor(physics)
            activity.tapAgain(tap(MainActivity.ACTION_OPEN, maths))
            activity.waitForEditor(maths)
            // The one that is open stays as it is.
            val canvas = activity.canvas()
            activity.tapAgain(tap(MainActivity.ACTION_OPEN, maths))
            settle()
            assertTrue(canvas === activity.canvas())
        }
    }

    @Test
    fun aNotebookThatIsGoneOpensTheLibrary() {
        val physics = library.add("Physik", 5)
        val trashed = library.add("Mathe", 6)
        runBlocking { app.library.trashDocuments(listOf(trashed)) }
        ActivityScenario.launch<MainActivity>(tap(MainActivity.ACTION_OPEN, "unknown")).use { activity ->
            activity.waitForLibrary()
            activity.tapAgain(tap(MainActivity.ACTION_OPEN, physics))
            activity.waitForEditor(physics)
            activity.tapAgain(tap(MainActivity.ACTION_OPEN, trashed))
            activity.waitForLibrary()
            activity.tapAgain(tap(MainActivity.ACTION_NEW_PAGE, "unknown"))
            settle()
            activity.waitForLibrary()
        }
        assertEquals(listOf(physics), runBlocking { app.library.observeTabs().first() }.map { it.docId })
    }

    @Test
    fun aFreshPageIsMadeOnceAndIsOpen() {
        val physics = library.add("Physik", 5, pages = 2, ink = WidgetTestLibrary::freeFall)
        library.write(physics, page = 1, WidgetTestLibrary::freeFall)
        val intent = tap(MainActivity.ACTION_NEW_PAGE, physics)
        ActivityScenario.launch<MainActivity>(intent).use { activity ->
            activity.waitForEditor(physics)
            val pages = runBlocking { app.pages.getPages(physics) }
            assertEquals(3, pages.size)
            compose.waitFor("the new page") { runBlocking { app.library.getDocument(physics)!!.lastPageIndex } == 2 }
            // Nothing was written on it yet: the next tap leads to the same page.
            activity.tapAgain(tap(MainActivity.ACTION_NEW_PAGE, physics))
            settle()
            assertEquals(3, runBlocking { app.pages.getPages(physics) }.size)
            library.write(physics, page = 2, WidgetTestLibrary::freeFall)
            activity.tapAgain(tap(MainActivity.ACTION_NEW_PAGE, physics))
            compose.waitFor("another page") { runBlocking { app.pages.getPages(physics) }.size == 4 }
            activity.waitForEditor(physics)
        }
    }

    @Test
    fun aWhiteboardGetsNoPage() {
        val board = library.add("Ideen", 5, DocumentType.WHITEBOARD)
        ActivityScenario.launch<MainActivity>(tap(MainActivity.ACTION_NEW_PAGE, board)).use { activity ->
            activity.waitForEditor(board)
            assertEquals(1, runBlocking { app.pages.getPages(board) }.size)
        }
    }
}
