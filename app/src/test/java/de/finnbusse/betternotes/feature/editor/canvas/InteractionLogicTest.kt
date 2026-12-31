package de.finnbusse.betternotes.feature.editor.canvas

import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.editor.render.PaperGeometry
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Gesture classification, hold detection, handle math and paper geometry (no engine needed). */
class InteractionLogicTest {
    private class Recorder : GestureListener {
        val log = ArrayList<String>()
        var commits = 0
        var claim = false
        override fun onCommit() { commits++ }
        var lastScale = 1f
        var second = ClaimPair.IGNORED
        override var keepsClaim = false
        var staysHeld = false
        override val holdsLong get() = keepsClaim || staysHeld
        override fun onClaim(x: Float, y: Float, kind: PointerKind): Boolean { if (claim) log += "claim"; return claim }
        override fun onClaimMove(x: Float, y: Float) { log += "claimMove" }
        override fun onClaimEnd(x: Float, y: Float, cancelled: Boolean, tap: Boolean) { log += if (!tap) "claimEnd($cancelled)" else if (cancelled) "claimTakenBack" else "claimTap" }
        override fun onClaimPair(x0: Float, y0: Float, x1: Float, y1: Float) = second.also { log += "pair" }
        override fun onClaimPairMove(x0: Float, y0: Float, x1: Float, y1: Float) { log += "pairMove(${x0.toInt()}, ${x1.toInt()})" }
        override fun onClaimPairEnd(x: Float, y: Float) { log += "pairEnd(${x.toInt()})" }
        override fun onDrawBegin(pointerId: Int, kind: PointerKind, x: Float, y: Float, timeMs: Long) { log += "draw:$kind" }
        override fun onDrawMove(pointerId: Int, x: Float, y: Float, timeMs: Long) { log += "drawMove" }
        override fun onDrawEnd(pointerId: Int, x: Float, y: Float, timeMs: Long, tap: Boolean) { log += "drawEnd(tap=$tap)" }
        override fun onDrawCancel(written: Boolean) { log += if (written) "drawCancel(written)" else "drawCancel" }
        override fun onPanBegin() { log += "panBegin" }
        override fun onPanZoom(dx: Float, dy: Float, scale: Float, focusX: Float, focusY: Float) {
            if (log.lastOrNull() != "pan") log += "pan"
            lastScale *= scale
        }
        override fun onPanEnd(fling: Boolean) { log += "panEnd($fling)" }
        override fun onTap(x: Float, y: Float, stylus: Boolean) { log += "tap" }
        override fun onDoubleTap(x: Float, y: Float) { log += "doubleTap" }
        override fun onLongPress(x: Float, y: Float, onClaim: Boolean) { log += "longPress($onClaim)" }
        override fun onMultiFingerTap(fingers: Int) { log += "tap$fingers" }
    }

    private fun classifier(r: GestureListener, fingerDraws: Boolean = false, presence: StylusPresence = StylusPresence()) = GestureClassifier(r, presence).apply {
        touchSlop = 10f
        palmMajorPx = 100f
        this.fingerDraws = fingerDraws
    }

    @Test
    fun stylusDrawsAndTapsAreDetected() {
        val r = Recorder()
        val g = classifier(r)
        g.down(0, PointerKind.STYLUS, 10f, 10f, 1f, 0)
        g.move(0, 40f, 40f, 16); g.endMove(16)
        g.up(0, 40f, 40f, 30)
        g.down(0, PointerKind.STYLUS, 100f, 100f, 1f, 1000)
        g.up(0, 101f, 100f, 1050)
        assertEquals(listOf("draw:STYLUS", "drawMove", "drawEnd(tap=false)", "draw:STYLUS", "drawEnd(tap=true)"), r.log)
    }

