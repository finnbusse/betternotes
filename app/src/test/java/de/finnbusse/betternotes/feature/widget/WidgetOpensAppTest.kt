package de.finnbusse.betternotes.feature.widget

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.finnbusse.betternotes.MainActivity
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.appContainer
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.feature.editor.canvas.CanvasHostView
import de.finnbusse.betternotes.feature.editor.canvas.resetSettings
import de.finnbusse.betternotes.feature.editor.canvas.warmUpNativeGraphics
import de.finnbusse.betternotes.feature.library.importing.PickedFiles
import de.finnbusse.betternotes.testing.waitFor
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import org.xmlpull.v1.XmlPullParser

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

    /** What the app asked the system for: the file picker. */
    private fun ActivityScenario<MainActivity>.picker(): Intent? {
        var intent: Intent? = null
        onActivity { intent = shadowOf(it).nextStartedActivityForResult?.intent }
        return intent
    }

    private fun ActivityScenario<MainActivity>.waitForPicker(): Intent {
        var intent: Intent? = null
        compose.waitFor("the file picker") { picker()?.also { intent = it } != null }
        return intent!!
    }

    @Test
    fun importAsksForFilesAtOnceAndCancellingLeavesTheLibrary() {
        ActivityScenario.launch<MainActivity>(tap(MainActivity.ACTION_IMPORT)).use { activity ->
            val picker = activity.waitForPicker()
            assertEquals(Intent.ACTION_OPEN_DOCUMENT, picker.action)
            assertArrayEquals(PickedFiles.PICKER_TYPES, picker.getStringArrayExtra(Intent.EXTRA_MIME_TYPES))
            activity.onActivity { shadowOf(it).receiveResult(picker, Activity.RESULT_CANCELED, null) }
            settle()
            activity.waitForLibrary()
            assertNull(activity.picker())
            // Only once: turning the device asks for nothing again.
            activity.recreate()
            settle()
            assertNull(activity.picker())
        }
    }

    @Test
    fun importWhileANotebookIsOpenSavesItFirst() {
        val physics = library.add("Physik", 5)
        ActivityScenario.launch<MainActivity>(tap(MainActivity.ACTION_OPEN, physics)).use { activity ->
            activity.waitForEditor(physics)
            val pageId = runBlocking { app.pages.getPages(physics) }.single().id
            val file = app.files.pageFile(physics, pageId)
            val before = file.length()
            activity.onActivity {
                val page = app.pageStore.acquire(physics, pageId)
                WidgetTestLibrary.freeFall(WidgetTestLibrary.Pen(page.handle))
                app.pageStore.markChanged(page, 0)
                app.pageStore.release(page)
            }
            activity.tapAgain(tap(MainActivity.ACTION_IMPORT))
            activity.waitForPicker()
            activity.waitForLibrary()
            compose.waitFor("the page on the disk") { file.length() > before + 1_000 }
        }
    }

    private fun searchField() = compose.onNode(hasSetTextAction())

    private fun keyboard(): Boolean = shadowOf(context.getSystemService(InputMethodManager::class.java)).isSoftInputVisible

    @Test
    fun searchIsReadyToType() {
        library.add("Physik", 5)
        ActivityScenario.launch<MainActivity>(tap(MainActivity.ACTION_SEARCH)).use { activity ->
            compose.waitFor("the keyboard") { keyboard() }
            searchField().assertIsFocused().performTextInput("Phy")
            settle()
            // Once more from the home screen, with the last search still there.
            activity.tapAgain(tap(MainActivity.ACTION_SEARCH))
            settle()
            searchField().assertIsFocused().assert(hasText("Phy").not())
        }
    }

    @Test
    fun searchWhileANotebookIsOpen() {
        val physics = library.add("Physik", 5)
        ActivityScenario.launch<MainActivity>(tap(MainActivity.ACTION_OPEN, physics)).use { activity ->
            activity.waitForEditor(physics)
            activity.tapAgain(tap(MainActivity.ACTION_SEARCH))
            compose.waitFor("the search") { activity.canvas() == null && compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
            compose.waitFor("the keyboard") { keyboard() }
            searchField().assertIsFocused()
        }
    }

    @Test
    fun aFolderOpensInTheLibrary() {
        library.folder("Schule")
        library.add("Physik", 5, folder = "Schule")
        library.add("Tagebuch", 6)
        val notes = tap(MainActivity.ACTION_NOTES).putExtra(MainActivity.EXTRA_FOLDER_ID, library.folders.getValue("Schule"))
        ActivityScenario.launch<MainActivity>(notes).use { activity ->
            compose.waitFor("the folder") { compose.onAllNodesWithText("Physik").fetchSemanticsNodes().isNotEmpty() }
            settle()
            compose.onAllNodesWithText("Tagebuch").assertCountEquals(0)
            // A folder that is gone by now leads to all of them.
            activity.tapAgain(tap(MainActivity.ACTION_NOTES).putExtra(MainActivity.EXTRA_FOLDER_ID, "gone"))
            compose.waitFor("all notebooks") { compose.onAllNodesWithText("Tagebuch").fetchSemanticsNodes().isNotEmpty() }
        }
    }

    @Test
    fun theLauncherShortcutsAreThoseOfTheQuickAccess() {
        val names = context.resources.getXml(R.xml.shortcuts).use { xml ->
            generateSequence { xml.next().takeIf { it != XmlPullParser.END_DOCUMENT } }
                .filter { it == XmlPullParser.START_TAG && xml.name == "intent" }
                .map { xml.getAttributeValue("http://schemas.android.com/apk/res/android", "action") }
                .toList()
        }
        assertEquals(listOf(MainActivity.ACTION_NEW_NOTEBOOK, MainActivity.ACTION_NEW_WHITEBOARD, MainActivity.ACTION_IMPORT, MainActivity.ACTION_SEARCH), names)
    }
}
