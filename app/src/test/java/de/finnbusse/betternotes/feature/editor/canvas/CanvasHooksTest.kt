package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Canvas
import android.view.HapticFeedbackConstants
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Guests, helpers of a stroke and effects: who is asked, in which order, and what is left alone. */
@RunWith(AndroidJUnit4::class)
class CanvasHooksTest {
    private val log = ArrayList<String>()
    private var readOnly = false
    private var redraws = 0
    private val guests = PageGuests({ readOnly }, { redraws++ })
    private val canvas = Canvas()

    private open inner class Guest(val name: String, override val z: Int, var takes: Boolean = false) : PageGuest {
        var moves = 0
        override fun draw(canvas: Canvas) { log += "draw $name" }
        override fun claim(x: Float, y: Float, kind: PointerKind): Boolean { log += "claim $name"; return takes }
        override fun move(x: Float, y: Float) { log += "move $name" }
        override fun end(x: Float, y: Float, vx: Float, vy: Float, tap: Boolean, cancelled: Boolean) { log += "end $name $vx tap=$tap cancelled=$cancelled" }
        override fun step(dt: Float): Boolean = moves-- > 0
        override fun covers(left: Float, top: Float, right: Float, bottom: Float) = left < 100f
        override fun onStrokeStarting(ps: PageSlot?): Boolean { log += "stroke $name"; return takes }
        override fun onTapBeside(x: Float, y: Float): Boolean { log += "beside $name"; return takes }
    }

    private fun logged(block: () -> Unit): List<String> {
        log.clear()
        block()
        return log.toList()
    }

    @Test
    fun whatLiesHigherIsDrawnLaterAndAskedFirst() {
        val line = Guest("line", 10)
        val square = Guest("square", 20)
        val handles = Guest("handles", 20)
        guests.add(square)
        guests.add(line)
        guests.add(handles)
        guests.add(square)
        assertEquals("one that is there is not added again", 3, redraws)
        assertEquals(listOf("draw line", "draw square", "draw handles"), logged { guests.draw(canvas) })
        assertEquals(listOf("claim handles", "claim square", "claim line"), logged { assertFalse(guests.claim(1f, 1f, PointerKind.FINGER)) })
        square.takes = true
        assertEquals(listOf("claim handles", "claim square"), logged { assertTrue(guests.claim(1f, 1f, PointerKind.STYLUS)) })
        assertTrue(guests.isHeld)
        assertEquals(listOf("move square", "end square 300.0 tap=false cancelled=false"), logged { guests.move(2f, 2f); guests.end(2f, 2f, 300f, 0f, tap = false, cancelled = false) })
        assertFalse(guests.isHeld)
        assertEquals("nobody is held", emptyList<String>(), logged { guests.move(3f, 3f); guests.end(3f, 3f, 0f, 0f, tap = false, cancelled = true) })
        assertSame("the lowest of its kind", line, guests.find(Guest::class.java))
    }

    @Test
    fun everyClaimEndsOnceAndWithoutSpeedWhenItIsTakenBack() {
        val g = Guest("g", 1, takes = true)
        guests.add(g)
        guests.claim(1f, 1f, PointerKind.FINGER)
        assertEquals(listOf("end g 0.0 tap=true cancelled=true"), logged { repeat(2) { guests.end(5f, 5f, 900f, 0f, tap = true, cancelled = true) } })
        // taken away while it is held: nothing arrives any more
        guests.claim(1f, 1f, PointerKind.FINGER)
        assertEquals(emptyList<String>(), logged { guests.remove(g); guests.move(1f, 1f); guests.end(1f, 1f, 0f, 0f, tap = false, cancelled = false) })
        assertTrue(guests.isEmpty)
    }

