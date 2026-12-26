package de.finnbusse.betternotes.feature.editor.graph

import de.finnbusse.betternotes.core.engine.NativeEngine
import kotlin.math.PI
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4

/** What a finger finds on a curve, in what it says of it and in what it catches. */
@RunWith(AndroidJUnit4::class)
class CurvePlacesTest {
    private fun places(term: String, vararg others: String, unit: TickUnit = TickUnit.ONE, to: Double = 5.0): CurvePlaces =
        PlotOutlines.Native.places(PlacesQuestion(term, others.toList(), -to, to, 1024, decimalsOf(unit), decimalsOf(unit), unit.isPi))

    private fun CurvePlaces.said(decimal: Char = ',') = places.map { PointWords.of(SaidPoint(it.saidX, it.saidY, it.kind), decimal) }

    @Test
    fun placesAreSaidAsAtSchool() {
        assertEquals(listOf("N(−1 | 0)", "T(1 | −4)", "N(3 | 0)").let { listOf(it[0], "(0 | −3)", it[1], it[2]) }, places("x^(2)-2x-3").said())
        assertEquals(listOf("(−1, 0)", "(0, −3)", "Min(1, −4)", "(3, 0)"), places("x^(2)-2x-3").said('.'))
        val cubic = places("x^(3)-3x")
        assertEquals(listOf("N(≈−1,73 | 0)", "H(−1 | 2)", "W(0 | 0)", "T(1 | −2)", "N(≈1,73 | 0)"), cubic.said())
        assertTrue("the place of a turning point is where three things are", cubic.places[2].isA(PlaceKind.ZERO) && cubic.places[2].isA(PlaceKind.Y_AXIS))
        assertEquals("π is π", listOf("H(π/2 | 1)", "W(π | 0)"), places("sin(x)", unit = TickUnit.PI_UNIT, to = 4.0).said().takeLast(2))
        assertTrue(places("x^(3)").places.single { it.isSaddle }.isA(PlaceKind.BEND))
    }

    @Test
    fun aPlaceIsAsExactAsItIsKnown() {
        val zero = places("x^(3)-3x").places.last()
        assertEquals("with all its digits, not 1.73", sqrt(3.0), zero.term.toDouble(), 1e-9)
        assertEquals("-1", places("x^(3)-3x").places[1].term)
        assertEquals("π/2", places("sin(x)", unit = TickUnit.PI_UNIT, to = 4.0).places.first { it.x > 1 }.term)
        for (x in listOf(0.0, 1.5, -2.25, 1e-12, 123456789.125)) assertEquals(x, PlaceText.read(PlaceText.of(x))!!, 0.0)
        assertFalse(PlaceText.of(1e-12).contains('E'))
        assertEquals(listOf(-PI / 6, 3 * PI, PI), listOf("-π/6", "3π", "π").map { PlaceText.read(it)!! })
        assertNull(PlaceText.read("x"))
    }

    @Test
    fun crossingsKnowTheOtherCurve() {
        val found = places("x^(2)", "x+2", "4")
        assertEquals(listOf(-2.0, -1.0, 2.0), found.places.filter { it.isA(PlaceKind.CROSSING) }.map { it.x })
        assertEquals(-1.0, found.of(PlaceKind.CROSSING, 0)[0].x, 0.0)
        assertEquals("2 is on both", listOf(1, 1), listOf(0, 1).map { found.of(PlaceKind.CROSSING, it).indexOf(found.places.last { p -> p.isA(PlaceKind.CROSSING) }) })
        assertNull(found.of(PlaceKind.CROSSING, 1).getOrNull(2))
        assertEquals(0.0, found.of(PlaceKind.LOW, -1).single().x, 0.0)
        assertNull(found.at(0.3, 0.1))
    }

    @Test
    fun decimalsFollowTheUnitOfTheAxis() {
        assertEquals(listOf(3, 2, 2, 2, 1, 1, 0, 2), listOf(TickUnit(0.2), TickUnit(0.5), TickUnit.ONE, TickUnit(5.0), TickUnit(10.0), TickUnit(50.0), TickUnit(100.0), TickUnit(PI / 2)).map(::decimalsOf))
    }

