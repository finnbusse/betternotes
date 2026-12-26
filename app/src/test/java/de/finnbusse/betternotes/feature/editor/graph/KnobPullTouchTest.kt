package de.finnbusse.betternotes.feature.editor.graph

import android.graphics.Bitmap
import android.os.Looper
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.ScrollMode
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.editor.canvas.PointerKind
import de.finnbusse.betternotes.feature.editor.canvas.Pt
import de.finnbusse.betternotes.feature.editor.canvas.trace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A finger at the knob of a slider that is ink: what its first way makes of it, and what it leaves on the page. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1280dp-h800dp-land-xhdpi")
internal class KnobPullTouchTest : KnobPage() {
    private val top get() = h.controller.viewport.ty

    /** Rests as one does who has found his value, and lifts the finger. */
    private fun lift() {
        frame(150)
        h.lift()
        rest()
        if (h.controller.animator.isRunning) h.settle()
    }

    @Test
    fun aKnobPulledSidewaysChangesItsValueInOneStep() {
        open()
        val was = top
        take(ticks = -1f)
        assertTrue(knobs.isPulled)
        // nothing is written before the finger lets go
        assertEquals(1.5f, value(), 0f)
        lift()
        assertEquals(0.5f, value(), 1e-6f)
        assertEquals("the other letter", -1f, value('b'), 0f)
        assertEquals("the page has not moved", was, top, 0f)
        undo()
        assertEquals(1.5f, value(), 0f)
        redo()
        assertEquals(0.5f, value(), 1e-6f)
        undo()
        undo()
        assertEquals("the step before is the graph itself", 0, h.count())
    }

    @Test
    fun takingHoldDoesNotChangeTheValueEvenAfterTheWayThatDecides() {
        open()
        keepSomethingToRedo()
        touchKnob()
        pull(9 * dp, steps = 9)
        assertTrue(knobs.isPulled)
        lift()
        assertUntouched("held")
        // there and back: the same value is the same page
        take(ticks = -1f)
        pull(tick)
        lift()
        assertUntouched("there and back")
    }

    @Test
    fun upwardsAndAskewThePageScrollsAlsoAfterARest() {
        open()
        keepSomethingToRedo()
        for ((name, rests, dx) in listOf(Triple("upwards", 0L, 0f), Triple("askew", 0L, -40f), Triple("after a rest", 2000L, 0f))) {
            val was = top
            touchKnob()
            assertTrue("$name: held", knobs.isHeld)
            if (rests > 0) frame(rests)
            pull(dx * dp, -40 * dp)
            assertFalse("$name: given back", knobs.isHeld)
            assertTrue("$name: scrolls ($was to $top)", top < was - 20 * dp)
            lift()
            assertUntouched(name)
            h.controller.viewport.ty = was
        }
    }

    @Test
    fun afterARestItIsStillPulled() {
        open()
        touchKnob()
        frame(2000)
        pull(9 * dp, steps = 3)
        pull(-tick)
        lift()
        assertEquals(0.5f, value(), 1e-6f)
    }

    @Test
    fun aSecondFingerZoomsAndTheValueGoesBack() {
        open()
        keepSomethingToRedo()
        val scale = h.controller.viewport.scale
        take(ticks = -1f)
        h.press(x, y + 200 * dp, id = 1)
        assertFalse(knobs.isPulled)
        for (i in 1..10) {
            h.slide(mapOf(0 to Pair(x, y - i * 10 * dp), 1 to Pair(x, y + 200 * dp + i * 10 * dp)))
            frame()
        }
        assertTrue("zoomed", h.controller.viewport.scale > scale * 1.3f)
        h.lift(1)
        h.lift(0)
        rest()
        assertUntouched("zoomed")
    }