    /** The moment a contact counts as meant for the canvas: the pen at once, a finger only when it does something. */
    @Test
    fun gesturesCommitOnceAndOnlyWhenMeant() {
        val r = Recorder()
        val g = classifier(r)
        fun commits(block: () -> Unit): Int { val before = r.commits; block(); return r.commits - before }

        assertEquals(1, commits { g.down(0, PointerKind.STYLUS, 10f, 10f, 1f, 0) })
        assertEquals(0, commits { g.move(0, 90f, 10f, 8); g.endMove(8); g.up(0, 90f, 10f, 16) })
        // a finger that only touches and trembles; then it drags
        assertEquals(0, commits { g.down(0, PointerKind.FINGER, 10f, 10f, 40f, 2000); g.move(0, 15f, 10f, 2010); g.endMove(2010) })
        assertEquals(1, commits { g.move(0, 60f, 10f, 2020); g.endMove(2020); g.move(0, 90f, 10f, 2030); g.endMove(2030); g.up(0, 90f, 10f, 2040) })
        // tap, double tap, two-finger tap, long press
        assertEquals(1, commits { g.down(0, PointerKind.FINGER, 10f, 10f, 40f, 4000); g.up(0, 10f, 10f, 4050) })
        assertEquals(1, commits { g.down(0, PointerKind.FINGER, 10f, 10f, 40f, 4100); g.up(0, 10f, 10f, 4150) })
        assertEquals(0, commits { g.down(0, PointerKind.FINGER, 10f, 10f, 40f, 6000); g.down(1, PointerKind.FINGER, 200f, 10f, 40f, 6010) })
        assertEquals(1, commits { g.up(1, 200f, 10f, 6100); g.up(0, 10f, 10f, 6110) })
        assertEquals(0, commits { g.down(0, PointerKind.FINGER, 10f, 10f, 40f, 8000); g.tick(8100) })
        assertEquals(1, commits { g.tick(8600); g.up(0, 10f, 10f, 8700) })
        // two resting fingers slide only within the slop, then pinch
        assertEquals(0, commits { g.down(0, PointerKind.FINGER, 10f, 10f, 40f, 10_000); g.down(1, PointerKind.FINGER, 200f, 10f, 40f, 10_010); g.move(1, 204f, 10f, 10_020); g.endMove(10_020) })
        assertEquals(1, commits { g.move(1, 300f, 10f, 10_030); g.endMove(10_030); g.up(1, 300f, 10f, 10_040); g.up(0, 10f, 10f, 10_050) })
        // a cancelled touch and a palm mean nothing
        assertEquals(0, commits { g.down(0, PointerKind.FINGER, 10f, 10f, 40f, 12_000); g.cancel(12_010) })
        assertEquals(0, commits { g.down(0, PointerKind.FINGER, 10f, 10f, 200f, 14_000); g.move(0, 90f, 10f, 14_010); g.endMove(14_010); g.up(0, 90f, 10f, 14_020) })
    }

    @Test
    fun fingersAreTheHandWhileThePenIsAtAnotherCanvas() {
        for (fingerDraws in listOf(false, true)) {
            val presence = StylusPresence()
            val pen = classifier(Recorder(), fingerDraws, presence)
            val r = Recorder()
            val other = classifier(r, fingerDraws, presence)
            fun touch(at: Long): Boolean {
                val before = r.log.size
                other.down(0, PointerKind.FINGER, 10f, 10f, 50f, at)
                other.move(0, 60f, 10f, at + 10); other.endMove(at + 10)
                other.up(0, 60f, 10f, at + 20)
                return r.log.size > before
            }
            // never used, then hovering (also without a new event for a while), then gone
            assertTrue(touch(1_000))
            pen.hover(10_000)
            assertFalse(touch(10_050))
            assertFalse(touch(11_000))
            pen.hoverExit()
            assertTrue(touch(11_100))
            pen.hover(20_000); pen.hoverExit()
            assertFalse(touch(20_100))
            assertTrue(touch(20_500))
            // down, however long the stroke takes, then just lifted
            pen.down(0, PointerKind.STYLUS, 10f, 10f, 1f, 30_000)
            assertFalse(touch(39_000))
            pen.up(0, 10f, 10f, 40_000)
            assertFalse(touch(40_300))
            assertTrue(touch(40_500))
            // cancelled by the system: the hand is still there
            pen.down(0, PointerKind.STYLUS, 10f, 10f, 1f, 50_000)
            pen.cancel(52_000)
            assertFalse(touch(52_300))
            assertTrue(touch(52_500))
            // the mouse has no hand
            pen.down(0, PointerKind.MOUSE, 10f, 10f, 1f, 60_000)
            assertTrue(touch(60_100))
            pen.up(0, 10f, 10f, 60_200)
            // without palm rejection only a pen that is down counts, as in a single canvas
            other.palmRejection = false
            pen.hover(70_000)
            assertTrue(touch(70_010))
            pen.down(0, PointerKind.STYLUS, 10f, 10f, 1f, 70_100)
            assertFalse(touch(70_200))
            // a pane that closes while the pen is down takes the pen with it
            pen.release()
            assertTrue(touch(70_300))
        }
    }

