package de.finnbusse.betternotes.feature.editor

import android.os.Looper
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.PenConfig
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.editor.canvas.CanvasHostView
import de.finnbusse.betternotes.feature.editor.canvas.PenHand
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.HandLettering
import de.finnbusse.betternotes.testing.RealInk
import java.time.Duration
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

/** What the pen has encircled in one half is pulled over the divider into the other one, without the pen being lifted. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-${Devices.TABLET}")
internal class SplitPenPullE2ETest : SplitMotionBase() {
    private var n = 0
    private var pen = Offset.Zero
    private val w get() = HandLettering.width("Kraft", 13f)

    private fun two(second: () -> String, more: () -> Unit = {}) {
        open(SplitViewState()) {
            RealInk.fill(app, a.id, runBlocking { app.pages.getFirstPage(a.id)!!.id }) { page -> n = PenHand.write(page, "Kraft", 200f, 320f, 13f).size }
            more()
        }
        act { open(second()) }
        rest()
        compose.runOnUiThread { canvases()[0].controller.updateTools { it.copy(active = Tool.PEN).withPen(PenConfig(0xFF1F1F1F.toInt(), 1.4f)) } }
        rest()
    }

    @After
    fun time() = ShadowChoreographer.setPaused(false)

    private fun frames(count: Int, ms: Long = 16) = repeat(count) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        compose.mainClock.advanceTimeByFrame()
    }

    private fun at(view: CanvasHostView, x: Float, y: Float, index: Int = 0): Offset {
        val c = view.controller
        return placeOf(view).topLeft + Offset(c.toScreenX(c.slots[index], x), c.toScreenY(c.slots[index], y))
    }

    private fun move(to: Offset) {
        pen = to
        touch(MotionEvent.ACTION_MOVE, to.x, to.y, MotionEvent.TOOL_TYPE_STYLUS)
    }

    private fun encircle(view: CanvasHostView) {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(8))
        val e = PenHand.ellipse(188f, 292f, 212f + w, 332f)
        pen = at(view, e[0].x, e[0].y)
        touch(MotionEvent.ACTION_DOWN, pen.x, pen.y, MotionEvent.TOOL_TYPE_STYLUS)
        for (p in e.drop(1)) { frames(1, 8); move(at(view, p.x, p.y)) }
        frames(140, 8)
        assertEquals("caught", n, view.controller.selectionState.count)
        assertTrue(view.controller.input.isBusy)
    }

    private fun pull(to: Offset, steps: Int = 24) {
        val from = pen
        for (i in 1..steps) { move(from + (to - from) * (i / steps.toFloat())); frames(1, 8) }
    }

    private fun lift(action: Int = MotionEvent.ACTION_UP) {
        touch(action, pen.x, pen.y, MotionEvent.TOOL_TYPE_STYLUS)
        arrived()
    }

    private fun arrived() {
        val end = System.nanoTime() + 20_000_000_000
        while (canvases().any { it.controller.travel.isSeen || it.controller.makeRoom.isBusy }) {
            assertTrue("it has arrived", System.nanoTime() < end)
            frames(1)
            Thread.sleep(2)
        }
        frames(60)
        ShadowChoreographer.setPaused(false)
        frames(2)
        rest()
    }

    private fun counts() = canvases().map { v -> v.controller.slots.map { NativeEngine.pageElementCount(v.controller.loadNow(it)!!.handle, NativeEngine.KIND_ALL) } }
    private fun undo(view: CanvasHostView) { compose.runOnUiThread { view.controller.undo() }; arrived() }
    private fun redo(view: CanvasHostView) { compose.runOnUiThread { view.controller.redo() }; arrived() }

    /** A copy: here nothing was done, and the line has done what it was drawn for. */
    @Test
    fun intoAnotherNotebook() {
        two({ b.id })
        val (left, right) = canvases()
        encircle(left)
        pull(at(right, 330f, 420f))
        assertSame(right.controller, left.controller.travel.over)
        lift()
        assertEquals("one here, one there", listOf(listOf(n), listOf(n)), counts())
        assertFalse("there is nothing to take back here", left.controller.canUndo.value)
        undo(left)
        assertEquals("and no line comes", listOf(listOf(n), listOf(n)), counts())
        undo(right)
        assertEquals(listOf(listOf(n), listOf(0)), counts())
        redo(right)
        assertEquals(listOf(listOf(n), listOf(n)), counts())
    }

    private fun sameNotebook(message: String, toPage: Int, second: Boolean) {
        two({ a.id }, more = { runBlocking { app.pages.addPage(a.id) } })
        val (left, right) = canvases()
        if (toPage == 1) { compose.runOnUiThread { right.controller.scrollToPage(1, animate = false) }; rest() }
        encircle(left)
        pull(at(right, 330f, 420f, toPage))
        lift()
        val moved = if (toPage == 1) listOf(0, n) else listOf(n, 0)
        assertEquals(message, listOf(moved, moved), counts())
        assertFalse("$message: no line", left.controller.input.holdsLoop || right.controller.input.holdsLoop)
        val by = if (second) right else left
        undo(by)
        assertEquals("$message undone", listOf(listOf(n, 0), listOf(n, 0)), counts())
        redo(by)
        assertEquals("$message again", listOf(moved, moved), counts())
        undo(if (second) left else right)
        assertEquals("$message undone in the other half", listOf(listOf(n, 0), listOf(n, 0)), counts())
        assertFalse("$message: nothing older", left.controller.canUndo.value)
    }

    @Test fun toAnotherPageOfTheSameNotebook() = sameNotebook("another page", 1, second = true)

    @Test fun toAnotherPageAndUndoneOnTheLeft() = sameNotebook("another page, left", 1, second = false)

    @Test fun toTheSamePageInTheOtherHalf() = sameNotebook("same page", 0, second = true)

    @Test
    fun theSystemTakesThePenOverTheOtherHalf() {
        two({ b.id })
        val (left, _) = canvases()
        encircle(left)
        pull(at(canvases()[1], 330f, 420f))
        lift(MotionEvent.ACTION_CANCEL)
        assertEquals(listOf(listOf(n), listOf(0)), counts())
        assertEquals(n, left.controller.selectionState.count)
        assertTrue(left.controller.input.holdsLoop)
        undo(left)
        assertEquals("the line is ink", listOf(listOf(n + 1), listOf(0)), counts())
        undo(left)
        assertEquals("as it was drawn", listOf(listOf(n + 1), listOf(0)), counts())
        undo(left)
        assertEquals(listOf(listOf(n), listOf(0)), counts())
    }

    @Test
    fun undoWhileItHangsOverTheOtherHalf() {
        two({ a.id }, more = { runBlocking { app.pages.addPage(a.id) } })
        val (left, right) = canvases()
        encircle(left)
        pull(at(right, 330f, 420f))
        // a finger presses undo in the other half meanwhile
        compose.runOnUiThread { right.controller.undo() }
        frames(10)
        pull(at(right, 300f, 300f), steps = 6)
        lift()
        assertEquals(counts()[0], counts()[1])
        assertTrue("nothing is lost, and nothing is there twice", counts()[0].sum() in n..n + 1)
        undo(left); undo(right)
        assertEquals(listOf(listOf(n, 0), listOf(n, 0)), counts())
    }
}