    @Test
    fun aPageThatIsMovingIsCaughtAndNoKnobIsHeld() {
        open()
        val k = knob()
        val at = h.sx(k.x)
        val y = h.sy(500f)
        // a finger that is lifted while it is quick
        h.press(at, y)
        for (i in 1..4) {
            h.advance(8)
            h.slide(at, y - i * 12 * dp)
        }
        h.lift()
        h.advance(48)
        assertTrue("moves", h.controller.animator.isRunning)
        h.press(h.sx(k.x), h.sy(k.y))
        assertFalse(knobs.isHeld)
        h.lift()
        h.settle()
    }

    @Test
    fun theSideOfAHandHoldsNoKnobAndAFingertipDoes() {
        open()
        val mm = 160 * dp / 25.4f
        h.touchMajor = 15 * mm
        touchKnob()
        assertFalse("hand", knobs.isHeld)
        lift()
        h.touchMajor = 11 * mm
        frame(400)
        touchKnob()
        assertTrue("fingertip", knobs.isHeld)
        // it lies down while it is there
        h.touchMajor = 15 * mm
        pull(20 * dp)
        assertFalse("turned into a hand", knobs.isPulled)
        lift()
        assertEquals(1.5f, value(), 0f)
    }

    @Test
    fun readingChangesNothing() {
        open()
        h.controller.readOnly = true
        touchKnob()
        assertFalse(knobs.isHeld)
        pull(9 * dp)
        pull(-tick)
        lift()
        assertEquals(1.5f, value(), 0f)
        h.controller.readOnly = false
        touchKnob()
        assertTrue(knobs.isHeld)
        lift()
    }

    @Test
    fun aPageThatMovesSidewaysIsTurnedByAQuickStrokeAndTheKnobIsPulledAfterARest() {
        open(mode = ScrollMode.HORIZONTAL)
        val was = h.controller.viewport.tx
        touchKnob()
        pull(-60 * dp, steps = 4)
        assertFalse("too soon", knobs.isPulled)
        assertTrue("the page goes along", h.controller.viewport.tx < was - 20 * dp)
        lift()
        h.settle()
        h.controller.viewport.tx = was
        rest()
        assertEquals(1.5f, value(), 0f)
        touchKnob()
        frame(200)
        pull(9 * dp, steps = 3)
        assertTrue("after a rest", knobs.isPulled)
        pull(-tick)
        lift()
        assertEquals(0.5f, value(), 1e-6f)
        // 22 dp beside it a finger means the page
        val k = knob()
        h.press(h.sx(k.x), h.sy(k.y) + k.radius * h.controller.viewport.scale + 12 * dp)
        assertFalse(knobs.isHeld)
        h.lift()
    }

    @Test
    fun aTapShowsTheValueLargeForAMomentAndChangesNothing() {
        open()
        keepSomethingToRedo()
        var typed = 0
        knobs.onType = { typed++ }
        val size = { value: Bitmap -> val k = knob(); h.countPixels(value, k.x - 12f, k.y - 12f, k.x + 12f, k.y + 12f) { it ushr 24 == 0xFF } }
        touchKnob()
        frame(150)
        h.lift()
        val large = size(h.renderOverlay())
        assertTrue("large $large", large > 1000)
        frame(KnobGuest.LARGE_MS - 100)
        assertEquals("still there", large.toFloat(), size(h.renderOverlay()).toFloat(), large * 0.1f)
        frame(600)
        assertEquals("ink again", 0, size(h.renderOverlay()))
        assertUntouched("tapped")
        assertEquals("the knob is not its value", 0, typed)
    }

    @Test
    fun aTapOnTheValueAsksForItOnceNoSecondOneCanFollow() {
        open()
        val typed = ArrayList<KnobValue>()
        knobs.onType = { typed += it }
        val b = knob('b').box!!
        val tapAt = { h.press(h.sx((b.left + b.right) / 2), h.sy((b.top + b.bottom) / 2)); frame(48); h.lift() }
        tapAt()
        frame(200)
        assertEquals("a second tap may follow", 0, typed.size)
        frame(200)
        assertEquals("b", typed.joinToString("") { it.letter.toString() })
        val v = typed.single()
        assertEquals(h.slot().id, v.pageId)
        assertTrue(NativeEngine.plotAt(h.handle, v.x, v.y, 0f, FloatArray(11))!!.contains("let b -1"))
        // twice in a row is a double tap, which is the page's
        frame(1000)
        val scale = h.controller.viewport.scale
        tapAt()
        frame(80)
        tapAt()
        frame(1000)
        assertEquals(1, typed.size)
        assertNotEquals("zoomed", scale, h.controller.viewport.scale)
    }