    @Test
    fun whatTheHandBeganIsTakenBackWhenThePenComesToAnotherCanvas() {
        val presence = StylusPresence()
        val pen = classifier(Recorder(), presence = presence)
        val r = Recorder()
        val other = classifier(r, fingerDraws = true, presence = presence)
        other.down(0, PointerKind.FINGER, 10f, 10f, 50f, 1_000)
        pen.hover(1_050)
        other.move(0, 90f, 10f, 1_060); other.endMove(1_060)
        other.up(0, 90f, 10f, 1_070)
        assertEquals(listOf("draw:FINGER", "drawCancel"), r.log)
        assertEquals(0, r.commits)

        // A stroke or pan under way goes on under a hovering pen and ends when the pen touches.
        r.log.clear()
        pen.hoverExit()
        other.down(0, PointerKind.FINGER, 10f, 10f, 50f, 5_000)
        other.move(0, 90f, 10f, 5_010); other.endMove(5_010)
        pen.hover(5_020)
        other.move(0, 95f, 10f, 5_030); other.endMove(5_030)
        assertEquals(listOf("draw:FINGER", "drawMove", "drawMove"), r.log)
        pen.down(0, PointerKind.STYLUS, 10f, 10f, 1f, 5_040)
        other.move(0, 99f, 10f, 5_050); other.endMove(5_050)
        assertEquals("drawCancel", r.log.last())
        other.up(0, 99f, 10f, 5_060)
        assertEquals("drawCancel", r.log.last())
        assertEquals(GestureClassifier.State.IDLE, other.state)
    }

    @Test
    fun twoFingersHoldWhatOneClaimed() {
        val r = Recorder().apply { claim = true; keepsClaim = true; second = ClaimPair.HELD }
        val g = classifier(r)
        g.down(0, PointerKind.FINGER, 10f, 10f, 1f, 0)
        g.down(1, PointerKind.FINGER, 90f, 10f, 1f, 20)
        g.move(0, 40f, 10f, 40); g.move(1, 120f, 10f, 40); g.endMove(40)
        // the first one leaves: the second goes on with it
        g.up(0, 40f, 10f, 60)
        g.move(1, 150f, 10f, 80); g.endMove(80)
        g.up(1, 150f, 10f, 400)
        assertEquals(listOf("claim", "pair", "pairMove(40, 120)", "pairEnd(120)", "claimMove", "claimEnd(false)"), r.log)
        assertEquals(1, r.commits)
        assertEquals(GestureClassifier.State.IDLE, g.state)
    }

    @Test
    fun whatTwoFingersOnlyTouchTheyDoNotHold() {
        val r = Recorder().apply { claim = true; keepsClaim = true; second = ClaimPair.HELD }
        val g = classifier(r)
        g.down(0, PointerKind.FINGER, 10f, 10f, 1f, 0)
        g.down(1, PointerKind.FINGER, 90f, 10f, 1f, 20)
        g.up(0, 10f, 10f, 80)
        g.up(1, 90f, 10f, 90)
        assertEquals("the tap that takes back", listOf("claim", "pair", "pairEnd(90)", "claimTakenBack", "tap2"), r.log)
        r.log.clear()
        for (i in 0..2) g.down(i, PointerKind.FINGER, 10f + 80 * i, 10f, 1f, 1_000L + 10 * i)
        for (i in 0..2) g.up(i, 10f + 80 * i, 10f, 1_080L + 10 * i)
        assertEquals("and the one that brings back", listOf("claim", "pair", "pairEnd(90)", "claimTakenBack", "tap3"), r.log)
        r.log.clear()
        for (i in 0..3) g.down(i, PointerKind.FINGER, 10f + 80 * i, 10f, 1f, 2_000L + 10 * i)
        for (i in 0..3) g.up(i, 10f + 80 * i, 10f, 2_080L + 10 * i)
        assertEquals("a hand means nothing", listOf("claim", "pair", "pairEnd(90)", "claimTakenBack"), r.log)
    }

    /** What the fingers did before says nothing about the pen. */
    @Test
    fun thePenTapsWhatItTouchesAfterTheFingersHavePinched() {
        for (kind in listOf(PointerKind.STYLUS, PointerKind.MOUSE)) {
            val r = Recorder()
            val g = classifier(r)
            g.down(0, PointerKind.FINGER, 100f, 100f, 1f, 0)
            g.down(1, PointerKind.FINGER, 200f, 100f, 1f, 20)
            g.move(0, 50f, 100f, 40); g.move(1, 250f, 100f, 40); g.endMove(40)
            g.up(0, 50f, 100f, 60)
            g.up(1, 250f, 100f, 70)
            r.log.clear()
            r.claim = true
            g.down(0, kind, 100f, 100f, 0f, 2_000)
            g.up(0, 100f, 100f, 2_060)
            assertEquals("$kind", listOf("claim", "claimTap"), r.log)
        }
    }

