package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PenConfig
import de.finnbusse.betternotes.core.model.PenStyle
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.core.ui.components.CanvasCovers
import de.finnbusse.betternotes.testing.Devices
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Finished ink is seen in every frame from the moment the pen is lifted, whatever one does next. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
internal class InkPresenceE2ETest : BackdropCanvas() {
    private lateinit var frames: WindowFrames
    private val looper get() = shadowOf(Looper.getMainLooper())

    private fun open(pages: Int = 1) {
        openNotebook(PaperColors.WHITE)
        if (pages > 1) {
            runBlocking { repeat(pages - 1) { app.pages.addPage(docId) } }
            waitUntil(message = "pages") { h.controller.slots.size == pages }
        }
        frames = WindowFrames(h.activity)
        h.view.ink.covers = CanvasCovers()
        tools { it.copy(active = Tool.PEN, penStyle = PenStyle.BALLPOINT, holdToShape = false).withPen(PenConfig(black, 4f)) }
        rest()
    }

    /** Frame after frame, with whatever happens on the main thread between them, until nothing changes any more. */
    private fun rest(each: (Bitmap) -> Unit = {}) {
        val end = System.currentTimeMillis() + 60_000
        while (true) {
            assertTrue("no end", System.currentTimeMillis() < end)
            when {
                frames.isDue -> frame(each)
                !looper.isIdle -> looper.runOneTask()
                !h.controller.isRenderIdle -> Thread.sleep(1)
                h.controller.animator.isRunning -> h.advance(8)
                else -> return
            }
        }
    }

    private fun frame(each: (Bitmap) -> Unit) {
        val bmp = frames.next()
        each(bmp)
        bmp.recycle()
    }

    /** A line on page [page]. */
    private inner class Line(val x0: Float, val y0: Float, val x1: Float, val y1: Float, val page: Int = 0) {
        fun write() = h.stroke(trace(x0, y0, x1, y1), index = page)

        /** Share of the points of the line in view that are dark in [bmp]; 1 when none is in view. */
        fun seen(bmp: Bitmap): Float {
            var all = 0
            var dark = 0
            for (i in 1..29) {
                val x = h.sx(x0 + (x1 - x0) * i / 30, page)
                val y = h.sy(y0 + (y1 - y0) * i / 30, page)
                if (x < 2 || y < 2 || x > bmp.width - 3 || y > bmp.height - 3) continue
                all++
                if (Color.luminance(bmp.getPixel(x.toInt(), y.toInt())) < 0.45f) dark++
            }
            return if (all == 0) 1f else dark / all.toFloat()
        }
    }

    private val missing = ArrayList<String>()

    /** Notes when one of [lines] is not whole in a frame. */
    private fun watching(what: String, vararg lines: Line): (Bitmap) -> Unit {
        var n = 0
        return { bmp ->
            n++
            for ((i, line) in lines.withIndex()) {
                val seen = line.seen(bmp)
                if (seen >= 0.9f) continue
                if (missing.isEmpty()) saveForInspection(bmp, "ink_missing")
                missing += "$what, frame $n: ${(seen * 100).toInt()} % of line $i"
            }
        }
    }

    private fun assertNothingMissed() = assertEquals(emptyList<String>(), missing)

    private val cx get() = h.view.width / 2f
    private val cy get() = h.view.height / 2f

    /** A pinch around the middle of the canvas by the factor [by], frame by frame, to its end. */
    private fun zoom(by: Float, each: (Bitmap) -> Unit = {}) {
        h.advance(5_000)
        val from = if (by > 1f) 250f else 700f
        h.pinch(cx, cy, from, from * by, stepMs = 8) {
            h.advance(8)
            if (frames.isDue) frame(each)
        }
        rest(each)
    }

    /** A short line in the middle of the canvas. */
    private fun lineInTheMiddle(): Line {
        val x = h.controller.toPageX(h.slot(), cx)
        val y = h.controller.toPageY(h.slot(), cy)
        return Line(x - 50f, y, x + 50f, y + 8f)
    }

    @Test
    fun inkWrittenCloseUpIsThereWhenOneZoomsOut() {
        open()
        val before = Line(150f, 150f, 420f, 170f).also { it.write() }
        rest()
        zoom(2.8f)
        val level = h.controller.renderLevel
        val line = lineInTheMiddle().also { it.write() }
        rest()
        zoom(1 / 2.8f, watching("zoomed out", line, before))
        assertNotEquals(level, h.controller.renderLevel)
        assertNothingMissed()
    }

    @Test
    fun inkWrittenFromAfarIsThereWhenOneZoomsInAgain() {
        open()
        val line = lineInTheMiddle()
        zoom(2.8f)
        zoom(1 / 2.8f)
        line.write()
        rest()
        zoom(2.8f, watching("zoomed in", line))
        assertNothingMissed()
    }

