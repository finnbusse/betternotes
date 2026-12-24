package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathEffect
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

/** The line of the lasso grows with the pen, and nothing else about it moves. */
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
        // from now on the screen gives the beat
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(8))
        tools { it.copy(active = Tool.LASSO) }
    }

    private fun down(at: Pt) = h.pen(MotionEvent.ACTION_DOWN, at)

    private fun up(at: Pt) {
        h.pen(MotionEvent.ACTION_UP, at)
        h.advance(100)
    }

    @Test
    fun theDashesLieStill() {
        open()
        down(loop.first())
        for (p in loop.drop(1)) h.pen(MotionEvent.ACTION_MOVE, p)
        val canvas = DashCanvas(h.blank())
        val was = h.renderOverlay()
        repeat(60) {
            h.advance(8)
            h.controller.renderer.drawOverlay(canvas)
        }
        assertTrue("a pen that rests moves nothing", was.sameAs(h.renderOverlay()))
        assertEquals("one effect for all of them", 1, canvas.effects.size)
        // the part of the line that was drawn stays as it is while the line grows
        val half = loop.size / 2
        up(loop.last())
        down(loop.first())
        for (p in loop.subList(1, half)) h.pen(MotionEvent.ACTION_MOVE, p)
        val before = h.renderOverlay()
        for (p in loop.drop(half)) h.pen(MotionEvent.ACTION_MOVE, p)
        val after = h.renderOverlay()
        var ink = 0
        for (x in 140..240) for (dy in -2..2) { // along the first side, away from where the line is closed
            val (px, py) = h.sx(x.toFloat()).toInt() to h.sy(100f + (x - 100f) * 30f / 160f).toInt() + dy
            if (isVisible(after.getPixel(px, py))) ink++
            assertEquals("at $x pt", Color.alpha(before.getPixel(px, py)) / 255f, Color.alpha(after.getPixel(px, py)) / 255f, 0.05f)
        }
        assertTrue("there is a line: $ink", ink > 50)
        up(loop.last())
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