    @Test
    fun inReadModeTheyAreHiddenAndComeBack() {
        val g = Guest("g", 1, takes = true)
        guests.add(g)
        guests.claim(1f, 1f, PointerKind.FINGER)
        readOnly = true
        assertEquals("what is held is let go", listOf("end g 0.0 tap=false cancelled=true"), logged { guests.onReadOnlyChanged() })
        assertEquals(emptyList<String>(), logged {
            guests.draw(canvas)
            assertFalse(guests.claim(1f, 1f, PointerKind.FINGER))
            assertFalse(guests.onStrokeStarting(null))
            assertFalse(guests.onTapBeside(1f, 1f))
            assertFalse(guests.covers(0f, 0f, 10f, 10f))
        })
        readOnly = false
        guests.onReadOnlyChanged()
        assertEquals(listOf("draw g"), logged { guests.draw(canvas) })
        assertTrue(guests.covers(0f, 0f, 10f, 10f))
        assertFalse(guests.covers(200f, 0f, 210f, 10f))
        assertTrue(guests.onStrokeStarting(null))
        assertTrue(guests.onTapBeside(1f, 1f))
    }

    @Test
    fun framesEndWithTheMovementAndTheLastOneIsDrawn() {
        val g = Guest("g", 1)
        guests.add(g)
        redraws = 0
        assertFalse(guests.step(0.008f))
        assertEquals("nothing moves, nothing is drawn", 0, redraws)
        g.moves = 2
        assertTrue(guests.step(0.008f))
        assertTrue(guests.step(0.008f))
        assertFalse(guests.step(0.008f))
        assertEquals("the place where it came to rest is drawn too", 3, redraws)
        assertFalse(guests.step(0.008f))
        assertEquals(3, redraws)
        guests.remove(g)
        assertFalse(guests.step(0.008f))
    }

    @Test
    fun aGuestMayGoWhileItIsCalled() {
        val gone = object : Guest("gone", 2) {
            override fun onStrokeStarting(ps: PageSlot?): Boolean { guests.remove(this); return true }
            override fun claim(x: Float, y: Float, kind: PointerKind): Boolean { guests.remove(this); return true }
        }
        guests.add(Guest("low", 1))
        guests.add(gone)
        assertEquals(listOf("stroke low"), logged { assertTrue(guests.onStrokeStarting(null)) })
        guests.add(gone)
        assertTrue("the touch was meant for it", guests.claim(1f, 1f, PointerKind.FINGER))
        assertFalse(guests.isHeld)
        assertEquals("low", guests.find(Guest::class.java)?.name)
    }

    private inner class Helper(val name: String, val leads: String = "") : StrokeAssist {
        private fun on(what: String, s: LiveStroke) {
            log += "$what $name"
            if (what == leads) s.guided = true
        }
        override fun begin(s: LiveStroke) = on("begin", s)
        override fun move(s: LiveStroke) = on("move", s)
        override fun hold(s: LiveStroke, stage: Int): Boolean { on("hold", s); return leads == "takes" }
        override fun lifted(s: LiveStroke): Boolean { on("lifted", s); return leads == "lifted" }
        override fun ended(s: LiveStroke, elementId: Long) = on("ended$elementId", s)
        override fun cancelled(s: LiveStroke) = on("cancelled", s)
    }

    private fun stroke(a: StrokeAssists, end: StrokeAssists.() -> Unit): List<String> = logged {
        a.stroke.guided = false
        a.begin()
        a.moved(FloatArray(5), 1)
        a.hold(1)
        a.end()
    }

    @Test
    fun allHelpersGoAlongUntilOneLeads() {
        assertEquals(
            listOf("begin a", "begin b", "move a", "move b", "hold a", "hold b", "ended7 a", "ended7 b"),
            stroke(StrokeAssists(Helper("a"), Helper("b"))) { ended(7) },
        )
        // led from its first point: the one behind it never hears of the stroke
        val edge = StrokeAssists(Helper("a"), Helper("edge", "begin"), Helper("c"))
        assertEquals(listOf("begin a", "begin edge", "cancelled a", "move edge", "hold edge", "ended7 edge"), stroke(edge) { assertTrue(isGuided); ended(7) })
        assertFalse("over", edge.isGuided)
        // led later: it is over for all the others
        assertEquals(
            listOf("begin a", "begin row", "begin c", "move a", "move row", "cancelled a", "cancelled c", "hold row", "cancelled row"),
            stroke(StrokeAssists(Helper("a"), Helper("row", "move"), Helper("c"))) { cancelled() },
        )
    }

