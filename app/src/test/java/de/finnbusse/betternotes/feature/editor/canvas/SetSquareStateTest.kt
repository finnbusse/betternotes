package de.finnbusse.betternotes.feature.editor.canvas

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.editor.chrome.MeasureSign
import de.finnbusse.betternotes.testing.RealInk
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** Fingers on the set square: every path a hand takes, with the engine that decides what catches. */
@RunWith(AndroidJUnit4::class)
class SetSquareStateTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val density = 2f
    private var page = 0L
    private var caught = 0
    private var wouldGo = 0
    private val sight = PageSight()

    @Before
    fun open() {
        page = NativeEngine.pageOpen(File(folder.root, "p.bnp").path)
        // a page as wide as the tablet: 1280 x 800 dp, two px per dp
        sight.set(24f, 184f, SCALE, 2560f, 1600f, 595f, 842f)
    }

    @After
    fun close() = NativeEngine.pageClose(page)

    private fun state(grid: FloatArray? = null, animated: Boolean = true, y: Float = 260f): SetSquareState {
        lateinit var s: SetSquareState
        s = SetSquareState(
            density, sight,
            { raw, px, py, settle, shown -> NativeEngine.setSquareSnap(page, raw, px, py, s.grid, settle, shown) },
            object : SetSquareState.Told {
                override fun caught() { caught++ }
                override fun wouldGo() { wouldGo++ }
            },
            { animated },
        )
        s.grid = grid
        s.come(300f, y)
        s.settle()
        return s
    }

    private fun SetSquareState.settle(each: () -> Unit = {}): Int {
        var n = 0
        while (step(FRAME)) {
            each()
            check(++n < 2000) { "never at rest" }
        }
        return n
    }

    /** px of a point of the glass, in mm from its zero mark. */
    private fun SetSquareState.at(mmX: Float, mmY: Float, turn: Float = this.turn, zx: Float = x, zy: Float = y): Pair<Float, Float> {
        val a = Math.toRadians(turn.toDouble())
        val s = SetSquareShape.PT_PER_MM * SCALE
        return Pair(
            sight.screenX(zx) + ((mmX * cos(a) + mmY * sin(a)) * s).toFloat(),
            sight.screenY(zy) + ((mmX * sin(a) - mmY * cos(a)) * s).toFloat(),
        )
    }

    /** Two fingers turn it about its zero mark, frame by frame, from [from] to [to] degrees. */
    private fun SetSquareState.turnThrough(from: Float, to: Float, step: Float, each: (Float) -> Unit = {}) {
        val zx = pose[0]
        val zy = pose[1]
        val n = (abs(to - from) / step).toInt()
        for (i in 1..n) {
            val t = from + (to - from) * i / n
            val p = at(-50f, 12f, t, zx, zy)
            val q = at(50f, 12f, t, zx, zy)
            pairMove(p.first, p.second, q.first, q.second)
            step(FRAME)
            each(t)
        }
    }

    private fun SetSquareState.takeWithTwo() {
        val p = at(-50f, 12f)
        val q = at(50f, 12f)
        dragBegin(p.first, p.second)
        pairBegin(p.first, p.second, q.first, q.second)
    }

    @Test
    fun oneFingerMovesItOneToOne() {
        val s = state()
        s.dragBegin(1000f, 700f)
        var t = 0f
        for (i in 1..200) {
            t += 0.05f
            val fx = 1000f + 300f * sin(t)
            val fy = 700f + 200f * sin(1.3f * t)
            s.dragMove(fx, fy)
            assertEquals((fx - 1000f) / SCALE, s.x - 300f, 0.001f)
            assertEquals((fy - 700f) / SCALE, s.y - 260f, 0.001f)
            assertEquals("it does not turn", 0f, s.turn, 0f)
            s.step(FRAME)
        }
        assertEquals("nothing is printed here that could catch it", 0, caught)
        assertEquals(1f, s.held, 0f)
        s.end(0f, 0f)
        val x = s.x
        s.settle()
        assertEquals(x, s.x, 0f)
        assertTrue(s.isPlain)
    }

    @Test
    fun twoFingersTurnItAboutTheirMiddleAndNeverResizeIt() {
        val s = state()
        val p = s.at(-20f, 40f)
        val q = s.at(45f, 8f)
        s.dragBegin(p.first, p.second)
        s.pairBegin(p.first, p.second, q.first, q.second)
        // the same place of the glass stays under the middle of the fingers, while they move apart as well
        fun underMiddle(mx: Float, my: Float): Pair<Float, Float> {
            val a = Math.toRadians(s.pose[2].toDouble())
            val dx = (sight.pageX(mx) - s.pose[0]).toDouble()
            val dy = (sight.pageY(my) - s.pose[1]).toDouble()
            return Pair((dx * cos(a) + dy * sin(a)).toFloat(), (dx * sin(a) - dy * cos(a)).toFloat())
        }
        val start = underMiddle((p.first + q.first) / 2, (p.second + q.second) / 2)
        val begin = Math.toDegrees(kotlin.math.atan2((q.second - p.second).toDouble(), (q.first - p.first).toDouble()))
        for (i in 1..100) {
            val turn = Math.toRadians(begin + 0.33 * i)
            val mx = (p.first + q.first) / 2 + 3f * i
            val my = (p.second + q.second) / 2 - 2f * i
            val r = 200f + i
            s.pairMove(mx - r * cos(turn).toFloat(), my - r * sin(turn).toFloat(), mx + r * cos(turn).toFloat(), my + r * sin(turn).toFloat())
            s.step(FRAME)
            val u = underMiddle(mx, my)
            assertEquals("after ${s.pose[2]} degrees", start.first, u.first, 0.02f)
            assertEquals(start.second, u.second, 0.02f)
        }
        assertEquals(1f, s.size, 0f)
        // 33 degrees, and 15 and 30 have held it for a while on the way
        s.pairEnd(p.first, p.second)
        s.settle()
        assertEquals(33f, s.turn, 0f)
        assertEquals(2, caught)
    }

    @Test
    fun fifteenDegreesCatchOnceAndLetGoLater() {
        val s = state()
        s.takeWithTwo()
        caught = 0
        val shown = ArrayList<Float>()
        var from = Float.NaN
        var to = Float.NaN
        s.turnThrough(0f, 20f, 0.1f) { raw ->
            shown += s.turn
            if (s.pose[2] == 15f) {
                if (from.isNaN()) from = raw
                to = raw
            }
        }
        assertEquals("catches 1.5 degrees before", 13.5f, from, 0.15f)
        assertEquals("and lets go 2.2 degrees behind", 17.2f, to, 0.15f)
        assertEquals("one tick on the way", 1, caught)
        // it goes into its place and out of it with a spring, never in one jump: 1.5 degrees within a frame would be one
        assertTrue("${shown.largestStep()}", shown.largestStep() < 0.6f)
        // back again: another catch, another tick
        s.turnThrough(20f, 15.4f, 0.1f)
        assertEquals(2, caught)
        repeat(60) { s.step(FRAME) }
        assertEquals(15f, s.turn, 0.01f)
        assertEquals(15, s.degrees)
        // the finger trembles while it is held: it does not move at all
        s.turnThrough(15.4f, 14.7f, 0.1f) { assertEquals(15f, s.pose[2], 0f) }
        assertEquals(2, caught)
    }

    @Test
    fun theAngleSettlesOnTheWholeDegreeThePillSays() {
        val s = state()
        s.takeWithTwo()
        s.turnThrough(0f, 36.6f, 0.2f)
        assertEquals(37, s.degrees)
        repeat(60) { s.step(FRAME) }
        assertEquals(36.6f, s.turn, 0.01f)
        assertEquals("the horizontal is there", 1f, s.read, 0.01f)
        val felt = caught
        val p = s.at(-50f, 12f)
        s.pairEnd(p.first, p.second)
        s.end(0f, 0f)
        val turns = ArrayList<Float>()
        s.settle { turns += s.turn }
        assertEquals(37f, s.turn, 0f)
        assertEquals("the zero mark was the middle of the fingers' turn", 300f, s.pose[0], 0.4f)
        assertTrue(turns.largestStep() < 0.2f)
        assertEquals("settling is no catch", felt, caught)
        // until the pill goes the horizontal stays
        assertEquals(1f, s.read, 0f)
        assertFalse(s.isPlain)
        assertTrue(s.isPlaced)
        s.angleRead()
        s.settle()
        assertEquals(0f, s.read, 0f)
        assertTrue(s.isPlain)
    }

    @Test
    fun whichRowIsRead() {
        val s = state(animated = false)
        // d = turn mod 180: the outer row up to 90 degrees, the inner one behind it, none at 0
        for ((turn, says, inner, line) in listOf(
            Reading(0, 0, 0f, 0f), Reading(20, 20, 0f, 1f), Reading(90, 90, 0f, 1f), Reading(127, 53, 1f, 1f),
            Reading(180, 0, 0f, 0f), Reading(217, 37, 0f, 1f), Reading(270, 90, 0f, 1f), Reading(323, 37, 1f, 1f), Reading(5, 5, 0f, 1f), Reading(176, 4, 1f, 1f),
        )) {
            s.turnBy(turn - s.pose[2].toInt())
            assertEquals("$turn", turn.toFloat(), s.turn, 0f)
            assertEquals("$turn", says, s.degrees)
            assertEquals("$turn", inner, s.inner, 0f)
            assertEquals("$turn", line, s.read, 0f)
            assertEquals("$turn", if (turn == 5) 1f else 0f, s.flatRight, 0f)
            assertEquals("$turn", if (turn == 176) 1f else 0f, s.flatLeft, 0f)
        }
    }

    private data class Reading(val turn: Int, val says: Int, val inner: Float, val line: Float)

    @Test
    fun numeralsTurnOverLaterThanBack() {
        val s = state(animated = false)
        fun turnTo(t: Int) = s.turnBy(t - s.pose[2].toInt()).let { s.flip }
        assertEquals(listOf(0f, 0f, 1f, 1f, 1f, 0f), listOf(90, 100, 101, 90, 80, 79).map(::turnTo))
        assertEquals(listOf(1f, 1f, 1f, 0f, 0f, 1f), listOf(180, 270, 280, 281, 260, 259).map(::turnTo))
    }

    @Test
    fun itCatchesTheLastLineAndKnowsHowItLies() {
        // a line at 23 degrees
        val a = Math.toRadians(23.0)
        RealInk.line(page, NativeEngine.BRUSH_BALLPOINT, 0xFF000000.toInt(), 1.4f, 100f, 600f, 100f + 200f * cos(a).toFloat(), 600f + 200f * sin(a).toFloat())
        val s = state()
        s.lastLine = 23f
        s.takeWithTwo()
        s.turnThrough(0f, 24f, 0.2f)
        assertEquals(23f, s.pose[2], 0.05f)
        assertEquals(MeasureSign.PARALLEL, s.sign)
        s.turnThrough(24f, 112.4f, 0.2f)
        assertEquals(113f, s.pose[2], 0.05f)
        assertEquals(MeasureSign.PERPENDICULAR, s.sign)
        assertEquals(67, s.degrees)
        // the side at 45 degrees lies along it: caught, but the long edge does neither
        s.turnThrough(112.4f, 68.2f, 0.2f)
        assertEquals(68f, s.pose[2], 0.05f)
        assertNull(s.sign)
        // a line nobody told it about gets no sign
        s.lastLine = Float.NaN
        s.turnThrough(68.2f, 22.8f, 0.2f)
        assertEquals(23f, s.pose[2], 0.05f)
        assertNull(s.sign)
    }

    @Test
    fun aPrintedLineCatchesTheEdge() {
        val grid = checkNotNull(PrintedGrid.of(PaperTemplate.GRID, 14.17f, 595f, 842f).forEngine())
        val line = grid[1] + 19 * grid[3]
        // between two lines, on neither of them
        val s = state(grid, y = 265f)
        s.dragBegin(1000f, 700f)
        val shown = ArrayList<Float>()
        val places = ArrayList<Float>()
        // slowly down across the line, to 5 pt below it
        val y0 = s.pose[1]
        var fy = 700f
        caught = 0
        while (y0 + (fy - 700f) / SCALE < line + 5f) {
            fy += 1f
            s.dragMove(1000f + (fy - 700f) * 0.5f, fy)
            s.step(FRAME)
            shown += s.y
            places += s.pose[1]
            assertEquals("along the line it is free", 300f + (fy - 700f) * 0.5f / SCALE, s.x, 0.01f)
        }
        assertTrue("it has lain on the line", places.count { it == line || abs(it - line) < 0.001f } > 10)
        assertEquals("one tick for one line", 1, caught)
        assertTrue("${shown.largestStep()}", shown.largestStep() < 1.2f)
        // turned by 5 degrees no edge can lie on a line
        val t = state(grid)
        t.turnBy(5)
        t.settle()
        caught = 0
        t.dragBegin(1000f, 700f)
        for (i in 1..100) t.dragMove(1000f, 700f + i)
        assertEquals(0, caught)
        assertEquals(260f + 100f / SCALE, t.y, 0.001f)
    }

    @Test
    fun theFingerThatStaysDoesNotPushItOffItsPlace() {
        val s = state()
        s.takeWithTwo()
        s.turnThrough(0f, 37f, 0.5f)
        val p = s.at(-50f, 12f)
        s.pairEnd(p.first, p.second)
        val x = s.pose[0]
        val y = s.pose[1]
        // it rolls away by 5 dp
        for (i in 1..10) s.dragMove(p.first + i, p.second)
        assertEquals(x, s.pose[0], 0f)
        // and is lifted with a flick of its tip
        s.end(3000f, 0f)
        s.settle()
        assertEquals(x, s.x, 0f)
        assertEquals(37f, s.turn, 0f)

        // but a finger that goes on takes it along, without a jump
        s.takeWithTwo()
        val q = s.at(-50f, 12f)
        s.pairEnd(q.first, q.second)
        val places = ArrayList<Float>()
        for (i in 1..100) {
            s.dragMove(q.first + 2 * i, q.second)
            places += s.x
            s.step(FRAME)
        }
        assertTrue(places.largestStep() <= 2.01f / SCALE)
        assertEquals("all but the 6 dp until it was taken", x + (200f - 12f) / SCALE, s.x, 2.1f / SCALE)
        assertEquals(37f, s.turn, 0f)
        s.end(0f, 0f)
        s.settle()
        assertEquals(y, s.y, 0.001f)
    }

    @Test
    fun inALargeZoomItsEdgeCanBeMovedIntoView() {
        val s = state()
        // 300 %: from the zero mark to the middle are 484 dp, more than half the canvas
        val scale = 3 * SCALE
        sight.set(-1300f, -700f, scale, 2560f, 1600f, 595f, 842f)
        fun drag(zx: Float, zy: Float) {
            val x = sight.screenX(s.x)
            val y = sight.screenY(s.y)
            s.dragBegin(x, y - 40f)
            for (i in 1..20) s.dragMove(x + (zx - x) * i / 20, y - 40f + (zy - y) * i / 20)
            s.end(0f, 0f)
            s.settle()
        }
        drag(1200f, 700f)
        drag(1200f, 340f)
        assertFalse(s.isLeaving)
        assertEquals("the edge lies 170 dp below the top", 340f, sight.screenY(s.y), 1f)
        assertEquals(0, wouldGo)
        // the middle of the right edge in the middle of the canvas
        val leg = 40f * SetSquareShape.PT_PER_MM * scale
        drag(1280f - leg, 800f + leg)
        assertFalse(s.isLeaving)
        // only a corner of it is left: zoomed in like this it stays, whoever touches it
        sight.set(sight.left - 3000f, sight.top, scale, 2560f, 1600f, 595f, 842f)
        drag(sight.screenX(s.x) + 60f, sight.screenY(s.y))
        assertFalse(s.isLeaving)
        assertEquals(0, wouldGo)
        // back in view it can be pushed off like everywhere
        drag(1280f, 1500f)
        drag(1280f, 300f)
        assertEquals(1, wouldGo)
        assertEquals(SetSquareState.Phase.GONE, s.phase)
    }

    @Test
    fun pushedOffThePageItGoesOnWithTheFinger() {
        val s = state()
        s.dragBegin(1300f, 900f)
        var fx = 1300f
        while (wouldGo == 0) {
            fx += 10f
            s.dragMove(fx, 900f)
            s.step(FRAME)
            assertTrue("it never says so", fx < 4000f)
        }
        assertEquals("its middle has just left the page", 24f + 595f * SCALE, sight.screenX(s.x), 10f)
        repeat(60) { s.step(FRAME) }
        assertEquals(0.4f, s.alpha, 0.001f)
        // back again: it is all there, and nothing is felt
        for (i in 1..20) s.dragMove(fx - 10f * i, 900f)
        repeat(60) { s.step(FRAME) }
        assertEquals(1f, s.alpha, 0.001f)
        assertEquals(1, wouldGo)
        // out again and let go
        for (i in 1..20) s.dragMove(fx - 200f + 20f * i, 900f)
        assertEquals(2, wouldGo)
        repeat(60) { s.step(FRAME) }
        val x = s.x
        s.end(2000f, 0f)
        assertTrue(s.isLeaving)
        val places = arrayListOf(x)
        val alphas = arrayListOf(s.alpha)
        val frames = s.settle { places += s.x; alphas += s.alpha }
        assertEquals(SetSquareState.Phase.GONE, s.phase)
        assertEquals("the speed of the finger", 2000f / SCALE * FRAME, places[1] - places[0], 0.3f)
        assertTrue("it only fades", alphas.zipWithNext().all { (a, b) -> b <= a })
        assertTrue("$frames frames", frames in 5..40)
        assertEquals("its size stays", 1f, s.size, 0f)
    }

    @Test
    fun letGoWithSpeedItGlidesAndStays() {
        val s = state()
        s.dragBegin(1000f, 700f)
        s.dragMove(1000f, 700f)
        // 600 dp/s to the left, 100 down
        s.end(-1200f, 200f)
        assertFalse(s.isLeaving)
        val places = arrayListOf(s.x)
        val frames = s.settle { places += s.x }
        assertEquals("the way of a speed with a friction of 4.2 per second", 300f - 1200f / 4.2f / SCALE, s.x, 0.05f)
        assertEquals(260f + 200f / 4.2f / SCALE, s.y, 0.05f)
        assertEquals("it begins as fast as the finger was", -1200f / SCALE * FRAME, places[1] - places[0], 0.12f)
        assertTrue("only slower", places.zipWithNext { a, b -> a - b }.zipWithNext().all { (a, b) -> b <= a + 1e-3f })
        assertTrue("$frames", frames in 60..260)
        assertEquals("a glide says nothing", 0, caught + wouldGo)
        assertTrue(s.isPlain)

        // slower than 120 dp/s it stands
        s.dragBegin(1000f, 700f)
        s.end(230f, 0f)
        val x = s.x
        s.settle()
        assertEquals(x, s.x, 0f)

        // so fast that it would come to rest outside: it goes
        s.dragBegin(1000f, 700f)
        s.end(-9000f, 0f)
        assertTrue(s.isLeaving)
        s.settle()
        assertEquals(SetSquareState.Phase.GONE, s.phase)
    }

    @Test
    fun aGlideEndsOnAPrintedLine() {
        val grid = checkNotNull(PrintedGrid.of(PaperTemplate.GRID, 14.17f, 595f, 842f).forEngine())
        val s = state(grid)
        val line = grid[1] + 14 * grid[3]
        s.dragBegin(1000f, 700f)
        // it would come to rest 2 pt beside the line, that is 0.7 mm
        s.end(0f, (line + 2f - 260f) * SCALE * 4.2f)
        caught = 0
        s.settle()
        assertEquals(line, s.y, 0.001f)
        assertEquals("nobody holds it any more", 0, caught)
        // the next finger stops it where it is
        s.dragBegin(1000f, 700f)
        s.end(0f, 1200f)
        repeat(10) { s.step(FRAME) }
        val y = s.y
        s.dragBegin(1000f, 700f)
        assertEquals(y, s.y, 0f)
        repeat(30) { s.step(FRAME) }
        assertEquals(y, s.y, 0f)
    }

    @Test
    fun aHandThatOnlyLayThereMovesNothing() {
        val s = state()
        s.dragBegin(1000f, 700f)
        for (i in 1..10) s.dragMove(1000f + 2 * i, 700f)
        s.cancel()
        s.settle()
        assertEquals("10 dp: taken back", 300f, s.x, 0f)
        s.dragBegin(1000f, 700f)
        for (i in 1..50) s.dragMove(1000f + 2 * i, 700f)
        s.cancel()
        s.settle()
        assertEquals("50 dp: he has put it there, and now he writes", 300f + 100f / SCALE, s.x, 0.001f)
        // a tap
        s.dragBegin(1000f, 700f)
        s.dragMove(1003f, 702f)
        s.takeBack()
        s.settle()
        assertEquals(300f + 100f / SCALE, s.x, 0.001f)
        assertEquals(260f, s.y, 0f)
    }

    @Test
    fun aStrokeStopsEverythingAtOnce() {
        val s = state()
        s.takeWithTwo()
        s.turnThrough(0f, 36.6f, 0.4f)
        val p = s.at(-50f, 12f)
        s.pairEnd(p.first, p.second)
        s.end(0f, 0f)
        s.step(FRAME)
        assertTrue(s.isMoving)
        s.stand()
        assertFalse(s.isMoving)
        assertTrue(s.isPlain)
        assertEquals(37f, s.turn, 0f)
        s.ink(-10f, 20f)
        assertFalse("the inked millimetres need no frame", s.isMoving)
        assertEquals(1f, s.inked, 0f)

        s.dragBegin(1000f, 700f)
        s.end(-1200f, 0f)
        repeat(20) { s.step(FRAME) }
        val x = s.x
        s.stand()
        assertEquals("it stops where it was seen", x, s.x, 0f)
        assertEquals(x, s.pose[0], 0f)
        assertFalse(s.isMoving)
    }

    @Test
    fun withoutAnimationsEverythingIsThereAtOnce() {
        val grid = checkNotNull(PrintedGrid.of(PaperTemplate.GRID, 14.17f, 595f, 842f).forEngine())
        val s = state(grid, animated = false)
        assertEquals(1f, s.alpha, 0f)
        s.takeWithTwo()
        assertEquals(1f, s.held, 0f)
        s.turnThrough(0f, 14f, 0.5f) { assertFalse(s.isMoving) }
        assertEquals("catching stays, it belongs to the finger", 15f, s.turn, 0f)
        val p = s.at(-50f, 12f)
        s.pairEnd(p.first, p.second)
        s.end(-1200f, 0f)
        assertFalse(s.isMoving)
        assertEquals(1f, s.read, 0f)
        s.angleRead()
        assertEquals(0f, s.read, 0f)
        s.leave()
        assertEquals(SetSquareState.Phase.GONE, s.phase)
    }

    @Test
    fun itComesAndGoes() {
        val s = SetSquareState(density, sight, { raw, _, _, _, shown -> raw.copyInto(shown); 0 }, object : SetSquareState.Told {
            override fun caught() = Unit
            override fun wouldGo() = Unit
        }, { true })
        s.come(300f, 260f)
        assertEquals(0f, s.alpha, 0f)
        assertEquals(0.94f, s.size, 0f)
        var most = 0f
        s.settle { most = maxOf(most, s.size) }
        assertEquals(1f, s.alpha, 0f)
        assertEquals(1f, s.size, 0f)
        assertTrue("$most", most < 1.01f)
        s.leave()
        var small = 1f
        val frames = s.settle { small = s.size }
        assertEquals(SetSquareState.Phase.GONE, s.phase)
        assertEquals(0.94f, small, 0.004f)
        assertTrue("$frames", frames < 40)
        // nothing brings it back
        s.dragBegin(1000f, 700f)
        assertEquals(0, s.fingers)
    }

    @Test
    fun stepsOfThePrintDoNotFlicker() {
        val steps = PrintSteps { false }
        fun at(k: Float): Int { steps.settle(k); return steps.level }
        assertEquals("the first time exactly at the limit", 4, at(3.61f))
        assertEquals(4, at(3.45f))
        assertEquals(3, at(3.41f))
        assertEquals(3, at(3.7f))
        assertEquals(4, at(3.79f))
        assertEquals(4, at(14.6f))
        assertEquals(5, at(14.8f))
        assertEquals(listOf(5, 4, 1, 0, 0, 1), listOf(13.4f, 13.2f, 1.1f, 0.5f, 0.62f, 0.64f).map(::at))
        assertEquals(6f, PrintSteps.unit(6f), 0f)
        assertEquals("fine print stays fine", 10.96f, PrintSteps.unit(17.95f), 0.01f)
        assertTrue(hypot(steps[1] - 1f, steps[2]) == 0f)
    }

    private companion object {
        /** px per pt: as wide as the tablet. */
        const val SCALE = 1256f / 595f * 2
        const val FRAME = 1f / 120f
    }

    /** The largest difference between a run of positions from one frame to the next. */
    private fun List<Float>.largestStep(): Float = zipWithNext { a, b -> abs(b - a) }.max()
}
