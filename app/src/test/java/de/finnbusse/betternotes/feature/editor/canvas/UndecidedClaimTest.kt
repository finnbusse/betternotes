package de.finnbusse.betternotes.feature.editor.canvas

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A finger that perhaps means something that lies on the page: its first way decides, and until then nothing of it is lost. */
class UndecidedClaimTest {
    /** Holds what goes sideways, as a knob on a level line does. */
    private class Knob : GestureListener {
        val log = ArrayList<String>()
        var perhaps = true
        var commits = 0
        var pair = ClaimPair.PAGE

        /** The last point of the event that is being dispatched, and those that were kept. */
        var now = 0f to 0f
        val kept = ArrayList<Pair<Float, Float>>()
        private var from = 0f to 0f

        /** Every point of the strokes, in the order in which they came. */
        val ink = ArrayList<Pair<Float, Float>>()

        override val keepsClaim = true
        override val claimsPerhaps get() = perhaps
        override fun onCommit() { commits++ }
        override fun onClaim(x: Float, y: Float, kind: PointerKind): Boolean {
            log += "claim"
            from = x to y
            return true
        }
        override fun onClaimKeep() { kept += now }
        override fun onClaimAsk(x: Float, y: Float): Boolean {
            log += "ask"
            return abs(x - from.first) >= 2 * abs(y - from.second)
        }
        override fun onClaimMove(x: Float, y: Float) { log += "move" }
        override fun onClaimEnd(x: Float, y: Float, cancelled: Boolean, tap: Boolean) { log += if (cancelled) "back" else if (tap) "tap" else "end" }
        override fun onClaimPair(x0: Float, y0: Float, x1: Float, y1: Float) = pair
        override fun onDrawKept(pointerId: Int, kind: PointerKind) {
            log += "kept:$kind"
            ink += kept
            kept.clear()
        }
        override fun onDrawBegin(pointerId: Int, kind: PointerKind, x: Float, y: Float, timeMs: Long) { log += "draw:$kind"; ink += x to y }
        override fun onDrawMove(pointerId: Int, x: Float, y: Float, timeMs: Long) { log += "drawMove"; ink += x to y }
        override fun onDrawEnd(pointerId: Int, x: Float, y: Float, timeMs: Long, tap: Boolean) { log += "drawEnd($tap)" }
        override fun onDrawCancel(written: Boolean) { log += "drawCancel($written)" }
        override fun onPanBegin() { log += "panBegin" }
        override fun onPanZoom(dx: Float, dy: Float, scale: Float, focusX: Float, focusY: Float) { log += "pan(${dx.toInt()}, ${dy.toInt()})" }
        override fun onPanEnd(fling: Boolean) { log += "panEnd($fling)" }
        override fun onTap(x: Float, y: Float, stylus: Boolean) { log += "pageTap" }
        override fun onDoubleTap(x: Float, y: Float) { log += "doubleTap" }
        override fun onLongPress(x: Float, y: Float, onClaim: Boolean) { log += "menu" }
        override fun onMultiFingerTap(fingers: Int) { log += "tap$fingers" }
    }

    private val knob = Knob()
    private val presence = StylusPresence()

    private fun classifier(fingerDraws: Boolean = false) = GestureClassifier(knob, presence).apply {
        touchSlop = 8f
        decidePx = 8f
        decideDrawingPx = 14f
        palmMajorPx = 100f
        this.fingerDraws = fingerDraws
    }

    private fun GestureClassifier.touch(x: Float, y: Float, ms: Long, kind: PointerKind = PointerKind.FINGER, id: Int = 0, major: Float = 1f) {
        knob.now = x to y
        down(id, kind, x, y, major, ms)
    }

    private fun GestureClassifier.go(x: Float, y: Float, ms: Long, id: Int = 0) {
        knob.now = x to y
        move(id, x, y, ms)
        endMove(ms)
    }

