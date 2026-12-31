package de.finnbusse.betternotes.feature.editor.canvas

import de.finnbusse.betternotes.testing.FigureStates
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** One pt is one px is one dp here. */
class MeasureLayoutTest {
    private val figure = FigureRead()
    private val measures = FigureMeasures()
    private val layout = MeasureLayout(1f)
    private val widths = FloatArray(64) { 44f }

    private fun begin() {
        measures.begin()
        layout.forget()
    }

    private fun lay(state: FloatArray, held: Int = FigureMarks.ALL, hand: Pair<Float, Float>? = null, pen: Boolean = true, chrome: FloatArray? = null) {
        figure.read(state)
        measures.read(figure, held)
        for (i in 0 until measures.count) widths[i] = if (measures[i].kind == MeasureKind.ANGLE) 22f else 44f
        layout.figure(figure, 1f, 0f, 0f)
        layout.window(0f, 0f, 1000f, 1000f)
        chrome?.let { layout.take(it[0], it[1], it[2], it[3]) }
        hand?.let { layout.hand(it.first, it.second, pen, 0) }
        layout.lay(figure, measures, widths, 15f, held)
    }

    private fun shown() = (0 until measures.count).filter { layout[it].isShown }
    private fun box(i: Int) = layout[i].let { floatArrayOf(it.x - it.halfWidth, it.y - it.halfHeight, it.x + it.halfWidth, it.y + it.halfHeight) }
    private fun meet(a: FloatArray, b: FloatArray) = a[0] < b[2] - 0.01f && a[2] > b[0] + 0.01f && a[1] < b[3] - 0.01f && a[3] > b[1] + 0.01f

    /** Whether some point of the way from a to b lies in [box]. */
    private fun crosses(ax: Float, ay: Float, bx: Float, by: Float, box: FloatArray): Boolean = (0..400).any {
        val x = ax + (bx - ax) * it / 400
        val y = ay + (by - ay) * it / 400
        x > box[0] + 0.5f && x < box[2] - 0.5f && y > box[1] + 0.5f && y < box[3] - 0.5f
    }

    @Test
    fun lengthsStandOutsideAndAnglesInTheCorners() {
        begin()
        lay(FigureStates.closed(300f, 600f, 700f, 600f, 560f, 300f))
        assertEquals(6, shown().size)
        val (foot, right, left) = List(3) { layout[it] }
        assertTrue(foot.y > 600f && abs(foot.x - 500f) < 1f)
        assertTrue(right.x > 630f)
        assertTrue(left.x < 430f)
        for (i in 3..5) {
            val at = measures[i].at
            assertTrue("inside", FigureHit.isOn(floatArrayOf(300f, 600f, 700f, 600f, 560f, 300f, 300f, 600f), true, layout[i].x, layout[i].y, 0f))
            assertTrue("near", hypot(layout[i].x - figure.x[at], layout[i].y - figure.y[at]) < 90f)
        }
    }

    @Test
    fun nothingLiesOnAnythingElse() {
        val random = Random(7)
        var said = 0
        var found = 0
        repeat(3000) { round ->
            begin()
            val n = 3 + round % 4
            val r = 40 + random.nextInt(300)
            val turns = List(n) { random.nextDouble() * 2 * PI }.sorted()
            val at = turns.flatMap { listOf((500 + r * cos(it)).toFloat(), (500 + r * sin(it)).toFloat()) }.toFloatArray()
            val hand = at[0] to at[1]
            val chrome = floatArrayOf(300f, 0f, 700f, 200f)
            lay(FigureStates.closed(*at), held = 0, hand = hand, chrome = chrome)
            said += (0 until measures.count).count { measures[it].isSaid && !measures[it].isRight }
            val shown = shown()
            found += shown.size
            for (i in shown) {
                val b = box(i)
                assertFalse("under the hand", meet(b, floatArrayOf(hand.first - 60f, hand.second + 5f, hand.first + 60f, hand.second + 200f)))
                assertFalse("under the chrome", meet(b, chrome))
                assertTrue("off the window", b[0] >= 0f && b[1] >= 0f && b[2] <= 1000f && b[3] <= 1000f)
                for (j in shown) if (j < i) assertFalse("$i on $j", meet(b, box(j)))
                for (k in 0 until n) {
                    val m = (k + 1) % n
                    assertFalse("$i on the side $k of ${at.toList()}", crosses(at[2 * k], at[2 * k + 1], at[2 * m], at[2 * m + 1], b))
                }
            }
        }
        // what has room is there
        assertTrue("$found of $said", found > 0.7 * said)
    }

