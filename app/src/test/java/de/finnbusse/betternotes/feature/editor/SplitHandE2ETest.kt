package de.finnbusse.betternotes.feature.editor

import android.graphics.Rect
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.editor.canvas.CanvasHostView
import de.finnbusse.betternotes.feature.editor.canvas.configure
import de.finnbusse.betternotes.testing.Devices
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/**
 * The hand that holds the pen rests on the other notebook: small contacts (6 to 10 mm, far below
 * the size that alone gives a palm away) while the pen is down, hovering or just lifted neither
 * activate that pane nor scroll it nor draw in it. A finger that means it still does all three.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
internal class SplitHandE2ETest : SplitViewTestBase() {
    private val split = SplitViewState()

    private fun open(fingerDrawing: Boolean, secondActive: Boolean = false) {
        setUp()
        configure(app, { it.copy(stylusSeen = true, fingerDrawing = fingerDrawing, palmRejection = true) })
        split.open(b.id)
        split.secondActive = secondActive
        show(split)
        waitUntil(message = "settings reached the canvases") {
            compose.waitForIdle()
            canvases().all { it.controller.input.classifier.fingerDraws == fingerDrawing }
        }
    }

    private fun mm(v: Float) = v / 25.4f * compose.activity.resources.displayMetrics.xdpi

    /** Time passes on the device (hover and palm grace run on the event clock). */
    private fun pass(ms: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        compose.waitForIdle()
    }

    /** What a contact must not change in a pane: its page position, its ink and its selection. */
    private fun look(v: CanvasHostView) = v.controller.viewport.let { listOf(it.scale, it.docX(0f), it.docY(0f), count(v), v.controller.selection.value) }

    /** One pointer whose events are sent one by one; [toView] = straight to a canvas (its own device stream). */
    private inner class Hand(private val pane: CanvasHostView, private val tool: Int, private val major: Float, private val toView: Boolean = false) {
        private var downTime = 0L
        private var x = 0f
        private var y = 0f

        fun event(action: Int): MotionEvent {
            val at = IntArray(2).also(pane::getLocationInWindow)
            val ox = if (toView) 0 else at[0]
            val oy = if (toView) 0 else at[1]
            val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = tool })
            val coords = arrayOf(
                MotionEvent.PointerCoords().apply {
                    x = ox + this@Hand.x; y = oy + this@Hand.y; pressure = 0.5f; size = 0.05f; touchMajor = major; touchMinor = major * 0.7f
                },
            )
            val source = if (tool == MotionEvent.TOOL_TYPE_STYLUS) InputDevice.SOURCE_STYLUS or InputDevice.SOURCE_TOUCHSCREEN else InputDevice.SOURCE_TOUCHSCREEN
            return MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, 1, props, coords, 0, 0, 1f, 1f, if (tool == MotionEvent.TOOL_TYPE_STYLUS) 1 else 2, 0, source, 0)
        }

        private fun send(action: Int) {
            val e = event(action)
            val target = if (toView) pane else compose.activity.window.decorView
            if (action == MotionEvent.ACTION_HOVER_ENTER || action == MotionEvent.ACTION_HOVER_MOVE || action == MotionEvent.ACTION_HOVER_EXIT) {
                target.dispatchGenericMotionEvent(e)
            } else {
                target.dispatchTouchEvent(e)
            }
            e.recycle()
        }

        /** Position as a share of the pane. */
        fun at(fx: Float, fy: Float) = apply { x = pane.width * fx; y = pane.height * fy }
        fun down() = apply { downTime = SystemClock.uptimeMillis(); send(MotionEvent.ACTION_DOWN) }
        fun up() = apply { send(MotionEvent.ACTION_UP); compose.waitForIdle() }
        fun cancel() = apply { send(MotionEvent.ACTION_CANCEL); compose.waitForIdle() }
        fun hover() = apply { downTime = 0; send(MotionEvent.ACTION_HOVER_ENTER); send(MotionEvent.ACTION_HOVER_MOVE) }
        fun hoverMove(dx: Float) = apply { x += dx; send(MotionEvent.ACTION_HOVER_MOVE) }
        fun hoverExit() = apply { send(MotionEvent.ACTION_HOVER_EXIT); pass(20) }

        fun move(dx: Float, dy: Float, steps: Int = 10) = apply {
            repeat(steps) {
                pass(8)
                x += dx / steps
                y += dy / steps
                send(MotionEvent.ACTION_MOVE)
            }
            compose.waitForIdle()
        }
    }

    private fun pen(pane: CanvasHostView) = Hand(pane, MotionEvent.TOOL_TYPE_STYLUS, 4f)
    private fun finger(pane: CanvasHostView, sizeMm: Float, toView: Boolean = false) = Hand(pane, MotionEvent.TOOL_TYPE_FINGER, mm(sizeMm), toView)

    /** A resting contact that touches, creeps [dy] px and lifts, in each realistic size; nothing in [pane] may notice. */
    private fun restOn(pane: CanvasHostView, toView: Boolean = false, between: () -> Unit = {}) {
        val active = split.secondActive
        val before = look(pane)
        for (size in listOf(6f, 8f, 10f)) {
            finger(pane, size, toView).at(0.3f, 0.6f).down().move(0f, -90f).up()
            between()
            finger(pane, size, toView).at(0.3f, 0.5f).down().up()
            between()
            assertEquals("a $size mm contact changed the pane", before, look(pane))
            assertEquals("a $size mm contact activated the pane", active, split.secondActive)
        }
    }

    private fun whileThePenHovers(fingerDrawing: Boolean, penLeft: Boolean) {
        open(fingerDrawing, secondActive = !penLeft)
        val pen = pen(if (penLeft) left() else right()).at(0.5f, 0.4f).hover()
        restOn(if (penLeft) right() else left()) { pen.hoverMove(1f) }
    }

    @Test
    fun hoveringOnTheLeft() = whileThePenHovers(fingerDrawing = false, penLeft = true)

    @Test
    fun hoveringOnTheRight() = whileThePenHovers(fingerDrawing = false, penLeft = false)

    @Test
    fun hoveringOnTheLeftWithFingerDrawing() = whileThePenHovers(fingerDrawing = true, penLeft = true)

    @Test
    fun hoveringOnTheRightWithFingerDrawing() = whileThePenHovers(fingerDrawing = true, penLeft = false)

    private fun whileThePenIsDown(fingerDrawing: Boolean, penLeft: Boolean) {
        open(fingerDrawing, secondActive = !penLeft)
        val writing = if (penLeft) left() else right()
        val pen = pen(writing).at(0.5f, 0.4f).down().move(40f, 0f)
        // The hand is its own input device: its events arrive between those of the pen.
        restOn(if (penLeft) right() else left(), toView = true) { pen.move(6f, 0f, steps = 2) }
        pen.move(60f, 0f).up()
        waitUntil(message = "the stroke is on the page") { count(writing) == 1 }
        assertEquals(!penLeft, split.secondActive)
    }

    @Test
    fun writingOnTheLeft() = whileThePenIsDown(fingerDrawing = false, penLeft = true)

    @Test
    fun writingOnTheRight() = whileThePenIsDown(fingerDrawing = false, penLeft = false)

    @Test
    fun writingOnTheLeftWithFingerDrawing() = whileThePenIsDown(fingerDrawing = true, penLeft = true)

    @Test
    fun writingOnTheRightWithFingerDrawing() = whileThePenIsDown(fingerDrawing = true, penLeft = false)

    private fun justAfterThePenLifted(fingerDrawing: Boolean, penLeft: Boolean) {
        open(fingerDrawing, secondActive = !penLeft)
        val writing = if (penLeft) left() else right()
        val other = if (penLeft) right() else left()
        val before = look(other)
        for (size in listOf(6f, 8f, 10f)) {
            pen(writing).at(0.4f, 0.4f).down().move(60f, 0f).up()
            pass(120)
            finger(other, size).at(0.3f, 0.6f).down().move(0f, -90f).up()
            assertEquals(before, look(other))
            assertEquals(!penLeft, split.secondActive)
        }
        // A moment later the same finger means it.
        pass(600)
        finger(other, 8f).at(0.3f, 0.6f).down().move(0f, -90f).up()
        assertEquals(penLeft, split.secondActive)
    }

    @Test
    fun justLiftedOnTheLeft() = justAfterThePenLifted(fingerDrawing = false, penLeft = true)

    @Test
    fun justLiftedOnTheRight() = justAfterThePenLifted(fingerDrawing = false, penLeft = false)

    @Test
    fun justLiftedOnTheLeftWithFingerDrawing() = justAfterThePenLifted(fingerDrawing = true, penLeft = true)

    @Test
    fun justLiftedOnTheRightWithFingerDrawing() = justAfterThePenLifted(fingerDrawing = true, penLeft = false)

    /** The hand lands first, then the pen comes: what the hand began there is taken back. */
    private fun theHandLandsFirst(fingerDrawing: Boolean) {
        open(fingerDrawing)
        val before = look(right())
        val hand = finger(right(), 8f, toView = true).at(0.3f, 0.6f).down()
        assertFalse(split.secondActive)
        val pen = pen(left()).at(0.5f, 0.4f).hover().hoverExit()
        pen.down()
        hand.move(0f, -90f)
        pen.move(80f, 0f)
        hand.up()
        pen.up()
        waitUntil(message = "the stroke is on the left page") { count(left()) == 1 }
        assertEquals(before, look(right()))
        assertFalse(split.secondActive)
    }

    @Test
    fun theHandBeforeThePen() = theHandLandsFirst(fingerDrawing = false)

    @Test
    fun theHandBeforeThePenWithFingerDrawing() = theHandLandsFirst(fingerDrawing = true)

    /** Fingers that mean it: the pane becomes active once the contact is a pan, a tap or a stroke, not before. */
    @Test
    fun aFingerActivatesThePaneOnceItMeansIt() {
        open(fingerDrawing = false)
        val before = look(right())
        // Touching alone does nothing yet, nor does trembling on the spot.
        val scroll = finger(right(), 8f).at(0.5f, 0.6f).down().move(0f, -4f, steps = 2)
        assertFalse(split.secondActive)
        assertEquals(before, look(right()))
        scroll.move(0f, -200f)
        assertTrue(split.secondActive)
        assertTrue(before[2] != look(right())[2])
        scroll.up()

        finger(left(), 8f).at(0.5f, 0.5f).down().up()
        assertFalse(split.secondActive)

        // Pressing and holding, too.
        val hold = finger(right(), 8f).at(0.5f, 0.5f).down()
        assertFalse(split.secondActive)
        pass(1200)
        assertTrue(split.secondActive)
        hold.up()
    }

    @Test
    fun aFingerStrokeActivatesThePaneAndLandsThere() {
        open(fingerDrawing = true)
        val stroke = finger(right(), 8f).at(0.4f, 0.4f).down()
        assertFalse(split.secondActive)
        stroke.move(120f, 0f)
        assertTrue(split.secondActive)
        stroke.up()
        waitUntil(message = "finger stroke") { count(right()) == 1 }
        assertEquals(0, count(left()))
    }

    /** A text box being typed in on the left survives the hand on the right, and ends when that pane is really used. */
    @Test
    fun aTextBoxStaysOpenUnderAHandOnTheOtherPane() {
        open(fingerDrawing = false)
        left().controller.selectTool(Tool.TEXT)
        compose.waitForIdle()
        pen(left()).at(0.5f, 0.3f).down().up()
        waitUntil(message = "editing") { compose.waitForIdle(); left().controller.textEdit.value != null }
        val hand = finger(right(), 8f).at(0.3f, 0.6f).down().move(0f, -90f)
        hand.up()
        assertNotNull(left().controller.textEdit.value)
        assertFalse(split.secondActive)
        pass(600)
        finger(right(), 8f).at(0.3f, 0.6f).down().move(0f, -90f).up()
        assertNull(left().controller.textEdit.value)
        assertTrue(split.secondActive)
    }

    // Devices that report pen and fingers as pointers of one stream: every event carries them all.

    /** A contact at a share of [pane] where that lies when the contact begins; the halves may move under it. */
    private class Contact(val id: Int, val pane: CanvasHostView, val fx: Float, val fy: Float, val tool: Int, val place: Rect = Rect()) {
        init {
            if (place.isEmpty) IntArray(2).also(pane::getLocationInWindow).let { (x, y) -> place.set(x, y, x + pane.width, y + pane.height) }
        }
    }

    private fun Contact.at(fx: Float, fy: Float = this.fy) = Contact(id, pane, fx, fy, tool, place)

    private var streamDown = 0L

    /** Sends [contacts] to the window; [index] is the pointer that goes down or up. */
    private fun together(action: Int, index: Int, vararg contacts: Contact) {
        if (action == MotionEvent.ACTION_DOWN) streamDown = SystemClock.uptimeMillis()
        val props = Array(contacts.size) { i -> MotionEvent.PointerProperties().apply { id = contacts[i].id; toolType = contacts[i].tool } }
        val coords = Array(contacts.size) { i ->
            val c = contacts[i]
            MotionEvent.PointerCoords().apply {
                x = c.place.left + c.place.width() * c.fx; y = c.place.top + c.place.height() * c.fy; pressure = 0.5f; size = 0.05f
                touchMajor = mm(8f); touchMinor = mm(6f)
            }
        }
        val e = MotionEvent.obtain(
            streamDown, SystemClock.uptimeMillis(), action or (index shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), contacts.size, props, coords,
            0, 0, 1f, 1f, 3, 0, InputDevice.SOURCE_TOUCHSCREEN, 0,
        )
        compose.activity.window.decorView.dispatchTouchEvent(e)
        e.recycle()
    }

    private fun handAndPenTogether(fingerDrawing: Boolean, handFirst: Boolean) {
        open(fingerDrawing)
        val before = look(right())
        val hand = Contact(0, right(), 0.3f, 0.6f, MotionEvent.TOOL_TYPE_FINGER)
        val pen = Contact(1, left(), 0.4f, 0.4f, MotionEvent.TOOL_TYPE_STYLUS)
        val pointers = if (handFirst) arrayOf(hand, pen) else arrayOf(pen, hand)
        together(MotionEvent.ACTION_DOWN, 0, pointers[0])
        pass(8)
        together(MotionEvent.ACTION_POINTER_DOWN, 1, *pointers)
        for (i in 1..10) {
            pass(8)
            // The hand creeps along with the pen.
            val p = pen.at(0.4f + i * 0.02f)
            val h = hand.at(0.3f, 0.6f - i * 0.01f)
            together(MotionEvent.ACTION_MOVE, 0, *(if (handFirst) arrayOf(h, p) else arrayOf(p, h)))
        }
        pass(700)
        together(MotionEvent.ACTION_POINTER_UP, pointers.indexOf(pen), *pointers)
        pass(700)
        together(MotionEvent.ACTION_UP, 0, hand)
        compose.waitForIdle()
        waitUntil(message = "the stroke is on the left page") { count(left()) == 1 }
        assertEquals(before, look(right()))
        assertFalse(split.secondActive)
    }

    @Test
    fun handThenPenInOneStream() = handAndPenTogether(fingerDrawing = false, handFirst = true)

    @Test
    fun handThenPenInOneStreamWithFingerDrawing() = handAndPenTogether(fingerDrawing = true, handFirst = true)

    @Test
    fun penThenHandInOneStream() = handAndPenTogether(fingerDrawing = false, handFirst = false)

    @Test
    fun penThenHandInOneStreamWithFingerDrawing() = handAndPenTogether(fingerDrawing = true, handFirst = false)

    /** A finger on each notebook scrolls that notebook; together they are no pinch. */
    @Test
    fun aFingerOnEachPaneIsNoPinch() {
        open(fingerDrawing = false)
        val l = Contact(0, left(), 0.5f, 0.6f, MotionEvent.TOOL_TYPE_FINGER)
        val r = Contact(1, right(), 0.5f, 0.6f, MotionEvent.TOOL_TYPE_FINGER)
        val leftBefore = look(left())
        val rightBefore = look(right())
        together(MotionEvent.ACTION_DOWN, 0, l)
        together(MotionEvent.ACTION_POINTER_DOWN, 1, l, r)
        for (i in 1..10) {
            pass(8)
            together(MotionEvent.ACTION_MOVE, 0, l, r.at(0.5f, 0.6f - i * 0.02f))
        }
        assertEquals(leftBefore, look(left()))
        assertEquals(rightBefore[0], look(right())[0])
        assertTrue(rightBefore[2] != look(right())[2])
        assertTrue(split.secondActive)
        together(MotionEvent.ACTION_CANCEL, 0, l, r)
        compose.waitForIdle()
    }

    // ------------------------------------------------ gestures that end without a word

    /** A finger scrolls [pane], and the pen writes in it. */
    private fun assertUsable(pane: CanvasHostView) {
        pass(700)
        val before = look(pane)
        // downwards: pulled beyond its end, the notebook would get a new page and go there
        val finger = finger(pane, 8f).at(0.5f, 0.4f).down().move(0f, 200f)
        assertTrue("a finger scrolls", before[2] != look(pane)[2])
        finger.up()
        pass(700)
        waitUntil(message = "the page comes to rest") { compose.waitForIdle(); !pane.controller.animator.isRunning }
        val strokes = count(pane)
        pen(pane).at(0.4f, 0.5f).down().move(80f, 0f).up()
        waitUntil(message = "the pen writes") { count(pane) == strokes + 1 }
    }

    private fun cancelledTogether(second: Int, steps: Int) {
        open(fingerDrawing = false)
        val l = Contact(0, left(), 0.5f, 0.6f, MotionEvent.TOOL_TYPE_FINGER)
        val r = Contact(1, right(), 0.5f, 0.6f, second)
        together(MotionEvent.ACTION_DOWN, 0, l)
        together(MotionEvent.ACTION_POINTER_DOWN, 1, l, r)
        for (i in 1..steps) {
            pass(8)
            together(MotionEvent.ACTION_MOVE, 0, l, r.at(0.5f + i * 0.01f))
        }
        val active = split.secondActive
        together(MotionEvent.ACTION_CANCEL, 0, l, r)
        // Nobody holds anything down any more: no long press, no menu.
        pass(1500)
        assertEquals(active, split.secondActive)
        assertUsable(right())
        assertUsable(left())
    }

    @Test
    fun aRestingFingerOfTheOtherPaneIsForgottenWithACancelledGesture() = cancelledTogether(MotionEvent.TOOL_TYPE_FINGER, steps = 0)

    @Test
    fun aPenOnTheOtherPaneIsForgottenWithACancelledGesture() = cancelledTogether(MotionEvent.TOOL_TYPE_STYLUS, steps = 5)

    /** Where the grip of the divider lies over the right page, as a share of that pane. */
    private val grip = 0.012f

    @Test
    fun aDividerPulledWhileAHandRestsLeavesBothPanesUsable() {
        open(fingerDrawing = false)
        val hand = Contact(0, left(), 0.6f, 0.7f, MotionEvent.TOOL_TYPE_FINGER)
        val finger = Contact(1, right(), grip, 0.5f, MotionEvent.TOOL_TYPE_FINGER)
        val fraction = split.fraction
        together(MotionEvent.ACTION_DOWN, 0, hand)
        together(MotionEvent.ACTION_POINTER_DOWN, 1, hand, finger)
        for (i in 1..10) {
            pass(8)
            together(MotionEvent.ACTION_MOVE, 0, hand, finger.at(grip - i * 0.04f))
        }
        // Held still for a while: no long press on the page under it.
        val last = finger.at(grip - 0.4f)
        pass(1000)
        together(MotionEvent.ACTION_POINTER_UP, 1, hand, last)
        compose.waitForIdle()
        assertTrue("the divider moved", split.fraction != fraction)
        assertFalse(split.secondActive)
        together(MotionEvent.ACTION_CANCEL, 0, hand)
        pass(1500)
        assertFalse(split.secondActive)
        assertUsable(right())
        assertUsable(left())
    }

    /** The hand comes down on the divider and slides before the pen does: the pen writes, and the divider stays. */
    private fun thePenAfterAHandOnTheDivider(penLeft: Boolean, slides: Boolean = true) {
        open(fingerDrawing = false)
        val pane = if (penLeft) left() else right()
        val fraction = split.fraction
        val lies = Contact(0, right(), grip, 0.5f, MotionEvent.TOOL_TYPE_FINGER)
        fun hand(i: Int) = lies.at(if (slides) grip - i * 0.02f else grip)
        fun pen(i: Int) = Contact(1, pane, 0.4f + i * 0.02f, 0.3f, MotionEvent.TOOL_TYPE_STYLUS)
        together(MotionEvent.ACTION_DOWN, 0, hand(0))
        for (i in 1..4) {
            pass(8)
            together(MotionEvent.ACTION_MOVE, 0, hand(i))
        }
        together(MotionEvent.ACTION_POINTER_DOWN, 1, hand(4), pen(0))
        for (i in 1..10) {
            pass(8)
            together(MotionEvent.ACTION_MOVE, 0, hand(4 + i), pen(i))
        }
        together(MotionEvent.ACTION_POINTER_UP, 1, hand(14), pen(10))
        together(MotionEvent.ACTION_UP, 0, hand(14))
        compose.waitForIdle()
        assertEquals("the divider stays", fraction, split.fraction, 0f)
        assertEquals(2, canvases().size)
        waitUntil(message = "the stroke is on the page") { count(pane) == 1 }
    }

    @Test
    fun aHandOnTheDividerYieldsToThePenBesideIt() = thePenAfterAHandOnTheDivider(penLeft = true)

    @Test
    fun aHandOnTheDividerYieldsToThePenUnderIt() = thePenAfterAHandOnTheDivider(penLeft = false)

    @Test
    fun aHandRestingOnTheDividerLeavesThePageUnderItToThePen() = thePenAfterAHandOnTheDivider(penLeft = false, slides = false)

    /** A finger flings the page it is on, also while another one rests on the other notebook. */
    @Test
    fun aFlingHasTheSpeedOfTheFingerThatMadeIt() {
        open(fingerDrawing = false)
        runBlocking { repeat(5) { app.pages.addPage(b.id) } }
        waitUntil(message = "pages") { compose.waitForIdle(); right().controller.slots.size == 6 }
        val l = Contact(0, left(), 0.5f, 0.6f, MotionEvent.TOOL_TYPE_FINGER)
        fun r(i: Int) = Contact(1, right(), 0.5f, 0.8f - i * 0.03f, MotionEvent.TOOL_TYPE_FINGER)
        together(MotionEvent.ACTION_DOWN, 0, l)
        together(MotionEvent.ACTION_POINTER_DOWN, 1, l, r(0))
        for (i in 1..12) {
            pass(8)
            together(MotionEvent.ACTION_MOVE, 0, l, r(i))
        }
        val lifted = right().controller.viewport.docY(0f)
        together(MotionEvent.ACTION_POINTER_UP, 1, l, r(12))
        pass(400)
        together(MotionEvent.ACTION_UP, 0, l)
        waitUntil(message = "the page comes to rest") { compose.waitForIdle(); !right().controller.animator.isRunning }
        assertTrue("the page went on", right().controller.viewport.docY(0f) - lifted > 50f)
    }
}
