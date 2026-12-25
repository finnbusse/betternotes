package de.finnbusse.betternotes.feature.editor

import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.SetSquare
import de.finnbusse.betternotes.feature.editor.canvas.SetSquareShape
import de.finnbusse.betternotes.feature.editor.graph.AxisEnd
import de.finnbusse.betternotes.feature.editor.graph.GraphRange
import de.finnbusse.betternotes.feature.editor.graph.PlotArea
import de.finnbusse.betternotes.testing.HandwrittenPage
import de.finnbusse.betternotes.testing.HandwrittenPage.STEP
import de.finnbusse.betternotes.testing.HandwrittenPage.line
import de.finnbusse.betternotes.testing.testContainer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Where the set square, the graph and making room come to lie: beside what is written, beside each other and beside the keyboard. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1280dp-h800dp-land-xhdpi")
internal class WiredPlacesE2ETest : WiredEditorBase() {
    private fun CanvasEditorController.where() = viewport.run { listOf(scale, tx, ty) }
    private fun CanvasEditorController.keyboard(): Rect = graphDesk.taken!!.last()
    private fun CanvasEditorController.handle(end: AxisEnd): Offset = graphs.guest!!.nodes[end.ordinal]

    /** The axes on their page, in pt. */
    private fun CanvasEditorController.axes(): Rect = graphs.session!!.run { PlotArea.of(originX, originY, tickX, tickY, range) }.let { Rect(it.left, it.top, it.right, it.bottom) }

    private fun CanvasEditorController.onScreen(area: Rect): Rect = slot(graphs.pageId!!)!!.let { Rect(toScreenX(it, area.left), toScreenY(it, area.top), toScreenX(it, area.right), toScreenY(it, area.bottom)) }

    /** The strokes of page [page] that lie below [area] (pt). */
    private fun CanvasEditorController.inkBelow(area: Rect, page: Int = 0): Int {
        val handle = page(this, page).handle
        return ids(handle).map { bounds(handle, longArrayOf(it)) }.count { (l, t, r, b) -> l < area.right && r > area.left && t < area.bottom && b > area.top }
    }

    /** All of the axes with their handles is in view and beside everything that floats. */
    private fun assertSeen(c: CanvasEditorController) {
        val all = AxisEnd.entries.map { c.handle(it) }
        val area = Rect(all.minOf { it.x }, all.minOf { it.y }, all.maxOf { it.x }, all.maxOf { it.y })
        val window = Rect(0f, 0f, c.viewport.width.toFloat(), c.viewport.height.toFloat())
        assertEquals("in the window", area, area.intersect(window))
        for (it in c.graphDesk.taken!!) assertFalse("$area below $it", it.overlaps(area))
    }

    private fun putSetSquareAway(c: CanvasEditorController) {
        shapes(c)
        click("Geodreieck")
        assertFalse(c.setSquare.isOn)
        press(listOf(Key.Escape))
        tool(c, Tool.PEN)
    }

    // ---------------------------------------------------------------- the page stays

    /** The line of making room is far down in the window: what it moved reaches to the end of the page, and little of that is seen. */
    @Test
    fun undoingRoomMovesNoPage() {
        val (c, _) = openWritten(which = HandwrittenPage.rows.filter { it <= 23 })
        for (below in listOf(560f, 400f, 600f)) {
            c.view(0, line(10) + 7.8f, below)
            openRoom(c, line(10) + 7.8f)
            pullRoom(c, 2 * STEP)
            rest()
            pause()
            val was = c.where()
            for (step in listOf(c::undo, c::redo, c::undo)) {
                step()
                rest()
                assertEquals("the line $below dp below the upper edge", was, c.where())
            }
        }
    }

    // ---------------------------------------------------------------- the graph and the keyboard