    @Test
    fun aSecondFingerZoomsThePageWhereTheClaimLetsIt() {
        val r = Recorder().apply { claim = true; keepsClaim = true; second = ClaimPair.PAGE }
        val g = classifier(r)
        g.down(0, PointerKind.FINGER, 100f, 100f, 1f, 0)
        g.down(1, PointerKind.FINGER, 200f, 100f, 1f, 20)
        g.move(0, 75f, 100f, 40); g.move(1, 225f, 100f, 40); g.endMove(40)
        g.move(0, 0f, 100f, 56); g.move(1, 300f, 100f, 56); g.endMove(56)
        assertEquals(listOf("claim", "pair", "claimEnd(true)", "panBegin", "pan"), r.log)
        assertEquals(2f, r.lastScale, 0.01f)
    }

    /** A line that is held for long is held, and no menu opens above it. */
    @Test
    fun whatIsHeldOpensNoMenu() {
        val r = Recorder().apply { claim = true; keepsClaim = true }
        val g = classifier(r)
        g.down(0, PointerKind.FINGER, 10f, 10f, 1f, 0)
        g.tick(800)
        g.move(0, 60f, 10f, 900); g.endMove(900)
        g.up(0, 60f, 10f, 950)
        assertEquals(listOf("claim", "claimMove", "claimEnd(false)"), r.log)
    }

    /** A finger that rests within a selection opens its menu. One that rests on a corner of it is about to pull. */
    @Test
    fun aCornerThatIsHeldOpensNoMenu() {
        for (staysHeld in listOf(false, true)) {
            val r = Recorder().apply { claim = true; this.staysHeld = staysHeld }
            val g = classifier(r)
            g.down(0, PointerKind.FINGER, 10f, 10f, 1f, 0)
            g.tick(800)
            g.move(0, 60f, 10f, 900); g.endMove(900)
            g.up(0, 60f, 10f, 950)
            assertEquals("$staysHeld", if (staysHeld) listOf("claim", "claimMove", "claimEnd(false)") else listOf("claim", "claimEnd(true)", "longPress(true)"), r.log)
        }
    }

    /** Input runs hundreds of times a second: classifying it and sharing where the pen is allocates nothing. */
    @Test
    fun classifyingInputAllocatesNothing() {
        val quiet = object : GestureListener {
            var n = 0L
            override fun onCommit() { n++ }
            override fun onClaim(x: Float, y: Float, kind: PointerKind) = false
            override fun onClaimMove(x: Float, y: Float) { n++ }
            override fun onClaimEnd(x: Float, y: Float, cancelled: Boolean, tap: Boolean) { n++ }
            override fun onDrawBegin(pointerId: Int, kind: PointerKind, x: Float, y: Float, timeMs: Long) { n++ }
            override fun onDrawMove(pointerId: Int, x: Float, y: Float, timeMs: Long) { n++ }
            override fun onDrawEnd(pointerId: Int, x: Float, y: Float, timeMs: Long, tap: Boolean) { n++ }
            override fun onDrawCancel(written: Boolean) { n++ }
            override fun onPanBegin() { n++ }
            override fun onPanZoom(dx: Float, dy: Float, scale: Float, focusX: Float, focusY: Float) { n++ }
            override fun onPanEnd(fling: Boolean) { n++ }
            override fun onTap(x: Float, y: Float, stylus: Boolean) { n++ }
            override fun onDoubleTap(x: Float, y: Float) { n++ }
            override fun onLongPress(x: Float, y: Float, onClaim: Boolean) { n++ }
            override fun onMultiFingerTap(fingers: Int) { n++ }
        }
        val presence = StylusPresence()
        val pen = GestureClassifier(quiet, presence)
        val other = GestureClassifier(quiet, presence)
        fun gestures(count: Int) {
            for (i in 0 until count) {
                val t = i * 1000L
                pen.hover(t)
                pen.hoverExit()
                pen.down(0, PointerKind.STYLUS, 10f, 10f, 4f, t + 10)
                other.down(0, PointerKind.FINGER, 10f, 10f, 40f, t + 20)
                for (k in 1..20) {
                    pen.move(0, 10f + k * 3f, 10f, t + 20 + k); pen.endMove(t + 20 + k)
                    other.move(0, 10f + k, 10f, t + 20 + k); other.endMove(t + 20 + k)
                }
                pen.up(0, 70f, 10f, t + 50)
                other.up(0, 30f, 10f, t + 60)
            }
        }
        val threads = java.lang.management.ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        fun allocated() = threads.getThreadAllocatedBytes(Thread.currentThread().id)
        gestures(200)
        allocated()
        val before = allocated()
        gestures(2_000)
        val bytes = allocated() - before
        assertTrue("$bytes bytes for 88000 events", bytes < 2_000)
    }

