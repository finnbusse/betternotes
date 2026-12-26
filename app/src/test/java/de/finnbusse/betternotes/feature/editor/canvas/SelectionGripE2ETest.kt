package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import android.view.MotionEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.testing.Devices
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.hypot

/** A selection stays where it is gripped, and its frame comes and goes with the ink. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
internal class SelectionGripE2ETest : BackdropCanvas() {
    private val sel get() = h.controller.selectionState
    private val c get() = h.controller

    private fun open() {
        openNotebook(PaperColors.WHITE)
        h.stroke(trace(150f, 120f, 300f, 120f, 300f, 220f, 150f, 220f))
        tools { it.copy(active = Tool.LASSO) }
        c.selectAllOnCurrentPage()
        h.advance(3_000) // the hand that held the pen is not taken for a palm any more
    }

    /** Where handle [i] of the frame is on the screen. */
    private fun handle(i: Int): Pair<Float, Float> {
        val x = SelectionGeometry.handleX(i, sel.frame[0], sel.frame[2])
        val y = SelectionGeometry.handleY(i, sel.frame[1], sel.frame[3], 0f)
        val m = Affine.concat(sel.live, sel.frameM, FloatArray(6))
        return h.sx(Affine.mapX(m, x, y)) to h.sy(Affine.mapY(m, x, y))
    }

    @Test
    fun aHandleStaysWhereItIsUnderTheFinger() {
        open()
        for (kind in listOf(PointerKind.FINGER, PointerKind.STYLUS)) {
            for (i in listOf(SelectionGeometry.BOTTOM_RIGHT, SelectionGeometry.TOP_LEFT, SelectionGeometry.RIGHT, SelectionGeometry.BOTTOM)) {
                val (x0, y0) = handle(i)
                // taken beside its middle, well within what a finger hits
                val x = x0 + 9f
                val y = y0 + 9f
                assertEquals(i, sel.hit(x, y))
                h.press(x, y, kind)
                assertEquals("$kind, handle $i: taken", x0, handle(i).first, 0.01f)
                val out = if (i == SelectionGeometry.TOP_LEFT) -1f else 1f
                val slop = c.input.classifier.touchSlop / if (kind == PointerKind.STYLUS) 3f else 1f
                var moved = 0f
                for (step in 1..40) {
                    h.advance(8)
                    val way = step * out
                    h.slide(x + way, y + way)
                    val (hx, hy) = handle(i)
                    val go = if (i == SelectionGeometry.BOTTOM) (hy - y0) * out else (hx - x0) * out
                    assertTrue("$kind, handle $i, $step px: it jumps by ${go - moved}", go - moved in -0.05f..1.6f)
                    if (hypot(way, way) > slop + 1.5f && i != SelectionGeometry.BOTTOM_RIGHT && i != SelectionGeometry.TOP_LEFT) {
                        assertEquals("$kind, handle $i: the finger's way", 1f, go - moved, 0.05f)
                    }
                    moved = go
                }
                assertTrue("it went along", moved > 25f)
                h.lift()
                h.advance(200)
                c.undo()
                c.selectAllOnCurrentPage()
                h.advance(200)
            }
        }
    }

    @Test
    fun aPenThatMeansToMoveIsBelievedSoonerThanAFinger() {
        open()
        val b = c.selection.value!!.bounds
        val slop = c.input.classifier.touchSlop
        for ((kind, moves) in listOf(PointerKind.FINGER to false, PointerKind.STYLUS to true)) {
            h.press(b.center.x, b.center.y, kind)
            h.advance(8)
            h.slide(b.center.x + slop / 2f, b.center.y)
            assertEquals("$kind", moves, !Affine.isIdentity(sel.live))
            h.slide(b.center.x + slop * 4f, b.center.y)
            val gone = c.selection.value!!.bounds.left - b.left
            assertEquals("$kind: as far as it was taken", slop * 4f - if (moves) slop / 3f else slop, gone, 0.1f)
            h.slide(b.center.x, b.center.y)
            h.lift()
            h.advance(100)
            c.undo()
            c.selectAllOnCurrentPage()
            h.advance(200)
        }
    }

    @Test
    fun aCopyAndItsFrameComeTogether() {
        open()
        val blue = 0xFF0000FF.toInt()
        c.colors = c.colors.copy(inkOnLight = blue)
        fun frame(bmp: Bitmap) = h.countPixels(bmp, 0f, 0f, 595f, 380f) { it == blue }
        assertTrue("the frame is seen", frame(h.renderOverlay()) > 100)
        for (copy in listOf(c::duplicateSelection, { c.copySelection(); c.clearSelection(); c.paste(null) })) {
            copy()
            assertTrue("it is selected at once", c.selection.value != null)
            assertEquals("no frame around nothing", 0, frame(h.renderOverlay()))
            waitUntil(message = "the picture of the ink") { h.idle(); sel.isIdle }
            assertTrue("with the ink", frame(h.renderOverlay()) > 100)
        }
        assertEquals(3, h.count(NativeEngine.KIND_STROKE))
    }
}
