package de.finnbusse.betternotes.feature.editor.graph

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect as PixelRect
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.IntSize
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.editor.canvas.BackdropCanvas
import de.finnbusse.betternotes.feature.editor.canvas.CanvasHarness
import de.finnbusse.betternotes.feature.editor.canvas.PageGuests
import de.finnbusse.betternotes.feature.editor.canvas.PageView
import de.finnbusse.betternotes.feature.editor.canvas.PointerKind
import de.finnbusse.betternotes.feature.editor.canvas.PrintedGrid
import de.finnbusse.betternotes.feature.editor.canvas.differentPixels
import de.finnbusse.betternotes.feature.editor.canvas.nearest
import de.finnbusse.betternotes.feature.editor.canvas.newNotebook
import de.finnbusse.betternotes.feature.editor.canvas.viewOf
import de.finnbusse.betternotes.feature.editor.canvas.waitUntil
import de.finnbusse.betternotes.feature.editor.chrome.MeasurePillHost
import de.finnbusse.betternotes.feature.editor.chrome.MeasurePillState
import de.finnbusse.betternotes.testing.screenshot
import java.io.File
import java.util.concurrent.Executor
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val SCALE = 1.69f
private const val SQUARE = 14.17f

/**
 * A graph on a real page of the real canvas, with ink the engine wrote: how it looks while it is
 * built, that it becomes the same as ink, and that the canvas rests when nothing moves.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1280dp-h800dp-land-xhdpi")
internal class PlotPageTest : BackdropCanvas() {
    private val pill = MeasurePillState()
    private val guests = PageGuests({ false }, {})
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val grid = PrintedGrid.of(PaperTemplate.GRID, SQUARE, 595f, 842f)
    private lateinit var page: ControllerPlotCanvas

    /** The page as in the design: 1.69 dp for a pt, in the middle, its top edge 92 dp below that of the window. */
    private fun open(paper: Int, scale: Float = SCALE, phone: Boolean = false) {
        docId = newNotebook(app, paper, PaperTemplate.GRID).id
        harness = CanvasHarness(app, docId)
        page = ControllerPlotCanvas(h.controller, h.slot().id, phone)
        val d = h.controller.density
        val width = h.view.width / d
        lay(scale * d, (width - 595 * scale) / 2 * d, (if (phone) 118f else 92f) * d)
    }

    private fun lay(scale: Float, left: Float, top: Float) {
        val c = h.controller
        val vp = c.viewport
        c.animator.stop()
        vp.place(scale, c.pageLeft(h.slot()), c.pageTop(h.slot()), left, top)
        c.onViewportChanged()
    }

    /** Writes the strokes of `test/resources/graph/[name].txt`: colour, width, points. */
    private fun write(name: String, ink: Int = BLACK) {
        val dirty = FloatArray(4)
        javaClass.getResourceAsStream("/graph/$name.txt")!!.bufferedReader().forEachLine { line ->
            val v = line.split(' ')
            val argb = v[0].toLong(16).toInt() or Color.BLACK
            val points = (v.size - 2) / 2
            val samples = FloatArray(points * 5)
            for (i in 0 until points) {
                samples[5 * i] = v[2 + 2 * i].toFloat()
                samples[5 * i + 1] = v[3 + 2 * i].toFloat()
                samples[5 * i + 2] = 0.5f
                samples[5 * i + 4] = 4f * i
            }
            val stroke = NativeEngine.strokeBegin(h.handle, NativeEngine.BRUSH_BALLPOINT, if (argb == BLACK) ink else argb, v[1].toFloat(), 0f, 0, 1L)
            NativeEngine.strokeAdd(stroke, samples, points, null, 0)
            NativeEngine.strokeEnd(stroke, dirty)
        }
        h.controller.applied(h.slot(), floatArrayOf(0f, 0f, 595f, 842f), 1)
        waitUntil(message = "ground") { h.controller.isRenderIdle }
    }

    private fun session(paper: Int = PaperColors.WHITE, range: GraphRange = GraphRange()) = GraphSession(
        NativePlotEngine, BLACK, 1.4f, h.controller.tools.penPalette, paper, ',',
        originX = grid.x0 + 13 * SQUARE, originY = grid.y0 + 16 * SQUARE, range = range,
    )

    private fun guest(session: GraphSession, main: Executor = AtOnce, background: Executor = AtOnce) =
        PlotGuest(session, page, pill, grid, background = background, main = main).also {
            guests.add(it)
            it.sync()
            settle()
        }

    private fun settle() {
        var n = 0
        while (guests.step(0.016f)) check(n++ < 400)
    }

    private fun picture(): Bitmap = h.renderPages().also { guests.draw(Canvas(it)) }

    /** The screen without its chrome, but with the pill. */
    private fun shot(name: String, dark: Boolean = false) {
        val bmp = picture()
        screenshot(name, dark = dark) {
            Box(Modifier.fillMaxSize()) {
                Image(bmp.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
                MeasurePillHost(pill, { emptyList() }, insets = WindowInsets(0, 0, 0, 0))
            }
        }
        bmp.recycle()
    }

    /** Two functions, as in the design: f(x) = x² − 3 and g(x) = 0,5x + 1. */
    private fun GraphSession.two() = press("x² − 3").also { addFunction() }.press("0 , 5 x + 1")

    // ------------------------------------------------------------------------ pictures

    @Test
    fun whileItIsTyped() {
        open(PaperColors.WHITE)
        write("notes_head")
        val session = session().press("x² − 3")
        val g = guest(session)
        shot("plot_07_typing")
        // the right end one tick farther out, and held
        val right = g.nodes[AxisEnd.RIGHT.ordinal]
        assertTrue(g.claim(right.x, right.y, PointerKind.FINGER))
        g.move(right.x + 28.34f * page.scale, right.y)
        settle()
        shot("plot_range")
        g.end(right.x, right.y, 0f, 0f, tap = false, cancelled = true)
        settle()
        // and a tangent
        session.addTangent(session.lines.first() as GraphLine.Function)
        session.press("⌫ 1")
        g.sync()
        settle()
        val t = session.lines.last() as GraphLine.Tangent
        val x = page.screenX(session.originX + (t.x0 * session.tickX).toFloat())
        val y = page.screenY(session.originY - (t.y0 * session.tickY).toFloat())
        assertTrue(g.claim(x, y, PointerKind.STYLUS))
        g.move(page.screenX(session.originX + 1.3f * session.tickX), y)
        g.move(page.screenX(session.originX + session.tickX), y)
        assertEquals("m = 2", pill.text)
        settle()
        shot("plot_09_tangent")
    }

    @Test
    fun onDarkPaper() {
        open(PaperColors.INK)
        write("notes_head")
        guest(session(PaperColors.INK).two())
        shot("plot_11_dark", dark = true)
    }

    /** Six dp for a pt, so that every measure can be compared with the design. */
    @Test
    fun theMeasuresOfTheAxes() {
        open(PaperColors.WHITE)
        val session = session(range = GraphRange(-1, 2, -1, 2)).press("0 , 4 5 ( x − 0 , 3 ) x² + 0 , 3 5")
        assertEquals("0,45(x−0,3){2}+0,35", seen((session.lines.first() as GraphLine.Function).formula))
        val d = h.controller.density
        lay(6 * d, (400 - session.originX * 6) * d, (530 - session.originY * 6) * d)
        waitUntil(message = "ground") { h.controller.isRenderIdle }
        val bmp = preview(session)
        screenshot("plot_measures") { Image(bmp.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds) }
    }

    // ---------------------------------------------------------- the preview is the ink

    @Test
    fun insertedItDoesNotMoveByAPixel() {
        for ((paper, name) in listOf(PaperColors.WHITE to "plot_10_done", PaperColors.INK to "plot_10_done_dark")) {
            open(paper)
            write("notes_head")
            val builder = GraphBuilder(scope, guests, pill, {}, {}) { g -> PlotGuest(g.session, g.canvas, pill, g.grid, g.drawn, g.exact, AtOnce, AtOnce) }
            val session = session(paper)
            builder.start(session, page, grid)
            session.two()
            builder.guest!!.sync()
            settle()
            val before = NativeEngine.pageElementCount(h.handle, NativeEngine.KIND_ALL)
            // The tiles have a few scales only: at one of them a pixel of a tile is one of the screen.
            lay(2f * h.controller.density, 90f, 184f)
            waitUntil(message = "ground") { h.controller.isRenderIdle }
            val exact = preview(session)
            lay(SCALE * h.controller.density, (h.view.width - 595 * SCALE * h.controller.density) / 2, 92f * h.controller.density)
            waitUntil(message = "ground") { h.controller.isRenderIdle }
            val preview = preview(session)
            assertTrue(builder.insert())
            assertEquals("nothing is selected", 0, NativeEngine.selectionBounds(h.handle, FloatArray(4)))
            assertTrue(NativeEngine.pageElementCount(h.handle, NativeEngine.KIND_ALL) > before + 40)
            h.renderPages()
            settle()
            assertTrue("the preview is gone as soon as the tiles are there", guests.isEmpty)
            val ink = h.renderPages()
            assertTrue("something is there", differentPixels(ink, blank(paper), 40) > 5_000)
            // the tiles are drawn a little smaller here, and their edges are softer for it
            val soft = differentPixels(preview, ink, 96)
            lay(2f * h.controller.density, 90f, 184f)
            waitUntil(message = "tiles") { h.controller.isRenderIdle }
            val different = differentPixels(exact, h.renderPages(), 48)
            println("preview and ink differ by more than 48 of 255 at $different pixels, by more than 96 at $soft where the tiles are scaled")
            assertTrue("$different pixels differ", different < 60)
            assertTrue("$soft pixels differ", soft < 60)
            lay(SCALE * h.controller.density, (h.view.width - 595 * SCALE * h.controller.density) / 2, 92f * h.controller.density)
            // one step
            assertTrue(NativeEngine.undo(h.handle, FloatArray(4)))
            assertEquals(before, NativeEngine.pageElementCount(h.handle, NativeEngine.KIND_ALL))
            assertTrue(NativeEngine.redo(h.handle, FloatArray(4)))
            h.controller.applied(h.slot(), floatArrayOf(0f, 0f, 595f, 842f), 0)
            write("notes_rest")
            if (paper == PaperColors.WHITE) shotOfDone(name) else shot(name, dark = true)
            harness!!.close()
            harness = null
        }
    }

    /** The page with only the graph above it: the handles are not ink. */
    private fun preview(session: GraphSession): Bitmap = h.renderPages().also { bmp ->
        val canvas = Canvas(bmp).apply {
            translate(page.screenX(0f), page.screenY(0f))
            scale(page.scale, page.scale)
        }
        val painter = PlotPainter()
        val glide = PlotGlide { true }.also { it.show(PlotSheet.of(session)!!, glide = false) }
        PlotDrawer(AtOnce, AtOnce) { painter.show(it, glide = false) }.draw(glide.frame()!!)
        painter.draw(canvas, page.ground, glide.curves, 1f, exact = false)
    }

    /** The design shows one function here. */
    private fun shotOfDone(name: String) {
        shot(name + "_two")
        harness!!.close()
        open(PaperColors.WHITE)
        write("notes_head")
        assertNotNull(page.insert(PlotSheet.of(session().press("x² − 3"))!!.inkText()))
        write("notes_rest")
        shot(name)
    }

    private fun blank(paper: Int): Bitmap = Bitmap.createBitmap(h.view.width, h.view.height, Bitmap.Config.ARGB_8888).also { it.eraseColor(paper) }

    // ---------------------------------------------------------------------- the film

    /** Every 16 ms: x becomes x², x² becomes x² − 3, and the same with the 3 typed half-way. */
    @Test
    fun filmOfTheGlide() {
        open(PaperColors.WHITE)
        val session = session(range = GraphRange(-3, 3, -4, 4)).press("x")
        val g = guest(session)
        val frames = ArrayList<Pair<String, Bitmap>>()
        val cut = PixelRect(
            page.screenX(session.originX - 3.7f * 28.3465f).toInt(), page.screenY(session.originY - 5.3f * 28.3465f).toInt(),
            page.screenX(session.originX + 4.1f * 28.3465f).toInt(), page.screenY(session.originY + 4.6f * 28.3465f).toInt(),
        )
        val paper = h.renderPages()
        fun shoot(caption: String) {
            val bmp = paper.copy(Bitmap.Config.ARGB_8888, true)
            guests.draw(Canvas(bmp))
            frames += caption to Bitmap.createScaledBitmap(Bitmap.createBitmap(bmp, cut.left, cut.top, cut.width(), cut.height()), cut.width() / 3, cut.height() / 3, true)
            bmp.recycle()
        }
        fun run(ms: Int) {
            for (i in 1..ms / 16) {
                guests.step(0.016f)
                shoot("${i * 16} ms")
            }
        }
        shoot("x")
        session.press("xⁿ 2"); g.sync(); run(192)
        session.press("− 3"); g.sync(); shoot("− 3"); run(192)
        // interrupted
        val f = session.lines.first() as GraphLine.Function
        while (f.formula.signs.size > 1) session.press("⌫")
        assertEquals("x", f.term)
        g.sync(); settle(); shoot("x")
        session.press("xⁿ 2"); g.sync(); run(48)
        session.press("− 3"); g.sync(); shoot("48: − 3"); run(208)
        strip("plot_08_film", frames, columns = 13)
        assertEquals("x^(2)-3", (session.lines.first() as GraphLine.Function).term)
    }

    private fun strip(name: String, frames: List<Pair<String, Bitmap>>, columns: Int) {
        val w = frames[0].second.width + 12
        val high = frames[0].second.height + 34
        val sheet = Bitmap.createBitmap(w * columns, high * ((frames.size + columns - 1) / columns), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(sheet).apply { drawColor(0xFFF0EFE9.toInt()) }
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 18f; color = BLACK }
        frames.forEachIndexed { i, (caption, bmp) ->
            val x = (i % columns) * w + 6f
            val y = i / columns * high + 4f
            canvas.drawBitmap(bmp, x, y, null)
            canvas.drawText(caption, x + 4f, y + bmp.height + 20f, text)
        }
        val file = File("build/outputs/roborazzi/$name.png").also { it.parentFile!!.mkdirs() }
        file.outputStream().use { sheet.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    // ----------------------------------------------------------------------- at rest

    /** With the threads the app has: the canvas asks for frames only as long as something moves. */
    @Test
    fun theCanvasRestsWhenTheGraphDoes() {
        open(PaperColors.WHITE)
        val session = session().press("x² − 3")
        val g = PlotGuest(session, page, pill, PLAIN)
        guests.add(g)
        g.sync()
        waitUntil(message = "the first picture") { guests.covers(page.screenX(100f), page.screenY(200f), page.screenX(110f), page.screenY(210f)) }
        settle()
        h.idle()
        assertFalse(guests.step(0.016f))
        // and it is drawn where nothing else is
        val bmp = picture()
        assertTrue(differentPixels(bmp, h.renderPages(), 60) > 2_000)
        g.leave()
        settle()
        assertFalse(guests.step(0.016f))
    }

    // --------------------------------------------------------------------- the place

    private val discarded = ArrayList<OpenGraph>()
    private val graphs = GraphBuilder(scope, guests, pill, discarded::add, {}) { g -> PlotGuest(g.session, g.canvas, pill, g.grid, g.drawn, g.exact, AtOnce, AtOnce) }
    private val desk by lazy { GraphDesk(h.controller, graphs) }

    /** What is free of the window of a phone of 412 x 915 dp whose keyboard begins at [bottom] dp. */
    private fun phone(bottom: Float) = PlotStage(0f, 412f, barTop = 8f, barBottom = 64f, bottom, isNarrow = true, pageWidth = 595f)

    private fun startOnThePhone(): GraphSession {
        open(PaperColors.WHITE, scale = 412f / 595f, phone = true)
        // here nobody draws frames for the page, and it lies where it comes to rest
        h.controller.motionAllowed = { false }
        h.controller.viewport.clampNow()
        h.controller.onViewportChanged()
        write("notes_head")
        val start = scope.async(Dispatchers.Main) { desk.start(barBottom = 64 * h.controller.density, isNarrow = true) }
        waitUntil(message = "the place") { start.isCompleted }
        assertTrue(runBlocking { start.await() })
        return graphs.session!!
    }

    private fun stageIs(stage: PlotStage) {
        desk.stageIs(stage, IntSize(h.view.width, h.view.height))
        settle()
        graphs.guest?.let {
            it.sync()
            it.onViewSettled()
        }
        settle()
    }

    @Test
    @Config(qualifiers = "de-w412dp-h915dp-port-xhdpi")
    fun onAPhoneThePageGlidesToTheAxes() {
        val session = startOnThePhone().press("x² − 3")
        val c = h.controller
        val d = c.density
        val before = c.viewOf(h.slot())
        stageIs(phone(503f))
        val g = graphs.guest!!
        shot("plot_14_phone")
        assertTrue("the centre of the left handle", g.nodes[AxisEnd.LEFT.ordinal].x >= 32 * d - 1)
        assertTrue("and that of the right one", g.nodes[AxisEnd.RIGHT.ordinal].x <= 380 * d + 1)
        assertTrue(g.nodes[AxisEnd.TOP.ordinal].y > 64 * d && g.nodes[AxisEnd.BOTTOM.ordinal].y < 503 * d)
        val line = (session.originX - grid.x0) / SQUARE
        assertEquals("on a line", line.roundToInt().toFloat(), line, 0.01f)
        graphs.cancel()
        desk.closed(animate = false)
        assertEquals(before.scale, page.scale, 1e-3f)
        assertEquals(before.left, c.viewOf(h.slot()).left, 0.5f)
        // "Rückgängig": the page goes to it once more
        graphs.bringBack(discarded.single())
        val there = phone(503f)
        stageIs(there)
        waitUntil(message = "the graph is seen again") { PlotView.isSeen(there, PlotScene(areaOf(session), emptyList(), null, emptyList()), c.viewOf(h.slot()).inPx(1 / d)) }
        // moved by hand it stays where it is
        lay(page.scale, page.screenX(0f) - 60f, page.screenY(0f))
        val moved = c.viewOf(h.slot())
        desk.closed(animate = false)
        assertStays("where the hand has put it, as far as a page can lie there", c.nearest(h.slot(), moved), c.viewOf(h.slot()))
    }

    private fun areaOf(session: GraphSession) = PlotArea.of(session.originX, session.originY, session.tickX, session.tickY, session.range)

    /** With a second line the keyboard grows upwards by 40 dp, and what the system lays over the window may take more. */
    @Test
    @Config(qualifiers = "de-w412dp-h915dp-port-xhdpi")
    fun onAPhoneTheAxesMakeWayForTheKeyboard() {
        startOnThePhone().press("x² − 3")
        val c = h.controller
        val d = c.density
        val before = c.viewOf(h.slot())
        val g = graphs.guest!!
        for (bottom in listOf(503f, 463f, 420f)) {
            stageIs(phone(bottom))
            val (left, right, low, high) = g.nodes
            assertTrue("$bottom: ${high.y / d}..${low.y / d}", low.y <= (bottom - 8) * d && high.y >= 64 * d)
            assertTrue("$bottom: ${left.x / d}..${right.x / d}", left.x >= 32 * d - 1 && right.x <= 380 * d + 1)
            shot("plot_phone_keyboard_${bottom.toInt()}")
        }
        val there = c.viewOf(h.slot())
        stageIs(phone(463f))
        assertStays("with more room it stays", there, c.viewOf(h.slot()))
        desk.closed(animate = false)
        assertEquals(before.left, c.viewOf(h.slot()).left, 0.5f)
        assertEquals(before.top, c.viewOf(h.slot()).top, 0.5f)
    }

    /** The canvas may work out anew where a page lies, and the last bit of a float is no movement. */
    private fun assertStays(what: String, there: PageView, now: PageView) {
        assertEquals(what, there.scale, now.scale, 1e-6f)
        assertEquals(what, there.left, now.left, 0.01f)
        assertEquals(what, there.top, now.top, 0.01f)
    }

    // -------------------------------------------------------------- from the row to the ink

    /** Axes, inserted, found again with the lasso, and a second function for them. */
    @Test
    fun functionsAreAddedToAxesThatAreInkAlready() {
        open(PaperColors.WHITE)
        val c = h.controller
        val start = scope.async(Dispatchers.Main) { desk.start(barBottom = 0f, isNarrow = false) }
        waitUntil(message = "the place") { start.isCompleted }
        assertTrue(runBlocking { start.await() })
        val session = graphs.session!!
        assertEquals("the pen of the toolbar", listOf<Any>(c.tools.pen.color, c.tools.pen.width), listOf<Any>(session.pen, session.penWidth))
        val again = scope.async(Dispatchers.Main) { desk.start(barBottom = 0f, isNarrow = false) }
        waitUntil { again.isCompleted }
        assertSame("there is one already", session, graphs.session)
        session.press("x² − 3")
        assertTrue(graphs.insert())
        desk.closed(animate = false)
        settle()
        assertNull("nothing is selected", desk.drawnAxes())

        NativeEngine.selectAll(h.handle, NativeEngine.KIND_ALL, FloatArray(4))
        c.selectionState.refresh(h.slot())
        val axes = desk.drawnAxes()!!
        assertTrue(desk.add(axes, isNarrow = false))
        val more = graphs.session!!
        assertTrue(more.adding)
        assertEquals(session.originX, more.originX, 0.01f)
        assertEquals(session.originY, more.originY, 0.01f)
        assertEquals(session.range, more.range)
        assertEquals('g', (more.lines.single() as GraphLine.Function).letter)
        assertNull("the selection makes way", c.selectionState.slot)
        val before = NativeEngine.pageElementCount(h.handle, NativeEngine.KIND_ALL)
        more.press("0 , 5 x + 1")
        assertTrue(graphs.insert())
        assertTrue("a curve and its name", NativeEngine.pageElementCount(h.handle, NativeEngine.KIND_ALL) in before + 1..before + 4)
    }

    @Test
    fun whereNothingCanBeWrittenNoGraphBegins() {
        open(PaperColors.WHITE)
        h.controller.readOnly = true
        val start = scope.async(Dispatchers.Main) { desk.start(barBottom = 0f, isNarrow = false) }
        waitUntil { start.isCompleted }
        assertFalse(runBlocking { start.await() })
        assertNull(graphs.session)
        assertTrue(guests.isEmpty)
    }

    // --------------------------------------------------------------------- leafing on

    @Test
    fun insertedFromAnotherPageItIsSeen() {
        open(PaperColors.WHITE)
        repeat(14) { runBlocking { app.pages.addPage(docId) } }
        val c = h.controller
        waitUntil(message = "the pages") { c.slots.size == 15 }
        for (to in listOf(1, 4, 10)) {
            c.scrollToPage(0, animate = false)
            waitUntil(message = "the first page") { h.slot().engine != null }
            c.history.dropPage(h.slot().id)
            var refused = 0
            val builder = GraphBuilder(scope, guests, pill, {}, { refused++ })
            builder.start(session().press("x² − 3 x"), page, PLAIN)
            val before = NativeEngine.pageElementCount(h.handle, NativeEngine.KIND_ALL)
            c.scrollToPage(to, animate = false)
            h.idle()
            settle()
            assertFalse(c.isPageVisible(h.slot()))
            assertEquals("too far away to stay open without being held", to >= 10, h.slot().engine == null)
            assertTrue("from page ${to + 1}", builder.insert())
            assertEquals(0, refused)
            waitUntil(message = "the page comes back") { h.idle(); c.isPageVisible(h.slot()) }
            assertTrue(NativeEngine.pageElementCount(h.handle, NativeEngine.KIND_ALL) > before + 20)
            waitUntil(message = "the glide ends") { h.idle(); !c.animator.isRunning }
            settle()
        }
    }
}