    @Test
    fun oneFingerPansWhenFingerDrawingIsOff() {
        val r = Recorder()
        val g = classifier(r)
        g.down(0, PointerKind.FINGER, 10f, 10f, 10f, 0)
        g.move(0, 15f, 10f, 10); g.endMove(10)
        assertTrue(r.log.isEmpty()) // within slop
        g.move(0, 60f, 10f, 20); g.endMove(20)
        g.move(0, 90f, 10f, 30); g.endMove(30)
        g.up(0, 90f, 10f, 40)
        assertEquals(listOf("panBegin", "pan", "panEnd(true)"), r.log)
    }

    @Test
    fun oneFingerDrawsWhenEnabledAndSecondFingerTakesOver() {
        val r = Recorder()
        val g = classifier(r, fingerDraws = true)
        g.down(0, PointerKind.FINGER, 10f, 10f, 10f, 0)
        g.down(1, PointerKind.FINGER, 200f, 10f, 10f, 80)
        g.move(0, 0f, 10f, 100); g.move(1, 260f, 10f, 100); g.endMove(100)
        assertEquals("the page does not jump when the pinch is noticed", 1f, r.lastScale, 0f)
        g.move(1, 340f, 10f, 110); g.endMove(110)
        g.up(1, 340f, 10f, 200)
        g.up(0, 0f, 10f, 210)
        assertEquals("draw:FINGER", r.log[0])
        assertEquals("drawCancel", r.log[1])
        assertEquals("panBegin", r.log[2])
        assertTrue(r.lastScale > 1.1f)
    }

    @Test
    fun twoFingersThatPushDoNotZoom() {
        val r = Recorder()
        val g = classifier(r)
        fun both(y: Float, span: Float, t: Long) { g.move(0, 100f, y, t); g.move(1, 100f + span, y, t); g.endMove(t) }
        g.down(0, PointerKind.FINGER, 100f, 900f, 10f, 0)
        g.down(1, PointerKind.FINGER, 260f, 900f, 10f, 10)
        for (i in 1..20) both(900f - i * 20f, 160f + i * 1.4f, 10L + i * 8) // 28 px further apart in the end
        assertEquals(1f, r.lastScale, 0f)
        // on purpose: from where it is noticed on, without a jump
        both(500f, 200f, 200)
        assertEquals(1f, r.lastScale, 0f)
        both(500f, 300f, 208)
        assertEquals(1.5f, r.lastScale, 1e-4f)
        // and a pinch is noticed at once when the fingers do nothing else
        val p = Recorder()
        classifier(p).run {
            down(0, PointerKind.FINGER, 100f, 100f, 10f, 0)
            down(1, PointerKind.FINGER, 200f, 100f, 10f, 10)
            move(1, 222f, 100f, 20); endMove(20)
            move(1, 344f, 100f, 28); endMove(28)
        }
        assertEquals(2f, p.lastScale, 1e-4f)
    }

    /** A finger on a page that is gliding holds it, and is nothing else. */
    @Test
    fun aTouchThatCatchesThePageIsNoTap() {
        var moving = true
        val r = Recorder()
        val g = classifier(object : GestureListener by r {
            override fun onTouch() = moving.also { moving = false }
            override fun onCommit() = r.onCommit()
        }, fingerDraws = true)
        g.down(0, PointerKind.FINGER, 10f, 10f, 10f, 0)
        g.tick(900)
        g.up(0, 10f, 10f, 950)
        assertEquals(listOf("panBegin", "panEnd(true)"), r.log)
        assertEquals(1, r.commits)
        // the next one is a first tap again
        r.log.clear()
        g.fingerDraws = false
        g.down(0, PointerKind.FINGER, 10f, 10f, 10f, 1000)
        g.up(0, 10f, 10f, 1040)
        assertEquals(listOf("tap"), r.log)
        // it pushes from the first pixel on
        r.log.clear()
        moving = true
        g.down(0, PointerKind.FINGER, 10f, 10f, 10f, 3000)
        g.move(0, 10f, 12f, 3008); g.endMove(3008)
        assertEquals(listOf("panBegin", "pan"), r.log)
        g.up(0, 10f, 12f, 3016)
        // the pen is not asked: it writes
        moving = true
        r.log.clear()
        g.down(0, PointerKind.STYLUS, 10f, 10f, 1f, 5000)
        assertEquals(listOf("draw:STYLUS"), r.log)
    }