    /** Its handle would lie below the keyboard, out of reach. While the finger holds it the page lies still. */
    @Test
    fun anAxisThatGrowsBelowTheKeyboardComesOutAgain() {
        val c = open()
        openGraph(c, "x")
        val at = c.handle(AxisEnd.RIGHT)
        val was = c.where()
        assertTrue(at.x < c.keyboard().left)
        finger(left(), at.x, at.y, at.x + 190f * c.density, at.y, lift = false)
        rest()
        assertEquals("still below the finger", was, c.where())
        assertTrue("${c.onScreen(c.axes())} is below ${c.keyboard()}", c.onScreen(c.axes()).right > c.keyboard().left)
        hand.send(left(), MotionEvent.ACTION_UP, FINGER, at.x + 190f * c.density to at.y)
        rest()
        assertSeen(c)
        assertTrue("room for its name", c.keyboard().left - c.handle(AxisEnd.RIGHT).x >= 12 * c.density)
        assertEquals("as large as before", was[0], c.where()[0])
        // whoever has laid it there by hand can pull it out as well
        pause()
        capture("graph_grown")
        click("Abbrechen")
        rest()
        assertEquals("back where it was", was, c.where())
    }

    // ---------------------------------------------------------------- where it is free

    /** All that is in view is written on, farther down there is room: the page goes there. */
    @Test
    fun aGraphComesBelowWhatIsWritten() {
        val (c, _) = openWritten(which = HandwrittenPage.rows.filter { it <= 16 })
        c.view()
        openGraph(c)
        capture("graph_below")
        assertEquals("nothing is written there", 0, c.inkBelow(c.axes()))
        assertEquals(GraphRange(-5, 5, -4, 4), c.graphs.session!!.range)
        assertSeen(c)
    }

    /** Between two lines there is only room for a small one, and none farther down. */
    @Test
    fun aGraphBecomesSmallerBeforeItLiesOnWriting() {
        val (c, _) = openWritten(which = HandwrittenPage.rows.filter { it <= 3 || it >= 14 })
        c.view(below = 84f)
        val was = c.where()
        openGraph(c)
        capture("graph_between")
        assertEquals("nothing is written there", 0, c.inkBelow(c.axes()))
        assertNotEquals(GraphRange(-5, 5, -4, 4), c.graphs.session!!.range)
        assertEquals("the page stays", was, c.where())
        assertSeen(c)
    }

    @Test
    fun theSetSquareAndTheGraphLieBesideEachOther() {
        val c = open()
        laySetSquare(c)
        openGraph(c)
        capture("graph_beside_square")
        fun assertApart() {
            val axes = c.onScreen(c.axes())
            assertFalse("$axes is below the glass", c.setSquare.square!!.covers(axes.left, axes.top, axes.right, axes.bottom))
        }
        assertApart()
        click("Abbrechen")
        putSetSquareAway(c)
        // the other way round, on a page that has room for both beside the keyboard once the graph is pushed up
        c.view(scale = 1.05f)
        openGraph(c)
        val axes = c.onScreen(c.axes())
        finger(left(), axes.left + 40f, axes.center.y + 60f, axes.left + 40f, axes.center.y + 60f - 130 * c.density)
        rest()
        laySetSquare(c)
        capture("square_beside_graph")
        assertApart()
    }

    /** Its tip and its edges end some millimetres before a drawing, where that is possible. */
    @Test
    fun theSetSquareTouchesNoDrawing() {
        val c = open()
        c.view(scale = 1.3f)
        laySetSquare(c)
        val (x, y) = c.onGlass(0f, 82f)
        putSetSquareAway(c)
        pen(left(), x - 300f, y, x + 300f, y)
        rest()
        assertEquals(1, strokes(c))
        pause()
        laySetSquare(c)
        val mm = SetSquareShape.PT_PER_MM * c.viewport.scale
        assertFalse("not nearer than 3 mm", c.setSquare.square!!.covers(x - 300f, y - 2.9f * mm, x + 300f, y + 2.9f * mm))
    }

    // ---------------------------------------------------------------- making room beside the keyboard

