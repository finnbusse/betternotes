package de.finnbusse.betternotes.feature.editor.canvas

import de.finnbusse.betternotes.testing.FigureStates
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FigureMeasuresTest {
    private val cm = 72f / 2.54f
    private val figure = FigureRead()
    private val measures = FigureMeasures()

    private fun read(state: FloatArray, held: Int = FigureMarks.ALL, begins: Boolean = true) {
        figure.read(state)
        if (begins) measures.begin()
        measures.read(figure, held)
    }

    private fun all() = (0 until measures.count).map { measures[it] }
    private fun of(kind: MeasureKind) = all().filter { it.kind == kind }
    private fun values(kind: MeasureKind) = of(kind).map { it.value }

    @Test
    fun aLineHasItsLength() {
        read(FigureStates.path(0f, 0f, 3 * cm, 4 * cm))
        assertEquals(listOf(500), values(MeasureKind.LENGTH))
        assertTrue(measures.isSingle)
    }

    @Test
    fun aTriangleSaysAllItsSidesAndAngles() {
        read(FigureStates.closed(0f, 0f, 4 * cm, 0f, 0f, 3 * cm))
        assertEquals(listOf(400, 500, 300), values(MeasureKind.LENGTH))
        assertEquals(listOf(37, 53, 90), values(MeasureKind.ANGLE))
        assertEquals(listOf(false, false, true), of(MeasureKind.ANGLE).map { it.isRight })
        assertTrue(all().all { it.isSaid })
        assertFalse(measures.isSingle)
    }

    @Test
    fun theAnglesOfAnyFigureAddUpAndEqualOnesStayEqual() {
        val random = Random(4)
        repeat(4000) {
            val n = 3 + it % 6
            val turns = List(n) { random.nextDouble() }.sorted()
            val ats = turns.flatMap { t -> listOf((200 + 100 * cos(2 * PI * t)).toFloat(), (200 + 100 * sin(2 * PI * t)).toFloat()) }.toFloatArray()
            read(FigureStates.closed(*ats))
            val angles = of(MeasureKind.ANGLE)
            assertEquals("$n corners at $turns", 180 * (n - 2), angles.sumOf { a -> a.value })
            for (a in angles) assertTrue("${a.exact} is not ${a.value}", abs(a.exact - a.value) < 1.6f)
        }
    }

    @Test
    fun theSameSaysTheSame() {
        // the legs of an isosceles triangle, and the two angles at its foot, whatever has to give way for the sum
        for (k in 1..200) {
            val high = cm * k / 23f
            read(FigureStates.closed(0f, 0f, 2 * cm, high, 4 * cm, 0f))
            val sides = values(MeasureKind.LENGTH)
            assertEquals(sides[0], sides[1])
            val foot = of(MeasureKind.ANGLE).filter { it.at != 1 }.map { it.value }
            assertEquals(foot[0], foot[1])
            assertEquals(180, values(MeasureKind.ANGLE).sum())
        }
        // three times 60, five times 108
        read(FigureStates.closed(*regular(3)))
        assertEquals(listOf(60, 60, 60), values(MeasureKind.ANGLE))
        read(FigureStates.closed(*regular(5)))
        assertEquals(List(5) { 108 }, values(MeasureKind.ANGLE))
        // seven equal ones cannot be whole and add up: then each says what is nearest
        read(FigureStates.closed(*regular(7)))
        assertEquals(List(7) { 129 }, values(MeasureKind.ANGLE))
    }

    /** Turned in any way, as the page file has it: in steps of a hundredth of a pt. */
    @Test
    fun whatIsParallelAndAsLongIsOneNumber() {
        val random = Random(9)
        repeat(3000) {
            val w = random.nextDouble() * 2 * PI
            val lean = 0.3 + random.nextDouble() * 2.5
            val a = 20 + 400 * random.nextDouble()
            val b = 20 + 400 * random.nextDouble()
            fun at(along: Double, up: Double) = listOf(300 + along * cos(w) + up * cos(w + lean), 300 + along * sin(w) + up * sin(w + lean)).map { v -> (Math.round(v * 100) / 100.0).toFloat() }
            read(FigureStates.closed(*(at(0.0, 0.0) + at(a, 0.0) + at(a, b) + at(0.0, b)).toFloatArray()))
            assertEquals("$a, $b, turned by $w, $lean", listOf(0, 1, 0, 1), of(MeasureKind.LENGTH).map { it.twin })
        }
        read(FigureStates.closed(0f, 0f, 200f, 300f, 400f, 0f))
        assertEquals("the legs of a triangle are not parallel", listOf(0, 1, 2), of(MeasureKind.LENGTH).map { it.twin })
    }

    @Test
    fun anAngleThatGoesInwardsIsMeasuredInside() {
        read(FigureStates.closed(0f, 0f, 100f, 0f, 50f, 20f, 50f, 100f))
        val inwards = of(MeasureKind.ANGLE).single { it.at == 2 }.exact
        assertTrue("$inwards", inwards > 180f)
        assertEquals(360, values(MeasureKind.ANGLE).sum())
        // the other way around it is the same
        read(FigureStates.closed(50f, 100f, 50f, 20f, 100f, 0f, 0f, 0f))
        assertEquals(inwards, of(MeasureKind.ANGLE).single { it.at == 1 }.exact, 0.01f)
    }

    @Test
    fun anOpenPathHasTheAnglesBetweenItsSides() {
        read(FigureStates.path(0f, 0f, 100f, 0f, 100f, 100f, 0f, 200f))
        assertEquals(listOf(90, 135), values(MeasureKind.ANGLE))
        assertEquals(3, of(MeasureKind.LENGTH).size)
        read(FigureStates.path(0f, 200f, 100f, 100f, 100f, 0f, 0f, 0f))
        assertEquals(listOf(135, 90), values(MeasureKind.ANGLE))
    }

    @Test
    fun aCircleHasOneRadiusAndAnEllipseTwoAxes() {
        read(FigureStates.ellipse(100f, 100f, 2 * cm))
        assertEquals(listOf(200), values(MeasureKind.RADIUS))
        assertEquals(1, measures.count)
        assertFalse(measures.isSingle)
        read(FigureStates.ellipse(100f, 100f, 3 * cm, 2 * cm, turn = 30f))
        assertEquals(listOf(300), values(MeasureKind.AXIS_A))
        assertEquals(listOf(200), values(MeasureKind.AXIS_B))
    }

    @Test
    fun anArcHasARadiusAndAnOpening() {
        val r = 3 * cm
        fun at(degrees: Double) = floatArrayOf((200 + r * cos(Math.toRadians(degrees))).toFloat(), (200 + r * sin(Math.toRadians(degrees))).toFloat())
        for ((from, to) in listOf(10.0 to 100.0, 100.0 to 10.0, 0.0 to 270.0, 300.0 to 60.0)) {
            val p = at(from) + at((from + to) / 2) + at(to)
            read(FigureStates.path(*p, smooth = setOf(1)))
            assertEquals(listOf(300), values(MeasureKind.RADIUS))
            assertTrue(measures.isSingle)
            assertEquals(abs(to - from).toFloat(), Arc.opening(p[0], p[1], p[2], p[3], p[4], p[5]), 0.05f)
        }
        // a curve through more nodes is no arc: nothing to measure
        read(FigureStates.path(0f, 0f, 30f, 40f, 60f, -20f, 90f, 0f, smooth = setOf(1, 2)))
        assertEquals(0, measures.count)
    }

    @Test
    fun betweenAStraightSideAndACurveThereIsNoAngle() {
        read(FigureStates.path(0f, 0f, 100f, 0f, 150f, 50f, 100f, 100f, 0f, 100f, 0f, 0f, closed = false, smooth = setOf(2)))
        assertEquals(3, of(MeasureKind.LENGTH).size)
        assertEquals(1, of(MeasureKind.RADIUS).size)
        assertEquals(1, of(MeasureKind.ANGLE).size)
    }

    @Test
    fun ofManySidesOnlyThoseThatChangeAreSaid() {
        val before = regular(6)
        val after = before.copyOf().also { it[0] += 20f }
        read(FigureStates.closed(*before), held = 0)
        read(FigureStates.closed(*after), held = 0, begins = false)
        val said = all().filter { it.isSaid }
        assertEquals(setOf(0, 5), said.filter { it.kind == MeasureKind.LENGTH }.map { it.a }.toSet())
        assertEquals(setOf(0, 1, 5), said.filter { it.kind == MeasureKind.ANGLE }.map { it.at }.toSet())
        // while the whole of it is drawn, a number that is said at one side is not said at the next
        read(FigureStates.closed(*before))
        assertEquals(1, all().count { it.isSaid && it.kind == MeasureKind.LENGTH })
        assertEquals(1, all().count { it.isSaid && it.kind == MeasureKind.ANGLE })
    }

    @Test
    fun whatHasTooManySidesIsADrawing() {
        read(FigureStates.closed(*FloatArray(28) { if (it % 2 == 0) 100f + 90f * cos(it * 0.25f) + it % 5 else 100f + 70f * sin(it * 0.23f) + it % 7 }))
        assertTrue(all().none { it.isSaid })
        read(FigureStates.closed(*regular(40)))
        assertEquals(0, measures.count)
    }

    @Test
    fun aHandleIsHeldBeforeTheBody() {
        val x = floatArrayOf(0f, 100f)
        val y = floatArrayOf(0f, 0f)
        val line = floatArrayOf(0f, 0f, 100f, 0f)
        fun at(px: Float, py: Float) = FigureHit.of(x, y, 2, line, false, px, py, 24f, 20f)
        assertEquals(0, at(-10f, 8f))
        assertEquals(1, at(90f, 5f))
        assertEquals(FigureHit.BODY, at(50f, 12f))
        assertEquals(FigureHit.NONE, at(50f, 30f))
        // a short line can still be moved by its middle
        assertEquals(FigureHit.BODY, FigureHit.of(floatArrayOf(0f, 20f), y, 2, floatArrayOf(0f, 0f, 20f, 0f), false, 10f, 0f, 24f, 20f))
        // inside of a closed line, and of a closed line only
        val square = floatArrayOf(0f, 0f, 200f, 0f, 200f, 200f, 0f, 200f, 0f, 0f)
        assertTrue(FigureHit.isOn(square, true, 100f, 100f, 5f))
        assertFalse(FigureHit.isOn(square, false, 100f, 100f, 5f))
        assertEquals(100f, FigureHit.wayTo(square, 100f, -100f, 0f, 1f), 0.01f)
    }

    private fun regular(n: Int) = FloatArray(2 * n) { i -> (200 + 100 * if (i % 2 == 0) cos(2 * PI * (i / 2) / n) else sin(2 * PI * (i / 2) / n)).toFloat() }
}