    @Test
    fun twoAndThreeFingerTaps() {
        val r = Recorder()
        val g = classifier(r)
        g.down(0, PointerKind.FINGER, 100f, 100f, 10f, 0)
        g.down(1, PointerKind.FINGER, 200f, 100f, 10f, 20)
        g.up(0, 100f, 100f, 120)
        g.up(1, 200f, 100f, 130)
        assertTrue(r.log.contains("tap2"))
        r.log.clear()
        g.down(0, PointerKind.FINGER, 100f, 100f, 10f, 1000)
        g.down(1, PointerKind.FINGER, 200f, 100f, 10f, 1010)
        g.down(2, PointerKind.FINGER, 300f, 100f, 10f, 1020)
        g.up(2, 300f, 100f, 1100)
        g.up(1, 200f, 100f, 1110)
        g.up(0, 100f, 100f, 1120)
        assertTrue(r.log.contains("tap3"))
        assertFalse(r.log.contains("tap2"))
    }

    @Test
    fun slowTwoFingerTouchIsNotUndo() {
        val r = Recorder()
        val g = classifier(r)
        g.down(0, PointerKind.FINGER, 100f, 100f, 10f, 0)
        g.down(1, PointerKind.FINGER, 200f, 100f, 10f, 20)
        g.up(0, 100f, 100f, 900)
        g.up(1, 200f, 100f, 910)
        assertFalse(r.log.contains("tap2"))
    }

    @Test
    fun palmsAndFingersNearTheStylusAreRejected() {
        val r = Recorder()
        val g = classifier(r)
        g.down(0, PointerKind.FINGER, 10f, 10f, 400f, 0) // huge contact
        g.move(0, 300f, 10f, 20); g.endMove(20)
        g.up(0, 300f, 10f, 30)
        assertTrue(r.log.isEmpty())
        g.down(0, PointerKind.STYLUS, 10f, 10f, 1f, 100)
        g.down(1, PointerKind.FINGER, 500f, 500f, 10f, 120) // resting hand while writing
        g.move(1, 600f, 600f, 130); g.move(0, 20f, 20f, 130); g.endMove(130)
        g.up(1, 600f, 600f, 140)
        g.up(0, 20f, 20f, 150)
        assertEquals(listOf("draw:STYLUS", "drawMove", "drawEnd(tap=false)"), r.log)
        r.log.clear()
        // shortly after the stylus lifted, fingers are still ignored
        g.down(0, PointerKind.FINGER, 10f, 10f, 10f, 300)
        g.up(0, 10f, 10f, 350)
        assertTrue(r.log.isEmpty())
        g.down(0, PointerKind.FINGER, 10f, 10f, 10f, 2000)
        g.up(0, 10f, 10f, 2050)
        assertEquals(listOf("tap"), r.log)
    }

    @Test
    fun stylusCancelsFingerStroke() {
        val r = Recorder()
        val g = classifier(r, fingerDraws = true)
        g.palmRejection = true
        g.down(0, PointerKind.FINGER, 10f, 10f, 10f, 0)
        g.down(1, PointerKind.STYLUS, 50f, 50f, 1f, 400)
        assertEquals(listOf("draw:FINGER", "drawCancel", "draw:STYLUS"), r.log)
    }

    @Test
    fun cancelledPointerCancelsStroke() {
        val r = Recorder()
        val g = classifier(r)
        g.down(0, PointerKind.STYLUS, 10f, 10f, 1f, 0)
        g.cancelPointer(0, 50)
        assertEquals(listOf("draw:STYLUS", "drawCancel"), r.log)
        assertEquals(GestureClassifier.State.IDLE, g.state)
    }

    /** What the system takes from a pen that has written is ink; from a finger it is a gesture or the hand. */
    @Test
    fun onlyAPenHasWrittenWhenItIsTakenAway() {
        fun end(kind: PointerKind, way: Float, ms: Long, byApp: Boolean = false): String {
            val r = Recorder()
            val g = classifier(r, fingerDraws = true)
            g.down(0, kind, 10f, 10f, 10f, 1000)
            g.move(0, 10f + way, 10f, 1000 + ms); g.endMove(1000 + ms)
            g.cancel(1000 + ms, byApp)
            assertEquals(GestureClassifier.State.IDLE, g.state)
            return r.log.last()
        }
        assertEquals("a touch", "drawCancel", end(PointerKind.STYLUS, 5f, 40))
        assertEquals("a quick line", "drawCancel(written)", end(PointerKind.STYLUS, 60f, 40))
        assertEquals("a small letter", "drawCancel(written)", end(PointerKind.STYLUS, 5f, 120))
        assertEquals("the hand", "drawCancel", end(PointerKind.FINGER, 60f, 2000))
        assertEquals("a finger that writes in an editor that closes", "drawCancel(written)", end(PointerKind.FINGER, 60f, 2000, byApp = true))
        assertEquals("a finger that may become a pinch", "drawCancel", end(PointerKind.FINGER, 60f, 100, byApp = true))
    }

