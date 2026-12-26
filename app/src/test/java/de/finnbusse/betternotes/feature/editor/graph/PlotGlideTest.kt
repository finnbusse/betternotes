package de.finnbusse.betternotes.feature.editor.graph

import kotlin.math.exp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private const val FRAME = 0.016f

/** How curves get from term to term; the engine is not needed for it. */
class PlotGlideTest {
    private val f = GraphLine.Function('f', BLACK)

    /** Everything with a root or a logarithm in it has gaps. */
    private fun glide() = TermGlide(f) { "sqrt" !in it && "ln" !in it }

    private fun shown(term: String) = glide().apply { aim(term, glide = false) }

    private fun TermGlide.run(ms: Int, each: () -> Unit = {}): Int {
        var n = 0
        while (n * 16 < ms && !isResting) {
            step(FRAME)
            n++
            each()
        }
        return n
    }

    @Test
    fun aCurveBendsIntoTheNextOneAndNeverPassesIt() {
        val g = shown("x")
        assertEquals(1f, g.alpha, 0f)
        assertTrue(g.isResting)
        g.aim("x^(2)", glide = true)
        assertEquals("it begins where it was", "x", g.term!!.text)
        val way = ArrayList<Int>()
        val frames = g.run(1_000) { way += g.term!!.parts }
        assertEquals("only forwards", way.sorted(), way)
        // critically damped: 1 - (1 + 40 t) e^(-40 t), as closely as the springs of the canvas are worked out
        for ((i, parts) in way.withIndex()) {
            val x = 40 * 0.016 * (i + 1)
            assertEquals("after ${16 * (i + 1)} ms", 1000 * (1 - (1 + x) * exp(-x)), parts.toDouble(), 55.0)
        }
        assertTrue("home after about 180 ms: $way", way[11] > 990 && frames in 12..20)
        assertEquals("x^(2)", g.term!!.text)
        assertEquals("nothing fades", 1f, g.alpha, 0f)
    }

    @Test
    fun typedOnInBetweenItGoesOnFromWhereItIs() {
        val g = shown("x")
        g.aim("x^(2)", glide = true)
        repeat(3) { g.step(FRAME) }
        val seen = g.term!!.text
        g.aim("x^(2)-3", glide = true)
        assertEquals("no jump", seen, g.term!!.text)
        g.step(FRAME)
        assertTrue(g.term!!.text, g.term!!.text.contains("*($seen)+"))
        // again and again: the terms do not grow without end
        for (i in 1..12) {
            g.aim("x^(2)-$i", glide = true)
            repeat(2) { g.step(FRAME) }
            assertTrue(g.term!!.text.length < 2 * PlotTerms.LONGEST)
        }
        g.run(1_000)
        assertEquals("x^(2)-12", g.term!!.text)
    }

    @Test
    fun whatHasGapsFadesOutBeforeTheNextOneComes() {
        val g = shown("x")
        g.aim("ln(x)", glide = true)
        var before = 1f
        val first = g.generation
        while (g.generation == first) {
            assertEquals("the old one as it was", "x", g.term!!.text)
            assertTrue(g.isLeaving && g.alpha <= before)
            before = g.alpha
            g.step(FRAME)
        }
        assertTrue("almost gone: $before", before < 0.1f)
        assertEquals("ln(x)", g.term!!.text)
        assertEquals("the new one from the beginning", 0f, g.alpha, 0f)
        g.run(1_000)
        assertEquals(1f, g.alpha, 0f)
        // turned round half-way, it comes back without having been away
        g.aim("sqrt(x)", glide = true)
        repeat(2) { g.step(FRAME) }
        val half = g.alpha
        g.aim("ln(x)", glide = true)
        assertEquals(first + 1, g.generation)
        g.step(FRAME)
        assertTrue(g.alpha >= half * 0.5f && !g.isLeaving)
        g.run(1_000)
        assertEquals("ln(x)" to 1f, g.term!!.text to g.alpha)
    }

    @Test
    fun betweenTwoCurvesTheAxesAreNotEmpty() {
        val g = shown("x")
        g.aim("sqrt(x)", glide = true)
        var empty = 0
        repeat(120) {
            g.step(0.008f)
            if (g.alpha <= 0.05f) empty++
        }
        assertEquals("sqrt(x)" to 1f, g.term!!.text to g.alpha)
        assertTrue("$empty frames of 8 ms without a curve", empty <= 2)
    }

    @Test
    fun anEmptiedLineLosesItsCurveAndGetsANewOne() {
        val g = shown("x")
        g.aim(null, glide = true)
        assertEquals("fast", 1, listOf(g.run(1_000)).count { it <= 12 })
        assertEquals(0f, g.alpha, 0f)
        g.aim("x^(3)", glide = true)
        assertEquals("nothing is left of the old one", "x^(3)", g.term!!.text)
        g.run(1_000)
        assertEquals(1f, g.alpha, 0f)
    }

    @Test
    fun aPenOnThePageEndsAllWays() {
        for (next in listOf("x^(2)", "ln(x)")) {
            val g = shown("x")
            g.aim(next, glide = true)
            repeat(2) { g.step(FRAME) }
            g.finish()
            assertTrue(g.isResting)
            assertEquals(next to 1f, g.term!!.text to g.alpha)
            assertFalse(g.step(FRAME))
        }
        val g = shown("x")
        g.aim("x^(2)", glide = false)
        assertEquals("x^(2)", g.term!!.text)
        assertTrue(g.isResting)
    }

