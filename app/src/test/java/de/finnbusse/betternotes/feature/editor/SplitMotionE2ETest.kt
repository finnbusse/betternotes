package de.finnbusse.betternotes.feature.editor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.View
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.model.AccentColor
import de.finnbusse.betternotes.feature.editor.canvas.CanvasHostView
import de.finnbusse.betternotes.testing.Compositions
import de.finnbusse.betternotes.testing.Devices
import java.time.Duration
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Two halves on their way, looked at frame by frame. */
internal abstract class SplitMotionBase(motion: Float = 1f) : SplitViewTestBase(
    object : MotionDurationScale {
        override val scaleFactor = motion
    },
) {
    protected lateinit var split: SplitViewState

    /** The document the app has the editor show as its own. */
    protected var own by mutableStateOf("")
    protected val felt = mutableListOf<HapticFeedbackType>()
    protected lateinit var keys: InputModeManager
        private set
    protected val window: View get() = compose.activity.window.decorView
    protected val dp get() = compose.activity.resources.displayMetrics.density

    protected fun open(state: SplitViewState, ink: Boolean = false, dark: Boolean = false, accent: AccentColor = AccentColor.INK, content: () -> Unit = {}) {
        setUp(ink)
        content()
        runBlocking { app.settings.update { it.copy(hapticFeedback = true, stylusSeen = true) } }
        split = state
        own = a.id
        val hand = object : HapticFeedback {
            override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
                felt += hapticFeedbackType
            }
        }
        show(split, dark, accent) {
            keys = LocalInputModeManager.current
            CompositionLocalProvider(LocalHapticFeedback provides hand) {
                EditorScreen(own, null, onBack = {}, onSwitchDocument = { switched += it; own = it }, split = split)
            }
        }
        rest()
        felt.clear()
    }

    /** Lets everything arrive; the clock stands still afterwards. */
    protected fun rest() {
        compose.mainClock.autoAdvance = true
        repeat(12) {
            compose.waitForIdle()
            Thread.sleep(10)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(60))
        }
        drawn()
        compose.mainClock.autoAdvance = false
    }

    /** Lets the pages be drawn: what is missing is only asked for while drawing. A clock that stands still does so meanwhile. */
    protected fun drawn() = repeat(4) {
        shot().recycle()
        waitUntil(message = "tiles and images") { canvases().all { it.controller.isRenderIdle && it.controller.images.isIdle } }
    }

    protected fun frame(count: Int = 1) = repeat(count) {
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
    }

    /** Something the user does with the split view: the state changes, the frames come later. */
    protected fun act(change: SplitViewState.() -> Unit) = compose.runOnUiThread { split.change() }

    protected fun of(docId: String): CanvasHostView? = canvases().firstOrNull { it.controller.docId == docId }

    protected fun placeOf(view: View): Rect = IntArray(2).also(view::getLocationInWindow).let { (x, y) ->
        Rect(x.toFloat(), y.toFloat(), (x + view.width).toFloat(), (y + view.height).toFloat())
    }

    protected fun shot(): Bitmap = Bitmap.createBitmap(window.width, window.height, Bitmap.Config.ARGB_8888).also { compose.runOnUiThread { window.draw(Canvas(it)) } }

    /** The window as the display has it: with the corners the layers cut off, and only what was told to draw itself again has done so. */
    protected fun photo(): Bitmap {
        val bmp = Bitmap.createBitmap(window.width, window.height, Bitmap.Config.ARGB_8888)
        PixelCopy.request(compose.activity.window, bmp, {}, Handler(Looper.getMainLooper()))
        return bmp
    }

    /** A finger moves the divider from where it is recognised as a pull. */
    protected val slop get() = android.view.ViewConfiguration.get(compose.activity).scaledTouchSlop + 1f

    private var down = 0L
    protected fun touch(action: Int, x: Float, y: Float, tool: Int = MotionEvent.TOOL_TYPE_FINGER) {
        if (action == MotionEvent.ACTION_DOWN) down = SystemClock.uptimeMillis()
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = tool })
        val size = if (tool == MotionEvent.TOOL_TYPE_STYLUS) 4f else 40f
        val coords = arrayOf(MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 0.5f; this.size = 0.05f; touchMajor = size; touchMinor = size })
        val source = when (tool) {
            MotionEvent.TOOL_TYPE_STYLUS -> InputDevice.SOURCE_STYLUS or InputDevice.SOURCE_TOUCHSCREEN
            MotionEvent.TOOL_TYPE_MOUSE -> InputDevice.SOURCE_MOUSE
            else -> InputDevice.SOURCE_TOUCHSCREEN
        }
        val buttons = if (tool == MotionEvent.TOOL_TYPE_MOUSE && action != MotionEvent.ACTION_UP) MotionEvent.BUTTON_PRIMARY else 0
        val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 1, props, coords, 0, buttons, 1f, 1f, 0, 0, source, 0)
        compose.runOnUiThread { window.dispatchTouchEvent(e) }
        e.recycle()
    }

    protected fun handle(): Offset = compose.onNodeWithTag(SPLIT_DIVIDER_TAG).fetchSemanticsNode().boundsInWindow.center

    /** A finger takes the handle and goes to [x] with a frame after every step; it stays down. */
    protected fun pull(from: Offset, x: Float, steps: Int = 20, each: (Int) -> Unit = {}) {
        for (i in 1..steps) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            touch(MotionEvent.ACTION_MOVE, from.x + (x - from.x) * i / steps, from.y)
            frame()
            each(i)
        }
    }
}

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-${Devices.TABLET}")
internal class SplitMotionE2ETest : SplitMotionBase() {
    @Test
    fun thePagesFollowTheFingerAndNothingIsComposed() {
        open(SplitViewState(), ink = true)
        act { open(b.id) }
        rest()
        val from = handle()
        touch(MotionEvent.ACTION_DOWN, from.x, from.y)
        // the first steps up to the slop, and the handle that grows
        pull(from, from.x - 40f, steps = 10)
        frame(20)
        val left = of(a.id)!!
        val right = of(b.id)!!
        val held = Offset(from.x - 40f, from.y)
        val middle = left.controller.viewport.run { docX(focusX) }
        val width = left.width
        val zoom = left.controller.zoom.value
        var last = left.width
        val ran = Compositions.during {
            pull(held, held.x - 200f) { i ->
                val now = left.width
                assertEquals("step $i: the edge is under the finger", width - 10f * i, now.toFloat(), 1.5f)
                assertEquals("step $i: and so is the other half", placeOf(left).right + SplitDefaults.Gap.value * dp, placeOf(right).left, 1.5f)
                assertTrue("step $i", now < last)
                assertEquals("step $i: what was in the middle is there", middle, left.controller.viewport.run { docX(focusX) }, 1f)
                assertEquals("step $i: the page is as wide in its half as before", zoom, left.controller.zoom.value, 0.01f)
                assertTrue("step $i: whatever takes long waits", left.controller.paddingMoving && right.controller.paddingMoving)
                last = now
            }
        }
        assertEquals("nothing is composed for a step", "", ran.toString())
        touch(MotionEvent.ACTION_UP, held.x - 200f, held.y)
        frame(2)
        assertTrue("it goes on from where the finger was", abs(left.width - last) in 1..60)
        rest()
        assertEquals(1f / 3f, split.fraction, 0.001f)
        assertEquals((1280 + 12) / 3f - 12, left.width.toFloat(), 1.5f)
        assertFalse(left.controller.paddingMoving)
    }

