package de.finnbusse.betternotes.feature.editor.graph

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.editor.canvas.PageGuests
import de.finnbusse.betternotes.feature.editor.canvas.PointerKind
import de.finnbusse.betternotes.feature.editor.canvas.PrintedGrid
import de.finnbusse.betternotes.feature.editor.canvas.Tick
import de.finnbusse.betternotes.feature.editor.canvas.warmUpNativeGraphics
import de.finnbusse.betternotes.feature.editor.chrome.MeasurePillState
import de.finnbusse.betternotes.feature.editor.chrome.PlaceAbove
import java.util.concurrent.Executor
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

private const val TICK = 28.3465f

/** What the hand does with a graph on its page: the guest with the real engine, but without a window. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlotGuestTest {
    private val page = TestPlotCanvas()
    private val pill = MeasurePillState()
    private val guests = PageGuests({ false }, { page.redraws++ })
    private val engine = CountingOutlines()
    private val picture by lazy { Bitmap.createBitmap(2400, 3000, Bitmap.Config.ARGB_8888) }

    @Before
    fun setUp() = warmUpNativeGraphics()

    /** Squares of half a centimetre with a crossing at (200, 300), the origin of [testSession]. */
    private val squares = PrintedGrid.of(PaperTemplate.GRID, TICK / 2, 400f, 600f)

    private fun guest(session: GraphSession, grid: PrintedGrid = squares, background: Executor = AtOnce, main: Executor = AtOnce) =
        PlotGuest(session, page.also { it.grid = grid }, pill, background = background, main = main, engine = engine).also {
            guests.add(it)
            it.sync()
            page.frames(guests)
            draw()
        }

    private fun draw() = guests.draw(Canvas(picture))

    /** Where the handles are drawn in the design: beside the letters and the tails. */
    private fun GraphSession.handle(end: AxisEnd): Pair<Float, Float> {
        val r = range
        val name = 7.0866f * 1.15f
        val x = when (end) {
            AxisEnd.LEFT -> page.screenX(originX + r.left * tickX - 5f) - 30f
            AxisEnd.RIGHT -> page.screenX(originX + r.right * tickX + 14f + 3.4f + 0.52f * name) + 30f
            else -> page.screenX(originX)
        }
        val y = when (end) {
            AxisEnd.TOP -> page.screenY(originY - r.top * tickY - 14f - 3.4f - 0.96f * name) - 30f
            AxisEnd.BOTTOM -> page.screenY(originY - r.bottom * tickY + 5f) + 30f
            else -> page.screenY(originY)
        }
        return x to y
    }

    private fun PlotGuest.take(at: Pair<Float, Float>, kind: PointerKind = PointerKind.FINGER) = claim(at.first, at.second, kind)
    private fun PlotGuest.letGo(tap: Boolean = false, cancelled: Boolean = false) = end(0f, 0f, 0f, 0f, tap, cancelled)

    // ------------------------------------------------------------------------- at rest

    @Test
    fun itComesOnceAndThenNothingMoves() {
        val session = testSession().press("x² − 3")
        val g = PlotGuest(session, page, pill, background = AtOnce, main = AtOnce, engine = engine)
        guests.add(g)
        g.sync()
        val frames = page.frames(guests)
        assertTrue("it fades in: $frames frames", frames in 8..25)
        assertFalse(page.frameAsked)
        engine.asked.clear()
        val redraws = page.redraws
        repeat(5) { g.sync(); draw() }
        assertEquals("nothing is asked for at rest", listOf(false, 0, redraws), listOf(page.frameAsked, engine.asked.size, page.redraws))
        // the left and the right handle keep the gestures of the system away, 48 dp around them
        assertEquals(listOf(96 to 96, 96 to 96), page.excluded.map { it.width() to it.height() })
        val (x, y) = session.handle(AxisEnd.RIGHT)
        assertTrue(abs(page.excluded[1].exactCenterX() - x) <= 1.5f && abs(page.excluded[1].exactCenterY() - y) <= 1.5f)
        assertEquals(4, g.nodes.size)
    }

    /** The menu they were chosen in lies over them when they are new, and is gone before they are seen. */
    @Test
    fun newAxesComeWhenTheMenuHasGone() {
        fun firstSeen(was: PlotSheet?): Int {
            val session = testSession().press("x² − 3")
            val g = PlotGuest(session, page, pill, background = AtOnce, main = AtOnce, engine = engine, was = was)
            guests.add(g)
            g.sync()
            var first = -1
            page.frames(guests) { frame ->
                picture.eraseColor(0)
                draw()
                if (first < 0 && isInked()) first = frame * 16
            }
            guests.remove(g)
            return first
        }
        val new = firstSeen(null)
        assertTrue("after $new ms", new in 80..130)
        val sheet = PlotSheet.of(testSession().press("x² − 3"), null, true)!!
        assertTrue("one that is brought back is there at once", firstSeen(sheet) <= 32)
    }

    private fun isInked(): Boolean {
        val all = IntArray(picture.width * picture.height).also { picture.getPixels(it, 0, picture.width, 0, 0, picture.width, picture.height) }
        return all.any { it ushr 24 > 8 }
    }

    // ------------------------------------------------------------------------- handles

    @Test
    fun aHandleAddsWholeTicks() {
        val session = testSession().press("x² − 3")
        val g = guest(session)
        val at = session.handle(AxisEnd.RIGHT)
        assertTrue(g.take(at.first + 40f to at.second - 10f))
        assertEquals(Held.End(AxisEnd.RIGHT), session.held)
        assertFalse("the pill comes with the first step", pill.isShown)
        val tick = TICK * page.scale
        engine.asked.clear()
        // more slowly than anybody pulls, in steps of 4 px
        var x = 0f
        while (x < tick * 1.1f) {
            x += 4f
            g.move(at.first + 40f + x, at.second + 25f)
        }
        assertEquals(6, session.range.right)
        assertEquals(listOf(Tick.SNAP), page.ticks)
        assertEquals("−5 ≤ x ≤ 6", pill.text)
        assertTrue(pill.isShown)
        assertEquals("the axes and the curve, once", 2, engine.asked.size)
        assertTrue("the numbers that are there stay", engine.asked.first().contains("\nwithin "))
        draw()
        // 36 dp above the centre of the handle
        val place = pill.place as de.finnbusse.betternotes.feature.editor.chrome.PlaceBeside
        val now = session.handle(AxisEnd.RIGHT)
        assertEquals(now.first, place.x, 0.6f)
        assertEquals(now.second, place.y, 0.6f)
        assertEquals(72f, place.distance, 0f)
        engine.asked.clear()
        g.letGo()
        assertNull(session.held)
        assertFalse("now they go where they belong", engine.asked.any { it.contains("\nwithin ") })
        page.frames(guests)
        assertEquals(6, session.range.right)
        // and back, below nothing
        g.take(session.handle(AxisEnd.RIGHT))
        g.move(-3_000f, 0f)
        assertEquals(1, session.range.right)
        g.letGo(cancelled = true)
        assertEquals("taken back", 6, session.range.right)
        assertFalse(pill.isShown)
    }

    @Test
    fun numbersStayWhileAnAxisIsPulledAndGiveWayWhenTheHandleRests() {
        val session = testSession().press("x² − 3")
        val g = guest(session)
        val at = session.handle(AxisEnd.RIGHT)
        g.take(at)
        g.move(at.first + TICK * page.scale, at.second)
        page.wait(guests, 100)
        assertTrue("not yet: ${engine.asked.last()}", "\nwithin " in engine.asked.last { "\naxes" in it })
        engine.asked.clear()
        page.wait(guests, 100)
        assertFalse("where they belong on the longer axis", "\nwithin " in engine.asked.single { "\naxes" in it })
        val longer = PlotArea.of(session.originX, session.originY, session.tickX, session.tickY, session.range).right
        g.move(at.first + 2 * TICK * page.scale, at.second)
        val within = engine.asked.last { "\naxes" in it }.lines().first { it.startsWith("within ") }.split(' ')
        assertEquals("and there they stay from now on", longer, within[3].toFloat(), 0.01f)
        g.letGo()
        assertFalse("\nwithin " in engine.asked.last { "\naxes" in it })
    }

    @Test
    fun numbersStayWhileOneIsPulledInALine() {
        val session = testSession().press("x² − 3")
        val g = guest(session)
        val line = session.lines.first()
        session.grab(session.gripAt(line, line.typed!!.signs.lastIndex)!!)
        engine.asked.clear()
        val looked = engine.looked
        for (i in 1..12) {
            assertTrue(session.pull(i))
            g.sync()
            page.frames(guests, 64)
        }
        assertEquals("the axes stand still", emptyList<String>(), engine.asked.filter { "\naxes" in it })
        assertTrue("and the curve goes along", engine.asked.size > 12)
        page.wait(guests, 200)
        assertEquals("they give way when it rests", 1, engine.asked.count { "\naxes" in it })
        page.wait(guests, 2_000)
        assertFalse(page.frameAsked)
        session.letGo()
        g.sync()
        page.wait(guests, 200)
        assertEquals("letting go changes nothing", 1, engine.asked.count { "\naxes" in it })
        assertEquals("and a finger can find the places of the curve", looked + 1, engine.looked)
    }

    @Test
    fun anAxisEndsEightMillimetresBeforeTheEdgeOfThePage() {
        val session = testSession()
        val g = guest(session)
        for (end in AxisEnd.entries) {
            assertTrue(g.take(session.handle(end)))
            val way = if (end == AxisEnd.RIGHT || end == AxisEnd.BOTTOM) 9_000f else -9_000f
            g.move(if (end.horizontal) way else 0f, if (end.horizontal) 0f else way)
            g.letGo()
        }
        val r = session.range
        val a = PlotArea.of(session.originX, session.originY, session.tickX, session.tickY, r)
        val edge = PlotGuest.EDGE_PT
        assertTrue("$a", a.left >= edge && a.top >= edge && a.right <= 595 - edge && a.bottom <= 842 - edge)
        assertTrue("and not one tick earlier", a.left - TICK < edge && a.top - TICK < edge && a.right + TICK > 595 - edge && a.bottom + TICK > 842 - edge)
        // only the first quadrant, for a v-t diagram
        for (end in listOf(AxisEnd.LEFT, AxisEnd.BOTTOM)) {
            assertTrue(g.take(session.handle(end)))
            g.move(if (end.horizontal) 9_000f else 0f, if (end.horizontal) 0f else -9_000f)
            g.letGo()
        }
        assertEquals(0 to 0, session.range.left to session.range.bottom)
        assertEquals("0 ≤ y ≤ ${session.range.top}", pill.text)
    }

    @Test
    fun closeTicksGoBySeveralAndASmallPageHasTwoHandles() {
        val session = testSession()
        val g = guest(session)
        // 5.7 dp for a tick
        page.scale = 0.4f
        page.fitScale = 0.9f
        draw()
        assertTrue(g.take(session.handle(AxisEnd.RIGHT)))
        val at = session.handle(AxisEnd.RIGHT)
        val seen = HashSet<Int>()
        for (i in 0..60) {
            g.move(at.first + i, at.second)
            seen += session.range.right
        }
        g.letGo()
        assertEquals("by five: $seen", setOf(5, 10), seen)
        page.fitScale = 1.1f
        draw()
        page.frames(guests)
        assertFalse(g.take(session.handle(AxisEnd.LEFT), PointerKind.STYLUS))
        assertTrue(g.take(session.handle(AxisEnd.TOP), PointerKind.STYLUS))
        g.letGo()
    }

    /** In a window that is small itself nearly all of the page is seen, and still there is no room for four. */
    @Test
    fun inASmallWindowThePageHasTwoHandlesToo() {
        val session = testSession()
        val g = guest(session)
        page.fitScale = 1f
        for ((scale, isThere) in listOf(0.35f to true, 0.28f to false)) {
            page.scale = scale * page.density
            draw()
            page.frames(guests)
            assertEquals("$scale", isThere, g.take(session.handle(AxisEnd.BOTTOM), PointerKind.STYLUS))
            if (isThere) g.letGo()
            assertTrue(g.take(session.handle(AxisEnd.RIGHT), PointerKind.STYLUS))
            g.letGo()
        }
    }

    // --------------------------------------------------------------- moving all of it

    @Test
    fun aFingerMovesTheGraphAndThePenWritesOnIt() {
        val session = testSession().press("x² − 3")
        val g = guest(session)
        val on = page.screenX(230f) to page.screenY(260f)
        assertFalse("the pen writes", g.take(on, PointerKind.STYLUS))
        assertFalse("beside it", g.take(page.screenX(500f) to page.screenY(700f)))
        assertTrue("the pen takes a handle", g.take(session.handle(AxisEnd.LEFT), PointerKind.STYLUS))
        g.letGo()
        assertFalse(guests.letsPinch)
        assertTrue(guests.claim(on.first, on.second, PointerKind.FINGER))
        assertEquals(Held.Graph, session.held)
        assertTrue(guests.letsPinch)
        engine.asked.clear()
        page.ticks.clear()
        // 7 pt lie between two crossings and 4.25 pt are 1.5 mm: at 1.2 pt it is held, half-way it is not
        g.move(on.first + 1.2f * page.scale, on.second)
        assertEquals(200f, session.originX, 1e-3f)
        g.move(on.first + 7f * page.scale, on.second + 5f * page.scale)
        assertEquals(207f, session.originX, 1e-2f)
        assertEquals(305f, session.originY, 1e-2f)
        g.move(on.first + 27.5f * page.scale, on.second + 15f * page.scale)
        assertEquals("two squares to the right, one down", 200f + 28.3465f, session.originX, 1e-2f)
        assertEquals(300f + 14.17325f, session.originY, 1e-2f)
        assertEquals("the crossing it came from is not caught, the next one once", listOf(Tick.SNAP), page.ticks)
        assertEquals("the engine is not needed", 0, engine.asked.size)
        g.letGo()
        val (x, y) = session.handle(AxisEnd.RIGHT)
        assertTrue("the handles are where it is now", abs(g.nodes[1].x - x) < 0.6f && abs(g.nodes[1].y - y) < 0.6f)
        page.frames(guests)
        g.onViewSettled()
        assertTrue("and nothing glides: ${engine.asked.size}", engine.asked.size <= 2)
        assertTrue("$x, $y, ${g.nodes[1]}", abs(g.nodes[1].x - x) < 0.6f && abs(g.nodes[1].y - y) < 0.6f)
        // a tap moves nothing
        assertTrue(g.take(on))
        g.move(on.first + 9f, on.second)
        g.letGo(tap = true)
        assertEquals(200f + 28.3465f, session.originX, 1e-2f)
        // it stays on the page
        assertTrue(g.take(on))
        g.move(9_000f, 9_000f)
        g.letGo()
        val a = PlotArea.of(session.originX, session.originY, session.tickX, session.tickY, session.range)
        assertEquals(595f - PlotGuest.EDGE_PT, a.right, 1.5f * 72 / 25.4f)
        assertTrue("$a", a.right <= 595f - PlotGuest.EDGE_PT + 0.01f && a.bottom <= 842f - PlotGuest.EDGE_PT + 0.01f)
    }

    // ---------------------------------------------------------------------- tangents

    @Test
    fun aPointFollowsTheFingerAlongItsCurve() {
        val session = testSession().press("x² − 3")
        val f = session.lines.first() as GraphLine.Function
        session.addTangent(f)
        val t = session.lines.last() as GraphLine.Tangent
        session.setTangent(t, 1.0)
        val g = guest(session)
        fun at(x: Double, y: Double) = page.screenX(200f + x.toFloat() * TICK) to page.screenY(300f - y.toFloat() * TICK)
        assertTrue(g.take(at(1.0, -2.0), PointerKind.STYLUS))
        assertEquals(Held.Point(t), session.held)
        page.ticks.clear()
        fun PlotGuest.move(x: Double, y: Double) = at(x, y).let { move(it.first, it.second) }
        // to the side of the curve, which is as good as on it
        g.move(1.3 + 0.52, -1.31 - 0.2)
        assertEquals("the nearest place of the curve, not the one below the finger", 1.3, t.x0, 0.011)
        assertTrue(pill.text, pill.text.startsWith("m ≈ 2,6") || pill.text == "m = 2,6")
        assertEquals("nothing caught", emptyList<Tick>(), page.ticks)
        g.move(1.52, -0.7)
        assertEquals("falls onto the half", 1.5, t.x0, 1e-9)
        assertEquals("m = 3" to listOf(Tick.SNAP), pill.text to page.ticks)
        val place = pill.place as PlaceAbove
        assertEquals("above the point, which is on the curve", at(1.5, -0.75), place.x to place.y)
        assertTrue("and above the graph", place.top < page.screenY(300f - session.range.top * TICK))
        g.move(9.0, 40.0)
        assertTrue("not beyond the axes: ${t.x0}", t.x0 in 2.0..3.0)
        engine.asked.clear()
        g.move(2.0, 1.0)
        assertEquals("only the line is drawn anew", 1, engine.asked.size)
        g.letGo(cancelled = true)
        assertEquals("taken back", 1.0, t.x0, 1e-9)
    }

    @Test
    fun whereThereIsNoTangentOnlyThePointStays() {
        val session = testSession().press("| x )")
        val f = session.lines.first() as GraphLine.Function
        session.addTangent(f)
        val t = session.lines.last() as GraphLine.Tangent
        session.setTangent(t, 1.0)
        val g = guest(session)
        g.take(page.screenX(200f + TICK) to page.screenY(300f - TICK))
        g.move(page.screenX(200f + 0.7f * TICK), page.screenY(300f - 0.7f * TICK))
        assertEquals("m = 1", pill.text)
        g.move(page.screenX(200f + 0.05f * TICK), page.screenY(300f))
        assertEquals(0.0, t.x0, 1e-9)
        assertFalse("the corner of |x|", t.isDrawn)
        assertFalse(pill.isShown)
        assertEquals("no line, not even the last one", 0, PlotOutlines.Native.preview(engine.asked.last()).take(4).sumOf { it.toInt() })
        draw()
        g.letGo()
        assertTrue("it can be taken there again", g.take(page.screenX(200f) to page.screenY(300f), PointerKind.STYLUS))
        g.letGo()
    }

    // ----------------------------------------------------------------- on its way

    @Test
    fun typingLetsTheCurveGlideAndThePenEndsThat() {
        val session = testSession().press("x")
        val g = guest(session)
        engine.asked.clear()
        session.press("xⁿ 2")
        g.sync()
        assertEquals("x^(2)", g.session.lines.first().let { (it as GraphLine.Function).term })
        val frames = page.frames(guests)
        val curves = engine.curves()
        assertTrue("$frames frames, ${curves.size} curves", frames in 12..22 && curves.size in 8..22)
        assertTrue(curves.first(), curves.first().contains("(1-0."))
        assertTrue(curves.last(), curves.last().endsWith("solid x^(2)"))
        assertFalse(page.frameAsked)
        // the pen comes down half-way
        session.press("+ 2")
        g.sync()
        page.frames(guests, ms = 48)
        engine.asked.clear()
        assertFalse(g.onStrokeStarting(null))
        assertTrue(engine.curves().last().endsWith("solid x^(2)+2"))
        engine.asked.clear()
        page.frames(guests)
        assertEquals("nothing more", emptyList<String>(), engine.curves())
        // and while it writes nothing glides
        page.isWriting = true
        session.press("+ x")
        g.sync()
        assertEquals(listOf("x^(2)+2+x"), engine.curves().map { it.substringAfter("solid ") })
        assertTrue(page.frames(guests) <= 1)
    }

    @Test
    fun aNameIsThereAsMuchAsItsCurve() {
        val session = testSession().press("x").apply { addFunction() }.press("x + 1")
        val second = session.lines.last() as GraphLine.Function
        val glide = PlotGlide { "ln" !in it }
        val painter = PlotPainter()
        val drawer = PlotDrawer(AtOnce, AtOnce) { painter.show(it, glide = painter.axes != null) }
        val bmp = Bitmap.createBitmap(1200, 1400, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp).apply { scale(2.5f, 2.5f) }
        val pixels = IntArray(bmp.width * bmp.height)
        fun blue(): Int {
            bmp.eraseColor(PaperColors.WHITE)
            glide.frame()?.let(drawer::draw)
            painter.draw(canvas, page.ground, glide.curves, 1f, exact = false)
            bmp.getPixels(pixels, 0, bmp.width, 0, 0, bmp.width, bmp.height)
            return pixels.count { (it and 0xFF) - (it shr 16 and 0xFF) > 40 }
        }
        fun alpha() = glide.curves.first { it.curve.line === second }.alpha
        glide.show(PlotSheet.of(session)!!, glide = false)
        assertTrue(blue() > 1_000)
        session.press("⌫ ⌫ ⌫ ln x")
        glide.show(PlotSheet.of(session)!!, glide = true)
        var empty = 0
        repeat(80) {
            val seen = blue()
            if (alpha() <= 0.05f) {
                empty++
                assertEquals("the name alone after ${it * 8} ms", 0, seen)
            }
            glide.step(0.008f)
            painter.step(0.008f)
        }
        assertTrue("$empty", empty in 1..3)
        assertTrue(blue() > 1_000)
        assertTrue(painter.isResting)
    }

    @Test
    fun whenTheEngineIsSlowOnlyTheNewestFrameIsDrawn() {
        val jobs = ArrayDeque<Runnable>()
        val session = testSession().press("x")
        val g = guest(session, background = { jobs.add(it) })
        while (jobs.isNotEmpty()) jobs.removeFirst().run()
        page.frames(guests)
        while (jobs.isNotEmpty()) jobs.removeFirst().run()
        engine.asked.clear()
        session.press("xⁿ 2")
        g.sync()
        page.frames(guests) // twelve frames while the engine sits on the first one
        assertEquals("one at a time", 1, jobs.size)
        jobs.removeFirst().run()
        assertEquals("and only the last", listOf("x^(2)"), engine.curves().map { it.substringAfter("solid ") })
        assertTrue(jobs.isEmpty())
    }

    @Test
    fun aGraphThatIsTakenAwayFadesOut() {
        val session = testSession().press("x² − 3")
        val g = guest(session)
        var gone = 0
        g.onGone = { gone++; guests.remove(g) }
        g.leave()
        assertFalse(g.take(session.handle(AxisEnd.RIGHT)))
        assertEquals("the system has its gestures back", 0, page.excluded.size)
        val frames = page.frames(guests)
        assertTrue("$frames frames", frames in 3..12)
        assertEquals(1 to null, gone to guests.find(PlotGuest::class.java))
        assertFalse(page.frameAsked)
    }

    @Test
    fun whatIsInsertedStaysUntilThePageShowsIt() {
        val session = testSession().press("x² − 3")
        val g = guest(session)
        var gone = 0
        g.onGone = { gone++ }
        g.land(InsertedInk(0f, 0f, 300f, 300f, 3L))
        page.frames(guests, ms = 320)
        assertEquals("the tiles are not there yet", 0, gone)
        assertTrue(page.frameAsked)
        page.shows = true
        assertTrue(page.frames(guests) <= 2)
        assertEquals(1, gone)
        assertFalse(page.frameAsked)
    }

    @Test
    fun functionsForAxesThatAreInkHaveNoHandles() {
        val session = testSession(drawn = 1).press("x² − 3")
        val g = PlotGuest(session, page, pill, PlotArea.of(200f, 300f, TICK, TICK, GraphRange()), background = AtOnce, main = AtOnce, engine = engine)
        guests.add(g)
        g.sync()
        page.frames(guests)
        assertTrue(engine.asked.none { "\naxes " in it })
        assertFalse(g.take(session.handle(AxisEnd.RIGHT)))
        assertFalse("a finger moves nothing: the axes are ink", g.take(page.screenX(210f) to page.screenY(290f)))
        assertEquals(0 to 0, page.excluded.size to g.nodes.size)
    }

    @Test
    fun aHandleCanBeAdjustedWithoutBeingPulled() {
        val session = testSession()
        val g = guest(session)
        assertEquals(listOf("−5", "5", "−4", "4"), AxisEnd.entries.map(g::endValue))
        assertTrue(g.adjust(AxisEnd.LEFT, 1))
        assertEquals("−6", g.endValue(AxisEnd.LEFT))
        assertTrue(g.adjust(AxisEnd.TOP, -3))
        assertFalse(g.adjust(AxisEnd.TOP, -1))
        assertEquals("1", g.endValue(AxisEnd.TOP))
        assertNotNull(g.nodes[3])
    }
}