    // ------------------------------------------------------------------------------- beads

    private fun place(x: Double, bit: Int) = CurvePlace(x, 0.0, bit, SaidNumber(x, 0), SaidNumber(0.0, 0))
    private fun bead(x: Float, bit: Int = NativeEngine.PLOT_ZERO) = Beads.Bead(place(x.toDouble(), bit), x, 0f)

    @Test
    fun beadsKeepApartAndTheMoreImportantOneStays() {
        val all = listOf(bead(0f), bead(5f, NativeEngine.PLOT_HIGH), bead(13f, NativeEngine.PLOT_BEND), bead(14f, NativeEngine.PLOT_Y_AXIS), bead(30f))
        assertEquals(listOf(5.0, 14.0, 30.0), Beads.apart(all).map { it.place.x }.sorted())
        assertFalse("not under the point", Beads.isSeen(bead(20f), 3, 12f, 0f))
        assertTrue(Beads.isSeen(bead(20f), 3, 11f, 0f))
        assertTrue("few are all seen", Beads.isSeen(bead(200f), 12, 0f, 0f))
        assertFalse("of many those nearby", Beads.isSeen(bead(200f), 13, 0f, 0f))
        assertTrue(Beads.isSeen(bead(48f), 13, 0f, 0f))
    }

    // ---------------------------------------------------------------------------- catching

    @Test
    fun aPlaceCatchesThePointAndHoldsItALittleLonger() {
        val catch = CurveCatch(48f)
        val beads = listOf(bead(100f), bead(118f))
        fun to(x: Float) = catch.move(x, 0f, 0.3, beads, 1000f) { true }
        assertFalse(to(91f))
        assertTrue("at 8 dp, however fast", to(92f))
        assertSame(beads[0].place, catch.place)
        assertFalse("once", to(104f))
        assertTrue("the next one is nearer", to(110f))
        assertSame(beads[1].place, catch.place)
        assertFalse(to(129f))
        assertSame("12 dp away it is still held", beads[1].place, catch.place)
        assertFalse(to(131f))
        assertFalse(catch.isCaught)
    }

    @Test
    fun ticksCatchOnlyASlowFinger() {
        fun catch(tickDp: Float, ticks: Double, speed: Float = 50f, free: Boolean = true) =
            CurveCatch(tickDp).also { it.move(ticks.toFloat() * tickDp, 0f, ticks, emptyList(), speed) { free } }.tick
        assertEquals(2.0, catch(48f, 2.08), 0.0)
        assertEquals("a half, there is room for it", 1.5, catch(48f, 1.55), 0.0)
        assertTrue("no room for halves", catch(36f, 1.5).isNaN())
        assertTrue("4 dp at most", catch(96f, 2.05).isNaN())
        assertTrue("a twelfth of a tick at most", catch(24f, 2.1).isNaN())
        assertTrue("fast", catch(48f, 2.0, speed = 121f).isNaN())
        assertTrue("there is a hole", catch(48f, 2.0, free = false).isNaN())
        val held = CurveCatch(48f)
        fun to(ticks: Double, speed: Float) = held.move(0f, 0f, ticks, emptyList(), speed) { true }
        assertTrue(to(2.08, 50f))
        assertFalse(to(2.12, 500f))
        assertEquals("6 dp away it is still held", 2.0, held.tick, 0.0)
        to(2.13, 50f)
        assertFalse(held.isCaught)
    }

    @Test
    fun theSpeedOfAFingerIsThatOfTheLastMoments() {
        val speed = FingerSpeed()
        assertEquals(0f, speed.add(0f, 0f, 0), 0f)
        for (i in 1..5) assertEquals(1000f, speed.add(i * 8f, 0f, i * 8L), 1f)
        assertTrue("it stands still", (6..30).map { speed.add(40f, 0f, it * 8L) }.last() == 0f)
        speed.clear()
        assertEquals(0f, speed.add(500f, 0f, 300), 0f)
    }
}