    /** Triangles as they are drawn, in the window of a phone, of half a tablet and of a whole one: px per cm, and the hand at any corner. */
    private fun triangles(each: (window: FloatArray, perCm: Float, state: FloatArray, at: FloatArray, held: Int) -> Unit) {
        val random = Random(11)
        for ((window, perCm) in listOf(floatArrayOf(0f, 228f, 384f, 800f) to 18.3f, floatArrayOf(0f, 228f, 384f, 800f) to 36.6f, floatArrayOf(0f, 70f, 632f, 950f) to 29.3f, floatArrayOf(0f, 70f, 1100f, 950f) to 43.4f)) {
            var found = 0
            while (found < 600) {
                val size = 5 * perCm
                val at = FloatArray(6) { (if (it % 2 == 0) (window[0] + window[2]) / 2 else (window[1] + window[3]) / 2) + (random.nextFloat() - 0.5f) * 1.4f * size }
                val sides = List(3) { hypot(at[2 * it] - at[(2 * it + 2) % 6], at[2 * it + 1] - at[(2 * it + 3) % 6]) }
                if (sides.any { it < 0.5f * size } || sides.max() > 0.9f * (sides.sum() - sides.max())) continue
                found++
                each(window, perCm, FigureStates.closed(*at), at, found % 3)
            }
        }
    }

    private fun lay(window: FloatArray, state: FloatArray, held: Int, x: Float, y: Float, pen: Boolean, leans: Int) {
        figure.read(state)
        measures.read(figure, held)
        for (i in 0 until measures.count) widths[i] = if (measures[i].kind == MeasureKind.ANGLE) 24f else 48f
        layout.figure(figure, 1f, 0f, 0f)
        layout.window(window[0], window[1], window[2], window[3])
        if (!x.isNaN()) layout.hand(x, y, pen, leans)
        layout.lay(figure, measures, widths, 14.3f, held)
    }

    @Test
    fun theAngleInTheHandIsSaidAndNothingIsMissingAfterwards() {
        for ((pen, leans) in listOf(true to 1, true to -1, true to 0, false to 0)) {
            val shares = HashMap<Float, IntArray>()
            triangles { window, perCm, state, at, held ->
                begin()
                lay(window, state, held, at[2 * held], at[2 * held + 1], pen, leans)
                val n = shares.getOrPut(perCm) { IntArray(4) }
                n[0]++
                val angle = (0 until measures.count).first { measures[it].kind == MeasureKind.ANGLE && measures[it].at == held }
                if (layout[angle].isShown || measures[angle].isRight) n[1]++
                if ((0 until measures.count).all { layout[it].isShown || measures[it].isRight }) n[2]++
                // the hand has let go: the same figure is laid out again without it
                lay(window, state, held, Float.NaN, Float.NaN, pen, leans)
                if ((0 until measures.count).all { layout[it].isShown || measures[it].isRight }) n[3]++
            }
            for ((perCm, n) in shares) {
                val what = "${if (pen) "pen, leans $leans" else "finger"}, $perCm px per cm: of ${n[0]} the angle ${n[1]}, all six ${n[2]}, afterwards ${n[3]}"
                assertTrue(what, n[1] >= 0.99f * n[0])
                assertTrue(what, n[3] >= (if (perCm < 20f) 0.88f else 0.99f) * n[0])
            }
        }
    }

    @Test
    fun aSideShorterThanItsNumberHasNone() {
        begin()
        lay(FigureStates.closed(300f, 300f, 330f, 300f, 330f, 600f, 300f, 600f))
        assertFalse(layout[0].isShown)
        assertTrue(layout[1].isShown)
        assertFalse(layout[2].isShown)
    }

