package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Canvas
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.core.model.ElementJson
import de.finnbusse.betternotes.core.model.ToolState
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** The rules of what the pen does by itself, without a page. */
class PenGesturesTest {
    /** One pt is as large as in a page that fills a tablet. */
    private val glass = 0.27f

    private fun way(pts: List<Pt>) = FloatArray(2 * pts.size) { if (it % 2 == 0) pts[it / 2].x else pts[it / 2].y }
    private fun loop(pts: List<Pt>, glassMmPerPt: Float = glass) = PenLoop.of(way(pts), pts.size, glassMmPerPt)

    @Test
    fun whoComesFromAnEarlierVersionHasItAndIsToldOnce() {
        assertTrue(ElementJson.decodeFromString(ToolState.serializer(), "{}").scratchToErase)
        assertFalse(ElementJson.decodeFromString(AppSettings.serializer(), "{}").scratchExplained)
        val off = ToolState(scratchToErase = false)
        assertEquals("a switch that is off stays off", off, ElementJson.decodeFromString(ToolState.serializer(), ElementJson.encodeToString(ToolState.serializer(), off)))
    }

    // ------------------------------------------------------------------ what leads around something

    @Test
    fun aWayAroundSomethingIsALoop() {
        assertNotNull(loop(PenHand.ellipse(100f, 100f, 200f, 150f)))
        assertNotNull(loop(PenHand.bean(100f, 100f, 200f, 170f)))
        assertNotNull("with corners", loop(trace(100f, 100f, 200f, 104f, 196f, 150f, 98f, 148f, 101f, 103f)))
        assertNotNull("not quite closed", loop(PenHand.ellipse(100f, 100f, 200f, 150f).dropLast(3)))
    }

    @Test
    fun whatAHandWritesIsNone() {
        assertNull("a small o", loop(PenHand.ellipse(100f, 100f, 108f, 110f)))
        assertNull("a line", loop(trace(100f, 100f, 300f, 105f)))
        assertNull("a hook", loop(trace(100f, 100f, 200f, 100f, 200f, 160f)))
        assertNull("a scribble that ends where it began", loop(PenHand.scratch(100f, 200f, 100f, 120f, glass, runs = 8) + trace(100f, 120f, 100f, 100f)))
        assertNull("round and round", loop(PenHand.ellipse(100f, 100f, 200f, 150f) + PenHand.ellipse(103f, 98f, 204f, 151f) + PenHand.ellipse(99f, 99f, 202f, 149f)))
        assertNull("nothing", loop(listOf(Pt(100f, 100f))))
        assertNull(PenLoop.of(FloatArray(0), 0, glass))
    }

    @Test
    fun itIsMeasuredOnTheGlass() {
        val small = PenHand.ellipse(100f, 100f, 120f, 114f)
        assertNull(loop(small))
        assertNotNull("the same ink on a page that is shown larger", loop(small, glassMmPerPt = 4 * glass))
    }

    @Test
    fun whatTheHandDrewTooFarIsNoPartOfIt() {
        val pts = trace(100f, 100f, 200f, 100f, 200f, 160f, 100f, 160f, 100f, 90f)
        val line = loop(pts)!!
        assertEquals("it ends where it was drawn to", 90f, line.last(), 0.01f)
        val gap = hypot(line[0] - line[line.size - 2], line[1] - line[line.size - 1])
        assertTrue("from the nearest place on: $gap", gap <= 10.1f)
        // a lead-in is left out
        val tail = loop(trace(80f, 70f, 100f, 100f, 200f, 100f, 200f, 160f, 100f, 160f, 100f, 103f))!!
        assertTrue("${tail[0]}, ${tail[1]}", tail[0] >= 97f && tail[1] >= 95f)
    }

    @Test
    fun aShapeWithRoomInItIsClosed() {
        assertTrue(PenLoop.isClosed(floatArrayOf(0f, 0f, 10f, 0f, 10f, 10f, 0f, 0f)))
        assertFalse("a line", PenLoop.isClosed(floatArrayOf(0f, 0f, 10f, 0f)))
        assertFalse("an arrow", PenLoop.isClosed(floatArrayOf(0f, 0f, 10f, 0f, 8f, 2f, 10f, 0f, 8f, -2f)))
        assertFalse(PenLoop.isClosed(FloatArray(0)))
    }

    // ------------------------------------------------------------------ how long the pen rests

    private fun hold() = HoldDetector(radius = 6f, minTravel = 16f).also {
        it.reset(0f, 0f, 0)
        for (i in 1..20) it.add(5f * i, 0f, 8L * i)
    }