    @Test
    fun eightDpToTheSideHoldAndEightUpwardsScrollFromThere() {
        val g = classifier()
        g.touch(100f, 100f, 0)
        g.go(105f, 100f, 16)
        assertEquals("nothing is decided", listOf("claim"), knob.log)
        g.go(108f, 101f, 32)
        g.go(120f, 101f, 48)
        g.up(0, 120f, 101f, 64)
        assertEquals(listOf("claim", "ask", "move", "end"), knob.log)

        knob.log.clear()
        g.touch(100f, 100f, 1000)
        g.go(100f, 95f, 1016)
        g.go(101f, 92f, 1032)
        g.go(101f, 80f, 1048)
        g.up(0, 101f, 80f, 1064)
        // the page does not jump for the way that decided
        assertEquals(listOf("claim", "ask", "back", "panBegin", "pan(0, -12)", "panEnd(true)"), knob.log)
        assertEquals(GestureClassifier.State.IDLE, g.state)
    }

    @Test
    fun aSlantedWayScrolls() {
        val g = classifier()
        g.touch(100f, 100f, 0)
        g.go(106f, 106f, 16)
        assertEquals(listOf("claim", "ask", "back", "panBegin"), knob.log)
    }

    @Test
    fun afterARestTheSameWayDecides() {
        for (up in listOf(false, true)) {
            knob.log.clear()
            val g = classifier()
            g.touch(100f, 100f, 0)
            for (t in 100L..2000L step 100) { g.go(100f + t % 200 / 100f, 100f, t); g.tick(t) }
            assertEquals("no menu, no tap, and it is still open what it means", listOf("claim"), knob.log)
            if (up) g.go(100f, 91f, 2016) else g.go(109f, 100f, 2016)
            assertEquals(if (up) listOf("claim", "ask", "back", "panBegin") else listOf("claim", "ask"), knob.log)
        }
    }

    @Test
    fun liftedWithoutAWayItIsATapOnWhatLiesThere() {
        val g = classifier()
        g.touch(100f, 100f, 0)
        g.up(0, 102f, 100f, 90)
        g.touch(100f, 100f, 1000)
        g.up(0, 102f, 100f, 3000)
        assertEquals("the second one was held, and let go", listOf("claim", "tap", "claim", "end"), knob.log)
        assertEquals(2, knob.commits)
        // the press that closed a menu does nothing else
        knob.log.clear()
        g.takenPress = 5000
        g.touch(100f, 100f, 5000)
        g.up(0, 100f, 100f, 5050)
        assertEquals(listOf("claim", "back"), knob.log)
        assertEquals(2, knob.commits)
    }

    @Test
    fun aSecondFingerZoomsAndTwoThatOnlyTouchTakeBackAStep() {
        val g = classifier()
        g.touch(100f, 100f, 0)
        g.touch(200f, 100f, 30, id = 1)
        g.move(0, 60f, 100f, 60); g.move(1, 240f, 100f, 60); g.endMove(60)
        assertEquals(listOf("claim", "back", "panBegin", "pan(0, 0)"), knob.log)
        g.up(1, 240f, 100f, 80)
        g.up(0, 60f, 100f, 90)
        knob.log.clear()
        g.touch(100f, 100f, 1000)
        g.touch(200f, 100f, 1030, id = 1)
        g.up(1, 200f, 100f, 1060)
        g.up(0, 100f, 100f, 1070)
        assertEquals(listOf("claim", "back", "panBegin", "panEnd(false)", "tap2"), knob.log)
    }

    @Test
    fun thePenAndAPalmTakeItBack() {
        val g = classifier()
        g.touch(100f, 100f, 0)
        g.touch(300f, 100f, 50, PointerKind.STYLUS, id = 1)
        g.up(1, 300f, 100f, 300)
        g.up(0, 100f, 100f, 310)
        assertEquals(listOf("claim", "back", "claim", "tap"), knob.log.map { if (it == "end") "tap" else it })

        knob.log.clear()
        g.touch(100f, 100f, 5000)
        g.touch(150f, 160f, 5030, id = 1, major = 200f)
        g.go(130f, 100f, 5060)
        g.up(0, 130f, 100f, 5070)
        assertEquals("the finger belonged to the hand", listOf("claim", "back"), knob.log)
    }