    @Test
    fun aRightAngleIsAMarkAndNoNumber() {
        begin()
        lay(FigureStates.closed(300f, 300f, 600f, 300f, 600f, 600f, 300f, 600f))
        for (i in 4..7) {
            assertFalse(layout[i].isShown)
            assertEquals(MeasureLayout.RIGHT_DP, layout[i].arc, 0f)
        }
        assertEquals("one number for each two sides", 2, shown().size)
    }

    private fun lengths() = shown().filter { measures[it].kind == MeasureKind.LENGTH }

    /** Two sides that are parallel and as long as each other say so with one number; that they are as long alone is not enough. */
    @Test
    fun parallelSidesOfOneLengthShareTheirNumber() {
        begin()
        lay(FigureStates.closed(300f, 300f, 700f, 300f, 700f, 500f, 300f, 500f))
        assertEquals("a rectangle: above and on the right", listOf(0, 1), lengths())
        assertTrue(layout[0].y < 300f && layout[1].x > 700f)
        begin()
        lay(FigureStates.closed(300f, 500f, 300f, 300f, 700f, 300f, 700f, 500f))
        assertEquals("whatever side it begins with", listOf(1, 2), lengths())
        begin()
        lay(FigureStates.closed(300f, 300f, 600f, 300f, 600f, 600f, 300f, 600f))
        assertEquals("a square", 2, lengths().size)
        begin()
        lay(FigureStates.closed(300f, 300f, 700f, 300f, 800f, 550f, 400f, 550f))
        assertEquals("a parallelogram", 2, lengths().size)
        begin()
        lay(FigureStates.closed(300f, 600f, 500f, 250f, 700f, 600f))
        assertEquals("the legs of a triangle", 3, lengths().size)
        begin()
        lay(FigureStates.closed(400f, 300f, 600f, 300f, 700f, 550f, 300f, 550f))
        assertEquals("the legs of a trapezium", 4, lengths().size)
        begin()
        lay(FigureStates.path(300f, 300f, 300f, 600f, 600f, 600f))
        assertEquals("an L", 2, lengths().size)
        // a hair less long, and it is another number
        begin()
        lay(FigureStates.closed(300f, 300f, 700f, 300f, 700f, 500f, 300f, 500.2f))
        assertEquals(4, lengths().size)
    }

    @Test
    fun aSharedNumberGoesToTheOtherSideWhenTheHandComes() {
        val box = FigureStates.closed(300f, 300f, 700f, 300f, 700f, 600f, 300f, 600f)
        begin()
        lay(box)
        assertEquals(listOf(0, 1), lengths())
        // a finger on the right side, and what is above of it stays where it is
        lay(box, hand = 715f to 420f, pen = false)
        assertEquals(listOf(0, 3), lengths())
        assertTrue(layout[3].x < 300f)
        // it has a good place there and stays, also when the hand has gone
        lay(box)
        assertEquals(listOf(0, 3), lengths())
        // and comes back when it has to
        lay(box, hand = 285f to 420f, pen = false)
        assertEquals(listOf(0, 1), lengths())
        // each had its own number until they became the same
        begin()
        lay(FigureStates.closed(300f, 300f, 700f, 300f, 690f, 600f, 310f, 590f))
        assertEquals(4, lengths().size)
        lay(box)
        assertEquals(listOf(0, 1), lengths())
        // the hand that is there from the beginning
        begin()
        lay(box, hand = 715f to 420f, pen = false)
        assertEquals(listOf(0, 3), lengths())
    }

    /** What had to step aside for the hand goes back when it has gone, and a shared number stays at the side where it is. */
    @Test
    fun allStandsWhereItBelongsWhenTheHandHasGone() {
        val state = FigureStates.closed(300f, 600f, 520f, 600f, 460f, 420f)
        begin()
        lay(state)
        val best = shown().map { layout[it].x to layout[it].y }
        begin()
        lay(state, held = 2, hand = 460f to 420f)
        assertTrue("the hand is in the way", shown().map { layout[it].x to layout[it].y } != best)
        layout.loosen()
        lay(state)
        assertEquals(best, shown().map { layout[it].x to layout[it].y })
        begin()
        val box = FigureStates.closed(300f, 300f, 700f, 300f, 700f, 600f, 300f, 600f)
        lay(box, hand = 715f to 420f, pen = false)
        layout.loosen()
        lay(box)
        assertEquals(listOf(0, 3), lengths())
    }

