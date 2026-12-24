package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathEffect
import android.os.SystemClock
import android.view.MotionEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.model.LassoMode
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.testing.Devices
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration
import java.util.Collections
import java.util.IdentityHashMap

/** The dashes of the lasso march by the clock, and a frame of them costs no more than drawing the line. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
internal class LassoLineE2ETest : BackdropCanvas() {
    /** Notes every dash effect a line is drawn with. */
    private class DashCanvas(bitmap: Bitmap) : Canvas(bitmap) {
        val effects: MutableSet<PathEffect> = Collections.newSetFromMap(IdentityHashMap())
        override fun drawPath(path: Path, paint: Paint) {
            paint.pathEffect?.let { effects += it }
            super.drawPath(path, paint)
        }
    }

    private val loop = trace(100f, 100f, 260f, 130f, 240f, 260f, 120f, 240f, step = 8f)

    private fun open() {
        openNotebook(PaperColors.WHITE)
        // from now on the screen gives the beat: the lasso asks for one frame after the other
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(8))
        tools { it.copy(active = Tool.LASSO) }
    }

    /** Starts at a full second, so that the dashes of two lines can be compared. */
    private fun down(at: Pt) {
        h.advance(1000 - SystemClock.uptimeMillis() % 1000)
        h.pen(MotionEvent.ACTION_DOWN, at)
    }

    private fun up(at: Pt) {
        h.pen(MotionEvent.ACTION_UP, at)
        h.advance(100)
    }

    @Test
    fun theSameDashesAreDrawnAgainAndAgain() {
        open()
        down(loop.first())
        for (p in loop.drop(1)) h.pen(MotionEvent.ACTION_MOVE, p)
        val canvas = DashCanvas(h.blank())
        val frames = 600
        repeat(frames) {
            h.advance(if (it % 3 == 0) 9 else 8) // 120 a second
            h.controller.renderer.drawOverlay(canvas)
        }
        up(loop.last())
        assertTrue("${canvas.effects.size} dash effects for $frames frames", canvas.effects.size in 20..80)
    }

    @Test
    fun theDashesMarchByTheClockAndNotByTheFrame() {
        open()
        fun after(ms: Long, frameMs: Long): Bitmap {
            down(loop.first())
            for (p in loop.drop(1)) h.pen(MotionEvent.ACTION_MOVE, p)
            for (t in frameMs..ms step frameMs) { h.advance(frameMs); h.renderOverlay() }
            return h.renderOverlay().also { up(loop.last()) }
        }
        val at60 = after(480, 16)
        assertTrue("as far at 120 Hz as at 60 Hz", at60.sameAs(after(480, 8)))
        assertTrue("and with a frame left out", at60.sameAs(after(480, 160)))
        assertFalse("they do march", at60.sameAs(after(560, 16)))
        // 12 dp in a third of a second: 36 dp/s
        assertTrue("and are back after a second", after(1000, 20).sameAs(after(2000, 20)))
    }

    @Test
    fun theLineIsTheSameHoweverItCameAbout() {
        open()
        for (mode in LassoMode.entries) {
            tools { it.copy(lassoMode = mode) }
            // drawn in one go, one picture at the end
            fun whole(): Bitmap {
                down(loop.first())
                h.pen(MotionEvent.ACTION_MOVE, *loop.drop(1).toTypedArray())
                h.advance(200)
                return h.renderOverlay().also { up(loop.last()) }
            }
            // a frame for every sample; [halfway] something happens
            fun stepwise(halfway: () -> Unit = {}): Bitmap {
                down(loop.first())
                loop.drop(1).forEachIndexed { i, p ->
                    if (i == loop.size / 2) halfway()
                    h.pen(MotionEvent.ACTION_MOVE, p)
                    h.renderOverlay()
                }
                h.advance(200)
                return h.renderOverlay().also { up(loop.last()) }
            }
            val expected = whole()
            assertTrue("$mode: there is a line", h.countPixels(expected, 90f, 90f, 270f, 270f, predicate = ::isVisible) > 200)
            assertTrue("$mode: point by point", expected.sameAs(stepwise()))
            // the page moves and grows under the pen (a side panel slides in)
            val c = h.controller
            val moved = stepwise {
                c.viewport.place(c.viewport.scale * 1.5f, c.pageLeft(h.slot()) + 150f, c.pageTop(h.slot()) + 180f, 500f, 420f)
                c.viewport.clampNow()
                c.onViewportChanged()
            }
            assertFalse("$mode: it moved", expected.sameAs(moved))
            assertEquals("$mode: the line went with the page", 0, differentPixels(whole(), moved, 2))
        }
    }
}
