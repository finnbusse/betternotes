package de.finnbusse.betternotes.feature.editor

import android.os.Looper
import android.view.MotionEvent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.feature.editor.canvas.CanvasHostView
import de.finnbusse.betternotes.feature.editor.canvas.configure
import de.finnbusse.betternotes.feature.editor.canvas.waitUntil
import de.finnbusse.betternotes.testing.Devices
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

/** The divider between two notebooks: for the pen it is not there, for a finger it is easy to find, and it needs no drag. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
internal class SplitDividerE2ETest : SplitViewTestBase() {
    private lateinit var split: SplitViewState
    private val dp get() = compose.activity.resources.displayMetrics.density

    private fun open(fingerDrawing: Boolean = false, secondActive: Boolean = true) {
        setUp()
        configure(app, { it.copy(stylusSeen = true, fingerDrawing = fingerDrawing) })
        split = SplitViewState(b.id, secondActive = secondActive)
        show(split)
        waitUntil(message = "settings reached the canvases") {
            compose.waitForIdle()
            canvases().all { it.controller.input.classifier.fingerDraws == fingerDrawing }
        }
    }

    private fun handle(): Rect = compose.onNodeWithTag(SPLIT_DIVIDER_TAG).fetchSemanticsNode().boundsInWindow

    /** Left edge of the ink on the first page of [view], in window px. */
    private fun inkBounds(view: CanvasHostView): FloatArray {
        val slot = view.controller.slots[0]
        val b = FloatArray(4)
        assertTrue(NativeEngine.pageContentBounds(slot.engine!!.handle, b))
        val at = IntArray(2).also(view::getLocationInWindow)[0]
        return floatArrayOf(at + view.controller.toScreenX(slot, b[0]), at + view.controller.toScreenX(slot, b[2]))
    }

    /** Both pages zoomed in, so there is paper under both edges of the divider. */
    private fun paperUpToTheDivider() {
        for (v in canvases()) {
            val vp = v.controller.viewport
            vp.zoomTo(vp.baseScale * 2f, v.width / 2f, v.height / 2f)
            vp.clampNow()
            v.controller.onViewportChanged()
            v.controller.onViewportSettled()
        }
        compose.waitForIdle()
    }

    @Test
    fun aStrokeBesideTheHandleLandsOnThePage() {
        open(secondActive = true)
        paperUpToTheDivider()
        val h = handle()
        // 9 dp to the left of the middle of the handle: the page, not the divider.
        contact(h.center.x - 9 * dp, h.center.y, -120f * dp, MotionEvent.TOOL_TYPE_STYLUS)
        waitUntil(message = "stroke on the left page") { count(left()) == 1 }
        val l = inkBounds(left())
        assertEquals(h.center.x - 9 * dp, l[1], 4 * dp)
        assertEquals(h.center.x - 129 * dp, l[0], 4 * dp)
        assertFalse(split.secondActive)

        contact(h.center.x + 9 * dp, h.center.y + 20 * dp, 120f * dp, MotionEvent.TOOL_TYPE_STYLUS)
        waitUntil(message = "stroke on the right page") { count(right()) == 1 }
        val r = inkBounds(right())
        assertEquals(h.center.x + 9 * dp, r[0], 4 * dp)
        assertEquals(h.center.x + 129 * dp, r[1], 4 * dp)
        assertTrue(split.secondActive)
        assertEquals(1, count(left()))
        assertEquals(0.5f, split.fraction, 0.001f)
    }

    /** On the grip a finger means the handle, unless it pushes the page; next to it a tap is one on the page. */
    @Test
    fun aTapNextToTheGripAndAScrollOnItReachThePage() {
        open(secondActive = true)
        val h = handle()
        contact(h.left - 6 * dp, h.center.y, 0f, MotionEvent.TOOL_TYPE_FINGER, touchMajor = 40f)
        assertFalse(split.secondActive)
        contact(h.right + 6 * dp, h.center.y, 0f, MotionEvent.TOOL_TYPE_FINGER, touchMajor = 40f)
        assertTrue(split.secondActive)

        val before = left().controller.viewport.docY(0f)
        contact(h.center.x - 10 * dp, h.center.y, 4f, MotionEvent.TOOL_TYPE_FINGER, touchMajor = 40f, dy = -120f * dp)
        assertTrue(left().controller.viewport.docY(0f) != before)
        assertFalse(split.secondActive)
        assertEquals(0.5f, split.fraction, 0.001f)
    }

    /** Anywhere on the grip a finger pulls the divider; the page under it neither moves nor takes ink. */
    @Test
    fun aFingerStillFindsTheHandle() {
        open(fingerDrawing = true, secondActive = true)
        val width = compose.activity.window.decorView.width.toFloat()
        // A short pull settles back: the panes keep their size, and the pages their place.
        val looks = canvases().map { it.controller.viewport.docX(0f) to it.controller.viewport.docY(0f) }
        for (from in listOf(-14f, 0f, 14f)) contact(handle().center.x + from * dp, handle().center.y, 60f, MotionEvent.TOOL_TYPE_FINGER, touchMajor = 40f, dy = 20f)
        assertEquals(looks, canvases().map { it.controller.viewport.docX(0f) to it.controller.viewport.docY(0f) })
        assertEquals(0.5f, split.fraction, 0.001f)

        for ((from, snap) in listOf(-14f to 1f / 3f, 14f to 0.5f, 0f to 2f / 3f)) {
            val h = handle()
            assertTrue(h.width >= 32 * dp - 1f)
            contact(h.center.x + from * dp, h.center.y + 20 * dp, width * snap - h.center.x, MotionEvent.TOOL_TYPE_FINGER, touchMajor = 40f)
            assertEquals(snap, split.fraction, 0.001f)
            assertEquals(b.id, split.secondDocId)
            waitForCanvases(2)
            assertEquals(0, count(left()))
            assertEquals(0, count(right()))
            assertTrue("the finger on the divider is no input for a page", split.secondActive)
        }
        // In the gap above and below the handle, too.
        val h = handle()
        contact(h.center.x, h.top - 100 * dp, width * 0.5f - h.center.x, MotionEvent.TOOL_TYPE_FINGER, touchMajor = 40f)
        assertEquals(0.5f, split.fraction, 0.001f)
    }

    /** In the gap the pen takes the handle like a mouse; above and below it there is nothing for it. */
    @Test
    fun aPenTakesTheHandleInTheGap() {
        open(secondActive = true)
        val width = compose.activity.window.decorView.width.toFloat()
        val h = handle()
        contact(h.center.x, h.bottom + 60 * dp, -width / 6f, MotionEvent.TOOL_TYPE_STYLUS)
        assertEquals(0.5f, split.fraction, 0.001f)
        contact(h.center.x + 2 * dp, h.center.y + 10 * dp, -width / 6f, MotionEvent.TOOL_TYPE_STYLUS)
        assertEquals(1f / 3f, split.fraction, 0.001f)
        waitForCanvases(2)
        assertEquals("on no page is a stroke", listOf(0, 0), canvases().map(::count))
        assertTrue(split.secondActive)
    }

    /** The hand that writes at the inner edge of a page lies on the divider and creeps along: nothing moves. */
    @Test
    fun theHandThatWritesDoesNotMoveTheDivider() {
        open(secondActive = false)
        val width = compose.activity.window.decorView.width.toFloat()
        val h = handle()
        for (y in listOf(h.center.y, h.top - 100 * dp)) {
            contact(h.center.x - 200 * dp, h.center.y, 40f, MotionEvent.TOOL_TYPE_STYLUS)
            contact(h.center.x, y, -width * 0.2f, MotionEvent.TOOL_TYPE_FINGER, touchMajor = 40f)
            assertEquals(0.5f, split.fraction, 0.001f)
        }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
        contact(h.center.x, h.center.y, -width * 0.2f, MotionEvent.TOOL_TYPE_FINGER, touchMajor = 40f)
        assertEquals(1f / 3f, split.fraction, 0.001f)
    }

    private fun actions() = compose.onNodeWithTag(SPLIT_DIVIDER_TAG).fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions).orEmpty()

    private fun act(label: Int) {
        val action = actions().single { it.label == text(label) }
        compose.runOnUiThread { assertTrue(action.action()) }
        compose.waitForIdle()
    }

    private fun state() = compose.onNodeWithTag(SPLIT_DIVIDER_TAG).fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription)

    @Test
    fun screenReadersMoveTheDividerWithActions() {
        open()
        assertEquals(compose.activity.getString(R.string.editor_split_state, 50, 50), state())
        act(R.string.editor_split_wider)
        assertEquals(2f / 3f, split.fraction, 0.001f)
        assertEquals(compose.activity.getString(R.string.editor_split_state, 67, 33), state())
        // Nothing is offered that would do nothing.
        assertEquals(listOf(R.string.editor_split_narrower, R.string.editor_split_swap, R.string.editor_split_only_left_hint, R.string.editor_split_only_right_hint).map(::text), actions().map { it.label })
        act(R.string.editor_split_narrower)
        act(R.string.editor_split_narrower)
        assertEquals(1f / 3f, split.fraction, 0.001f)
        assertEquals(listOf(R.string.editor_split_wider, R.string.editor_split_swap, R.string.editor_split_only_left_hint, R.string.editor_split_only_right_hint).map(::text), actions().map { it.label })

        act(R.string.editor_split_only_left_hint)
        assertNull(split.secondDocId)
        assertEquals(emptyList<String>(), switched)
    }

    @Test
    fun closingTheLeftNotebookKeepsTheRightOne() {
        open()
        act(R.string.editor_split_only_right_hint)
        assertNull(split.secondDocId)
        assertEquals(listOf(b.id), switched)
    }

    @Test
    @Config(qualifiers = "de-${Devices.TABLET}")
    fun theActionsSpeakGerman() {
        open()
        assertEquals(
            listOf("Linkes Heft breiter", "Linkes Heft schmaler", "Hefte tauschen", "Nur das linke Heft zeigen", "Nur das rechte Heft zeigen"),
            actions().map { it.label },
        )
        assertEquals("Links 50 %, rechts 50 %", state())
    }

    /** Left and right mean the sides of the screen, whichever pane comes first in the reading direction. */
    @Test
    fun theActionsFollowTheScreenInRightToLeftToo() {
        setUp()
        split = SplitViewState(b.id)
        show(split) {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                EditorScreen(a.id, null, onBack = {}, onSwitchDocument = { switched += it }, split = split)
            }
        }
        assertEquals(b.id, left().controller.docId)
        act(R.string.editor_split_wider)
        assertEquals(1f / 3f, split.fraction, 0.001f)
        assertEquals(compose.activity.getString(R.string.editor_split_state, 67, 33), state())
        act(R.string.editor_split_only_right_hint)
        assertNull(split.secondDocId)
        assertEquals(emptyList<String>(), switched)
    }

    @OptIn(ExperimentalComposeUiApi::class, androidx.compose.ui.test.ExperimentalTestApi::class)
    @Test
    fun arrowKeysMoveTheDivider() {
        setUp()
        split = SplitViewState(b.id)
        var keyboard: androidx.compose.ui.input.InputModeManager? = null
        show(split) {
            keyboard = LocalInputModeManager.current
            EditorScreen(a.id, null, onBack = {}, onSwitchDocument = { switched += it }, split = split)
        }
        compose.runOnUiThread { assertTrue(keyboard!!.requestInputMode(InputMode.Keyboard)) }
        val node = compose.onNodeWithTag(SPLIT_DIVIDER_TAG)
        node.requestFocus()
        node.assertIsFocused()
        fun press(key: Key) {
            node.performKeyInput { pressKey(key) }
            compose.waitForIdle()
        }
        press(Key.DirectionRight)
        assertEquals(2f / 3f, split.fraction, 0.001f)
        // The outermost place is the end: a key held a moment too long closes nothing.
        press(Key.DirectionRight)
        assertEquals(2f / 3f, split.fraction, 0.001f)
        node.assertIsFocused()
        press(Key.DirectionLeft)
        press(Key.DirectionLeft)
        assertEquals(1f / 3f, split.fraction, 0.001f)
        press(Key.MoveEnd)
        assertEquals(2f / 3f, split.fraction, 0.001f)
        press(Key.MoveHome)
        assertEquals(1f / 3f, split.fraction, 0.001f)
        assertNotNull(split.secondDocId)
    }
}