    @Test
    fun aKnobBelowAValueCanBePulledFromTheValue() {
        // -2,8 stands below its own number
        open(spec = spec(a = "-2.8"))
        val b = knob().box!!
        touch(b.left + 7f, b.bottom)
        assertTrue(knobs.isHeld)
        pull(9 * dp, steps = 3)
        pull(2 * tick)
        lift()
        assertEquals(-0.8f, value(), 0.11f)
    }

    @Test
    fun aMouseHoldsAKnobLikeAFinger() {
        open()
        touchKnob(kind = PointerKind.MOUSE)
        assertTrue(knobs.isHeld)
        // it draws, so the way that decides is longer
        pull(15 * dp, steps = 5)
        assertTrue(knobs.isPulled)
        pull(-tick)
        lift()
        assertEquals(0.5f, value(), 1e-6f)
    }

    @Test
    fun aPenWritesOverAKnob() {
        open()
        val k = knob()
        val n = h.count(NativeEngine.KIND_STROKE)
        h.stroke(trace(k.x - 10f, k.y, k.x + 40f, k.y))
        rest()
        assertEquals(n + 1, h.count(NativeEngine.KIND_STROKE))
        assertEquals(1.5f, value(), 0f)
    }

    @Test
    fun nothingIsHeldWhileThePenIsNearOrSomethingElseHolds() {
        open()
        val k = knob()
        val held = { h.press(h.sx(k.x), h.sy(k.y)); knobs.isHeld.also { h.lift(); h.idle() } }
        h.hover(h.sx(k.x) + 300f, h.sy(k.y))
        assertFalse("a pen hovers", held())
        h.hover(h.sx(k.x) + 300f, h.sy(k.y), isGone = true)
        assertFalse("it was there a moment ago", held())
        h.advance(1000)
        assertTrue("it is gone", held())
        h.advance(1000)
        knobs.isBlocked = { true }
        assertFalse("a key is held", held())
        knobs.isBlocked = { false }
        h.advance(1000)
        h.controller.selectAllOnCurrentPage()
        h.idle()
        assertFalse("something is selected", held())
        h.advance(1000)
        h.tap(30f, 30f)
        assertNull("a tap beside it has let it go", h.controller.selectionState.slot)
        h.advance(1000)
        assertTrue("nothing is selected", held())
    }

    @Test
    fun whereFingersDrawAKnobGivesTheStrokeBackWithEveryPoint() {
        open()
        h.configure({ it.copy(fingerDrawing = true) })
        rest()
        val k = knob()
        // out of the middle of the knob in a bend, as an n begins
        val pts = List(60) { i -> Pt(k.x + 6f * kotlin.math.sin(i / 9f), k.y - i * 1.2f, 0.5f) }
        val pictures = listOf(true, false).map { blocked ->
            knobs.isBlocked = { blocked }
            val n = h.count(NativeEngine.KIND_STROKE)
            h.stroke(pts, kind = PointerKind.FINGER, batch = 3)
            rest()
            assertEquals(n + 1, h.count(NativeEngine.KIND_STROKE))
            val picture = h.renderPages()
            undo()
            picture
        }
        assertTrue("the same stroke", pictures[0].sameAs(pictures[1]))
        assertEquals(1.5f, value(), 0f)
    }