    @Test
    fun longPressAndDoubleTap() {
        val r = Recorder()
        val g = classifier(r)
        g.down(0, PointerKind.FINGER, 10f, 10f, 10f, 0)
        g.tick(200)
        g.tick(600)
        g.up(0, 10f, 10f, 700)
        assertEquals(listOf("longPress(false)"), r.log)
        r.log.clear()
        g.down(0, PointerKind.FINGER, 10f, 10f, 10f, 2000)
        g.up(0, 10f, 10f, 2050)
        g.down(0, PointerKind.FINGER, 12f, 10f, 10f, 2150)
        g.up(0, 12f, 10f, 2200)
        assertEquals(listOf("tap", "doubleTap"), r.log)
    }

    @Test
    fun longPressWhileTheFingerDrawsOpensTheMenu() {
        val r = Recorder()
        val g = classifier(r).apply { fingerDraws = true; longPressWhileDrawing = true }
        g.down(0, PointerKind.FINGER, 10f, 10f, 10f, 0)
        g.tick(200)
        g.tick(600)
        g.up(0, 10f, 10f, 700)
        assertEquals(listOf("draw:FINGER", "drawCancel", "longPress(false)"), r.log)

        // an eraser is not interrupted, and neither is a stroke that has set off
        r.log.clear()
        g.longPressWhileDrawing = false
        g.down(0, PointerKind.FINGER, 10f, 10f, 10f, 2000)
        g.tick(2600)
        g.up(0, 10f, 10f, 2700)
        assertEquals(false, "longPress(false)" in r.log)
        r.log.clear()
        g.longPressWhileDrawing = true
        g.down(0, PointerKind.FINGER, 10f, 10f, 10f, 4000)
        g.move(0, 90f, 90f, 4100); g.endMove(4100)
        g.tick(4700)
        g.up(0, 90f, 90f, 4800)
        assertEquals(false, "longPress(false)" in r.log)
    }

    @Test
    fun claimsRouteToSelection() {
        val r = Recorder().apply { claim = true }
        val g = classifier(r)
        g.down(0, PointerKind.STYLUS, 10f, 10f, 1f, 0)
        g.move(0, 50f, 50f, 10); g.endMove(10)
        g.up(0, 50f, 50f, 20)
        assertEquals(listOf("claim", "claimMove", "claimEnd(false)"), r.log)
    }

    @Test
    fun holdDetectorFiresOnceAfterStillness() {
        val h = HoldDetector(radius = 5f, holdMs = 450, minTravel = 20f)
        h.reset(0f, 0f, 0)
        for (i in 1..10) h.add(i * 5f, 0f, i * 10L)
        assertFalse(h.check(200))
        h.add(51f, 1f, 300)
        assertFalse(h.check(500)) // anchor moved at 100 ms → 400 ms still
        assertTrue(h.check(560))
        assertFalse(h.check(600))
        // too short strokes never fire
        h.reset(0f, 0f, 0)
        h.add(2f, 0f, 10)
        assertFalse(h.check(2000))
    }

    @Test
    fun aRestOnTheWayIsNotTheLastOne() {
        val h = HoldDetector(radius = 5f, holdMs = 450, minTravel = 20f, longMs = 1050)
        h.reset(0f, 0f, 0)
        for (i in 1..10) h.add(i * 5f, 0f, i * 10L)
        assertTrue(h.check(560))
        // The pen has gone on when it turns out that it draws.
        for (i in 11..14) h.add(i * 5f, 0f, 600 + i * 10L)
        h.drawsOn()
        assertFalse("not from the place of the first rest", h.check(1180))
        assertTrue(h.check(1190))
        assertFalse(h.checkLonger(1700))
        assertTrue(h.checkLonger(1790))
    }

    @Test
    fun handleHitTesting() {
        val hit = { x: Float, y: Float -> SelectionGeometry.hit(x, y, 100f, 100f, 300f, 200f, 12f, 30f, true, true, 4f) }
        assertEquals(SelectionGeometry.TOP_LEFT, hit(102f, 98f))
        assertEquals(SelectionGeometry.BOTTOM_RIGHT, hit(300f, 205f))
        assertEquals(SelectionGeometry.RIGHT, hit(298f, 150f))
        assertEquals(SelectionGeometry.ROTATE, hit(200f, 72f))
        assertEquals(SelectionGeometry.BODY, hit(180f, 160f))
        assertEquals(SelectionGeometry.NONE, hit(500f, 500f))
    }