    @Test
    fun aLongerRestIsRecognisedAfterTheFirst() {
        val h = hold()
        assertFalse("not before the first", h.checkLonger(5000))
        assertFalse(h.check(160 + 449))
        assertTrue(h.check(160 + 450))
        assertFalse(h.checkLonger(160 + 1049))
        h.add(102f, 3f, 900) // a hand trembles
        assertFalse(h.isOver)
        assertTrue(h.checkLonger(160 + 1050))
        assertTrue(h.isOver)
        assertFalse("once", h.checkLonger(9000))
        assertFalse("once", h.check(9000))
    }

    @Test
    fun aPenThatHasGoneOnRestsForTheFirstTimeOnly() {
        val h = hold()
        assertTrue(h.check(700))
        h.keep()
        h.add(110f, 0f, 710)
        assertTrue(h.isOver)
        assertFalse(h.check(9000))
        assertFalse(h.checkLonger(9000))
        h.reset(0f, 0f, 10_000)
        assertFalse("the next stroke is another one", h.isOver)
    }

    @Test
    fun aRestThatMeantNothingDoesNotEndTheMatter() {
        val h = hold()
        assertTrue(h.check(700))
        assertTrue("it may mean something when it lasts", h.checkLonger(5000))
        assertTrue(h.isOver)
        assertFalse("the same rest is not looked at again", h.check(5000))
        assertFalse(h.checkLonger(5000))
        h.add(103f, 0f, 5010) // a hand trembles
        assertFalse(h.check(9000))
        h.add(140f, 0f, 9010)
        assertFalse(h.isOver)
        assertFalse("another rest takes as long", h.check(9400))
        assertTrue(h.check(9460))
        assertTrue("and may last", h.checkLonger(9010 + 1050))
    }

    /** A corner on the way was only a pause: the pen goes on drawing, and its next rest is one like the first. */
    @Test
    fun aPenThatDrawsOnRestsAgain() {
        val h = hold()
        assertTrue(h.check(700))
        h.keep()
        h.add(140f, 0f, 710)
        h.add(200f, 0f, 730)
        assertFalse("the figure goes along with the pen", h.check(5000))
        h.drawsOn()
        h.add(300f, 0f, 5010)
        assertFalse(h.isOver)
        assertFalse(h.check(5400))
        assertTrue(h.check(5460))
        assertTrue(h.checkLonger(5010 + 1050))
    }

    @Test
    fun aPressIsLookedAtTwiceAndEndsWhenThePenGoesOn() {
        val h = HoldDetector(radius = 6f, minTravel = 16f)
        h.reset(0f, 0f, 0)
        assertFalse(h.checkLongPress(5000))
        assertFalse(h.checkPress(449))
        assertTrue(h.checkPress(450))
        assertFalse("once", h.checkPress(460))
        h.add(3f, 2f, 700)
        assertFalse(h.checkLongPress(1049))
        assertTrue(h.canPress)
        assertTrue(h.checkLongPress(1050))
        assertFalse(h.canPress)
        h.reset(0f, 0f, 10_000)
        assertTrue(h.checkPress(10_450))
        h.add(9f, 0f, 10_500)
        assertFalse("it draws", h.canPress)
        assertFalse(h.checkLongPress(20_000))
    }

    // ------------------------------------------------------------------ what a line goes around

    @Test
    fun aLineGoesAroundWhatFillsItAndNotAroundAMark() {
        val line = loop(PenHand.ellipse(100f, 100f, 200f, 150f))!!
        assertTrue("a word", PenLoop.isFilled(line, floatArrayOf(112f, 115f, 188f, 130f)))
        assertTrue("a number", PenLoop.isFilled(line, floatArrayOf(146f, 112f, 154f, 138f)))
        assertFalse("the mark of the middle", PenLoop.isFilled(line, floatArrayOf(146f, 121f, 154f, 129f)))
    }

    @Test
    fun figuresMeetWhereOneWasPutOnTheOther() {
        val square = floatArrayOf(0f, 0f, 100f, 0f, 100f, 100f, 0f, 100f, 0f, 0f)
        val round = FloatArray(2 * 73) { i -> 50f + 50f * (if (i % 2 == 0) kotlin.math.cos(i / 2 * Math.PI / 36) else kotlin.math.sin(i / 2 * Math.PI / 36)).toFloat() }
        assertTrue("a circle in a square", PenLoop.meet(square, round) && PenLoop.meet(round, square))
        val smaller = FloatArray(round.size) { 50f + (round[it] - 50f) * 0.96f }
        assertFalse("beside it", PenLoop.meet(square, smaller) || PenLoop.meet(smaller, square))
    }

    // ------------------------------------------------------------------ how a line closes round something

