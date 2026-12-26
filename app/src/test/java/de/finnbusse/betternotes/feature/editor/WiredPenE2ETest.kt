package de.finnbusse.betternotes.feature.editor

import android.os.Looper
import android.view.MotionEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.SetSquareShape
import de.finnbusse.betternotes.feature.editor.graph.AxisEnd
import de.finnbusse.betternotes.testing.HandwrittenPage
import de.finnbusse.betternotes.testing.HandwrittenPage.STEP
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration

/** What the pen does where a set square, a graph or a page on its way is in the whole editor: it writes, and moves nothing. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1280dp-h800dp-land-xhdpi")
internal class WiredPenE2ETest : WiredEditorBase() {
    private fun CanvasEditorController.pose() = setSquare.square!!.pose.toList()

    /** Does [act] with the pen; what it has written since, one id. */
    private fun CanvasEditorController.written(page: Int = 0, act: () -> Unit): Long {
        val before = ids(page(this, page).handle)
        act()
        rest()
        return (ids(page(this, page).handle) - before.toSet()).single()
    }

    // ---------------------------------------------------------------- the set square

    @Test
    fun aLineRunsAlongEachEdgeWithEachToolThatDraws() {
        val c = open()
        laySetSquare(c)
        val pose = c.pose()
        for (tool in listOf(Tool.PEN, Tool.HIGHLIGHTER, Tool.SHAPE)) {
            tool(c, tool)
            val width = if (tool == Tool.HIGHLIGHTER) c.tools.highlighterWidth else c.tools.pen.width
            for (edge in Edge.entries) {
                val what = "$tool along $edge"
                val id = c.written { draw(left(), c.along(edge, -30f, 30f)) }
                assertStraight(what, c, edge, id, width)
                val (from, _, to, _) = c.against(edge, id)
                assertEquals("$what begins where the pen did", -30f, from, 1.5f + width / SetSquareShape.PT_PER_MM)
                assertEquals("$what ends where the pen did", 30f, to, 1.5f + width / SetSquareShape.PT_PER_MM)
                assertEquals("$what: the glass lies still", pose, c.pose())
                c.undo()
                rest()
                assertFalse("$what was one step", c.history.canUndo)
                assertEquals(0, everything(c))
            }
        }
        for ((edge, tool) in Edge.entries.zip(listOf(Tool.PEN, Tool.HIGHLIGHTER, Tool.SHAPE))) {
            tool(c, tool)
            draw(left(), c.along(edge, -30f, 30f))
        }
        assertEquals(3, everything(c))
        capture("three_edges")
    }

    @Test
    fun anEraserTheLassoTextAndTheLaserPassOverTheGlass() {
        val c = open()
        laySetSquare(c)
        val pose = c.pose()
        // a word under the glass, written across it where no edge is near
        val word = c.written { draw(left(), List(20) { c.onGlass(-10f + it, 25f + if (it % 2 == 0) 0f else 3f) }) }
        val across = listOf(c.onGlass(-20f, -1f), c.onGlass(-12f, 26f), c.onGlass(0f, 26f), c.onGlass(12f, 26f), c.onGlass(20f, -1f))

        tool(c, Tool.LASER)
        draw(left(), across)
        assertEquals(listOf(word), ids(page(c).handle))

        tool(c, Tool.LASSO)
        draw(left(), listOf(c.onGlass(-20f, -2f), c.onGlass(-20f, 35f), c.onGlass(20f, 35f), c.onGlass(20f, -2f), c.onGlass(-19f, -2f)))
        rest()
        assertEquals("caught through the glass", 1, c.selection.value?.count)
        c.clearSelection()
        assertTrue(c.setSquare.isOn)

        tool(c, Tool.TEXT)
        draw(left(), listOf(c.onGlass(-30f, 12f)))
        rest()
        assertTrue("a text begins on the glass as well", c.textEditor.isEditing)
        c.finishTextEditing()
        rest()
        assertEquals("an empty one leaves nothing", listOf(word), ids(page(c).handle))

        tool(c, Tool.ERASER)
        draw(left(), across)
        rest()
        assertEquals("erased through the glass", 0, everything(c))
        assertEquals("none of them has moved it", pose, c.pose())
        c.undo()
        rest()
        assertEquals(listOf(word), ids(page(c).handle))
    }

    @Test
    fun fiveMillimetresBesideTheEdgeThePenIsFree() {
        val c = open()
        // half as large as on paper: on the glass the 3 mm in which it catches are 6 mm of the page
        laySetSquare(c)
        val pose = c.pose()
        val mm = c.viewport.scale * SetSquareShape.PT_PER_MM / (left().resources.displayMetrics.xdpi / 25.4f)
        for (edge in Edge.entries) {
            val id = c.written { draw(left(), c.along(edge, -20f, 20f, out = 5f / mm)) }
            val (_, near, _, far) = c.against(edge, id)
            assertTrue("$edge: it trembles as the hand did, ${far - near} pt", far - near > 6f)
            assertEquals("the glass lies still", pose, c.pose())
            // and on the glass away from its edges as well
            val on = c.written { draw(left(), c.along(edge, -10f, 10f, out = -5f / mm)) }
            c.against(edge, on).let { assertTrue("$edge: ${it[3] - it[1]} pt", it[3] - it[1] > 6f) }
            assertEquals(pose, c.pose())
        }
    }

    /** The first line is still under the pen's hand when the next one begins: ten of them, faster than the pill can be read. */
    @Test
    fun hatchingAlongTheEdgeLosesNoLine() {
        val c = open()
        laySetSquare(c)
        val pose = c.pose()
        repeat(10) { i ->
            draw(left(), c.along(Edge.entries[i % 3], -30f + i, -10f + i, steps = 5))
        }
        rest()
        assertEquals(10, strokes(c))
        assertEquals(pose, c.pose())
        repeat(10) { c.undo() }
        rest()
        assertEquals(0, strokes(c))
        assertFalse(c.history.canUndo)
        repeat(10) { c.redo() }
        rest()
        assertEquals(10, strokes(c))
    }

    // ---------------------------------------------------------------- the graph

    @Test
    fun aHandleIsPulledByThePenAndTheCurveIsWrittenOn() {
        val c = open()
        shapes(c)
        click("Koordinatensystem")
        waitUntil(message = "the keyboard") { c.graphs.session != null }
        rest()
        val s = c.graphs.session!!
        val guest = c.graphs.guest!!
        val range = s.range
        val right = guest.nodes[AxisEnd.RIGHT.ordinal]
        val tick = s.tickX * c.viewport.scale
        draw(left(), List(20) { right.x - 2 * tick * it / 19 to right.y })
        rest()
        assertEquals("two ticks shorter", range.right - 2, s.range.right)
        assertEquals("no other end has moved", listOf(range.left, range.top, range.bottom), listOf(s.range.left, s.range.top, s.range.bottom))
        assertEquals("and nothing is written", 0, everything(c))
        assertFalse(c.history.canUndo)

        val origin = s.originX to s.originY
        val slot = c.slots[0]
        fun at(x: Float, y: Float) = c.toScreenX(slot, s.originX + x * s.tickX) to c.toScreenY(slot, s.originY - y * s.tickY)
        val id = c.written { draw(left(), List(20) { at(-1f + it / 10f, 1f + if (it % 2 == 0) 0f else 0.2f) }) }
        val ink = bounds(page(c).handle, longArrayOf(id))
        assertEquals("where the pen was", s.originX - s.tickX, ink[0], 1.5f)
        assertEquals("the graph lies still", origin, s.originX to s.originY)
        assertEquals("and is still being built", s, c.graphs.session)
        // beside the pen a key takes the hand for a palm
        pause()
        tapKey("Fertig")
        rest()
        assertNull(c.graphs.session)
        assertTrue("what was written is there beside it", id in ids(page(c).handle))
        c.undo()
        rest()
        assertEquals("the graph goes, the stroke stays", listOf(id), ids(page(c).handle))
    }

    // ---------------------------------------------------------------- a page on its way

    @Test
    fun aStrokeInTheMomentANewPageComes() = strokeWhilePagesGlide(0)

    @Test
    fun aStrokeWhileThePagesBehindBeginToGlide() = strokeWhilePagesGlide(2)

    @Test
    fun aStrokeWhileTheyAreHalfWayThere() = strokeWhilePagesGlide(8)

    @Test
    fun aStrokeWhenTheyAreNearlyThere() = strokeWhilePagesGlide(24)

    /**
     * Lines go to a new page, and the pages behind glide down for it. After [frames] frames of that
     * the pen comes, and no page moves under it: they are where they go to at once, and what is
     * written stays where it was written, on the page that is seen there.
     */
    private fun strokeWhilePagesGlide(frames: Int) {
        val (c, _) = openWritten()
        // the end of the first page and the head of the second one are in view
        c.view(0, HandwrittenPage.line(19), scale = 1.2f)
        val second = c.slots[1].id
        openRoom(c, HandwrittenPage.line(20) - 5f)
        pullRoom(c, 3 * STEP, lift = false)
        val before = c.slots.associate { it.id to ids(it.engine!!.handle).size }
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(FRAME_MS))
        val grip = c.makeRoom.grip
        hand.send(left(), MotionEvent.ACTION_UP, FINGER, grip.x to grip.y)
        withoutFrames { c.slots.size == 4 && c.makeRoom.isIdle }
        repeat(frames) { frame() }
        assertTrue("they are on their way", c.makeRoom.pagesMove)
        val x = c.viewport.width / 2f
        val y = c.viewport.height - 120f * c.density
        hand.touch(left(), 0, STYLUS, x, y)
        fun places() = c.slots.map { c.toScreenY(it, 0f) }
        val lie = places()
        val seen = c.slots.single { y >= c.toScreenY(it, 0f) && y < c.toScreenY(it, it.entity.height) }
        assertEquals("the page that has come", 1, seen.index)
        repeat(20) { i ->
            hand.slide(left(), 0 to (x + i * 4f to y))
            frame()
            assertEquals("nothing moves under the pen", lie, places())
        }
        hand.lift(0)
        ShadowChoreographer.setPaused(false)
        pause()
        rest()
        assertEquals("the page behind has gone one on", listOf(3, 2), listOf(c.slots.size - 1, c.slots.first { it.id == second }.index))
        assertEquals("nor afterwards", lie, places())
        val slot = c.slots.first { it.id == seen.id }
        val id = ids(slot.engine!!.handle).max()
        val at = bounds(slot.engine!!.handle, longArrayOf(id))
        assertEquals("it stays where it was written", x, c.toScreenX(slot, at[0]), 6f)
        assertEquals(y, c.toScreenY(slot, at[1]), 6f)
        val total = c.slots.sumOf { it.engine?.let { page -> ids(page.handle).size } ?: 0 }
        assertEquals("nothing else has come or gone", before.values.sum() + 1, total)
        c.undo()
        rest()
        assertFalse("the stroke is the latest step", id in ids(slot.engine!!.handle))
        assertEquals(4, c.slots.size)
    }

    /** Waits for the disk and the database; nothing is drawn and nothing moves meanwhile. */
    private fun withoutFrames(condition: () -> Boolean) {
        val end = System.nanoTime() + 20_000_000_000L
        while (!condition()) {
            check(System.nanoTime() < end) { "it did not come" }
            Thread.sleep(2)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun frame() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(FRAME_MS))

    private companion object {
        const val FRAME_MS = 16L
    }
}