    // ------------------------------------------------------------------- the whole graph

    private fun line(kind: CurveKind, line: GraphLine, term: String, pale: Boolean = false, x0: Double = Double.NaN) =
        PlotCurve(line, kind, BLACK, term, if (x0.isNaN()) null else GraphSession.decimals(x0, 2), x0, isPale = pale)

    private fun sheet(vararg curves: PlotCurve, unitY: Double = 1.0, originY: Float = 300f, range: GraphRange = GraphRange()) = PlotSheet(
        200f, originY, 30f, 30f, TickUnit.ONE, TickUnit(unitY), PlotArea.of(200f, originY, 30f, 30f, range), BLACK, 1.4f, ',', false, curves.asList(), emptyList(),
    )

    private fun PlotGlide.settle(): Int {
        var n = 0
        while (step(FRAME)) n++
        return n
    }

    @Test
    fun derivativeAndTangentBendAlong() {
        val derivative = GraphLine.Derivative(f)
        val tangent = GraphLine.Tangent(f)
        fun all(term: String, x0: Double) =
            sheet(line(CurveKind.FUNCTION, f, term), line(CurveKind.DERIVATIVE, derivative, term), line(CurveKind.TANGENT, tangent, term, x0 = x0))
        val g = PlotGlide { true }
        g.show(all("x", 1.0), glide = false)
        assertEquals(listOf(1f, 1f, 1f), g.curves.map { it.alpha })
        g.show(all("x^(2)", 2.0), glide = true)
        repeat(3) { g.step(FRAME) }
        val terms = g.curves.map { it.function.term!!.text }
        assertEquals("one function", 1, terms.toSet().size)
        assertTrue(g.curves[2].place!!.x0 in 1.3..1.8)
        g.settle()
        assertEquals("2", g.curves[2].place!!.place)
        // a line that is removed goes, the others stay
        g.show(sheet(line(CurveKind.FUNCTION, f, "x^(2)"), line(CurveKind.TANGENT, tangent, "x^(2)", x0 = 2.0)), glide = true)
        g.step(FRAME)
        val going = g.curves.single { it.curve.line === derivative }
        assertTrue(going.alpha in 0.01f..0.99f)
        assertEquals(1f, g.curves.first { it.curve.line === f }.alpha, 0f)
        g.settle()
        assertEquals(listOf(f, tangent), g.curves.map { it.curve.line })
        // and all of it when the function goes
        g.show(sheet(), glide = true)
        g.settle()
        assertEquals(emptyList<MovingCurve>(), g.curves)
    }

    @Test
    fun aMistakeMakesTheCurvePale() {
        val g = PlotGlide { true }
        g.show(sheet(line(CurveKind.FUNCTION, f, "x")), glide = false)
        g.show(sheet(line(CurveKind.FUNCTION, f, "x", pale = true)), glide = true)
        g.settle()
        assertEquals(0.3f, g.curves.single().alpha, 1e-3f)
        g.show(sheet(line(CurveKind.FUNCTION, f, "x")), glide = true)
        assertTrue("in some frames", g.settle() in 3..10)
        assertEquals(1f, g.curves.single().alpha, 0f)
    }

    @Test
    fun otherUnitsLetTheCurveGlideFromWhereItIsSeen() {
        val g = PlotGlide { "ln" !in it }
        g.show(sheet(line(CurveKind.FUNCTION, f, "x^(2)")), glide = false)
        g.show(sheet(line(CurveKind.FUNCTION, f, "x^(2)"), unitY = 5.0), glide = true)
        assertEquals("5*(x^(2))", g.curves.single().function.term!!.text)
        g.settle()
        assertEquals("x^(2)", g.curves.single().function.term!!.text)
        // "Einpassen": the area stays, the x axis lies two ticks lower
        g.show(sheet(line(CurveKind.FUNCTION, f, "x^(2)"), unitY = 5.0, originY = 360f, range = GraphRange(bottom = -2, top = 6)), glide = true)
        assertEquals("x^(2)+10", g.curves.single().function.term!!.text)
        g.settle()
        // a graph that was moved takes its curve along
        g.show(sheet(line(CurveKind.FUNCTION, f, "x^(2)"), unitY = 5.0, originY = 400f, range = GraphRange(bottom = -2, top = 6)), glide = true)
        assertEquals("x^(2)", g.curves.single().function.term!!.text)
        g.settle()
        // where there is no way, the old picture goes before the new one comes
        g.show(sheet(line(CurveKind.FUNCTION, f, "ln(x)")), glide = false)
        val seen = g.curves.single().function.generation
        g.show(sheet(line(CurveKind.FUNCTION, f, "ln(x)"), unitY = 2.0), glide = true)
        assertTrue(g.curves.single().function.isLeaving)
        g.settle()
        assertEquals(seen + 1, g.curves.single().function.generation)
        assertEquals(1f, g.curves.single().alpha, 0f)
    }

    @Test
    fun aNumberThatRunsIsNotFollowedValueByValue() {
        val haste = Haste()
        assertEquals("every 26 ms is slow", List(12) { false }, List(12) { haste.step(1_000L + it * 26) })
        assertEquals("the fifth within 100 ms", listOf(false, false, false, false, true, true), List(6) { haste.step(5_000L + it * 25) })
        assertFalse("a moment later it glides again", haste.step(5_300))
    }
}