    /** A corner is pulled, and a hand that trembles goes with it: the numbers stay at their sides while those have room for them. */
    @Test
    fun aSharedNumberStaysWhileThereIsRoom() {
        val random = Random(5)
        begin()
        val first = ArrayList<Int>()
        for (k in 0..600) {
            val x = 640f + 160 * sin(k / 90f) + random.nextFloat()
            val y = 560f + 90 * cos(k / 70f) + random.nextFloat()
            lay(FigureStates.closed(300f, 300f, x, 300f, x, y, 300f, y), held = 2, hand = x to y)
            if (k == 0) first += lengths()
            assertEquals("step $k", first, lengths())
        }
        assertEquals(2, first.size)
    }

    @Test
    fun aRadiusStandsBesideItsLineOrOutsideOfASmallCircle() {
        begin()
        lay(FigureStates.ellipse(500f, 500f, 150f))
        assertTrue(hypot(layout[0].x - 500f, layout[0].y - 500f) < 100f)
        begin()
        lay(FigureStates.ellipse(500f, 500f, 14f))
        assertTrue(layout[0].isShown)
        assertTrue(hypot(layout[0].x - 500f, layout[0].y - 500f) > 20f)
    }

    /** The line to the radius of a circle can go anywhere: where the hand is not. One that is in the hand goes to the hand. */
    @Test
    fun aRadiusStepsAsideForTheHand() {
        begin()
        lay(FigureStates.ellipse(500f, 500f, 150f))
        assertTrue("to the right", layout[0].endX > 640f && layout[0].y < 500f)
        lay(FigureStates.ellipse(500f, 500f, 150f), hand = 600f to 390f)
        assertTrue(layout[0].isShown)
        assertTrue("on the free side", layout[0].endX < 360f && layout[0].x < 500f)
        lay(FigureStates.ellipse(500f, 500f, 150f))
        assertTrue("and there it stays", layout[0].endX < 360f)
        begin()
        lay(FigureStates.ellipse(500f, 500f, 150f), held = 1)
        assertEquals("to the handle in the hand", figure.y[1], layout[0].endY, 0f)
    }

    /** A corner goes along a circle slowly, with a hand that trembles: a number changes its place seldom, and never back at once. */
    @Test
    fun aNumberDoesNotJumpToAndFro() {
        val random = Random(3)
        begin()
        val last = IntArray(64) { MeasureLayout.NONE }
        var changes = 0
        val steps = 2400
        for (k in 0..steps) {
            val w = 2 * PI * k / steps
            val x = (500 + 230 * cos(w)).toFloat() + (random.nextFloat() - 0.5f) * 1.2f
            val y = (400 + 200 * sin(w)).toFloat() + (random.nextFloat() - 0.5f) * 1.2f
            lay(FigureStates.closed(300f, 700f, 760f, 660f, x, y), held = 2, hand = x to y)
            for (i in 0 until measures.count) {
                if (last[i] != layout[i].place) changes++
                last[i] = layout[i].place
            }
        }
        // once around there are six numbers
        assertTrue("$changes changes", changes < 60)
    }

    @Test
    fun aFrameMakesNothingNew() {
        for (state in listOf(FigureStates.closed(300f, 600f, 700f, 600f, 560f, 300f), FigureStates.closed(300f, 300f, 700f, 300f, 700f, 600f, 300f, 600f))) aFrameOf(state)
    }

    private fun aFrameOf(state: FloatArray) {
        begin()
        repeat(300) { lay(state) }
        val bean = java.lang.management.ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        val thread = Thread.currentThread().id
        fun made(times: Int): Long {
            val before = bean.getThreadAllocatedBytes(thread)
            for (i in 0 until times) {
                figure.read(state)
                measures.read(figure, 2)
                layout.figure(figure, 1f, 0f, 0f)
                layout.window(0f, 0f, 1000f, 1000f)
                layout.hand(560f, 300f, true, 0)
                layout.lay(figure, measures, widths, 15f, 2)
            }
            return bean.getThreadAllocatedBytes(thread) - before
        }
        made(200)
        assertTrue("${made(1000)} bytes in 1000 frames", made(1000) < 4000)
    }
}