    @Test
    fun aFingerThatDrawsHasDrawnFromWhereItCameDown() {
        val g = classifier(fingerDraws = true)
        val way = listOf(100f to 100f, 100f to 97f, 101f to 93f, 101f to 89f, 102f to 85f, 104f to 70f, 110f to 60f)
        g.touch(way[0].first, way[0].second, 0)
        for (i in 1 until way.size) g.go(way[i].first, way[i].second, i * 16L)
        g.up(0, 110f, 60f, 120)
        assertEquals("no point is lost, and none is there twice", way, knob.ink)
        assertEquals(listOf("claim", "ask", "back", "kept:FINGER", "drawMove", "drawMove", "drawEnd(false)"), knob.log)
    }

    @Test
    fun aFingerThatDrawsHoldsAfterFourteenDpToTheSide() {
        val g = classifier(fingerDraws = true)
        g.touch(100f, 100f, 0)
        g.go(110f, 100f, 16)
        assertEquals(listOf("claim"), knob.log)
        g.go(114f, 100f, 32)
        assertEquals(listOf("claim", "ask"), knob.log)
        assertEquals(GestureClassifier.State.CLAIMED, g.state)
        assertTrue(knob.ink.isEmpty())
    }

    /** Ten dp say nothing about a knob, but they are a stroke. */
    @Test
    fun aShortStrokeOfAFingerThatDrawsStaysInk() {
        val g = classifier(fingerDraws = true)
        g.touch(100f, 100f, 0)
        g.go(100f, 90f, 16)
        g.up(0, 100f, 90f, 30)
        assertEquals(listOf(100f to 100f, 100f to 90f), knob.ink)
        assertEquals(listOf("claim", "back", "kept:FINGER", "drawEnd(false)"), knob.log)

        // the app goes on to something else: what was meant stays, as everywhere
        knob.log.clear()
        g.touch(100f, 100f, 1000)
        g.go(100f, 90f, 1016)
        g.cancel(1400, byApp = true)
        assertEquals(listOf("claim", "back", "kept:FINGER", "drawCancel(true)"), knob.log)
        // the system says it was a mistake
        knob.log.clear()
        g.touch(100f, 100f, 3000)
        g.go(100f, 90f, 3016)
        g.cancel(3400)
        assertEquals(listOf("claim", "back"), knob.log)
    }

    /** A small letter takes longer than two fingers that mean the page, and never goes far enough to say what it is. */
    @Test
    fun theHandThatComesDownWhileAFingerWritesIsNoSecondFinger() {
        val letter = listOf(100f to 100f, 106f to 96f, 110f to 100f, 106f to 105f, 100f to 101f)
        for (gone in listOf(true, false)) {
            knob.log.clear()
            knob.ink.clear()
            val g = classifier(fingerDraws = true)
            g.touch(100f, 100f, 0)
            for (i in 1..3) g.go(letter[i].first, letter[i].second, i * 80L)
            g.touch(250f, 260f, 260, id = 1)
            if (gone) g.up(1, 250f, 260f, 290)
            g.go(letter[4].first, letter[4].second, 320)
            g.up(0, 100f, 101f, 340)
            if (!gone) g.up(1, 250f, 260f, 360)
            assertEquals(listOf("claim", "back", "kept:FINGER", "drawEnd(false)"), knob.log)
            assertEquals(letter, knob.ink)
        }
        // right after the first one it is one of two that mean the page
        knob.log.clear()
        val g = classifier(fingerDraws = true)
        g.touch(100f, 100f, 0)
        g.touch(250f, 260f, 259, id = 1)
        assertEquals(listOf("claim", "back", "panBegin"), knob.log)
        // a finger that does not draw is nothing but held until then, however long
        knob.log.clear()
        val held = classifier()
        held.touch(100f, 100f, 0)
        held.touch(250f, 260f, 2_000, id = 1)
        assertEquals(listOf("claim", "back", "panBegin"), knob.log)
    }

