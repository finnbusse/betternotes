package de.finnbusse.betternotes.app

import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.editor.SplitSide
import de.finnbusse.betternotes.feature.editor.SplitViewState
import de.finnbusse.betternotes.feature.editor.SplitViewTestBase
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.TestApp
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/** Another tab is another notebook on the same screen. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-${Devices.TABLET}")
internal class EditorTabsTest : SplitViewTestBase() {
    private lateinit var c: DocumentEntity
    private lateinit var nav: NavHostController
    private lateinit var split: SplitViewState
    private lateinit var restoration: StateRestorationTester

    @Before
    fun openApp() {
        setUp(ink = false)
        c = notebook("Biologie", PaperTemplate.DOTTED)
        runBlocking { app.library.openTab(c.id) }
        restoration = StateRestorationTester(compose)
        restoration.setContent {
            TestApp(app) {
                nav = rememberNavController()
                val state = rememberSaveable(saver = SplitViewState.Saver) { SplitViewState() }
                split = state
                AppNavHost(nav, importPdfUri = null, onImportHandled = {}, split = state)
            }
        }
        compose.waitForIdle()
    }

    /** A change of screens that is cut off with its window is still felt in the next one. */
    @After
    fun settle() = repeat(12) {
        compose.waitForIdle()
        Thread.sleep(20)
        ShadowLooper.idleMainLooper(40, TimeUnit.MILLISECONDS)
    }

    private fun open(docId: String, pageId: String? = null) {
        compose.runOnUiThread { nav.navigate(EditorRoute(docId, pageId)) }
        waitForCanvases(1)
    }

    private fun tapTab(title: String) {
        awaitNode(hasText(title) and hasClickAction()).performClick()
        compose.waitForIdle()
    }

    private fun shown() = canvases().map { it.controller.docId }

    private fun waitFor(vararg docs: String) = waitUntil(message = docs.joinToString()) {
        compose.waitForIdle()
        shown() == docs.toList() && canvases().all { it.controller.run { isOpened && slots[0].engine != null } }
    }

    private fun isInLibrary() = nav.currentDestination!!.hasRoute<LibraryRoute>()

    @Test
    fun theOtherHalfKeepsWhatCanBeUndone() {
        open(a.id)
        compose.runOnUiThread { split.open(b.id) }
        waitFor(a.id, b.id)
        val right = right()
        write(right, line(300f))
        waitUntil(message = "written") { count(right) == 1 }
        write(left(), line(200f))
        assertFalse(split.secondActive)
        val screen = nav.currentBackStackEntry

        tapTab("Biologie")
        waitFor(c.id, b.id)
        assertSame("the same screen", screen, nav.currentBackStackEntry)
        assertSame("the same canvas", right, right())
        tapTab("Vokabeln")
        assertTrue(split.secondActive)
        compose.onNodeWithContentDescription(text(R.string.action_undo)).performClick()
        waitUntil(message = "undone") { compose.waitForIdle(); count(right) == 0 }

        // one step leads to the library, however many tabs were looked at
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        waitUntil(message = "the library") { compose.waitForIdle(); isInLibrary() && canvases().isEmpty() }
        assertNull("and ends the split", split.secondDocId)
        // what was written in the first one is still there
        open(a.id)
        assertEquals(1, count(left()))
    }

    @Test
    fun theNotebookShownLastIsThereAgainAfterTheProcessHasEnded() {
        open(a.id)
        tapTab("Vokabeln")
        waitFor(b.id)
        restoration.emulateSavedInstanceStateRestore()
        waitFor(b.id)
        compose.runOnUiThread { split.open(c.id, SplitSide.START) }
        waitFor(c.id, b.id)
        restoration.emulateSavedInstanceStateRestore()
        waitFor(c.id, b.id)
        assertTrue(split.secondActive)
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        waitUntil(message = "the library") { compose.waitForIdle(); isInLibrary() }
    }

    private fun askFor(docId: String, pageId: String?) = compose.runOnUiThread { runBlocking { nav.openFromOutside(app, EditorRoute(docId, pageId), split) } }

    @Test
    fun theSameNotebookAtAnotherPageGoesThere() {
        val pages = runBlocking {
            repeat(4) { app.pages.addPage(a.id) }
            app.pages.getPages(a.id).map { it.id }
        }
        open(a.id, pages[1])
        val canvas = left()
        waitUntil(message = "the page it was opened at") { compose.waitForIdle(); canvas.controller.currentPageIndex.value == 1 }
        askFor(a.id, pages[4])
        waitUntil(message = "the other page") { compose.waitForIdle(); canvas.controller.currentPageIndex.value == 4 }
        assertSame(canvas, left())
        // of another one that is not on screen: it is opened there
        askFor(b.id, null)
        waitFor(b.id)
        askFor(a.id, pages[3])
        waitFor(a.id)
        waitUntil(message = "at the page") { compose.waitForIdle(); left().controller.currentPageIndex.value == 3 }
        assertNull(split.wanted)
    }

    /** What is under the question for another notebook is seen again when somebody asks for it. */
    @Test
    fun askedForWhileAHalfAsks() {
        open(a.id)
        compose.runOnUiThread { split.open(b.id); split.choose(SplitSide.END) }
        waitFor(a.id, b.id)
        askFor(b.id, null)
        waitUntil(message = "the one asked for") { compose.waitForIdle(); split.choosing == null && split.secondActive }
        assertEquals(listOf(a.id, b.id), shown())
        compose.runOnUiThread { split.choose(SplitSide.START) }
        askFor(c.id, null)
        waitFor(c.id)
        assertFalse(split.isSplit)
    }
}
