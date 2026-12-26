package de.finnbusse.betternotes.app

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.model.DocumentType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The page panel is there again as it was left, whatever notebook is opened next, and it is there at once. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1707dp-h971dp-land-hdpi")
class KeptPanelTest : PageFlightTestBase(motion = 1f) {
    private val kept: Boolean get() = runBlocking { app.settings.loaded().pagePanelOpen }

    private fun tapOn(description: String) {
        compose.onAllNodesWithContentDescription(description).onFirst().performClick()
        settle()
    }

    private fun openEditor(name: String) {
        tap(name)
        settle()
        settleUntil("the notebook") { host()?.controller?.slots?.firstOrNull()?.engine != null }
        settle()
    }

    private fun leave() {
        back()
        settle()
        assertEquals("in the library", null, host())
    }

    private fun systemBack() {
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        settle(2)
    }

    /** Where a tool of the panel lies, and with that the panel. */
    private fun panel(): Rect? = compose.onAllNodesWithContentDescription("Auswählen").fetchSemanticsNodes(atLeastOneRootRequired = false).firstOrNull()?.boundsInRoot

    private fun pageAt(): Pair<Float, Float>? = host()?.controller?.let { c -> c.slots.firstOrNull()?.let { c.toScreenX(it, 0f) to c.toScreenX(it, 595f) } }

    @Test
    fun theNextNotebookOpensWithItAsItWasLeft() {
        open()
        openEditor(NAME)
        assertEquals("closed at first", null, panel())
        tapOn("Seiten")
        assertNotNull(panel())
        leave()
        assertTrue("kept for the day the app is started again", kept)
        openEditor(OTHER)
        assertNotNull(panel())
        tapOn("Seiten")
        leave()
        assertFalse(kept)
        openEditor(NAME)
        assertEquals(null, panel())
    }

    @Test
    fun itIsThereFromTheFirstFrameAndThePageDoesNotMove() {
        open()
        runBlocking { app.settings.update { it.copy(pagePanelOpen = true, pagePanelExpanded = true) } }
        settle()
        compose.mainClock.autoAdvance = false
        tap(NAME)
        val panels = ArrayList<Rect>()
        val pages = ArrayList<Pair<Float, Float>>()
        repeat(60) {
            play(1)
            if (host() != null) panels += checkNotNull(panel()) { "frame $it has no panel" }
            pageAt()?.let(pages::add)
        }
        settle()
        assertTrue(panels.size > 20 && pages.size > 20)
        assertEquals("it stands still", setOf(panel()), panels.toSet())
        assertEquals("so does the page", setOf(pageAt()), pages.toSet())
        assertTrue("beside it", pageAt()!!.second < panel()!!.left)
    }

    /** What is written first on a whiteboard goes around its middle, and that is not under the panel. */
    @Test
    fun aNewWhiteboardHasItsMiddleBesideThePanel() {
        open()
        runBlocking {
            app.settings.update { it.copy(pagePanelOpen = true, pagePanelExpanded = true) }
            app.library.createDocument(DocumentType.WHITEBOARD, BOARD)
        }
        settleUntil("its card") { shown(BOARD) }
        openEditor(BOARD)
        val c = host()!!.controller
        val panel = checkNotNull(compose.onAllNodesWithContentDescription("Als Leiste anzeigen").fetchSemanticsNodes().firstOrNull()) { "the panel is wide" }
        val middle = c.viewport.tx
        assertEquals("in the middle of what is free", c.viewport.focusX, middle, 1f)
        assertTrue("$middle", middle < panel.boundsInRoot.left - c.viewport.padRight / 2f)
    }

    @Test
    fun aFoldedToolbarIsUnfoldedTheNextTime() {
        open()
        openEditor(NAME)
        tapOn("Seiten")
        tapOn("Werkzeugleiste einklappen (ziehen zum Verschieben)")
        leave()
        openEditor(NAME)
        assertNotNull(panel())
        assertTrue(compose.onAllNodesWithContentDescription("Werkzeugleiste einklappen (ziehen zum Verschieben)").fetchSemanticsNodes().isNotEmpty())
    }

    /** Back closes the panel and then the notebook: on that way nobody has said that it shall be closed. */
    @Test
    fun whoGoesBackFindsItAgain() {
        open()
        openEditor(NAME)
        tapOn("Seiten")
        systemBack()
        assertEquals("the first step closes it", null, panel())
        assertNotNull(host())
        systemBack()
        settle()
        assertEquals("the second one leaves", null, host())
        assertTrue(kept)
        openEditor(NAME)
        assertNotNull(panel())
    }

    @Test
    fun whoStaysAfterBackHasClosedIt() {
        open()
        openEditor(NAME)
        tapOn("Seiten")
        systemBack()
        compose.mainClock.advanceTimeBy(2_500)
        settle()
        assertFalse(kept)
        tapOn("Seiten")
        assertTrue(kept)
        // opened again in the meantime
        systemBack()
        tapOn("Seiten")
        compose.mainClock.advanceTimeBy(2_500)
        settle()
        assertTrue(kept)
    }

    @Test
    @Config(qualifiers = "de-w412dp-h915dp-port-xhdpi")
    fun aPhoneStartsWithoutItAndSaysNothingAboutIt() {
        open()
        runBlocking { app.settings.update { it.copy(pagePanelOpen = true) } }
        settle()
        openEditor(NAME)
        assertEquals(null, panel())
        tapOn("Mehr")
        compose.onAllNodesWithText("Seiten").onFirst().performClick()
        settle()
        assertNotNull("as a sheet", panel())
        assertTrue(kept)
    }

    private companion object {
        const val BOARD = "Ideen"
    }
}