    @Test
    fun theGripKeepsClearOfTheKeyboard() {
        val (c, _) = openWritten(which = HandwrittenPage.rows.filter { it <= 23 })
        c.view()
        openGraph(c)
        val y = c.toPageY(c.slots[0], c.keyboard().center.y)
        val gap = (0..22).map { line(it) + 7.8f }.minBy { abs(it - y) }
        openRoom(c, gap)
        capture("room_beside_card")
        val grip = c.makeRoom.grip
        assertTrue("${grip.x} is beside ${c.keyboard()}", grip.x < c.keyboard().left - 12 * c.density)
        assertTrue("and near to it", grip.x > c.keyboard().left - 60 * c.density)
        // above the keyboard there is all of the page
        val was = grip.x
        click("Abbrechen")
        rest()
        assertTrue("${grip.x} goes out again", grip.x > was + 100 * c.density)
    }

    // ---------------------------------------------------------------- on another page

    @Test
    fun theSwitchSpeaksOfThePageInView() {
        val (c, _) = openWritten(which = listOf(1, 3))
        laySetSquare(c)
        // turned by thirty degrees
        val (x0, y0) = c.onGlass(-25f, 20f)
        val (x1, y1) = c.onGlass(25f, 20f)
        hand.touch(left(), 0, FINGER, x0, y0)
        hand.touch(left(), 1, FINGER, x1, y1)
        val mx = (x0 + x1) / 2
        val my = (y0 + y1) / 2
        for (i in 1..20) {
            val a = Math.toRadians(1.5 * i)
            val dx = (x1 - mx) * cos(a).toFloat()
            val dy = (x1 - mx) * sin(a).toFloat()
            hand.slide(left(), 0 to (mx - dx to my - dy), 1 to (mx + dx to my + dy))
        }
        hand.lift(1)
        hand.lift(0)
        rest()
        pause()
        val first = c.setSquare.square!!
        val turn = first.pose[2]
        assertEquals(30f, turn, 1f)
        shapes(c)
        compose.onNodeWithText("Geodreieck").assertIsOn()
        press(listOf(Key.Escape))
        c.view(page = 2)
        shapes(c)
        compose.onNodeWithText("Geodreieck").assertIsOff()
        compose.onNodeWithText("Geodreieck").performClick()
        waitUntil(message = "it is here") { c.setSquare.square?.ps === c.slots[2] }
        rest()
        assertTrue(c.setSquare.isOn)
        assertEquals("as it lay there", turn, c.setSquare.square!!.pose[2], 0.01f)
        assertSame("the other one is gone", c.setSquare.square, c.guests.find(SetSquare::class.java))
        capture("square_fetched")
    }

    @Test
    fun theRowOfTheGraphLeadsToTheGraph() {
        val (c, _) = openWritten(which = listOf(1, 3))
        openGraph(c)
        c.view(page = 2)
        shapes(c)
        click("Koordinatensystem")
        waitUntil(message = "the empty axes come here") { c.graphs.pageId == c.slots[2].id }
        rest()
        assertSeen(c)
        assertNull("nothing was thrown away that is worth a word", c.graphs.takeIf { it.canBringBack })
        type("0,5x")
        val session = c.graphs.session
        c.view(page = 0)
        shapes(c)
        click("Koordinatensystem")
        rest()
        assertSame("what was typed stays", session, c.graphs.session)
        assertSeen(c)
        // in view it only closes the menu
        val was = c.where()
        shapes(c)
        click("Koordinatensystem")
        rest()
        assertEquals(was, c.where())
    }

    /** The page has just come into view and is still read from the disk. */
    @Test
    fun aGraphWaitsForItsPage() {
        val goOn = CountDownLatch(1)
        val disk = TestDisk()
        val c = openWritten(pages = 24, container = disk.under(testContainer()), which = listOf(1)).first
        disk.beforeOpen = { goOn.await(30, TimeUnit.SECONDS) }
        compose.runOnUiThread { c.scrollToPage(20, animate = false) }
        assertNull(c.slots[20].engine)
        val begun = c.scope.async(Dispatchers.Main) { c.graphDesk.start(barBottom = 0f, isNarrow = false) }
        compose.waitForIdle()
        assertNull(c.graphs.session)
        goOn.countDown()
        waitUntil(message = "the axes") { c.graphs.session != null }
        assertTrue(runBlocking { begun.await() })
    }
}