    @Test
    fun aTickAtEveryRestingPlace() {
        open(SplitViewState())
        act { open(b.id); settleAt(1f / 3f) }
        rest()
        val from = handle()
        touch(MotionEvent.ACTION_DOWN, from.x, from.y)
        pull(from, 1280f * 0.45f)
        assertEquals("on its way", emptyList<HapticFeedbackType>(), felt)
        pull(Offset(1280f * 0.45f, from.y), 1280f * 0.6f)
        assertEquals("over the middle", listOf(HapticFeedbackType.SegmentTick), felt)
        pull(Offset(1280f * 0.6f, from.y), 1280f * 0.72f)
        assertEquals("over two thirds", listOf(HapticFeedbackType.SegmentTick, HapticFeedbackType.SegmentTick), felt)
        pull(Offset(1280f * 0.72f, from.y), 1280f * 0.9f)
        assertEquals("let go here it closes", HapticFeedbackType.GestureThresholdActivate, felt.last())
        assertEquals(3, felt.size)
        pull(Offset(1280f * 0.9f, from.y), 1280f * 0.78f)
        assertEquals("back again nothing is said", 3, felt.size)
        touch(MotionEvent.ACTION_UP, 1280f * 0.78f, from.y)
        rest()
        assertEquals(2f / 3f, split.fraction, 0.001f)
        assertEquals(b.id, split.secondDocId)
    }

