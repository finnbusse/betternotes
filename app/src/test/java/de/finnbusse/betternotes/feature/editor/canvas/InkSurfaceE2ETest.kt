package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.RectF
import android.os.Looper
import android.view.MotionEvent
import android.view.ViewGroup
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.model.LaserMode
import de.finnbusse.betternotes.core.model.LassoMode
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PenConfig
import de.finnbusse.betternotes.core.model.PenStyle
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.core.model.ToolState
import de.finnbusse.betternotes.core.ui.components.CanvasCovers
import de.finnbusse.betternotes.testing.Backdrops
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
import java.time.Duration
import kotlin.math.sin

/**
 * A frame in which only the pen has moved draws the surroundings of the pen again and not the
 * window, and nobody can tell from the picture.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
internal class InkSurfaceE2ETest : BackdropCanvas() {
    private val covers = CanvasCovers()
    private lateinit var frames: WindowFrames

    /** Opens a notebook whose canvas nothing covers. */
    private fun open(paper: Int = PaperColors.WHITE) {
        openNotebook(paper)
        frames = WindowFrames(h.activity)
        h.view.ink.covers = covers
        rest()
    }

    /** Frames until nothing changes any more: the picture that stays. */
    private fun rest(): Bitmap {
        repeat(200) {
            waitUntil(message = "tiles and images") { h.controller.isRenderIdle && h.controller.images.isIdle }
            h.idle()
            val bmp = frames.next()
            if (h.controller.isRenderIdle && h.controller.images.isIdle && !frames.pagesDrawn && !frames.overlayDrawn && !frames.inkViewDrawn) return bmp
            bmp.recycle()
        }
        throw AssertionError("the window does not come to rest")
    }

    /** Joined-up writing from ([x], [y]). */
    private fun word(x: Float, y: Float, letters: Int = 5): List<Pt> =
        (0..letters * 8).map { i -> Pt(x + i * 1.2f, y + 5f * sin(i * 0.8f), 0.4f + 0.3f * sin(i * 0.3f), tilt = 0.4f) }

    private val window get() = h.view.width.toLong() * h.view.height

    @Test
    fun aFrameOfInkCostsTheSurroundingsOfThePen() {
        open()
        val way = word(200f, 300f, letters = 20)
        h.pen(MotionEvent.ACTION_DOWN, way.first())
        var pixels = 0L
        var n = 0
        for (p in way.drop(1)) {
            h.pen(MotionEvent.ACTION_MOVE, p)
            frames.skip()
            assertTrue("the ink is drawn", frames.inkViewDrawn)
            assertFalse("the pages are left alone", frames.pagesDrawn)
            assertFalse("and so is the overlay", frames.overlayDrawn)
            pixels += frames.damaged
            n++
        }
        assertTrue("${pixels / n} px a frame, the window has $window", pixels / n < window / 8)
        h.pen(MotionEvent.ACTION_UP, way.last())
    }

    /** The pages take a finished stroke from the surface of the pen. The overlay showed nothing of it before and does not after. */
    @Test
    fun aFinishedStrokeLeavesTheOverlayAlone() {
        open()
        val way = word(200f, 300f)
        write(way)
        frames.skip()
        lift(way.last())
        var pages = 0
        frames.rest(h) {
            assertFalse("the overlay is left alone", frames.overlayDrawn)
            if (frames.pagesDrawn) pages++
        }
        assertTrue("the pages have the stroke", pages > 0 && h.count() == 1)
        assertFalse("nothing is wet any more", h.controller.input.inkArea(Rect()))
    }

    private enum class Ink { FOUNTAIN, BALLPOINT, FELT, PENCIL, TRANSLUCENT, HIGHLIGHTER }

    private fun take(ink: Ink) = tools {
        val pen = it.copy(active = Tool.PEN, holdToShape = false, highlighterStraighten = false)
        when (ink) {
            Ink.FOUNTAIN -> pen.copy(penStyle = PenStyle.FOUNTAIN).withPen(PenConfig(0xFF1A237E.toInt(), 3f))
            Ink.BALLPOINT -> pen.copy(penStyle = PenStyle.BALLPOINT).withPen(PenConfig(black, 1.2f))
            Ink.FELT -> pen.copy(penStyle = PenStyle.FELT).withPen(PenConfig(0xFFB3261E.toInt(), 6f))
            Ink.TRANSLUCENT -> pen.copy(penStyle = PenStyle.FELT).withPen(PenConfig(0x80B3261E.toInt(), 6f))
            Ink.PENCIL -> pen.copy(penStyle = PenStyle.PENCIL).withPen(PenConfig(black, 3f))
            Ink.HIGHLIGHTER -> pen.copy(active = Tool.HIGHLIGHTER)
        }
    }

    /** The picture of the next frame is the one the overlay would draw. */
    private fun assertAsInTheOverlay(what: String, shown: Bitmap = frames.next()) {
        h.view.ink.covers = null
        val inOverlay = frames.next()
        assertTrue(frames.overlayDrawn)
        h.view.ink.covers = covers
        val again = frames.next()
        // a layer of its own rounds on its own: one step of 255 at the soft edge of a line
        val d = differentPixels(shown, inOverlay, 1)
        val e = differentPixels(shown, again, 0)
        if (d == 0 && e == 0) return listOf(inOverlay, again).forEach(Bitmap::recycle)
        saveForInspection(shown, "ink_surface")
        saveForInspection(inOverlay, "ink_overlay")
        throw AssertionError("$what: $d pixels are different, $e after a change there and back")
    }

    /** Puts the pen down and moves it along [way], without lifting it. */
    private fun write(way: List<Pt>) {
        h.pen(MotionEvent.ACTION_DOWN, way.first())
        for (p in way.drop(1)) h.pen(MotionEvent.ACTION_MOVE, p)
    }

    private fun lift(at: Pt) = h.pen(MotionEvent.ACTION_UP, at)

    private fun hover(p: Pt) = h.controller.input.hover(h.sx(p.x), h.sy(p.y), PointerKind.STYLUS, false)

    /** Moves the pen on; [yes]: after that nothing of the canvas itself is drawn again. */
    private fun assertApart(what: String, yes: Boolean) {
        repeat(2) {
            lastPoint = lastPoint.copy(x = lastPoint.x + 1f)
            h.pen(MotionEvent.ACTION_MOVE, lastPoint)
            frames.skip()
        }
        assertEquals("$what: on the surface", yes, frames.inkViewDrawn && !frames.overlayDrawn)
    }

    private var lastPoint = Pt(0f, 0f)

    @Test
    fun theInkLooksAsItDoesInTheOverlay() {
        open(PaperColors.INK)
        image("sheet.png", Backdrops.worksheet(), 200f, 120f, 330f, 230f)
        for ((row, ink) in Ink.entries.withIndex()) {
            take(ink)
            val before = rest()
            val way = word(150f, 140f + 24f * row, letters = 14)
            write(way)
            val wet = frames.next()
            assertFalse("$ink is on the surface", frames.overlayDrawn)
            assertTrue("$ink is seen", differentPixels(before, wet, 8) > 100)
            assertAsInTheOverlay("$ink under the pen", wet)
            lift(way.last())
            assertAsInTheOverlay("$ink, finished")
            rest()
        }
        assertEquals(Ink.entries.size + 1, h.count())
    }

    @Test
    fun theCursorLooksAsItDoesInTheOverlay() {
        open(PaperColors.INK)
        image("sheet.png", Backdrops.worksheet(), 200f, 120f, 330f, 230f)
        val before = rest()
        for (tool in listOf(Tool.PEN, Tool.HIGHLIGHTER, Tool.ERASER)) {
            tools { it.copy(active = tool) }
            rest()
            for (p in listOf(Pt(180f, 180f), Pt(190f, 182f), Pt(400f, 250f))) {
                hover(p)
                val shown = frames.next()
                assertFalse("$tool is on the surface", frames.overlayDrawn)
                assertTrue("$tool is seen", differentPixels(before, shown, 2) > 5)
                assertAsInTheOverlay("$tool over the page", shown)
            }
            h.controller.input.hoverExit()
            assertEquals("$tool has left nothing behind", 0, differentPixels(before, frames.next(), 0))
        }
    }

    /**
     * The laser and the lasso follow the pen like ink and change with it, the laser for a moment
     * after it as well. A frame of them costs their surroundings, and looks as it did in the
     * overlay.
     */
    @Test
    fun theLaserAndTheLassoCostTheirSurroundingsAndLookAsTheyDoInTheOverlay() {
        open(PaperColors.INK)
        image("sheet.png", Backdrops.worksheet(), 200f, 120f, 330f, 230f)
        val before = rest()
        // from now on the screen gives the beat
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(FRAME_MS))
        val kinds = LaserMode.entries.associate { mode -> "laser, $mode" to { t: ToolState -> t.copy(active = Tool.LASER, laserMode = mode) } } +
            LassoMode.entries.associate { mode -> "lasso, $mode" to { t: ToolState -> t.copy(active = Tool.LASSO, lassoMode = mode) } }
        for ((what, kind) in kinds) {
            tools(kind)
            // the settings have it, and will not say so in the middle of a stroke
            waitUntil(message = "the settings") { h.app.settings.toolState.value == h.controller.toolState.value }
            rest()
            /** The next frame: nothing but the surface is drawn for it. */
            fun next(): Bitmap {
                h.advance(FRAME_MS)
                val shown = frames.next()
                assertTrue("$what: something is drawn", frames.inkViewDrawn)
                assertFalse("$what: the pages are left alone", frames.pagesDrawn)
                assertFalse("$what: and so is the overlay", frames.overlayDrawn)
                assertTrue("$what: ${frames.damaged} px, the window has $window", frames.damaged < window / 8)
                return shown
            }
            val way = word(230f, 200f)
            h.pen(MotionEvent.ACTION_DOWN, way.first())
            // where the pen comes down, the surface comes from where it was the last time
            h.pen(MotionEvent.ACTION_MOVE, way[1])
            h.advance(FRAME_MS)
            frames.skip()
            for ((i, p) in way.drop(2).withIndex()) {
                h.pen(MotionEvent.ACTION_MOVE, p)
                val shown = next()
                if (i % 10 == 9) assertAsInTheOverlay("$what under the pen", shown) else shown.recycle()
            }
            // the light of the laser goes on fading under a pen that rests, the line of the lasso lies still
            val fades = kind(ToolState()).active == Tool.LASER
            h.advance(FRAME_MS)
            val shown = frames.next()
            assertEquals("$what: drawn while the pen rests", fades, frames.inkViewDrawn)
            assertTrue("$what is seen", differentPixels(before, shown, 8) > 100)
            lift(way.last())
            var n = 0
            while (h.controller.input.overlayAnimating()) next().let { if (n++ % 20 == 0) assertAsInTheOverlay("$what fades", it) else it.recycle() }
            assertEquals("$what goes on after the pen", fades, n > 50)
            assertFalse("$what has gone", h.controller.input.inkArea(area))
            assertEquals("$what has left nothing behind", 0, differentPixels(before, rest(), 0))
        }
    }

    /** From the pen to the tiles: in no frame is a stroke missing, there twice or drawn at two places. */
    @Test
    fun theTilesTakeTheInkOverInOneFrame() {
        open()
        for (ink in listOf(Ink.FOUNTAIN, Ink.TRANSLUCENT, Ink.HIGHLIGHTER)) {
            take(ink)
            rest()
            val way = word(120f, 200f + 60f * ink.ordinal, letters = 24)
            write(way)
            val wet = frames.next()
            lift(way.last())
            val looper = shadowOf(Looper.getMainLooper())
            var n = 0
            var last = frames.next()
            waitUntil(timeoutMs = 60_000, message = "the tiles") {
                if (frames.isDue) {
                    last = frames.next()
                    assertAsInTheOverlay("$ink, frame ${n++} after the pen", last)
                }
                if (!looper.isIdle) looper.runOneTask()
                h.controller.isRenderIdle && looper.isIdle && !frames.isDue
            }
            // the same ink from the engine: other pixels at its edges, nowhere a gap
            assertEquals("$ink: ink that came or went", 0, differentPixels(wet, last, 110))
            assertFalse("$ink: nothing is wet any more", h.controller.input.inkArea(Rect()))
            assertEquals("$ink: the surface is empty", 0, differentPixels(last, rest(), 0))
        }
    }

    /**
     * The tiles of a long stroke arrive one after the other, over several frames when the uploads
     * are spread. In each of them every pixel looks as it did while writing or as it does in the
     * end: where a tile has the ink, the wet ink is gone, and translucent ink is never drawn twice.
     */
    @Test
    fun inkOnSeveralTilesIsNeverThereTwice() {
        open()
        for (ink in Ink.entries) {
            take(ink)
            rest()
            val border = TileGrid.tileSizePt(h.controller.renderLevel)
            val y = border - 60f + 22f * ink.ordinal
            val way = (0..120).map { i -> Pt(40f + 4f * i, y + 8f * sin(i * 0.5f), 0.5f, tilt = 0.4f) }
            write(way)
            val wet = frames.next()
            lift(way.last())
            // tile by tile: a frame after everything that happens on the main thread
            val looper = shadowOf(Looper.getMainLooper())
            val between = arrayListOf(frames.next())
            val end = System.currentTimeMillis() + 60_000
            while (!h.controller.isRenderIdle || !looper.isIdle || frames.isDue) {
                assertTrue("the tiles", System.currentTimeMillis() < end)
                if (looper.isIdle) Thread.sleep(1) else looper.runOneTask()
                if (frames.isDue) between += frames.next()
            }
            val dry = rest()
            assertTrue("$ink: ${between.size} frames for several tiles", between.size > 3)
            assertEquals("$ink: pixels that are neither wet nor dry, by frame", between.map { 0 }, between.map { neither(it, wet, dry) })
            (between + wet + dry).forEach(Bitmap::recycle)
        }
    }

    /**
     * A page with ink in three colours and a line that is marked already, a picture under a part of
     * it, and the highlighter in the hand. What is wet is compared with what stays.
     */
    private fun assertDriesAsItIs(paper: Int, apart: Boolean) {
        open(paper)
        image("sheet.png", Backdrops.worksheet(), 300f, 120f, 230f, 160f)
        for ((i, color) in listOf(0xFF1E4FC2.toInt(), 0xFFB3261E.toInt(), black).withIndex()) {
            tools { it.copy(active = Tool.PEN, penStyle = PenStyle.FELT, holdToShape = false).withPen(PenConfig(color, 5f)) }
            h.stroke(word(80f, 150f + 50f * i, letters = 40))
        }
        take(Ink.HIGHLIGHTER)
        h.stroke(marked(80f, 250f))
        rest().recycle()
        h.view.ink.covers = if (apart) covers else null
        val wrong = ArrayList<String>()
        for ((what, y) in listOf("blue ink" to 150f, "red ink" to 200f, "black ink and a marked line" to 256f, "nothing" to 330f)) {
            val before = rest()
            // there and back, beside and over a first one that is still wet itself
            write(marked(70f, y))
            lift(marked(70f, y).last())
            write(marked(96f, y + 7f).reversed())
            frames.skip()
            // only the pen has moved
            h.pen(MotionEvent.ACTION_MOVE, marked(90f, y + 7f).first())
            val wet = frames.next()
            assertEquals("on the surface", apart, !frames.overlayDrawn)
            assertTrue("it is seen", differentPixels(before, wet, 8) > 1_000)
            lift(marked(90f, y + 7f).first())
            val dry = rest()
            val (wetPart, dryPart) = between(wet) to between(dry)
            val jump = differentPixels(wetPart, dryPart, DRY_EDGE)
            if (jump > 0) {
                wrong += "over $what: $jump px"
                saveForInspection(wet, "highlighter_wet")
                saveForInspection(dry, "highlighter_dry")
            }
            listOf(before, wet, dry, wetPart, dryPart).forEach(Bitmap::recycle)
        }
        assertEquals("pixels that change when the pen is lifted", emptyList<String>(), wrong)
    }

    /** The part of a picture between the ends of [marked] lines: the ends of a stroke are finished by a fraction of a pixel when the pen goes. */
    private fun between(bmp: Bitmap): Bitmap {
        val x = h.sx(100f).toInt()
        return Bitmap.createBitmap(bmp, x, 0, h.sx(420f).toInt() - x, bmp.height)
    }

    private fun marked(x: Float, y: Float) = (0..60).map { Pt(x + 6f * it, y, 0.5f) }

    /** The part of the page that is shown with a wet highlighter costs as little as the ink, and is never older than the page around it. */
    @Test
    fun markingInkCostsTheSurroundingsOfThePen() {
        open()
        take(Ink.FELT)
        h.stroke(word(150f, 300f, letters = 30))
        take(Ink.HIGHLIGHTER)
        rest().recycle()
        val way = marked(150f, 300f).take(20)
        h.pen(MotionEvent.ACTION_DOWN, way.first())
        frames.skip()
        var pixels = 0L
        for (p in way.drop(1)) {
            h.pen(MotionEvent.ACTION_MOVE, p)
            frames.skip()
            assertTrue("the ink view is drawn, and nothing else", frames.inkViewDrawn && !frames.pagesDrawn && !frames.overlayDrawn)
            pixels += frames.damaged
        }
        assertTrue("${pixels / way.size} px a frame, the window has $window", pixels / way.size < window / 8)
        // a tile, a picture or the PDF below has come: its old pixels may be in use for something else soon
        h.view.invalidatePages()
        frames.skip()
        assertTrue("goes along with the pages", frames.pagesDrawn && frames.inkViewDrawn)
        lift(way.last())
    }

    @Test
    fun aHighlighterDriesAsItIsOnLightPaper() = assertDriesAsItIs(PaperColors.WHITE, apart = true)

    @Test
    fun aHighlighterDriesAsItIsOnDarkPaper() = assertDriesAsItIs(PaperColors.INK, apart = true)

    @Test
    fun aHighlighterInTheOverlayDriesAsItIs() = assertDriesAsItIs(PaperColors.WHITE, apart = false)

    /**
     * Pixels of [shown] with a colour that lies outside of what [a] and [b] have there, by more
     * than [EDGE]: how a path is smoothed depends a little on where its layer begins.
     */
    private fun neither(shown: Bitmap, a: Bitmap, b: Bitmap): Int {
        val (ps, pa, pb) = List(3) { IntArray(shown.width) }
        var n = 0
        for (y in 0 until shown.height) {
            shown.getPixels(ps, 0, shown.width, 0, y, shown.width, 1)
            a.getPixels(pa, 0, shown.width, 0, y, shown.width, 1)
            b.getPixels(pb, 0, shown.width, 0, y, shown.width, 1)
            for (x in ps.indices) {
                if (ps[x] == pa[x] || ps[x] == pb[x]) continue
                if ((0..16 step 8).any { shift ->
                        val p = pa[x] ushr shift and 0xFF
                        val q = pb[x] ushr shift and 0xFF
                        (ps[x] ushr shift and 0xFF) !in minOf(p, q) - EDGE..maxOf(p, q) + EDGE
                    }
                ) n++
            }
        }
        return n
    }

    @Test
    fun inkThatComesNearTheChromeLiesBelowIt() {
        open()
        val x = h.sx(300f)
        val y = h.sy(200f)
        val cover = CanvasCovers.Cover()
        covers.put(cover, x, y - 40f, x + 200f, y + 40f, 0f)
        rest()
        val way = (0..60).map { Pt(180f + 5f * it, 200f + 2f * sin(it * 0.5f), 0.5f) }
        h.pen(MotionEvent.ACTION_DOWN, way.first())
        var apart = 0
        var below = 0
        for (p in way.drop(1)) {
            h.pen(MotionEvent.ACTION_MOVE, p)
            val shown = frames.next()
            val touches = h.controller.input.let { it.inkArea(area); area.right > x }
            assertEquals("at ${p.x}", touches, frames.overlayDrawn)
            if (touches) below++ else apart++
            assertAsInTheOverlay("at ${p.x}", shown)
        }
        assertTrue("$apart apart, $below below", apart > 5 && below > 20)
        // the chrome moves away, and back onto the ink
        lastPoint = way.last()
        covers.put(cover, 0f, 0f, 10f, 10f, 0f)
        assertApart("the chrome is gone", true)
        covers.put(cover, x, y - 40f, x + 200f, y + 40f, 0f)
        frames.skip()
        assertTrue("drawn below it at once", frames.overlayDrawn)
        assertApart("the chrome is back", false)
        covers.remove(cover)
        assertApart("the chrome has left the window", true)
        lift(way.last())
    }

    private val area = Rect()

    @Test
    fun inkAtTheEdgeOfTheCanvasIsCutOffThere() {
        open()
        h.resize(700, 500)
        rest()
        val c = h.controller
        val slot = h.slot()
        // out of the canvas to the right and at the bottom, where the window goes on
        for ((dx, dy) in listOf(1f to 0f, 0f to 1f)) {
            val from = Pt(c.toPageX(slot, 700f - 160f * dx - 100f * dy), c.toPageY(slot, 500f - 160f * dy - 100f * dx), 0.5f)
            val to = Pt(from.x + 200f * dx / c.viewport.scale, from.y + 200f * dy / c.viewport.scale, 0.5f)
            val way = (0..40).map { i -> Pt(from.x + (to.x - from.x) * i / 40, from.y + (to.y - from.y) * i / 40, 0.5f) }
            h.pen(MotionEvent.ACTION_DOWN, way.first())
            frames.skip()
            assertFalse("inside", frames.overlayDrawn)
            for (p in way.drop(1)) {
                h.pen(MotionEvent.ACTION_MOVE, p)
                val shown = frames.next()
                for (i in 0 until 200) {
                    assertEquals("right of the canvas", 0, shown.getPixel(705 + i, 2 * i) and 0xFFFFFF xor (shown.getPixel(1000, 700) and 0xFFFFFF))
                }
                assertAsInTheOverlay("at ${p.x}, ${p.y}", shown)
            }
            assertTrue("cut off by the canvas", h.controller.input.inkArea(area) && !Rect(0, 0, 700, 500).contains(area))
            lift(way.last())
            rest()
        }
    }

    /** What moves the page under ink that is still wet takes the ink along, in the same frame. */
    @Test
    fun theInkStaysWhereItIsOnThePage() {
        open()
        val c = h.controller
        fun wetWord(y: Float): Pt {
            val way = word(200f, y, letters = 6)
            write(way)
            return way.last()
        }
        // finished ink the tiles do not have yet: scrolled, zoomed, turned to another page
        lift(wetWord(100f))
        frames.skip()
        assertTrue("wet", c.input.inkArea(area))
        val placeBefore = Rect(area)
        c.viewport.panBy(0f, -30f)
        c.onViewportChanged()
        assertAsInTheOverlay("scrolled")
        c.input.inkArea(area)
        assertTrue("moved by the scroll: $placeBefore, $area", area.top < placeBefore.top)
        c.viewport.zoomTo(c.viewport.scale * 1.7f, 400f, 300f)
        c.onViewportChanged()
        assertAsInTheOverlay("zoomed")
        val ty = c.viewport.ty
        c.viewport.ty = ty - 5000f
        c.onViewportChanged()
        assertAsInTheOverlay("out of sight")
        c.viewport.ty = ty
        c.onViewportChanged()
        assertAsInTheOverlay("back")
        rest()
        // the window gets another size while the pen is down
        val at = wetWord(160f)
        frames.skip()
        h.resize(900, 640)
        assertAsInTheOverlay("after the resize")
        h.resize(1280, 800)
        assertAsInTheOverlay("and back")
        lift(at)
        rest()
    }

    /** While screens change, the one with the canvas is faded and scaled as a whole: its ink has to be part of it. */
    @Test
    fun aCanvasThatIsNotInFrontDrawsItsInkItself() {
        open()
        val screen = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry(this)
        }
        val content = h.activity.findViewById<ViewGroup>(android.R.id.content)
        content.removeView(h.view)
        h.view.setViewTreeLifecycleOwner(screen)
        screen.lifecycle.currentState = Lifecycle.State.STARTED
        content.addView(h.view)
        h.view.ink.covers = covers
        rest()
        val way = word(200f, 300f)
        write(way)
        lastPoint = way.last()
        assertApart("coming", false)
        screen.lifecycle.currentState = Lifecycle.State.RESUMED
        assertApart("in front", true)
        screen.lifecycle.currentState = Lifecycle.State.STARTED
        frames.skip()
        assertTrue("part of the canvas from the first frame on", frames.overlayDrawn)
        assertApart("going", false)
        assertAsInTheOverlay("going")
        screen.lifecycle.currentState = Lifecycle.State.RESUMED
        assertApart("in front again", true)
        lift(way.last())
        rest()
        assertEquals(1, h.count())
    }

    @Test
    fun nothingIsLeftOfACanvasThatIsGone() {
        open()
        val way = word(200f, 300f)
        write(way)
        val content = h.activity.findViewById<ViewGroup>(android.R.id.content)
        val empty = h.blank()
        empty.eraseColor(0)
        frames.skip()
        assertEquals("the canvas, its ink and the number in its pill", 3, content.childCount)
        content.removeView(h.view)
        val gone = frames.next()
        h.idle()
        assertEquals("the small views left as well", 0, content.childCount)
        assertEquals("no ink in the frame in which the canvas goes", 0, differentPixels(gone, frames.next(), 0))
        content.addView(h.view)
        h.idle()
        assertEquals(3, content.childCount)
        h.view.ink.covers = covers
        rest()
        write(word(200f, 360f))
        assertAsInTheOverlay("again in the window")
        // taken out and put back at once: one view, and the ink goes on
        content.removeView(h.view)
        content.addView(h.view)
        h.idle()
        assertEquals(3, content.childCount)
        lift(way.last())
    }

    @Test
    fun whatLiesAboveWetInkStillDoes() {
        open()
        val way = word(200f, 300f)
        write(way)
        lastPoint = way.last()
        assertApart("alone", true)
        h.controller.flashRegions(h.slot().id, listOf(RectF(190f, 280f, 300f, 320f)))
        assertTrue("a search hit is shown", h.controller.flashes.isNotEmpty())
        assertAsInTheOverlay("under the mark of a search hit")
        assertTrue(h.controller.input.drawsAboveInk)
        h.controller.flashes.clear()
        h.controller.host!!.invalidateOverlay()
        assertApart("alone again", true)
        lift(way.last())
    }

    private companion object {
        const val FRAME_MS = 8L

        /** Steps of 255 by which a pixel on a smoothed edge may differ; half a pixel of ink is 127. */
        const val EDGE = 40

        /** The same for the edge of a highlighter that is drawn here by the canvas and there by the engine; twice marked is 54 more, blue ink that is marked 136. */
        const val DRY_EDGE = 48
    }
}