    @Test
    fun inkIsThereWhenOneComesBackToThePage() {
        open(4)
        val line = Line(100f, 200f, 480f, 230f)
        line.write()
        h.controller.scrollToPage(1, animate = false)
        frames.skip()
        h.controller.scrollToPage(0, animate = false)
        rest(watching("back at once", line))
        // and with everything at rest in between
        val second = Line(100f, 260f, 480f, 290f)
        second.write()
        h.controller.scrollToPage(2, animate = false)
        rest()
        val ps = h.slot()
        assertTrue(
            "the tiles out of sight have the ink",
            h.controller.tiles.isCurrent(ps.slot, TileGrid.LAYER_INK, h.controller.renderLevel, 100f, 260f, 480f, 290f, ps.clipW, ps.clipH, NativeEngine.pageRevision(h.handle), IntArray(4)),
        )
        h.advance(60_000)
        rest()
        h.controller.scrollToPage(0, animate = false)
        rest(watching("back a minute later", line, second))
        assertNothingMissed()
    }

    /** A cache that is full makes room when the level changes, but not at the expense of what is on the screen. */
    @Test
    fun aFullCacheKeepsWhatIsSeenUntilTheNewTilesAreThere() {
        open()
        val lines = List(6) { Line(150f, 60f + 40f * it, 420f, 70f + 40f * it) }
        for (line in lines) line.write()
        rest()
        val c = h.controller
        c.tiles.budgetBytes = c.tiles.usedBytes * 3 / 2
        for (zoom in listOf(2.2f, 0.6f)) {
            c.setZoom(zoom, animate = false)
            rest(watching("zoom $zoom", *lines.toTypedArray()))
            c.setZoom(1f, animate = false)
            rest()
        }
        assertTrue("${c.tiles.usedBytes} bytes", c.tiles.usedBytes <= c.tiles.budgetBytes)
        assertNothingMissed()
    }

    /** Tiles of two levels and the wet ink share the screen for some frames: nowhere is ink on top of itself. */
    @Test
    fun translucentInkIsNeverThereTwiceWhileOneZooms() {
        open()
        tools { it.copy(penStyle = PenStyle.FELT).withPen(PenConfig(0x80B3261E.toInt(), 6f)) }
        val c = h.controller
        val line = Line(60f, 200f, 520f, 210f)
        line.write()
        rest()
        fun green(bmp: Bitmap, l: Line, i: Int) = Color.green(bmp.getPixel(h.sx(l.x0 + (l.x1 - l.x0) * i / 30).toInt(), h.sy(l.y0 + (l.y1 - l.y0) * i / 30).toInt()))
        var once = 255
        frames.next().let { bmp -> for (i in 2..28) once = minOf(once, green(bmp, line, i)); bmp.recycle() }
        val twice = ArrayList<String>()
        for (n in 0 until 12) {
            val zoom = if (n % 2 == 0) 1.5f else 1f
            val next = Line(60f, 220f + 12f * n, 520f, 222f + 12f * n)
            next.write()
            // so much of what follows the stroke has happened when the zoom changes
            repeat(n) {
                if (frames.isDue) frames.skip()
                if (looper.isIdle) Thread.sleep(1) else looper.runOneTask()
            }
            c.setZoom(zoom, animate = false)
            var frame = 0
            rest { bmp ->
                frame++
                for (i in 2..28) {
                    val x = h.sx(next.x0 + (next.x1 - next.x0) * i / 30)
                    val y = h.sy(next.y0 + (next.y1 - next.y0) * i / 30)
                    if (x < 2 || y < 2 || x > bmp.width - 3 || y > bmp.height - 3) continue
                    val g = green(bmp, next, i)
                    if (g < once - 20) twice += "stroke $n, frame $frame: $g for $once"
                    if (g > once + 60) twice += "stroke $n, frame $frame: missing"
                }
            }
        }
        assertEquals(emptyList<String>(), twice)
    }

    /** Everything that lets go of tiles, wants others, or changes the page again before they have the ink. */
    @Test
    fun inkIsThereWhateverComesRightAfterThePenIsLifted() {
        open(3)
        val c = h.controller
        val acts = linkedMapOf<String, () -> Unit>(
            "nothing" to {},
            "memory is short" to { c.trimMemory(critical = false) },
            "memory is very short" to { c.trimMemory(critical = true) },
            "another stroke and undo" to { Line(100f, 500f, 300f, 520f).write(); c.undo() },
            "undo and redo" to { c.undo(); c.redo() },
            "zoomed in" to { c.setZoom(2.2f, animate = false) },
            "zoomed back" to { c.setZoom(1f, animate = false) },
            "zoomed there and back" to { c.setZoom(2.6f, animate = false); c.setZoom(1f, animate = false) },
            "saved" to { runBlocking { app.pageStore.flushAll() } },
            "a page more" to { runBlocking { app.pages.addPage(docId) }; h.idle() },
            "zoomed out" to { c.setZoom(0.9f, animate = false) },
            "a narrow window" to { h.resize(900, 700) },
            "a wide window" to { h.resize(1280, 800) },
        )
        var y = 60f
        for ((what, act) in acts) for (atOnce in listOf(true, false)) {
            y += 14f
            val line = Line(180f, y, 330f, y + 4f)
            line.write()
            if (!atOnce) frames.skip()
            act()
            rest(watching(if (atOnce) what else "$what, a frame later", line))
        }
        assertNothingMissed()
    }
}