    /** How dark the darkest point of the first page of [view] is: ink on paper, or nothing at all. */
    private fun contrast(picture: Bitmap, area: Rect): Int {
        var min = 255
        var max = 0
        for (x in area.left.toInt() until area.right.toInt() step 2) for (y in 300 until 500 step 2) {
            val g = Color.green(picture.getPixel(x, y))
            min = minOf(min, g)
            max = maxOf(max, g)
        }
        return max - min
    }

    @Test
    fun oneSeesThatAHalfWillClose() {
        open(SplitViewState(), ink = true)
        act { open(b.id) }
        rest()
        val from = handle()
        touch(MotionEvent.ACTION_DOWN, from.x, from.y)
        pull(from, 1280f * 0.7f)
        val right = of(b.id)!!
        val seen = contrast(shot(), placeOf(right))
        assertTrue("$seen", seen > 60)
        pull(Offset(1280f * 0.7f, from.y), 1280f * 0.88f)
        assertTrue("only the backdrop is left", contrast(shot(), placeOf(right).let { Rect(it.left + 4, it.top, minOf(it.right, 1280f), it.bottom) }) < 12)
        assertEquals("nothing is closed yet", b.id, split.secondDocId)
        // back again, and it is all there
        pull(Offset(1280f * 0.88f, from.y), 1280f * 0.7f)
        assertTrue(contrast(shot(), placeOf(right)) > 60)
        pull(Offset(1280f * 0.7f, from.y), 1280f * 0.9f)
        val left = of(a.id)!!
        val width = left.width
        touch(MotionEvent.ACTION_UP, 1280f * 0.9f, from.y)
        frame(2)
        assertNull(split.secondDocId)
        assertTrue("it goes out, it is not gone", left.width in width until 1280)
        assertTrue(canvases().size == 2)
        rest()
        assertSame("the notebook that stays has its canvas", left, canvases().single())
        assertEquals(1280, left.width)
    }

    @Test
    fun aNotebookComesInAtItsEdgeAndGoesOutThere() {
        open(SplitViewState())
        val left = of(a.id)!!
        act { open(b.id) }
        frame()
        waitUntil(message = "the second canvas") { frame(); of(b.id) != null }
        val right = of(b.id)!!
        var edge = placeOf(right).left
        var frames = 0
        val size = right.width
        while (placeOf(right).left > 648 && frames < 200) {
            frame()
            frames++
            val now = placeOf(right)
            assertTrue("frame $frames: ${now.left} after $edge", now.left <= edge + 1f)
            assertEquals("it slides, it does not grow", size.toFloat(), now.width, 8f)
            assertEquals("the other one makes room", now.left - 12, placeOf(left).right, 1.5f)
            edge = now.left
        }
        assertTrue("$frames frames", frames > 6)
        rest()
        assertEquals(634f, placeOf(left).right, 1f)
        assertEquals(646f, placeOf(right).left, 1f)
        assertEquals(1280f, placeOf(right).right, 1f)

        act { closeSide(SplitSide.END, own) }
        var last = placeOf(right).left
        var out = 0
        while (canvases().size == 2 && out < 200) {
            frame()
            out++
            if (canvases().size == 2) {
                assertTrue(placeOf(right).left >= last - 1f)
                last = placeOf(right).left
            }
        }
        assertTrue("$out frames", out > 6)
        rest()
        assertSame(left, canvases().single())
        assertEquals(1280, left.width)
    }

    @Test
    fun twoSheetsPassEachOther() {
        open(SplitViewState())
        act { open(b.id); settleAt(2f / 3f) }
        rest()
        val first = of(a.id)!!
        val second = of(b.id)!!
        val places = listOf(placeOf(first), placeOf(second))
        act { swap() }
        frame(5)
        assertTrue("on their way", placeOf(first).left > places[0].left + 20 && placeOf(second).left < places[1].left - 20)
        rest()
        assertSame(first, of(a.id))
        assertSame(second, of(b.id))
        assertEquals("the halves keep their sizes", places, listOf(placeOf(second), placeOf(first)))
        // and back in the middle of it
        act { swap() }
        frame(5)
        val turned = placeOf(first).left
        act { swap() }
        frame()
        assertEquals("from where it is, with the speed it has", turned, placeOf(first).left, 160f)
        rest()
        assertEquals(places, listOf(placeOf(second), placeOf(first)))
    }