    @Test
    fun aLetterWrittenWithAFingerIsThereWhateverItIsWrittenOnAndHoweverTheHandComesDown() {
        open()
        h.configure({ it.copy(fingerDrawing = true, stylusSeen = false) })
        rest()
        val k = knob()
        val places = mapOf("paper" to (100f to 500f), "the knob" to (k.x to k.y - 4f), "the value" to k.box!!.center.let { it.x to it.y })
        val top = h.controller.viewport.ty
        for ((name, at) in places) for ((from, until) in listOf(17 to 19, 17 to 20, 18 to 30)) {
            // whatever is taken for two taps with two fingers takes this one back
            h.stroke(trace(60f, 400f, 200f, 400f), kind = PointerKind.FINGER)
            h.advance(9000)
            rest()
            val n = h.count(NativeEngine.KIND_STROKE)
            val (x, y) = h.sx(at.first) to h.sy(at.second)
            h.press(x, y)
            for (i in 1..20) {
                val w = i / 20f * 2 * Math.PI.toFloat()
                h.slide(x + 5 * dp * kotlin.math.sin(w), y + 5 * dp * (1 - kotlin.math.cos(w)))
                frame(16)
                if (i == from) h.press(x + 150 * dp, y + 160 * dp, id = 1)
                if (i == until) h.lift(1)
            }
            h.lift(0)
            if (until > 20) { frame(16); h.lift(1) }
            h.idle()
            frame(600)
            rest()
            val message = "on $name, the hand from $from to $until"
            assertEquals(message, n + 1, h.count(NativeEngine.KIND_STROKE))
            assertFalse(message, h.controller.canRedo.value)
            assertEquals("$message: the page lies still", top, h.controller.viewport.ty, 0f)
        }
        assertEquals(1.5f, value(), 0f)
    }

    /** What is done at a set time in [ms] in which nobody does anything. */
    private fun wakes(ms: Long): Int {
        val looper = shadowOf(Looper.getMainLooper())
        val end = SystemClock.uptimeMillis() + ms
        var n = 0
        while (true) {
            val next = looper.nextScheduledTaskTime.toMillis()
            if (next == 0L || next > end) return n
            h.advance(maxOf(next - SystemClock.uptimeMillis(), 1))
            n++
        }
    }

    @Test
    fun aFingerThatRestsOnAKnobCostsNoMoreThanAnyOtherAndTheSlidersAreKnownAfterwards() {
        open()
        h.advance(3000)
        rest()
        assertEquals("a page", 0, wakes(5_000))
        val before = knob().x
        take(ticks = -1f)
        // the page is looked at as after every change of its ink
        knobs.look(h.slot())
        frame(1000)
        assertTrue(knobs.isPulled)
        // every finger has a clock that tells a rest from a way: ten times in a second
        val n = wakes(5_000)
        assertTrue("held: $n times in 5 s", n <= 51)
        h.lift()
        rest()
        h.advance(3000)
        assertEquals(0, wakes(5_000))
        assertEquals("known where it is now", before - GraphSession.CENTIMETRE, knob().x, .1f * GraphSession.CENTIMETRE)
    }

    @Test
    fun whereFingersDrawFourteenDpDecide() {
        open()
        h.configure({ it.copy(fingerDrawing = true) })
        rest()
        val n = h.count(NativeEngine.KIND_STROKE)
        touchKnob()
        pull(11 * dp, steps = 4)
        assertFalse(knobs.isPulled)
        pull(4 * dp)
        assertTrue(knobs.isPulled)
        pull(-tick)
        lift()
        assertEquals(0.5f, value(), 1e-6f)
        assertEquals("nothing was drawn", n, h.count(NativeEngine.KIND_STROKE))
        // shorter than that is ink: a dash through the knob
        touchKnob()
        pull(11 * dp, steps = 4)
        lift()
        assertEquals(0.5f, value(), 1e-6f)
        assertEquals("a dash", n + 1, h.count(NativeEngine.KIND_STROKE))
        // 16 dp beside it a finger draws at once
        val k = knob()
        h.press(h.sx(k.x), h.sy(k.y) + 16 * dp)
        assertFalse(knobs.isHeld)
        h.lift()
        h.idle()
        tools { it.copy(active = Tool.ERASER) }
        h.advance(1000)
        touchKnob()
        assertFalse("an eraser rubs out", knobs.isHeld)
        h.cancel()
    }
}
