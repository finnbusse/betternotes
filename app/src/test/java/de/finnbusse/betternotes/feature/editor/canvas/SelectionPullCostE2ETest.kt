package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sun.management.ThreadMXBean
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.testing.Devices
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.lang.management.ManagementFactory

/** What a frame of a pull costs while five hundred strokes hang on the finger. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
internal class SelectionPullCostE2ETest : BackdropCanvas() {
    private val c get() = h.controller

    @Test
    fun aFrameOfAPullCostsTheSameHoweverMuchIsSelected() {
        openNotebook(PaperColors.WHITE)
        // 500 strokes as large as letters
        repeat(500) {
            val x = 60f + it % 25 * 19f
            val y = 60f + it / 25 * 24f
            h.stroke(trace(x, y, x + 5f, y + 10f, x + 11f, y + 2f), gapMs = 1)
        }
        tools { it.copy(active = Tool.LASSO) }
        c.selectAllOnCurrentPage()
        // so long the pen has written; and the hand that held it is not taken for a palm any more
        h.advance(120_000)
        h.renderScreen()
        assertEquals(500, c.selectionState.count)
        val screen = Canvas(Bitmap.createBitmap(h.view.width, h.view.height, Bitmap.Config.ARGB_8888))
        val threads = ManagementFactory.getThreadMXBean() as ThreadMXBean
        val me = Thread.currentThread().threadId()
        val x = h.sx(300f)
        val y = h.sy(300f)
        h.press(x, y)
        fun frame(i: Int) = c.selectionState.drag(x + i % 40, y + i % 60)
        h.slide(x + 40f, y)
        assertTrue("the strokes hang on the finger", c.selectionState.transforming && !Affine.isIdentity(c.selectionState.live))
        repeat(3_000) { frame(it) }
        repeat(60) { c.renderer.drawOverlay(screen) }
        var bytes = threads.getThreadAllocatedBytes(me)
        var time = System.nanoTime()
        repeat(FRAMES) { frame(it) }
        val moves = (System.nanoTime() - time) / 1e3 / FRAMES
        val movesBytes = (threads.getThreadAllocatedBytes(me) - bytes) / FRAMES
        bytes = threads.getThreadAllocatedBytes(me)
        time = System.nanoTime()
        repeat(DRAWN) { c.renderer.drawOverlay(screen) }
        val draws = (System.nanoTime() - time) / 1e3 / DRAWN
        val drawsBytes = (threads.getThreadAllocatedBytes(me) - bytes) / DRAWN
        h.lift()
        h.idle()
        println("PULL 500: a move %.1f us and %d bytes, a picture %.0f us and %d bytes".format(moves, movesBytes, draws, drawsBytes))
        assertTrue("$movesBytes bytes for a move", movesBytes < 400)
        assertTrue("$drawsBytes bytes for a picture", drawsBytes < 400)
    }

    private companion object {
        const val FRAMES = 2_000
        const val DRAWN = 100
    }
}
