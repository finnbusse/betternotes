package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.model.LaserMode
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.testing.Devices
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

/** The canvas is redrawn when something on it changes, and only then: what fades ends, and nobody runs on unseen. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
internal class OverlayFramesE2ETest : BackdropCanvas() {
    private val overlay: View get() = h.view.getChildAt(1)
    private val picture by lazy { h.blank() }

    /** The next frame of the screen: true when the overlay was drawn again for it. */
    private fun frame(): Boolean {
        if (!overlay.isDirty) return false
        picture.eraseColor(0)
        overlay.draw(Canvas(picture))
        return true
    }

    private fun ink(bmp: Bitmap = picture): Int {
        val all = IntArray(bmp.width * bmp.height)
        bmp.getPixels(all, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        return all.count { it ushr 24 > 0 }
    }

    /** How often the main thread is woken in [ms], frame by frame; [each] runs after every frame. */
    private fun wakeUps(ms: Long, each: () -> Unit = {}): Int {
        val looper = shadowOf(Looper.getMainLooper())
        var n = 0
        for (i in 0 until ms / FRAME_MS) {
            ShadowSystemClock.advanceBy(FRAME)
            while (!looper.isIdle) {
                looper.runOneTask()
                n++
            }
            each()
        }
        return n
    }

    /** What stopping the activity does to its window (`ActivityThread.updateVisibility`). */
    private fun show(visible: Boolean) {
        h.activity.window.decorView.visibility = if (visible) View.VISIBLE else View.INVISIBLE
        wakeUps(FRAME_MS * 5)
    }

    private fun open() {
        openNotebook(PaperColors.WHITE)
        h.renderPages()
        // from now on the screen gives the beat, 60 times a second
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(FRAME)
        wakeUps(20_000) // whatever opening a notebook leaves to do
        frame()
    }

    // ------------------------------------------------------------------ the frame loop

    @Test
    fun nothingIsAnimatedInAWindowNobodySees() {
        open()
        for (mode in LaserMode.entries) {
            tools { it.copy(active = Tool.LASER, laserMode = mode) }
            h.stroke(trace(100f, 100f, 300f, 200f))
            assertTrue("$mode: the trail fades", h.controller.input.overlayAnimating())
            show(false)
            // 45 minutes of a recording with the screen off
            val n = wakeUps(HIDDEN_MS)
            assertTrue("$mode, hidden: $n wake-ups", n < 20)
            show(true)
            assertFalse("$mode: gone", h.controller.input.overlayAnimating())
        }
        // the pen still points while the window goes away
        h.stroke(trace(100f, 100f, 300f, 200f), during = {
            show(false)
            wakeUps(5_000)
            val n = wakeUps(1_000)
            assertTrue("pen down, hidden: $n wake-ups", n < 20)
            show(true)
        })
        // a search hit
        wakeUps(5_000)
        h.controller.flashRegions(h.slot().id, listOf(RectF(100f, 100f, 200f, 120f)))
        show(false)
        val n = wakeUps(HIDDEN_MS)
        assertTrue("flash, hidden: $n wake-ups", n < 20)
        show(true)
        assertTrue("forgotten", h.controller.flashes.isEmpty())
    }

    @Test
    fun whatFadesOutEndsOnTimeAndLeavesNothingBehind() {
        open()
        // drawn at every frame until it is gone, then once without it, then never again
        for (mode in LaserMode.entries) {
            tools { it.copy(active = Tool.LASER, laserMode = mode) }
            frame()
            h.stroke(trace(100f, 100f, 300f, 200f))
            val start = SystemClock.uptimeMillis()
            var last = start
            var frames = 0
            wakeUps(5_000) {
                if (!frame()) return@wakeUps
                frames++
                if (ink() > 0) last = SystemClock.uptimeMillis()
            }
            val lasted = last - start
            assertTrue("$mode is seen for $lasted ms", lasted in CanvasInput.LASER_FADE_MS - 100..CanvasInput.LASER_FADE_MS)
            assertTrue("$mode: $frames frames", frames in 38..48)
            assertEquals("$mode is gone", 0, ink())
        }
        // a pen that keeps pointing at one place: the dot stays without being drawn again and again
        tools { it.copy(active = Tool.LASER, laserMode = LaserMode.DOT) }
        h.stroke(trace(100f, 100f, 300f, 200f), during = {
            wakeUps(2_000) { frame() }
            assertTrue("the dot is there", ink() > 0)
            var frames = 0
            wakeUps(5_000) { if (frame()) frames++ }
            assertEquals("held still", 0, frames)
        })
        wakeUps(2_000) { frame() }
        assertEquals("the dot is gone", 0, ink())

        h.controller.flashRegions(h.slot().id, listOf(RectF(100f, 100f, 200f, 120f)))
        val start = SystemClock.uptimeMillis()
        var last = start
        wakeUps(5_000) { if (frame() && ink() > 0) last = SystemClock.uptimeMillis() }
        assertTrue("a flash is seen for ${last - start} ms", last - start in CanvasInput.FLASH_MS - 100..CanvasInput.FLASH_MS)
        assertEquals(0, ink())
        assertEquals("nothing left to do", 0, wakeUps(HIDDEN_MS))
    }

    @Test
    fun aPenThatRestsWithTheLassoAsksForNoFrames() {
        open()
        tools { it.copy(active = Tool.LASSO) }
        h.stroke(trace(100f, 100f, 300f, 200f, 120f, 240f), during = {
            wakeUps(1_000) { frame() }
            assertTrue("the line is there", ink() > 0)
            var frames = 0
            val n = wakeUps(5_000) { if (frame()) frames++ }
            assertEquals("held still", 0, frames)
            assertFalse(h.controller.input.overlayAnimating())
            assertTrue("only the clock for a long press goes on: $n wake-ups", n <= 55)
        })
        wakeUps(1_000) { frame() }
        assertEquals("and gone with the pen", 0, ink())
    }

    /** Frames of the overlay or the pages, and wake-ups of the main thread, in a minute in which nobody touches what lies on the page. */
    private fun assertRests(what: String) {
        val pages = h.view.getChildAt(0)
        // springs, pictures made beside the main thread, a pill that is read
        repeat(10) {
            Thread.sleep(20)
            wakeUps(1_000) { frame(); pages.draw(Canvas(picture)) }
        }
        var frames = 0
        val n = wakeUps(60_000) {
            if (frame()) frames++
            if (pages.isDirty) frames++
        }
        assertEquals("$what: frames and wake-ups", listOf(0, 0), listOf(frames, n))
        assertTrue("$what is there", ink() > 1_000)
    }

    private fun await(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 20_000
        while (!condition()) {
            check(System.currentTimeMillis() < end) { "not there: $what" }
            Thread.sleep(2)
            wakeUps(FRAME_MS)
        }
    }

    @Test
    fun whatLiesOnThePageAndIsNotTouchedAsksForNoFrames() {
        open()
        val c = h.controller
        for (y in listOf(150f, 300f)) h.stroke(trace(100f, y, 400f, y + 4f))
        wakeUps(5_000) { frame() }

        c.setSquare.set(true)
        await("the set square") { c.setSquare.square != null }
        assertRests("the set square")
        // it was moved, turned and let go
        val square = c.setSquare.square!!
        square.turnBy(20)
        assertTrue("it turns", wakeUps(200) > 0)
        assertRests("the set square, turned")
        c.setSquare.putAway()
        wakeUps(2_000) { frame() }

        c.makeRoom.look(c.toScreenX(h.slot(), 250f), c.toScreenY(h.slot(), 225f))
        await("a gap") { c.makeRoom.canOpen }
        assertTrue(c.makeRoom.open())
        await("the line") { c.makeRoom.isIdle }
        assertRests("the line of making room")
        c.setSquare.set(true)
        await("the set square") { c.setSquare.square != null }
        assertRests("both")
    }

    // ------------------------------------------------------------------ hover

    private fun hover(x: Float, y: Float, button: Boolean = false, action: Int = MotionEvent.ACTION_HOVER_MOVE) {
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS })
        val at = arrayOf(MotionEvent.PointerCoords().apply { this.x = x; this.y = y })
        val t = SystemClock.uptimeMillis()
        val e = MotionEvent.obtain(t, t, action, 1, props, at, 0, if (button) MotionEvent.BUTTON_STYLUS_PRIMARY else 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
        h.view.dispatchGenericMotionEvent(e)
        e.recycle()
    }

    /** Frames drawn while the pen hovers along [points], one event per frame. */
    private fun hovering(points: List<Pair<Float, Float>>): Int = points.count { (x, y) -> hover(x, y); frame() }

    @Test
    fun aHoveringPenRedrawsOnlyACursorThatChanged() {
        open()
        val way = (0 until 100).map { 200f + it * 3f to 300f + it }
        for (tool in listOf(Tool.LASSO, Tool.TEXT, Tool.PAN, Tool.LASER)) {
            tools { it.copy(active = tool) }
            frame()
            assertEquals("$tool has no cursor", 0, hovering(way))
        }
        tools { it.copy(active = Tool.PEN) }
        frame()
        assertEquals("the cursor follows the pen", way.size, hovering(way))
        assertTrue(ink() > 0)
        assertEquals("held still", 0, hovering(List(100) { way.last() }))
        val (x, y) = way.last()
        assertEquals("the hand trembles", 0, hovering(List(100) { x + (it % 3) * 0.2f to y }))
        // slower than half a pixel per event the cursor still keeps up
        val creeping = hovering(List(100) { x + it * 0.1f to y })
        assertTrue("$creeping frames for 10 px", creeping in 15..20)

        hover(x + 9.9f, y, button = true)
        assertTrue("the eraser of the button is shown", frame())
        hover(x + 9.9f, y)
        assertTrue("and the pen again", frame())
        hover(x + 9.9f, y, action = MotionEvent.ACTION_HOVER_EXIT)
        assertTrue("the cursor leaves with the pen", frame())
        assertEquals(0, ink())
        hover(x + 9.9f, y)
        assertTrue("and comes back at the same place", frame())
        assertTrue(ink() > 0)
        // a tool chosen while the pen hovers
        tools { it.copy(active = Tool.LASSO) }
        frame()
        hover(x + 9.9f, y)
        assertTrue("its cursor goes", frame())
        assertEquals(0, ink())
    }

    private companion object {
        const val FRAME_MS = 16L
        val FRAME: Duration = Duration.ofMillis(FRAME_MS)
        const val HIDDEN_MS = 45 * 60_000L
    }
}
