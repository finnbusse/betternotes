package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PenConfig
import de.finnbusse.betternotes.core.model.PenStyle
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.testing.Backdrops
import de.finnbusse.betternotes.testing.Devices
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.sin

/**
 * Wet ink costs what it covers: its layers are as large as the ink, not as the page, and nothing
 * of it is cut off for that. It looks like the tiles that replace it.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
internal class WetInkE2ETest : BackdropCanvas() {
    /** Every way wet ink is drawn. [split]: across the edge of an image it has two colours. */
    private enum class Ink(val layered: Boolean, val split: Boolean = false) {
        FOUNTAIN(false), BALLPOINT(false), FELT(false), PENCIL(true), TRANSLUCENT(true), HIGHLIGHTER(true),
        TWO_TONE(true, split = true), PENCIL_TWO_TONE(true, split = true), HIGHLIGHTER_ON_AN_EDGE(true, split = true),
    }

    private fun take(ink: Ink) = tools {
        val pen = it.copy(active = Tool.PEN, holdToShape = false, highlighterStraighten = false)
        when (ink) {
            Ink.FOUNTAIN -> pen.copy(penStyle = PenStyle.FOUNTAIN).withPen(PenConfig(0xFF1A237E.toInt(), 3f))
            Ink.BALLPOINT -> pen.copy(penStyle = PenStyle.BALLPOINT).withPen(PenConfig(black, 1.2f))
            Ink.FELT -> pen.copy(penStyle = PenStyle.FELT).withPen(PenConfig(0xFFB3261E.toInt(), 6f))
            Ink.TWO_TONE -> pen.copy(penStyle = PenStyle.FELT).withPen(PenConfig(black, 4f))
            Ink.TRANSLUCENT -> pen.copy(penStyle = PenStyle.FELT).withPen(PenConfig(0x80B3261E.toInt(), 6f))
            Ink.PENCIL, Ink.PENCIL_TWO_TONE -> pen.copy(penStyle = PenStyle.PENCIL).withPen(PenConfig(black, 3f))
            Ink.HIGHLIGHTER, Ink.HIGHLIGHTER_ON_AN_EDGE -> pen.copy(active = Tool.HIGHLIGHTER)
        }
    }

    /** Looks at the page point ([x], [y]) with [scale] px per pt. */
    private fun look(scale: Float, x: Float, y: Float) {
        val c = h.controller
        c.viewport.place(scale, c.pageLeft(h.slot()) + x, c.pageTop(h.slot()) + y, h.view.width / 2f, h.view.height / 2f)
        c.onViewportChanged()
        c.onViewportSettled()
        h.idle()
    }

    /** Joined-up writing from ([x], [y]), [letters] of about 8 pt. */
    private fun word(x: Float, y: Float, letters: Int = 5): List<Pt> =
        (0..letters * 8).map { i -> Pt(x + i * 1.2f, y + 5f * sin(i * 0.8f), 0.4f + 0.3f * sin(i * 0.3f), tilt = 0.4f) }

    private fun visiblePagePixels(index: Int = 0): Long {
        val w = minOf(h.sx(595f, index), h.view.width.toFloat()) - maxOf(h.sx(0f, index), 0f)
        val height = minOf(h.sy(842f, index), h.view.height.toFloat()) - maxOf(h.sy(0f, index), 0f)
        return w.toLong() * height.toLong()
    }

    private fun count(): CountingCanvas = CountingCanvas(h.blank()).also { h.controller.renderer.drawOverlay(it) }

    // ------------------------------------------------------------------ what it costs

    @Test
    fun aLayerIsAsLargeAsTheInkInIt() {
        openNotebook(PaperColors.INK)
        image("sheet.png", Backdrops.worksheet(), 200f, 120f, 330f, 230f)
        val page = visiblePagePixels()
        for ((row, ink) in Ink.entries.withIndex()) {
            take(ink)
            h.renderPages()
            var cost: CountingCanvas? = null
            h.stroke(word(if (ink.split) 180f else 40f, 140f + 14f * row), during = { cost = count() })
            val c = cost!!
            assertEquals("$ink opens a layer", ink.layered, c.layers > 0)
            assertTrue("$ink: layers of ${c.layerPixels} px for a word, the page has $page", c.layerPixels < page / 100)
            assertTrue("$ink: ${c.filledPixels} px filled for a word", c.filledPixels < page / 100)
        }
        // finished strokes that wait for their tiles
        h.renderPages()
        take(Ink.PENCIL)
        repeat(3) { h.stroke(word(40f + 60f * it, 300f)) }
        val waiting = count()
        assertEquals(3, waiting.layers)
        assertTrue("${waiting.layerPixels} px for three words that wait", waiting.layerPixels < page / 100 * 3)
    }

    @Test
    fun inkOnAPageStillLoadingTakesNoLayerOfItsSizeEither() {
        val gate = CountDownLatch(1)
        openNotebook(PaperColors.WHITE)
        runBlocking { repeat(6) { app.pages.addPage(docId) } }
        waitUntil(message = "pages") { h.controller.slots.size == 7 }
        try {
            h.controller.beforeAcquire = { gate.await(20, TimeUnit.SECONDS) }
            h.controller.scrollToPage(5, animate = false)
            take(Ink.HIGHLIGHTER)
            var live: CountingCanvas? = null
            val top = h.controller.toPageY(h.slot(5), 100f)
            h.stroke(word(60f, top), index = 5, during = { live = count() })
            assertEquals(null, h.slot(5).engine)
            val page = visiblePagePixels(5)
            for ((what, c) in listOf("under the pen" to live!!, "waiting" to count())) {
                assertEquals(what, 1, c.layers)
                assertTrue("$what: ${c.layerPixels} px", c.layerPixels < page / 100)
            }
            assertSameInk("a gesture that waits for its page")
        } finally {
            gate.countDown()
        }
    }

    // ------------------------------------------------------------------ nothing is cut off

    /**
     * The overlay is the same picture as with layers of the size of the page. Smoothed edges may
     * differ by [EDGE]: how a path is smoothed depends a little on where its layer begins.
     */
    private fun assertSameInk(what: String) {
        val limited = h.renderOverlay()
        val whole = h.blank().also { h.controller.renderer.drawOverlay(WholePageLayers(it)) }
        val a = IntArray(limited.width * limited.height)
        val b = IntArray(a.size)
        limited.getPixels(a, 0, limited.width, 0, 0, limited.width, limited.height)
        whole.getPixels(b, 0, whole.width, 0, 0, whole.width, whole.height)
        var ink = 0
        var different = 0
        for (i in a.indices) {
            if (b[i] != 0) ink++
            if (a[i] == b[i]) continue
            val p = Color.alpha(a[i])
            val q = Color.alpha(b[i])
            val far = abs(p - q) > EDGE || listOf(Color.red(a[i]) * p - Color.red(b[i]) * q, Color.green(a[i]) * p - Color.green(b[i]) * q, Color.blue(a[i]) * p - Color.blue(b[i]) * q)
                .any { abs(it) > EDGE * 255 }
            if (far) different++
        }
        assertTrue("$what: there is ink", ink > 5)
        if (different == 0) return
        saveForInspection(limited, "wet_limited")
        saveForInspection(whole, "wet_whole")
        throw AssertionError("$what: $different pixels are different (wet_limited.png, wet_whole.png)")
    }

    @Test
    fun noInkIsCutOffAtTheEdgeOfALayer() {
        configure(app, { it.copy(motionPrediction = true) })
        openNotebook(PaperColors.INK)
        image("sheet.png", Backdrops.worksheet(), 200f, 120f, 330f, 230f)
        for (scale in listOf(0.6f, 1f, 2.37f, 8f)) for (ink in Ink.entries) {
            take(ink)
            val x = if (ink.split) 196f else 60f
            look(scale, x, 200f)
            // the predicted tip lies far outside of what has been written, in each direction
            for ((dx, dy) in listOf(0f to 0f, 90f to 40f, -120f to -30f)) {
                StraightAhead(h, dx, dy).install()
                h.stroke(word(x, 200f, letters = 2), during = { assertSameInk("$ink at $scale, $dx/$dy px ahead") })
            }
            // over the edge of the page, and a dot
            look(scale, 0f, 400f)
            StraightAhead(h, -60f, 0f).install()
            h.stroke(trace(12f, 396f, 2f, 402f, step = 1f), during = { assertSameInk("$ink at $scale over the page edge") })
            h.stroke(listOf(Pt(20f, 410f)), during = { assertSameInk("$ink at $scale, a dot") })
            assertSameInk("$ink at $scale, finished")
            h.renderPages()
        }
    }

    // ------------------------------------------------------------------ wet and dry

    /**
     * Pixels in the page area where one picture shows ink ([wet] or [dry] against [paper]) and the
     * other has none within a pixel of it.
     */
    private fun lost(paper: Bitmap, wet: Bitmap, dry: Bitmap, l: Float, t: Float, r: Float, b: Float): Pair<Int, Int> {
        val x0 = h.sx(l).toInt().coerceIn(1, paper.width - 2)
        val x1 = h.sx(r).toInt().coerceIn(1, paper.width - 2)
        val y0 = h.sy(t).toInt().coerceIn(1, paper.height - 2)
        val y1 = h.sy(b).toInt().coerceIn(1, paper.height - 2)
        fun ink(bmp: Bitmap, x: Int, y: Int): Int {
            val p = bmp.getPixel(x, y)
            val q = paper.getPixel(x, y)
            return maxOf(abs(Color.red(p) - Color.red(q)), abs(Color.green(p) - Color.green(q)), abs(Color.blue(p) - Color.blue(q)))
        }
        fun missing(has: Bitmap, lacks: Bitmap): Int {
            var n = 0
            for (y in y0..y1) for (x in x0..x1) {
                if (ink(has, x, y) < 60) continue
                if ((-1..1).none { dy -> (-1..1).any { dx -> ink(lacks, x + dx, y + dy) >= 20 } }) n++
            }
            return n
        }
        return missing(dry, wet) to missing(wet, dry)
    }

    @Test
    fun wetInkCoversWhatTheTilesCover() {
        openNotebook(PaperColors.INK)
        image("sheet.png", Backdrops.worksheet(), 200f, 120f, 330f, 230f)
        for (scale in listOf(0.7f, 1f, 2.37f, 5.66f)) for (ink in Ink.entries) {
            take(ink)
            // on plain ground or across the edge of the picture; and over the edge of the page
            val x = if (ink.split) 190f else 60f
            for ((what, at, points) in listOf(
                Triple("a word", x to 200f, word(x, 200f, letters = 2)),
                Triple("over the page edge", 0f to 400f, trace(14f, 396f, -6f, 408f, step = 1.5f)),
            )) {
                look(scale, at.first, at.second)
                val paper = screen()
                var wet: Bitmap? = null
                h.stroke(points, during = { wet = overPaper(paper) })
                val dry = screen()
                val (notWet, notDry) = lost(paper, wet!!, dry, at.first - 20f, at.second - 16f, at.first + 40f, at.second + 16f)
                assertEquals("$ink, $what at $scale: dry ink that was not there while writing", 0, notWet)
                assertEquals("$ink, $what at $scale: wet ink that is gone when dry", 0, notDry)
                h.controller.undo()
            }
        }
        assertEquals("all taken back", 0, h.count(NativeEngine.KIND_STROKE))
    }

    /** The tip that was drawn ahead of the pen goes when the pen does, not when the tiles come. */
    @Test
    fun nothingButInkStaysWhenThePenIsLifted() {
        configure(app, { it.copy(motionPrediction = true) })
        openNotebook(PaperColors.INK)
        image("sheet.png", Backdrops.worksheet(), 200f, 120f, 330f, 230f)
        for (ink in Ink.entries) {
            take(ink)
            StraightAhead(h, 60f, 0f).install()
            val x = if (ink.split) 190f else 60f
            val paper = screen()
            var ahead: Bitmap? = null
            h.stroke(word(x, 200f, letters = 2), during = { ahead = overPaper(paper) })
            val lifted = overPaper(paper)
            val dry = screen()
            val area = floatArrayOf(x - 20f, 180f, x + 100f, 220f)
            assertTrue("$ink: a tip ahead of the pen", lost(paper, ahead!!, dry, area[0], area[1], area[2], area[3]).second > 20)
            assertEquals("$ink: wet, but not dry / dry, but not wet", 0 to 0, lost(paper, lifted, dry, area[0], area[1], area[2], area[3]))
            h.controller.undo()
        }
    }

    /** [paper] with what the overlay shows now. */
    private fun overPaper(paper: Bitmap): Bitmap = paper.copy(Bitmap.Config.ARGB_8888, true).also { h.controller.renderer.drawOverlay(Canvas(it)) }

    private companion object {
        /** Steps of 255 by which a pixel on a smoothed edge may differ; half a pixel cut off is 127. */
        const val EDGE = 40
    }
}
