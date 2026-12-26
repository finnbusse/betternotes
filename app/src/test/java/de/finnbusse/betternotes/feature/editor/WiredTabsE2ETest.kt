package de.finnbusse.betternotes.feature.editor

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.graph.GraphSession.Companion.CENTIMETRE
import de.finnbusse.betternotes.feature.editor.graph.press
import de.finnbusse.betternotes.testing.HandwrittenPage
import de.finnbusse.betternotes.testing.HandwrittenPage.STEP
import de.finnbusse.betternotes.testing.HandwrittenPage.line
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Another tab is chosen while the set square, a graph or the line of making room is on the page: they stay behind, and nothing of them is written. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1280dp-h800dp-land-xhdpi")
internal class WiredTabsE2ETest : WiredEditorBase() {
    private var route by mutableStateOf("")

    /** The editor as the app hosts it: another tab is another notebook on the same screen. */
    private fun host(): CanvasEditorController {
        val split = SplitViewState()
        route = a.id
        show(split) {
            EditorScreen(route, null, onBack = {}, onSwitchDocument = { switched += it; route = it }, split = split)
        }
        rest()
        return left().controller
    }

    private fun arrivedAt(doc: String): CanvasEditorController {
        waitUntil(message = "the other tab") { compose.waitForIdle(); canvases().singleOrNull()?.controller?.docId == doc }
        waitForCanvases(1)
        rest()
        return left().controller
    }

    private fun tab(title: String, doc: String): CanvasEditorController {
        awaitNode(hasText(title) and hasClickAction()).performClick()
        return arrivedAt(doc)
    }

    /** What is on the pages of "Mechanik" as they are on the disk, with nothing left to be written. */
    private fun written(): List<List<String>> {
        runBlocking { assertTrue(app.pageStore.flushAll()) }
        return runBlocking { app.pages.getPages(a.id) }.map { entity ->
            val file = app.files.pageFile(a.id, entity.id)
            if (!file.exists()) return@map emptyList()
            val copy = file.copyTo(File(app.context.cacheDir, "tab-${System.nanoTime()}.bnp"))
            val page = NativeEngine.pageOpen(copy.path)
            picture(page).also { NativeEngine.pageClose(page) }
        }
    }

    /** It is offered where one is then, and comes back with its notebook. */
    @Test
    fun aGraphThatWasTypedComesBackWithItsNotebook() {
        setUp()
        writtenNotebook(2)
        val c = host()
        val before = written()
        fun CanvasEditorController.where() = viewport.run { listOf(scale, tx, ty) }
        val where = c.where()
        openGraph(c, "0,5x")
        assertTrue("the page has made room", abs(where[2] - c.where()[2]) > 20f)
        val kept = c.graphDesk.kept()!!.toList()
        val other = tab("Vokabeln", b.id)
        awaitNode(hasText("Graph verworfen"))
        compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Formeltastatur")).assertDoesNotExist()
        assertNull(other.graphs.session)
        assertEquals(0, everything(other))
        assertEquals("nothing was written", before, written())

        compose.onNodeWithText("Rückgängig").performClick()
        val again = arrivedAt(a.id)
        waitUntil(message = "the graph is back") { again.graphs.session != null }
        rest()
        assertEquals("the same lines at the same place", kept, again.graphDesk.kept()!!.toList())
        compose.onNodeWithText("Graph verworfen").assertDoesNotExist()
        assertFalse("nothing of it is ink yet", again.history.canUndo)
        assertEquals(before, written())

        tapKey("Abbrechen")
        rest()
        val back = again.where()
        for (i in where.indices) assertEquals("the page lies where it was before all of this, $where and $back", where[i], back[i], if (i == 0) 0.001f else 3f)
    }

    /** A finished graph that is open again stays ink on its page, and what was done to it is offered like a new one. */
    @Test
    fun whatWasDoneToAFinishedGraphComesBackWithItsNotebook() {
        setUp()
        val c = host()
        openGraph(c)
        compose.runOnUiThread { c.graphs.session!!.run { press("x² − 3"); moveOrigin(200f, 300f) } }
        rest()
        tapKey("Fertig")
        rest()
        pause()
        val ink = written()
        c.view(0, 200f)
        rest()
        contact(c.toScreenX(c.slots[0], 200f + CENTIMETRE), c.toScreenY(c.slots[0], 300f + 2 * CENTIMETRE), 0f, FINGER)
        pause(400)
        waitUntil(message = "it is open") { c.graphs.session != null }
        rest()
        compose.runOnUiThread { c.graphs.session!!.press("⌫ 1 + 0 , 5 x") }
        rest()
        tab("Vokabeln", b.id)
        awaitNode(hasText("Änderung verworfen"))
        assertEquals("the page has nothing of it", ink, written())

        compose.onNodeWithText("Rückgängig").performClick()
        val again = arrivedAt(a.id)
        waitUntil(message = "it is open again") { again.graphs.session != null }
        rest()
        assertTrue(again.graphs.session!!.isReopened)
        assertEquals(ink, written())
        tapKey("Fertig")
        rest()
        assertNull(again.graphs.session)
        assertFalse("and can be put back", ink == written())
        tapKey("Rückgängig")
        rest()
        assertEquals("in one step", ink, written())
    }

