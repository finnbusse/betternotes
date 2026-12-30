package de.finnbusse.betternotes.feature.editor

import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.data.paper
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.SetSquare
import de.finnbusse.betternotes.feature.editor.canvas.SetSquareShape
import de.finnbusse.betternotes.feature.editor.canvas.printedLines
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
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Where the set square, the graph and making room come to lie: beside what is written, beside each other and clear of the keyboard. */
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
        val before = c.where()
        openGraph(c, "x")
        val at = c.handle(AxisEnd.BOTTOM)
        val was = c.where()
        assertTrue(at.y < c.keyboard().top)
        val to = at.y + 40f * c.density
        finger(left(), at.x, at.y, at.x, to, lift = false)
        rest()
        assertEquals("still below the finger", was, c.where())
        assertTrue("${c.onScreen(c.axes())} is below ${c.keyboard()}", c.onScreen(c.axes()).bottom > c.keyboard().top - 12 * c.density)
        hand.send(left(), MotionEvent.ACTION_UP, FINGER, at.x to to)
        rest()
        assertEquals(-5, c.graphs.session!!.range.bottom)
        assertSeen(c)
        assertTrue("room for a finger", c.keyboard().top - c.handle(AxisEnd.BOTTOM).y >= 12 * c.density)
        pause()
        capture("graph_grown")
        tapKey("Abbrechen")
        rest()
        assertEquals("back where it was", before, c.where())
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
        val (c, _) = openWritten(which = HandwrittenPage.rows.filter { it <= 3 || it >= 12 })
        c.view(below = 84f)
        openGraph(c)
        capture("graph_between")
        assertEquals("nothing is written there", 0, c.inkBelow(c.axes()))
        assertNotEquals(GraphRange(-5, 5, -4, 4), c.graphs.session!!.range)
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
        tapKey("Abbrechen")
        rest()
        assertNotNull("the glass stays", c.setSquare.square)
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

    /** On a phone that lies down the keyboard stands beside the page. */
    @Test
    @Config(qualifiers = "de-w915dp-h412dp-land-xhdpi")
    fun theGripKeepsClearOfTheKeyboard() {
        val (c, _) = openWritten(which = HandwrittenPage.rows.filter { it in 16..27 })
        c.view(scale = 1.3f)
        openGraph(c)
        // what is written below the graph
        c.view(0, c.axes().bottom - 40f, scale = 1.3f)
        val y = c.toPageY(c.slots[0], c.keyboard().center.y)
        val gap = (16..26).map { line(it) + 7.8f }.minBy { abs(it - y) }
        openRoom(c, gap)
        capture("room_beside_card")
        val grip = c.makeRoom.grip
        assertTrue("${grip.x} is beside ${c.keyboard()}", grip.x < c.keyboard().left - 12 * c.density)
        assertTrue("and near to it", grip.x > c.keyboard().left - 60 * c.density)
        // without it there is all of the page
        val was = grip.x
        tapKey("Abbrechen")
        rest()
        assertTrue("${grip.x} goes out again", grip.x > was + 100 * c.density)
    }

    /** What is not ink yet does not go with the writing: above it no room is made, or that would run into it. Below it there is some. */
    @Test
    fun noRoomIsMadeAboveAGraphThatIsNotInkYet() {
        val (c, _) = openWritten(which = listOf(1, 3, 26))
        openGraph(c, "0,5x")
        fun look(y: Float) = c.makeRoom.look(c.toScreenX(c.slots[0], 330f), c.toScreenY(c.slots[0], y))
        look(c.axes().bottom + 20f)
        waitUntil { c.makeRoom.canOpen }
        look(line(3) + 7.8f)
        rest()
        assertFalse(c.makeRoom.canOpen)
        tapKey("Fertig")
        rest()
        look(line(3) + 7.8f)
        waitUntil(message = "room above the ink") { c.makeRoom.canOpen }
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

    /** The number of the page stands where the grip can come to lie. */
    @Test
    fun nothingLiesOnTheGrip() {
        val (c, _) = openWritten()
        c.view(scale = 0.9f)
        fun number() = compose.onAllNodes(hasText("1 / 3", substring = true)).fetchSemanticsNodes().map { it.boundsInWindow }
        assertEquals("the number is there", 1, number().size)
        openRoom(c, line(20) + 7.8f)
        capture("grip_and_number")
        assertEquals("the grip has the edge for itself", emptyList<Rect>(), number())
        compose.runOnUiThread { c.makeRoom.close() }
        rest()
        assertEquals("and it is there again", 1, number().size)
    }

    // ---------------------------------------------------------------- paper that is changed

    /** The heights (pt) at which what a finger pulls down by [way] px from ([x], [y]) stays for a moment, as [now] says it. */
    private fun rests(c: CanvasEditorController, x: Float, y: Float, way: Int, now: () -> Float): List<Float> {
        val stays = ArrayList<Float>()
        var last = Float.NaN
        var times = 0
        hand.touch(c.host!!, 0, FINGER, x, y)
        for (at in 1..way) {
            hand.slide(c.host!!, 0 to (x to y + at))
            val v = now()
            if (v == last) times++ else {
                if (times >= 3) stays += last
                times = 0
            }
            last = v
        }
        hand.lift(0)
        rest()
        pause()
        return stays
    }

    private fun assertOnLines(what: String, c: CanvasEditorController, stays: List<Float>) {
        val lines = c.slots[0].printedLines
        assertTrue("$what rests on lines: $stays", stays.size >= 2)
        for (v in stays) assertEquals("$what at $v of $stays", 0f, (v - lines.y0) / lines.dy - ((v - lines.y0) / lines.dy).roundToInt(), 0.01f)
    }

    private fun squared(c: CanvasEditorController) {
        runBlocking { app.pages.updatePaper(listOf(c.slots[0].id)) { it.paper().copy(template = PaperTemplate.GRID, spacing = 14.1732f) } }
        waitUntil(message = "the paper") { compose.waitForIdle(); c.slots[0].entity.template == PaperTemplate.GRID }
        rest()
    }

    /** What lies on a page is caught by the lines one sees there, also when they are other ones than when it was laid down. */
    @Test
    fun theGlassKnowsThePaperThatIsThere() {
        val (c, _) = openWritten(which = listOf(1))
        laySetSquare(c)
        fun pull(what: String) {
            val (x, y) = c.onGlass(0f, 12f)
            assertOnLines(what, c, rests(c, x, y, 180) { c.setSquare.square!!.pose[1] })
        }
        pull("on ruled paper")
        squared(c)
        pull("on paper that is squared now")
    }

    @Test
    fun theGraphKnowsThePaperThatIsThere() {
        val (c, _) = openWritten(which = listOf(1))
        openGraph(c, "0,5x")
        fun pull(what: String) {
            val s = c.graphs.session!!
            val x = c.toScreenX(c.slots[0], s.originX + 2.5f * s.tickX)
            val y = c.toScreenY(c.slots[0], s.originY + 2.5f * s.tickY)
            assertOnLines(what, c, rests(c, x, y, 180) { s.originY })
        }
        pull("on ruled paper")
        squared(c)
        pull("on paper that is squared now")
    }

    // ---------------------------------------------------------------- "Fertig"

    /** The page goes back with the keyboard, but not from what was just made; and one that was thrown away is nothing to look at. */
    @Test
    fun theNewGraphIsSeenAfterwards() {
        val (c, _) = openWritten(which = HandwrittenPage.rows.filter { it <= 17 })
        c.view()
        val before = c.where()
        openGraph(c, "0,5x")
        assertNotEquals("the page has made way", before, c.where())
        val area = c.axes()
        tapKey("Abbrechen")
        rest()
        assertEquals("back where it was", before, c.where())
        compose.mainClock.advanceTimeBy(6_000)
        openGraph(c, "0,5x")
        assertEquals(area, c.axes())
        tapKey("Fertig")
        rest()
        capture("graph_is_seen")
        assertNull(c.graphs.session)
        val on = c.slots[0]
        val (top, bottom) = c.toScreenY(on, area.top) to c.toScreenY(on, area.bottom)
        assertTrue("from $top to $bottom of ${c.viewport.height}", top > 72 * c.density && bottom < c.viewport.height)
        assertEquals("as large as before", before[0], c.where()[0], 0.001f)
    }
}