    /** The mouse draws as well, and takes hold of things as a finger does. */
    @Test
    fun theMouseGoesTheSameWay() {
        val g = classifier()
        g.touch(100f, 100f, 0, PointerKind.MOUSE)
        g.go(100f, 90f, 16)
        g.go(100f, 80f, 32)
        g.up(0, 100f, 80f, 40)
        assertEquals(listOf("claim", "ask", "back", "kept:MOUSE", "drawEnd(false)"), knob.log)
        assertEquals(listOf(100f to 100f, 100f to 90f, 100f to 80f), knob.ink)
        knob.log.clear()
        g.stylusPans = true
        g.touch(100f, 100f, 1000, PointerKind.MOUSE)
        g.go(100f, 91f, 1016)
        assertEquals(listOf("claim", "ask", "back", "panBegin"), knob.log)
        assertEquals(GestureClassifier.State.STYLUS_PAN, g.state)
    }

    @Test
    fun aMovingPageIsCaughtAndNothingElse() {
        val g = GestureClassifier(object : GestureListener by knob {
            override fun onTouch() = true
        })
        g.touch(100f, 100f, 0)
        assertEquals(listOf("panBegin"), knob.log)
    }

    @Test
    fun aTapOnWhatWasTouchedIsTheFirstOfADoubleTapThatMeansThePage() {
        val held = object : GestureListener by knob {
            var takes = true
            override fun onClaim(x: Float, y: Float, kind: PointerKind) = takes && knob.onClaim(x, y, kind)
        }
        val g = GestureClassifier(held, presence).apply {
            touchSlop = 8f
            decidePx = 8f
        }
        g.touch(100f, 100f, 0)
        g.up(0, 100f, 100f, 60)
        assertEquals(listOf("claim", "tap"), knob.log)
        // it leaves the second one alone
        held.takes = false
        g.touch(101f, 100f, 200)
        g.up(0, 101f, 100f, 250)
        assertEquals(listOf("claim", "tap", "doubleTap"), knob.log)
        // one that was held for long is no tap
        held.takes = true
        g.touch(100f, 100f, 5_000)
        g.up(0, 100f, 100f, 6_000)
        held.takes = false
        g.touch(100f, 100f, 6_100)
        g.up(0, 100f, 100f, 6_150)
        assertEquals("pageTap", knob.log.last())
    }

    @Test
    fun thePenOnTheGlassIsToldFromOneThatHovers() {
        val g = classifier()
        assertFalse(presence.isOnGlass(0) || presence.isHovering(0) || presence.isNear(0))
        g.hover(1_000)
        assertTrue(presence.isHovering(1_200) && presence.isNear(1_200))
        assertFalse(presence.isOnGlass(1_200))
        assertFalse("it has not been heard of for long", presence.isHovering(3_000) || presence.isNear(3_000))
        g.touch(10f, 10f, 4_000, PointerKind.STYLUS)
        assertTrue(presence.isOnGlass(9_000) && presence.isNear(9_000))
        assertFalse(presence.isHovering(9_000))
        g.up(0, 10f, 10f, 9_100)
        g.hover(9_150)
        assertTrue("the hand still lies there", presence.isOnGlass(9_400))
        assertFalse(presence.isHovering(9_400))
        g.hover(9_600)
        assertFalse(presence.isOnGlass(9_600))
        assertTrue(presence.isHovering(9_600))
        g.hoverExit()
        assertFalse(presence.isHovering(9_700))
        assertTrue("it has just been there", presence.isNear(9_700))
        assertFalse(presence.isNear(10_100))
        // the end of a contact that hovering tells of
        g.touch(10f, 10f, 20_000, PointerKind.STYLUS)
        g.hover(21_000)
        assertTrue(presence.isOnGlass(21_100))
        // the system takes it away
        g.touch(10f, 10f, 30_000, PointerKind.STYLUS)
        g.cancel(31_000)
        assertTrue(presence.isOnGlass(31_300))
        assertFalse(presence.isOnGlass(31_500))
    }
}