    /** Nobody wants it back: after the snackbar it is gone for good. */
    @Test
    fun aGraphThatIsNotWantedBackIsForgotten() {
        setUp()
        val c = host()
        openGraph(c, "0,5x")
        tab("Vokabeln", b.id)
        awaitNode(hasText("Graph verworfen"))
        compose.mainClock.advanceTimeBy(10_000)
        rest()
        compose.onNodeWithText("Graph verworfen").assertDoesNotExist()
        val again = tab("Mechanik", a.id)
        assertNull(again.graphs.session)
        compose.onNodeWithText("Graph verworfen").assertDoesNotExist()
        assertTrue(written().all { it.isEmpty() })
    }

    /** Less than what anybody types again without a word is not worth one. */
    @Test
    fun aGraphOfTwoSignsIsNotOffered() {
        setUp()
        val c = host()
        openGraph(c, "2x")
        tab("Vokabeln", b.id)
        compose.onNodeWithText("Graph verworfen").assertDoesNotExist()
    }

    /** It was thrown away, and another tab is chosen while that can still be taken back: the offer goes along and leads back. */
    @Test
    fun theOfferToBringAGraphBackGoesAlong() {
        setUp()
        val c = host()
        openGraph(c, "0,5x")
        val kept = c.graphDesk.kept()!!.toList()
        tapKey("Abbrechen")
        awaitNode(hasText("Graph verworfen"))
        val other = tab("Vokabeln", b.id)
        awaitNode(hasText("Graph verworfen"))
        assertNull(other.graphs.session)
        assertTrue(written().all { it.isEmpty() })

        compose.onNodeWithText("Rückgängig").performClick()
        val again = arrivedAt(a.id)
        waitUntil(message = "the graph is back") { again.graphs.session != null }
        rest()
        assertEquals("the same lines at the same place", kept, again.graphDesk.kept()!!.toList())
        compose.onNodeWithText("Graph verworfen").assertDoesNotExist()
        assertTrue(written().all { it.isEmpty() })
    }

    /** The offer had its time before the other tab was chosen: it does not come again. */
    @Test
    fun anOfferThatIsOverStaysBehind() {
        setUp()
        val c = host()
        openGraph(c, "0,5x")
        tapKey("Abbrechen")
        awaitNode(hasText("Graph verworfen"))
        compose.mainClock.advanceTimeBy(10_000)
        rest()
        tab("Vokabeln", b.id)
        compose.onNodeWithText("Graph verworfen").assertDoesNotExist()
        tab("Mechanik", a.id)
        compose.onNodeWithText("Graph verworfen").assertDoesNotExist()
    }

    /** Two lines more fit on the page. */
    @Test
    fun linesThatHangOnTheFingerStayWhereTheyWere() = linesHangOnTheFinger(2)

    /** Five do not: some would have gone to a new page. */
    @Test
    fun linesThatWouldGoToANewPageStayWhereTheyWere() = linesHangOnTheFinger(5)

    private fun linesHangOnTheFinger(pull: Int) {
        setUp()
        writtenNotebook(3, HandwrittenPage.rows.filter { it < 26 })
        val c = host()
        c.view(0, line(12))
        val before = written()
        openRoom(c, line(14) + 7.8f)
        val x = c.makeRoom.grip.x
        val y = c.makeRoom.grip.y
        draw(left(), List(21) { i -> x to y + pull * STEP * c.viewport.scale * i / 20 }, tool = FINGER, lift = false)
        assertTrue("they hang on the finger", c.guests.isHeld && c.pill.isShown)
        // the other hand taps the tab
        val tab = awaitNode(hasText("Vokabeln") and hasClickAction()).fetchSemanticsNode().boundsInWindow.center
        hand.touch(compose.activity.window.decorView, 1, FINGER, tab.x, tab.y)
        hand.lift(1)
        val other = arrivedAt(b.id)
        hand.lift(0)
        rest()
        assertFalse(other.makeRoom.grip.isShown)
        assertEquals("nothing was written", before, written())
        assertEquals("no page has come", 3, runBlocking { app.pages.getPages(a.id) }.size)
        val again = tab("Mechanik", a.id)
        assertFalse(again.makeRoom.grip.isShown)
        assertFalse("there is no step to take back", again.history.canUndo)
        assertEquals(before[0], picture(page(again).handle))
    }

    @Test
    fun theSwitchOfTheSetSquareSaysOffWhenOneComesBack() {
        setUp()
        val c = host()
        laySetSquare(c)
        shapes(c)
        compose.onNodeWithText("Geodreieck").assertIsOn()
        tool(c, Tool.PEN)
        val other = tab("Vokabeln", b.id)
        assertFalse("the other tab has none", other.setSquare.isOn)
        shapes(other)
        compose.onNodeWithText("Geodreieck").assertIsOff()
        tool(other, Tool.PEN)
        val again = tab("Mechanik", a.id)
        assertFalse(again.setSquare.isOn)
        shapes(again)
        compose.onNodeWithText("Geodreieck").assertIsOff()
        // and it can be laid down again
        click("Geodreieck")
        waitUntil(message = "the set square") { again.setSquare.square != null }
    }
}
