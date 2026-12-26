package de.finnbusse.betternotes.feature.editor.graph

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.geometry.Rect
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.editor.canvas.PageGuests
import de.finnbusse.betternotes.feature.editor.canvas.PointerKind
import de.finnbusse.betternotes.feature.editor.canvas.PrintedGrid
import de.finnbusse.betternotes.feature.editor.canvas.Tick
import de.finnbusse.betternotes.feature.editor.canvas.warmUpNativeGraphics
import de.finnbusse.betternotes.feature.editor.chrome.MeasurePillState
import java.lang.management.ManagementFactory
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

private const val CM = GraphSession.CENTIMETRE

/** A finger on the curves and on the sliders of a graph that is open. 1 cm is 95.8 px and 47.9 dp here. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlotTouchTest {
    private val page = TestPlotCanvas()
    private val pill = MeasurePillState()
    private val guests = PageGuests({ false }, { page.redraws++ })
    private val engine = CountingOutlines()
    private val picture by lazy { Bitmap.createBitmap(2400, 3000, Bitmap.Config.ARGB_8888) }
    private val squares = PrintedGrid.of(PaperTemplate.GRID, CM / 2, 595f, 842f)

    @Before
    fun setUp() = warmUpNativeGraphics()

    private fun guest(session: GraphSession) = PlotGuest(session, page, pill, squares, background = AtOnce, main = AtOnce, engine = engine).also {
        guests.add(it)
        it.sync()
        page.wait(guests, 1_000)
        draw()
    }

    /** The values of `a` that a [kind] of line was drawn with since the last [CountingOutlines.asked] was cleared, one after the other. */
    private fun letters(kind: String) = engine.asked.filter { "\n$kind " in it }.mapNotNull { text -> text.lines().firstOrNull { it.startsWith("let a ") }?.drop(6) }.distinct()

    private fun draw() = guests.draw(Canvas(picture))

    /** Where ([x], [y]) of the axes is on the screen. */
    private fun GraphSession.at(x: Double, y: Double) = page.screenX(originX + x.toFloat() * CM) to page.screenY(originY - y.toFloat() * CM)
    private fun GraphSession.slider(letter: Char) = sliders.first { it.letter == letter }

    /** Where the knob of [letter] is on the screen, [dx] dp beside it. */
    private fun GraphSession.knob(letter: Char, dx: Float = 0f): Pair<Float, Float> {
        val s = slider(letter)
        val ticks = s.value.parts.toFloat() / s.line.tick.parts
        return page.screenX(originX + s.place!!.x + ticks * CM) + dx * page.density to page.screenY(originY + s.place!!.y)
    }

    private fun PlotGuest.take(at: Pair<Float, Float>, kind: PointerKind = PointerKind.FINGER) = claim(at.first, at.second, kind)
    private fun PlotGuest.move(at: Pair<Float, Float>) = move(at.first, at.second)
    private fun PlotGuest.letGo(at: Pair<Float, Float> = 0f to 0f, tap: Boolean = false, cancelled: Boolean = false) = end(at.first, at.second, 0f, 0f, tap, cancelled)

    private fun PlotGuest.tap(at: Pair<Float, Float>) {
        assertTrue(take(at))
        page.now += 60
        letGo(at, tap = true)
    }

    // ------------------------------------------------------------------------- a curve

    @Test
    fun aFingerRunsAlongACurveAndNothingStaysOfIt() {
        val session = testSession().press("− 3 x + x xⁿ 3")
        val g = guest(session)
        assertTrue(g.take(session.at(1.4, -1.35)))
        assertNull("nothing is held that a step of undo would come from", session.held)
        assertTrue("a second finger zooms the page", g.letsPinch)
        assertTrue(pill.text, Regex("\\(1,\\d\\d \\| −1,\\d\\d\\)").matches(pill.text))
        page.ticks.clear()
        page.now += 100
        g.move(session.at(1.03, -2.1))
        assertEquals("T(1 | −2)" to listOf(Tick.SNAP), pill.text to page.ticks)
        page.now += 100
        g.move(session.at(1.72, 0.05))
        assertEquals("N(≈1,73 | 0)", pill.text)
        page.now += 100
        // far off the line it has the point all the same
        g.move(session.at(0.0, -3.0))
        assertTrue(pill.text, pill.text.startsWith("(") || pill.text.startsWith("T"))
        g.letGo()
        page.frames(guests, 200)
        assertTrue("name and place can be read", pill.isShown)
        assertEquals(emptyList<GraphCross>(), session.crosses)
        page.wait(guests, 2_000)
        assertFalse("at rest", page.frameAsked)
        val typed = testSession().press("− 3 x + x xⁿ 3").apply { undo(page = false) }
        session.undo(page = false)
        assertEquals("the last step is still the last key", typed.f.term, session.f.term)
    }

    @Test
    fun aFingerBesideTheCurveMovesThePageOrTheGraph() {
        val session = testSession().press("x²")
        val g = guest(session)
        // 14 dp are 28 px
        val (x, y) = session.at(0.0, 0.0)
        assertTrue(g.take(x to y + 27f))
        assertEquals("T(0 | 0)", pill.text)
        g.letGo()
        assertTrue(g.take(x to y + 40f))
        assertEquals("the graph as a whole", Held.Graph, session.held)
        g.letGo(cancelled = true)
        assertFalse("the pen writes on it", g.take(x to y, PointerKind.STYLUS))
        assertFalse(g.take(x to y, PointerKind.ERASER))
    }

    @Test
    fun aTapSetsACrossAndTheNextTakesItAway() {
        val session = testSession().press("x² − 3")
        val g = guest(session)
        page.ticks.clear()
        g.tap(session.at(1.41, -1.0))
        val cross = session.crosses.single()
        assertNull("an ordinary place", cross.kind)
        assertEquals("the one that was said", "(1,41 | −1,01)" to 1.41, pill.text to cross.x)
        assertEquals(listOf(Tick.SNAP), page.ticks)
        page.wait(guests, 1_000)
        page.ticks.clear()
        g.tap(session.at(0.0, -3.0))
        assertEquals(listOf(PlaceKind.LOW, null), session.crosses.map { it.kind }.sortedBy { it == null })
        assertEquals("it had caught when the finger came down", listOf(Tick.SNAP), page.ticks)
        page.wait(guests, 1_000)
        page.ticks.clear()
        g.tap(session.at(1.41, -1.0))
        assertEquals(listOf(PlaceKind.LOW) to listOf(Tick.SOFT), session.crosses.map { it.kind } to page.ticks)
        session.undo(page = false)
        assertEquals("each is a step", 2, session.crosses.size)
    }

    @Test
    fun twoTapsAreThePageAndLeaveNothing() {
        val session = testSession().press("x² − 3")
        val g = guest(session)
        assertTrue(g.take(session.at(1.41, -1.0)))
        assertTrue("the page counts it", g.tapCounts)
        g.letGo(session.at(1.41, -1.0), tap = true)
        assertEquals(1, session.crosses.size)
        page.now += 150
        assertFalse("the second is left to the page", g.take(session.at(1.45, -1.0)))
        guests.onDoubleTap()
        assertEquals(0, session.crosses.size)
        assertFalse("and there is nothing to take up again", session.canRedo(page = false))
        page.now += 500
        assertTrue(g.take(session.at(1.45, -1.0)))
        g.letGo(cancelled = true)
        assertEquals(0, session.crosses.size)
    }

    @Test
    fun aFingerThatOnlyReadsLeavesNoCross() {
        val session = testSession().press("x² − 3")
        val g = guest(session)
        g.take(session.at(0.0, -3.0))
        g.letGo(session.at(0.0, -3.0), tap = false)
        assertEquals(0, session.crosses.size)
    }

    // ------------------------------------------------------------------------ a slider

    @Test
    fun theSliderComesWithItsLetterRightOfTheGraph() {
        val session = testSession(range = GraphRange(-3, 3, -3, 3)).press("x² + a")
        val g = guest(session)
        val s = session.slider('a')
        assertNotNull(s.place)
        assertFalse(s.place!!.isByHand)
        val x = session.originX + s.place!!.x
        val y = session.originY + s.place!!.y
        assertTrue("right of the axes: $x", x + s.line.from * CM > session.originX + 3 * CM + 14f)
        assertEquals("on a printed line", 0f, ((y - squares.y0) / squares.dy).let { abs(it - Math.round(it)) }, 0.01f)
        assertTrue("its place is no step of undo", session.undo(page = false) == Turn.GRAPH && session.sliders.isEmpty())
        g.sync()
        page.wait(guests, 500)
        assertTrue(session.canRedo(page = false))
        session.redo(page = false)
        assertEquals("where it was", x, session.originX + session.slider('a').place!!.x, 1e-3f)
    }

    @Test
    fun aKnobIsPulledInOneStepAndTheCurveGoesAlong() {
        val session = testSession(range = GraphRange(-3, 3, -3, 3)).press("x² + a")
        val g = guest(session)
        engine.asked.clear()
        assertTrue(g.take(session.knob('a', 10f)))
        assertTrue(session.isHeld)
        assertFalse("there is no pill at a slider", pill.isShown)
        val (x, y) = session.knob('a', 10f)
        assertEquals("taking hold changes nothing", "1", session.slider('a').value.term)
        var way = 0f
        while (way < 1.5f * CM * page.scale) {
            way += 5f
            g.move(x + way, y + 30f)
            page.frames(guests, 16)
        }
        val value = session.slider('a').value.parts / 10_000.0
        assertTrue("about 2.5: $value", value in 2.3..2.6)
        val curves = letters("graph")
        assertTrue("the curve follows the finger, not the tenths: $curves", curves.size > 20 && curves.count { it.length > 3 } > 15)
        assertTrue("the name says tenths", letters("slider").all { it.length <= 3 })
        assertEquals("the axes stand still", emptyList<String>(), engine.asked.filter { "\naxes" in it })
        engine.asked.clear()
        page.wait(guests, 200)
        assertTrue("numbers give way when it rests", engine.asked.any { "axes" in it })
        g.letGo()
        val after = session.slider('a').value.term
        page.wait(guests, 2_000)
        draw()
        assertFalse(page.frameAsked)
        assertEquals("one step", Turn.GRAPH to "1", session.undo(page = false) to session.slider('a').value.term)
        session.redo(page = false)
        assertEquals(after, session.slider('a').value.term)
    }

    /** Pulls the knob of a by [px] and leaves the finger there. */
    private fun PlotGuest.pullKnob(session: GraphSession, px: Float) {
        val (x, y) = session.knob('a')
        assertTrue(take(x to y))
        var way = 0f
        while (way < px) {
            way = minOf(way + 5f, px)
            page.now += 16
            move(x + way, y)
            guests.step(.016f)
        }
    }

    /** The numbers of the axes have their places for the curves of now. */
    private fun areNumbersInPlace(session: GraphSession) = letters("axes").lastOrNull() == session.slider('a').value.term

    @Test
    fun theNumbersOfTheAxesGiveWayAsSoonAsTheFingerRests() {
        val session = testSession(range = GraphRange(-3, 3, -3, 3)).press("x² + a")
        val g = guest(session)
        // between two tenths: when it rests the knob goes to one of them, and the curve with it
        for (px in listOf(1.33f, 1.37f, .84f)) {
            g.pullKnob(session, px * CM * page.scale)
            engine.asked.clear()
            val from = page.now
            var ms = 0L
            page.frames(guests, 400) { if (ms == 0L && areNumbersInPlace(session)) ms = page.now - from }
            assertTrue("after $ms ms", ms in 100..160)
            g.letGo(cancelled = true)
            page.wait(guests, 1_000)
        }
    }

    @Test
    fun theNumbersOfTheAxesGiveWayWhenItIsLetGoHoweverLongTheFingerHasRested() {
        val session = testSession(range = GraphRange(-3, 3, -3, 3)).press("x² + a")
        val g = guest(session)
        for (rest in 0..320 step 16) {
            g.pullKnob(session, 1.33f * CM * page.scale)
            engine.asked.clear()
            page.frames(guests, rest)
            g.letGo()
            page.frames(guests, 32)
            assertTrue("a rest of $rest ms", areNumbersInPlace(session))
            assertFalse(session.isHeld)
            page.wait(guests, 2_000)
            session.undo(page = false)
            g.sync()
            page.wait(guests, 1_000)
        }
    }

    @Test
    fun aPullThatIsTakenAwayWasNeverThere() {
        val session = testSession(range = GraphRange(-3, 3, -3, 3)).press("x² + a")
        val g = guest(session)
        val (x, y) = session.knob('a')
        g.take(x to y)
        for (i in 1..20) {
            page.now += 16
            g.move(x + 8f * i, y)
        }
        assertFalse(session.slider('a').value.term == "1")
        g.letGo(cancelled = true)
        assertEquals("1", session.slider('a').value.term)
        assertFalse(session.isHeld)
        page.wait(guests, 1_000)
        assertFalse(page.frameAsked)
    }

    @Test
    fun aSliderIsCarriedByItsNameAndTheValueIsTypedWithATap() {
        val session = testSession(range = GraphRange(-3, 3, -3, 3)).press("x² + a")
        val g = guest(session)
        var typed: Char? = null
        g.onType = { typed = it }
        val s = session.slider('a')
        val old = s.place!!
        fun name() = page.screenX(session.originX + s.place!!.x + s.line.from * CM + 10f) to page.screenY(session.originY + s.place!!.y - 14f)
        g.tap(name())
        assertEquals('a', typed)
        assertEquals(old, s.place)
        val (x, y) = name()
        g.take(x to y)
        g.move(x + 5f, y)
        assertEquals("not moved by a finger that trembles", old, s.place)
        g.move(x + 20f, y)
        assertEquals(Held.Slider('a'), session.held)
        page.ticks.clear()
        // 3.3 cm down: the printed lines are half a centimetre apart
        g.move(x + 20f, y + 3.45f * CM * page.scale)
        assertEquals(old.y + 3.5f * CM, s.place!!.y, 0.01f)
        assertEquals(listOf(Tick.SNAP), page.ticks)
        g.letGo()
        assertTrue(s.place!!.isByHand)
        assertEquals("one step", Turn.GRAPH, session.undo(page = false))
        assertEquals(old, session.slider('a').place)
    }

    @Test
    fun aSliderInTheWayOfALongerAxisGoesElsewhere() {
        val session = testSession(range = GraphRange(-3, 2, -3, 3)).apply { moveOrigin(120f, 200f) }.press("x² + a")
        val g = guest(session)
        val old = session.slider('a').place!!
        val end = page.screenX(session.originX + 2 * CM + 14f + 3.4f + 0.52f * 8.15f) + 30f to page.screenY(session.originY)
        assertTrue(g.take(end))
        g.move(end.first + 5 * CM * page.scale, end.second)
        assertEquals("not before it is let go", old, session.slider('a').place)
        g.letGo()
        val now = session.slider('a').place!!
        assertTrue("$now", now != old)
        val b = SliderSpots.box(session.slider('a').line, session.originX + now.x, session.originY + now.y)
        val axes = Rect(session.originX - 3 * CM, session.originY - 3 * CM, session.originX + session.range.right * CM, session.originY + 3 * CM)
        assertFalse("$b", b.overlaps(axes))
        session.undo(page = false)
        assertEquals("with the axis in one step", 2 to old, session.range.right to session.slider('a').place)
    }

    @Test
    fun aGraphTakesItsSlidersAlong() {
        val session = testSession(range = GraphRange(-3, 3, -3, 3)).press("x² + a")
        val g = guest(session)
        val place = session.slider('a').place!!
        val at = session.at(2.6, -1.5)
        assertTrue(g.take(at))
        assertEquals(Held.Graph, session.held)
        g.move(at.first, at.second + 2 * CM * page.scale)
        draw()
        g.letGo()
        assertEquals(place, session.slider('a').place)
        assertEquals(300f + 2 * CM, session.originY, 0.5f)
    }

    // ------------------------------------------------------------------- it comes with its curve

    @Test
    fun theKnobRunsWithTheCurveWhenTheCurveMoves() {
        val session = testSession(range = GraphRange(-3, 3, -3, 3)).press("x²")
        val g = guest(session)
        engine.asked.clear()
        session.press("+ a")
        g.sync()
        page.frames(guests)
        val values = letters("slider")
        assertTrue("it counts: $values", values.size > 5 && values == values.sortedBy { it.toFloat() })
        assertEquals("from 0 to its value", "0" to "1", values.first() to values.last())
        // √ is no curve that bends: one fades into the other, and the knob stands
        val root = testSession(range = GraphRange(-3, 3, -3, 3)).press("√ x")
        val other = PlotGuest(root, page, pill, squares, background = AtOnce, main = AtOnce, engine = engine)
        guests.add(other)
        other.sync()
        page.wait(guests, 1_000)
        engine.asked.clear()
        root.press(") + a")
        other.sync()
        page.frames(guests)
        assertEquals(listOf("1"), letters("slider"))
    }

    // -------------------------------------------------------------------- an eraser near it

    /** An eraser asks with every event as long as it has not met the graph. */
    @Test
    fun anEraserLearnsWhatItTouchesAndLeavesNoGarbageBehind() {
        val session = testSession(range = GraphRange(-3, 3, -3, 3)).press("x² + 1")
        val g = guest(session)
        fun touches(x: Float, y: Float) = g.touches(floatArrayOf(session.originX + x * CM, session.originY - y * CM), 1, 4f)
        val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        val me = Thread.currentThread().id
        repeat(3) {
            assertTrue("the curve", touches(1f, 2f))
            assertFalse("between curve and axis", touches(-2f, 2f))
        }
        val from = threads.getThreadAllocatedBytes(me)
        repeat(200) { touches(-2f, 2f) }
        val bytes = (threads.getThreadAllocatedBytes(me) - from) / 200
        assertTrue("$bytes bytes for each", bytes < 8_000)
        // it is where it is drawn, also when it has just been carried
        session.moveOrigin(session.originX + 60f, session.originY)
        g.sync()
        page.wait(guests, 1_000)
        assertTrue("the curve elsewhere", touches(1f, 2f))
        assertFalse(touches(-2f, 2f))
    }
}