    @Test
    fun aStrokeThatIsLetGoOfStaysWithItsHelper() {
        val a = StrokeAssists(Helper("a"), Helper("row", "move"))
        a.stroke.guided = false
        a.begin()
        a.moved(FloatArray(5), 1)
        assertTrue(a.isGuided)
        a.stroke.guided = false
        assertFalse(a.isGuided)
        assertEquals("for the others it stays over", listOf("hold row", "lifted row", "ended3 row"), logged { a.hold(1); a.lifted(); a.ended(3) })
    }

    @Test
    fun aStrokeMayBeLedOnlyWhenThePenIsLifted() {
        val a = StrokeAssists(Helper("a"), Helper("row", "lifted"), Helper("c"))
        a.stroke.guided = false
        a.begin()
        assertEquals(listOf("lifted a", "lifted row", "cancelled a", "cancelled c", "ended3 row"), logged { assertTrue(a.lifted()); assertTrue(a.isGuided); a.ended(3) })
        assertFalse("it is over", a.lifted())
        val none = StrokeAssists(Helper("a"), Helper("b"))
        none.stroke.guided = false
        none.begin()
        assertEquals(listOf("lifted a", "lifted b", "ended3 a", "ended3 b"), logged { assertFalse(none.lifted()); none.ended(3) })
    }

    @Test
    fun aHoldIsForTheFirstWhoWantsIt() {
        val a = StrokeAssists(Helper("a", "takes"), Helper("b"))
        a.stroke.guided = false
        a.begin()
        assertEquals(listOf("hold a"), logged { assertTrue(a.hold(2)) })
        a.ended(1)
        assertEquals("told once", emptyList<String>(), logged { a.ended(1); a.cancelled(); a.moved(FloatArray(5), 1); assertFalse(a.hold(1)) })
        val none = StrokeAssists()
        none.begin()
        assertFalse(none.hold(1))
        assertFalse(none.isGuided)
    }

    @Test
    fun ticksExistOnEveryVersion() {
        for ((sdk, kinds) in listOf(26 to 3, 30 to 5, 33 to 5, 34 to 7, 36 to 7)) assertEquals("$sdk", kinds, Tick.entries.map { it.constant(sdk) }.distinct().size)
        assertEquals(HapticFeedbackConstants.SEGMENT_TICK, Tick.SNAP.constant(34))
        assertEquals(HapticFeedbackConstants.CONTEXT_CLICK, Tick.SNAP.constant(33))
        assertEquals(HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE, Tick.THRESHOLD.constant(34))
        assertEquals(HapticFeedbackConstants.CONTEXT_CLICK, Tick.THRESHOLD.constant(33))
        assertEquals(HapticFeedbackConstants.TOGGLE_OFF, Tick.OFF.constant(34))
        assertEquals(HapticFeedbackConstants.CLOCK_TICK, Tick.OFF.constant(33))
        assertEquals(HapticFeedbackConstants.LONG_PRESS, Tick.REJECT.constant(29))
        assertEquals(HapticFeedbackConstants.CONFIRM, Tick.CONFIRM.constant(30))
        assertEquals(HapticFeedbackConstants.CONTEXT_CLICK, Tick.CONFIRM.constant(29))
    }

    @Test
    fun theSpringsAreThoseOfTheApp() {
        // home after about 180 ms and never beyond: colours and alpha
        val fade = CanvasSprings.defaultEffects().apply { target = 1f }
        var highest = 0f
        repeat(22) { fade.step(1f / 120f, 0.001f, 0.01f); highest = maxOf(highest, fade.value) }
        assertEquals(1f, fade.value, 0.01f)
        assertTrue(highest <= 1f)
        val grow = CanvasSprings.fastSpatial().apply { target = 1f }
        highest = 0f
        repeat(60) { grow.step(1f / 120f, 0.001f, 0.01f); highest = maxOf(highest, grow.value) }
        assertEquals("it swings a little beyond", 1.09f, highest, 0.03f)
        assertEquals(1f, grow.value, 0.001f)
    }

    @Test
    fun millimetresOnTheGlassAreCountedInDp() {
        assertEquals("a page of 595 pt as wide as 1256 dp", 0.335f, glassMmPerPt(2 * 1256f / 595f, 2f), 0.001f)
        assertNull(guests.find(Guest::class.java))
    }
}