    /** Asked for and taken back in the middle: it goes back from where it is, with the same notebook. */
    @Test
    fun openedAndClosedAndOpenedAgain() {
        open(SplitViewState())
        act { open(b.id) }
        waitUntil(message = "the second canvas") { frame(); of(b.id) != null }
        frame(3)
        val at = placeOf(of(b.id)!!).left
        val canvas = of(b.id)
        act { closeSide(SplitSide.END, own) }
        frame(2)
        assertTrue("from where it is", abs(placeOf(of(b.id)!!).left - at) < 160)
        act { open(b.id) }
        rest()
        assertSame("nothing was opened again", canvas, of(b.id))
        assertEquals(646f, placeOf(canvas!!).left, 1f)
    }

    /** The pen goes down while a sheet is still on its way: the page under it stands until it has rested. */
    @Test
    fun thePenStopsEverything() {
        open(SplitViewState())
        act { open(b.id) }
        waitUntil(message = "the second canvas") { frame(); of(b.id) != null }
        frame(2)
        val left = of(a.id)!!
        val moving = left.width
        touch(MotionEvent.ACTION_DOWN, 300f, 400f, MotionEvent.TOOL_TYPE_STYLUS)
        frame(2)
        val stands = left.width
        assertTrue("$moving, $stands", stands > 660)
        for (i in 1..30) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            touch(MotionEvent.ACTION_MOVE, 300f + 4 * i, 400f, MotionEvent.TOOL_TYPE_STYLUS)
            frame()
            assertEquals("step $i", stands, left.width)
        }
        touch(MotionEvent.ACTION_UP, 420f, 400f, MotionEvent.TOOL_TYPE_STYLUS)
        frame(3)
        assertEquals("between two strokes as well", stands, left.width)
        compose.mainClock.advanceTimeBy(600)
        rest()
        assertEquals("then it goes on", 634, left.width)
        waitUntil(message = "the stroke") { count(left) == 1 }
        assertFalse("and the half that was written in is the active one", split.secondActive)
    }

    @Test
    fun nothingAsksForFramesAtRest() {
        open(SplitViewState())
        act { open(b.id) }
        rest()
        val ran = Compositions.during { frame(30) }
        assertEquals("", ran.toString())
        assertEquals(0, compose.onNodeWithTag(SPLIT_DIVIDER_TAG).fetchSemanticsNode().let { felt.size })
    }
}

/** With the system's "remove animations" everything simply is there. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
internal class SplitWithoutMotionE2ETest : SplitMotionBase(motion = 0f) {
    @Test
    fun everythingIsThereAtOnce() {
        open(SplitViewState())
        act { open(b.id) }
        frame(2)
        assertEquals(634f, placeOf(of(a.id)!!).right, 1f)
        assertEquals(646f, placeOf(of(b.id)!!).left, 1f)
        rest()
        act { swap() }
        frame(2)
        assertEquals(0f, placeOf(of(b.id)!!).left, 1f)
        act { settleAt(1f / 3f) }
        frame(2)
        assertEquals((1280 + 12) / 3f - 12, placeOf(of(b.id)!!).right, 1.5f)
        act { closeSide(SplitSide.START, own) }
        frame(3)
        assertEquals(listOf(a.id), canvases().map { it.controller.docId })
        assertEquals(1280, canvases().single().width)
    }

    @Test
    fun theDividerStillFollowsTheFinger() {
        open(SplitViewState())
        act { open(b.id) }
        rest()
        val from = handle()
        touch(MotionEvent.ACTION_DOWN, from.x, from.y)
        pull(from, from.x - 150f)
        assertEquals(634f - 150f, of(a.id)!!.width.toFloat(), slop)
        touch(MotionEvent.ACTION_UP, from.x - 150f, from.y)
        frame(2)
        assertEquals((1280 + 12) / 3f - 12, of(a.id)!!.width.toFloat(), 1.5f)
    }
}