    /** One letter, a short word, a dot: held in the middle they move, however near the handles are. */
    @Test
    fun whatIsSmallIsMovedByItsMiddle() {
        for ((w, h) in listOf(4f to 4f, 18f to 24f, 60f to 20f, 30f to 90f)) {
            val hit = { x: Float, y: Float -> SelectionGeometry.hit(x, y, 100f, 100f, 100f + w, 100f + h, 22f, 30f, false, true, 10f) }
            val (mx, my) = 100f + w / 2 to 100f + h / 2
            assertEquals("$w x $h", SelectionGeometry.BODY, hit(mx, my))
            assertEquals("$w x $h, beside the middle", SelectionGeometry.BODY, hit(mx + 5f, my - 5f))
            assertEquals("$w x $h", SelectionGeometry.TOP_LEFT, hit(94f, 94f))
            assertEquals("$w x $h", SelectionGeometry.BOTTOM_RIGHT, hit(110f + w, 110f + h))
            assertEquals("$w x $h", SelectionGeometry.ROTATE, hit(mx, 66f))
        }
    }

    @Test
    fun cornerScalesUniformlyAndEdgeOneAxis() {
        val b = floatArrayOf(0f, 0f, 100f, 50f)
        val m = FloatArray(6)
        SelectionGeometry.scaleMatrix(SelectionGeometry.BOTTOM_RIGHT, b, 200f, 60f, 4f, m)
        assertEquals(2f, m[0], 1e-5f)
        assertEquals(2f, m[3], 1e-5f)
        assertEquals(0f, Affine.mapX(m, 0f, 0f), 1e-5f) // anchor stays
        SelectionGeometry.scaleMatrix(SelectionGeometry.LEFT, b, -50f, 999f, 4f, m)
        assertEquals(1.5f, m[0], 1e-5f)
        assertEquals(1f, m[3], 1e-5f)
        assertEquals(100f, Affine.mapX(m, 100f, 0f), 1e-4f)
        // cannot collapse
        SelectionGeometry.scaleMatrix(SelectionGeometry.RIGHT, b, -500f, 0f, 4f, m)
        assertEquals(0.04f, m[0], 1e-5f)
    }

    @Test
    fun rotationSnapsTo45Degrees() {
        val snapped = BooleanArray(1)
        val a = SelectionGeometry.rotationAngle(0f, 0f, 0f, 100f, 102f, 4f, snapped) // ≈ 45.6°
        assertTrue(snapped[0])
        assertEquals(Math.toRadians(45.0).toFloat(), a, 1e-5f)
        SelectionGeometry.rotationAngle(0f, 0f, 0f, 100f, 50f, 4f, snapped) // ≈ 26.6°
        assertFalse(snapped[0])
    }

    @Test
    fun cropFractionsRoundTrip() {
        val crop = floatArrayOf(0.25f, 0f, 0.75f, 1f) // middle half shown in 100 x 100
        val full = FloatArray(4)
        SelectionGeometry.fullImageRect(crop, 100f, 100f, full)
        assertArrayEquals(floatArrayOf(-50f, 0f, 150f, 100f), full, 1e-4f)
        val out = FloatArray(4)
        assertTrue(SelectionGeometry.cropFractions(crop, 100f, 100f, floatArrayOf(-50f, 0f, 150f, 100f), out))
        assertArrayEquals(floatArrayOf(0f, 0f, 1f, 1f), out, 1e-5f)
        assertTrue(SelectionGeometry.cropFractions(crop, 100f, 100f, floatArrayOf(0f, 50f, 50f, 100f), out))
        assertArrayEquals(floatArrayOf(0.25f, 0.5f, 0.5f, 1f), out, 1e-5f)
        assertFalse(SelectionGeometry.cropFractions(crop, 100f, 100f, floatArrayOf(10f, 10f, 10f, 20f), out))
    }

    @Test
    fun paperLineRanges() {
        val out = IntArray(2)
        PaperGeometry.lineRange(10f, 5f, 0f, 30f, out)
        assertEquals(listOf(-2, 4), out.toList())
        PaperGeometry.lineRange(0f, 25.5f, 76.5f, 816.5f, out) // A4 ruled
        assertEquals(3, out[0])
        assertEquals(32, out[1])
        assertEquals(2.5f, PaperGeometry.centredOrigin(25f, 10f), 1e-5f)
        assertTrue(PaperGeometry.marginX(PaperTemplate.CORNELL, 600f) > PaperGeometry.marginX(PaperTemplate.RULED_MARGIN, 600f))
        assertTrue(PaperGeometry.cornellSummaryTop(842f) > PaperGeometry.cornellHeader(842f, 25.5f))
    }
}