    private val frame = floatArrayOf(110f, 112f, 190f, 138f)

    private fun points(way: LoopWay, near: Float) = List(LoopWay.POINTS) { i -> FloatArray(2).also { way.at(i, near, it) } }

    private fun area(p: List<FloatArray>): Float {
        var sum = 0f
        for (i in p.indices) {
            val q = p[(i + 1) % p.size]
            sum += p[i][0] * q[1] - q[0] * p[i][1]
        }
        return sum / 2
    }

    @Test
    fun theLineBecomesTheFrame() {
        val loops = mapOf(
            "an ellipse" to PenHand.ellipse(100f, 100f, 200f, 150f),
            "the other way round" to PenHand.ellipse(100f, 100f, 200f, 150f).reversed(),
            "a bean" to PenHand.bean(100f, 96f, 200f, 156f),
            "a rectangle" to trace(100f, 100f, 200f, 100f, 200f, 150f, 100f, 150f, 100f, 100f),
            "a triangle" to trace(150f, 60f, 260f, 150f, 40f, 150f, 150f, 60f),
        )
        for ((what, pts) in loops) {
            val way = LoopWay(way(pts), frame)
            val first = points(way, 0f)
            for (p in first) {
                val beside = pts.minOf { hypot(it.x - p[0], it.y - p[1]) }
                assertTrue("$what: ${p.toList()} lies on what was drawn ($beside)", beside < 4f)
            }
            val last = points(way, 1f)
            assertEquals("$what: its left", frame[0], last.minOf { it[0] }, 0.01f)
            assertEquals("$what: its top", frame[1], last.minOf { it[1] }, 0.01f)
            assertEquals("$what: its right", frame[2], last.maxOf { it[0] }, 0.01f)
            assertEquals("$what: its bottom", frame[3], last.maxOf { it[1] }, 0.01f)
            for (p in last) assertTrue("$what: on the frame", min(min(abs(p[0] - frame[0]), abs(p[0] - frame[2])), min(abs(p[1] - frame[1]), abs(p[1] - frame[3]))) < 0.01f)
            // it closes: at every moment there is less within it, and it never turns inside out
            val areas = (0..10).map { area(points(way, it / 10f)) }
            for (k in 1..10) assertTrue("$what: $areas", areas[k] > 0 && areas[k] < areas[k - 1] + 1f)
            // no point goes farther than across the corner next to it
            val far = first.indices.maxOf { hypot(first[it][0] - last[it][0], first[it][1] - last[it][1]) }
            assertTrue("$what: $far", far < 0.75f * max(200f, 60f))
        }
    }

    @Test
    fun aLineWithoutRoomIsTheFrameAtOnce() {
        val way = LoopWay(floatArrayOf(100f, 100f, 100f, 100f), frame)
        for ((a, b) in points(way, 0f) zip points(way, 1f)) assertArrayEquals(b, a, 1e-3f)
    }

    // ------------------------------------------------------------------ what is shown for a moment

    private class Shown(private val until: Long, override val isBelowInk: Boolean = true, override val isStill: Boolean = false, val page: PageSlot? = null) : OverlayEffect {
        var drawn = 0
        override fun animate(now: Long) = now < until
        override fun draw(canvas: Canvas) { drawn++ }
        override fun isAbout(ps: PageSlot) = ps === page
        override fun holds(ps: PageSlot, layer: Int, l: Float, t: Float, r: Float, b: Float) = page === ps
    }

    @Test
    fun effectsEndByThemselvesOrWhenTheyAreNotTrueAnyMore() {
        var frames = 0
        val redrawn = ArrayList<Boolean>()
        val effects = OverlayEffects({ frames++ }) { redrawn += it }
        assertFalse(effects.isRunning)
        effects.end()
        assertTrue("nothing to end", redrawn.isEmpty())
        val short = Shown(100)
        val long = Shown(200)
        effects.start(short)
        effects.start(long)
        assertEquals("frames are asked for", 2, frames)
        redrawn.clear()
        effects.animate(50)
        assertEquals(listOf(false), redrawn)
        effects.animate(100)
        assertFalse(effects.shows(short))
        assertTrue(effects.shows(long))
        effects.end(long)
        assertFalse(effects.isRunning)
        assertEquals("what was held is asked for", true, redrawn.last())
    }

    @Test
    fun whatWaitsIsNotDrawnAgain() {
        val redrawn = ArrayList<Boolean>()
        val effects = OverlayEffects({ }) { redrawn += it }
        effects.start(Shown(1000, isStill = true))
        redrawn.clear()
        effects.animate(10)
        assertTrue(redrawn.isEmpty())
    }
}
