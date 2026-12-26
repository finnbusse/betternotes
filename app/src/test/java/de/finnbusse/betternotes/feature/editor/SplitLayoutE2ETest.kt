package de.finnbusse.betternotes.feature.editor

import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.ToolbarAnchor
import de.finnbusse.betternotes.feature.editor.canvas.CanvasHostView
import de.finnbusse.betternotes.feature.editor.canvas.WindowFrames
import de.finnbusse.betternotes.testing.TestApp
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
import java.time.Duration

/** Which notebook lies where, on a tablet that is turned around: what is done in a notebook stays with it. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1280dp-h1280dp-mdpi")
internal class SplitLayoutE2ETest : SplitViewTestBase() {
    private val lying = DpSize(1280.dp, 800.dp)
    private val upright = DpSize(800.dp, 1280.dp)
    private val narrow = DpSize(640.dp, 800.dp)
    private var window by mutableStateOf(lying)
    private var own by mutableStateOf("")
    private lateinit var split: SplitViewState

    private fun open(state: SplitViewState, size: DpSize = lying, anchor: ToolbarAnchor = ToolbarAnchor.BOTTOM) {
        runBlocking { app.settings.update { it.copy(toolbarAnchor = anchor, stylusSeen = true) } }
        split = state
        window = size
        own = a.id
        compose.setContent {
            TestApp(app) {
                Box(Modifier.fillMaxSize().wrapContentSize(Alignment.TopStart).size(window)) {
                    EditorScreen(own, null, onBack = {}, onSwitchDocument = { switched += it; own = it }, split = split)
                }
            }
        }
        waitForCanvases(if (split.isOpen) 2 else 1)
    }

    private fun turn(size: DpSize, canvases: Int = 2) {
        window = size
        waitForCanvases(canvases)
    }

    private fun act(change: SplitViewState.() -> Unit) {
        compose.runOnUiThread { split.change() }
        compose.waitForIdle()
    }

    private fun shown() = canvases().map { it.controller.docId }
    private fun of(docId: String) = canvases().first { it.controller.docId == docId }
    private fun placeOf(view: View): Rect = IntArray(2).also(view::getLocationInWindow).let { (x, y) ->
        Rect(x.toFloat(), y.toFloat(), (x + view.width).toFloat(), (y + view.height).toFloat())
    }

    private fun undo() {
        compose.onNodeWithContentDescription(text(R.string.action_undo)).performClick()
        compose.waitForIdle()
    }

    private fun writeInBoth(first: CanvasHostView, second: CanvasHostView) {
        write(first, line(200f))
        waitUntil(message = "the first stroke") { count(first) == 1 }
        write(second, line(300f))
        waitUntil(message = "the second stroke") { count(second) == 1 }
    }

    @Test
    fun afterChangingPlacesEverythingCanStillBeUndone() {
        setUp()
        open(SplitViewState(b.id))
        val first = of(a.id)
        val second = of(b.id)
        writeInBoth(first, second)
        act { swap() }
        assertEquals(listOf(b.id, a.id), shown())
        assertSame(first, of(a.id))
        assertSame(second, of(b.id))
        assertTrue("the one written in last is still the active one", split.secondActive)
        undo()
        waitUntil(message = "undone at the left") { count(second) == 0 }
        assertEquals(1, count(first))
        // the pen in the right half: what is at the right is the active one now
        write(first, line(400f))
        waitUntil(message = "written at the right") { count(first) == 2 }
        assertFalse(split.secondActive)
        undo()
        waitUntil(message = "undone at the right") { count(first) == 1 }
    }

    @Test
    fun anotherNotebookInOneHalfLeavesTheOtherOneAlone() {
        setUp()
        val c = notebook("Biologie", PaperTemplate.DOTTED)
        open(SplitViewState(b.id))
        val first = of(a.id)
        val second = of(b.id)
        writeInBoth(first, second)
        // dropped on the half of the editor's own notebook
        compose.runOnUiThread { own = split.put(c.id, SplitSide.START, own) }
        compose.waitForIdle()
        waitUntil(message = "the new one") { compose.waitForIdle(); shown() == listOf(c.id, b.id) }
        assertSame(second, of(b.id))
        compose.runOnUiThread { split.activate(SplitSide.END) }
        compose.waitForIdle()
        undo()
        waitUntil(message = "undone") { count(second) == 0 }
        // the one that has gone was saved
        assertEquals(1, runBlocking { app.pages.getPages(a.id) }.size)
        waitUntil(message = "released") { !app.pageStore.isDocumentOpen(a.id) }
        compose.runOnUiThread { own = split.put(a.id, SplitSide.START, own) }
        waitForCanvases(2)
        waitUntil(message = "its stroke is there") { count(of(a.id)) == 1 }
    }

    @Test
    fun turnedAroundTheyLieOneAboveTheOther() {
        setUp()
        open(SplitViewState(b.id, 1f / 3f))
        val first = of(a.id)
        val second = of(b.id)
        writeInBoth(first, second)
        turn(upright)
        assertEquals(listOf(a.id, b.id), shown())
        assertSame(first, of(a.id))
        assertSame(second, of(b.id))
        val upper = placeOf(first)
        val lower = placeOf(second)
        assertEquals(Rect(0f, 0f, 800f, upper.bottom), upper)
        assertEquals((1280 + 12) / 3f - 12, upper.bottom, 1.5f)
        assertEquals(upper.bottom + 12, lower.top, 1f)
        assertEquals(Rect(0f, lower.top, 800f, 1280f), lower)
        assertEquals("the divider stays where it was", 1f / 3f, split.fraction, 0.001f)
        undo()
        waitUntil(message = "undone") { count(second) == 0 }
        turn(lying)
        assertSame(first, of(a.id))
        assertEquals(1280f, placeOf(second).right, 1f)
        // where there is room for one the active one is shown, and the other one is back afterwards
        turn(narrow, 1)
        assertEquals(listOf(b.id), shown())
        turn(upright)
        assertEquals(listOf(a.id, b.id), shown())
    }

    /** What lies over the window belongs to the half it lies over. */
    @Test
    fun eachHalfMakesRoomForWhatIsAtItsOwnEdges() {
        setUp()
        open(SplitViewState(b.id), upright)
        val upper = of(a.id).controller.viewport
        val lower = of(b.id).controller.viewport
        assertTrue("the bar at the top: ${upper.padTop}", upper.padTop > 60f)
        assertEquals(0f, upper.padBottom, 0f)
        assertEquals(0f, lower.padTop, 0f)
        assertTrue("the tools at the bottom: ${lower.padBottom}", lower.padBottom > 60f)
        // the divider covers more or less of the upper page and takes the lower one along
        fun topOf(docId: String) = of(docId).let { placeOf(it).top + it.controller.toScreenY(it.controller.slots[0], 0f) }
        val (first, second) = topOf(a.id) to topOf(b.id)
        assertEquals("the page begins below the bar", upper.padTop + 12f, first, 1.5f)
        val edge = placeOf(of(b.id)).top
        act { settleAt(2f / 3f) }
        assertEquals("the upper page stands still", first, topOf(a.id), 0.5f)
        assertEquals("the lower one stays with its edge", second - edge, topOf(b.id) - placeOf(of(b.id)).top, 0.5f)
        act { swap() }
        assertTrue(of(b.id).controller.viewport.padTop > 60f)
        assertEquals(0f, of(a.id).controller.viewport.padTop, 0f)
        turn(lying)
        for (view in canvases()) view.controller.viewport.run {
            assertTrue(padTop > 60f)
            assertTrue(padBottom > 60f)
        }
    }

    private fun dividerState() = compose.onNodeWithTag(SPLIT_DIVIDER_TAG).fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription)

    @Test
    fun theDividerBetweenAboveAndBelow() {
        setUp()
        open(SplitViewState(b.id), upright)
        assertEquals("Oben 50 %, unten 50 %", dividerState())
        val actions = compose.onNodeWithTag(SPLIT_DIVIDER_TAG).fetchSemanticsNode().config[SemanticsActions.CustomActions]
        assertEquals(listOf("Oberes Heft höher", "Oberes Heft niedriger", "Hefte tauschen", "Nur das obere Heft zeigen", "Nur das untere Heft zeigen"), actions.map { it.label })
        val handle = compose.onNodeWithTag(SPLIT_DIVIDER_TAG).fetchSemanticsNode().boundsInWindow
        assertTrue("$handle", handle.width > handle.height)
        // sideways nothing moves, along the axis it does
        contact(handle.center.x, handle.center.y, 200f, MotionEvent.TOOL_TYPE_FINGER, touchMajor = 40f)
        assertEquals(0.5f, split.fraction, 0f)
        contact(handle.center.x, handle.center.y, 0f, MotionEvent.TOOL_TYPE_FINGER, touchMajor = 40f, dy = 200f)
        assertEquals(2f / 3f, split.fraction, 0.001f)
        compose.runOnUiThread { actions.first { it.label == "Nur das untere Heft zeigen" }.action() }
        compose.waitForIdle()
        waitForCanvases(1)
        assertEquals(b.id, own)
        assertEquals(1280, canvases().single().height)
    }

    @Test
    fun theHandleStandsInTheMiddleOfThePagesWhateverIsBesideThem() {
        setUp()
        open(SplitViewState(b.id), upright)
        compose.onNodeWithContentDescription(text(R.string.editor_pages)).performClick()
        fun handle() = compose.onNodeWithTag(SPLIT_DIVIDER_TAG).fetchSemanticsNode().boundsInWindow.center.x
        waitUntil(message = "the panel is there") { compose.waitForIdle(); of(a.id).controller.viewport.padRight > 200f }
        compose.waitForIdle()
        for (id in listOf(a.id, b.id)) of(id).controller.viewport.run { assertEquals((width + padLeft - padRight) / 2f, handle(), 1f) }
    }

    /** Every half says its page at its own corner, clear of the tools. */
    @Test
    fun thePageNumbersOfTheHalves() {
        setUp()
        open(SplitViewState(b.id), upright)
        fun numbers() = compose.onAllNodes(hasText("1 / 1")).fetchSemanticsNodes().map { it.boundsInWindow }.sortedBy { it.top }
        val (first, second) = numbers()
        val edge = placeOf(of(a.id)).bottom
        assertTrue("$first above $edge", first.bottom < edge && first.bottom > edge - 40 && first.right > 760)
        assertTrue("$second", second.bottom > 1100 && second.right > 760)
        runBlocking { app.settings.update { it.copy(toolbarAnchor = ToolbarAnchor.END) } }
        compose.waitForIdle()
        waitUntil(message = "clear of the tools") { compose.waitForIdle(); numbers().firstOrNull()?.let { it.left < 40 } == true }
        // the divider takes the number of the upper half along
        act { settleAt(2f / 3f) }
        assertEquals(placeOf(of(a.id)).bottom - 12, numbers().first().bottom, 8f)
    }

    @Test
    fun aHalfThatAsksForANotebook() {
        setUp()
        open(SplitViewState())
        val first = of(a.id)
        write(first, line(200f))
        act { choose(SplitSide.START) }
        waitUntil(message = "the question") { compose.onAllNodesWithText(text(R.string.editor_chooser_title)).fetchSemanticsNodes().isNotEmpty() }
        assertEquals("one can go on writing beside it", 646f, placeOf(first).left, 1f)
        write(first, line(300f))
        waitUntil(message = "written") { count(first) == 2 }
        awaitNode(hasText("Vokabeln") and hasAnyAncestor(hasScrollAction()) and hasClickAction())
        compose.runOnUiThread { own = split.pick(b.id, own) }
        waitForCanvases(2)
        assertEquals(listOf(b.id, a.id), shown())
        assertSame(first, of(a.id))
        assertTrue(split.secondActive)
        // under the question for another one the notebook is still there
        val second = of(b.id)
        act { choose(SplitSide.START) }
        assertFalse(split.secondActive)
        act { stopChoosing() }
        assertSame(second, of(b.id))
    }

    /** Alone beside a question the notebook cannot be pushed out of the window. */
    @Test
    fun theOnlyNotebookStays() {
        setUp()
        open(SplitViewState())
        act { choose(SplitSide.END) }
        waitForCanvases(1)
        val handle = compose.onNodeWithTag(SPLIT_DIVIDER_TAG).fetchSemanticsNode().boundsInWindow.center
        contact(handle.x, handle.y, -600f, MotionEvent.TOOL_TYPE_FINGER, touchMajor = 40f)
        assertTrue(split.isSplit)
        assertEquals(1f / 3f, split.fraction, 0.001f)
        assertEquals(listOf(a.id), shown())
        // the question can go
        val now = compose.onNodeWithTag(SPLIT_DIVIDER_TAG).fetchSemanticsNode().boundsInWindow.center
        contact(now.x, now.y, 1240f - now.x, MotionEvent.TOOL_TYPE_FINGER, touchMajor = 40f)
        assertFalse(split.isSplit)
        assertEquals(listOf(a.id), shown())
        assertEquals(1280, canvases().single().width)
    }

    /** Deleted in the library of another window. */
    @Test
    fun aNotebookThatIsDeletedLeavesItsHalf() {
        setUp()
        open(SplitViewState(b.id, secondActive = false))
        val second = of(b.id)
        runBlocking { app.library.trashDocuments(listOf(a.id)) }
        waitUntil(message = "the other one alone") { compose.waitForIdle(); shown() == listOf(b.id) }
        assertSame(second, canvases().single())
        assertNull(split.secondDocId)
        assertEquals(b.id, own)
    }

    @Test
    fun ofTheSameNotebookTwiceTheHalfThatStaysKeepsItsPlace() {
        setUp()
        runBlocking { repeat(4) { app.pages.addPage(a.id) } }
        open(SplitViewState(a.id))
        compose.runOnUiThread { right().controller.scrollToPage(3, animate = false) }
        compose.waitForIdle()
        val stays = right()
        compose.runOnUiThread { split.closeSide(SplitSide.START, own)!!.let { own = it } }
        waitUntil(message = "one of them") { compose.waitForIdle(); canvases().size == 1 }
        assertSame(stays, canvases().single())
        assertEquals(3, stays.controller.currentPageIndex.value)
    }

    @Test
    fun leavingAHalfTakesTheHistoryOfTheOtherOneNowhere() {
        setUp()
        open(SplitViewState(b.id))
        val first = of(a.id)
        val second = of(b.id)
        writeInBoth(first, second)
        compose.runOnUiThread { own = split.closeSide(SplitSide.START, own)!! }
        waitUntil(message = "alone") { compose.waitForIdle(); shown() == listOf(b.id) }
        assertSame(second, canvases().single())
        undo()
        waitUntil(message = "undone") { count(second) == 0 }
    }

    /** The mark of the active half lies over its edge and nowhere else: ink costs no more than in a window of its own. */
    @Test
    fun inkInAnActiveHalfCostsTheSurroundingsOfThePen() {
        setUp()
        show(SplitViewState(b.id))
        val frames = WindowFrames(compose.activity)
        for ((n, view) in listOf(left(), right()).withIndex()) {
            write(view, line(150f)) // makes it the active one
            waitUntil(message = "written") { count(view) == 1 }
            repeat(40) {
                compose.waitForIdle()
                frames.skip()
            }
            waitUntil(message = "at rest") { view.controller.isRenderIdle }
            var pixels = 0L
            var samples = 0
            write(view, line(300f)) {
                frames.skip()
                assertTrue("half $n: ink in a view of its own", frames.inkViewDrawn)
                if (samples++ > 2) pixels += frames.damaged
            }
            val size = view.width.toLong() * view.height
            assertTrue("half $n: ${pixels / (samples - 3)} px a frame of $size", pixels / (samples - 3) < size / 8)
        }
    }

    private fun keyboard(height: Int) {
        val insets = WindowInsetsCompat.Builder().setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, height)).build()
        compose.runOnUiThread { ViewCompat.dispatchApplyWindowInsets(compose.activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0), insets) }
        compose.waitForIdle()
    }

    /** The keyboard lies over the lower half: the upper one keeps its room, unless it reaches that far. */
    @Test
    fun theKeyboardBelongsToTheHalfItCovers() {
        setUp()
        open(SplitViewState(b.id), upright)
        fun covered(docId: String) = of(docId).controller.viewport.run { padKeyboard to keyboardDue }
        val room = of(a.id).controller.viewport.padBottom
        keyboard(500)
        assertEquals("above it", 0f to 0f, covered(a.id))
        assertEquals(room, of(a.id).controller.viewport.padBottom, 0f)
        assertEquals("under it", 500f to 500f, covered(b.id))
        // the divider goes down: now the upper one reaches under it as well
        act { settleAt(2f / 3f) }
        val below = 1280f - placeOf(of(a.id)).bottom
        assertEquals("${covered(a.id)}", 500f - below, covered(a.id).first, 1.5f)
        assertEquals(500f - below, covered(a.id).second, 1.5f)
        act { swap() }
        assertEquals(500f to 500f, covered(a.id))
        keyboard(0)
        assertEquals(0f to 0f, covered(a.id))
        assertEquals(0f to 0f, covered(b.id))
    }

    /** The tablet is turned while a finger has the handle: the finger has nothing any more, and nobody loses anything. */
    @Test
    fun turnedWhileTheDividerIsPulled() {
        setUp()
        open(SplitViewState(b.id))
        val first = of(a.id)
        val second = of(b.id)
        writeInBoth(first, second)
        // A finger that comes right after the pen would be its hand. The samples of a stroke run ahead of the clock.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        val handle = compose.onNodeWithTag(SPLIT_DIVIDER_TAG).fetchSemanticsNode().boundsInWindow.center
        val window = compose.activity.window.decorView
        val down = SystemClock.uptimeMillis()
        fun finger(action: Int, x: Float, y: Float) {
            val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER })
            val coords = arrayOf(MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 0.5f; size = 0.05f; touchMajor = 40f; touchMinor = 40f })
            window.dispatchTouchEvent(MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 1, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0))
            compose.waitForIdle()
        }
        finger(MotionEvent.ACTION_DOWN, handle.x, handle.y)
        for (i in 1..10) finger(MotionEvent.ACTION_MOVE, handle.x - 20f * i, handle.y)
        assertTrue(first.width < 500)
        turn(upright)
        for (i in 1..5) finger(MotionEvent.ACTION_MOVE, handle.x - 200f, handle.y + 20f * i)
        finger(MotionEvent.ACTION_UP, handle.x - 200f, handle.y + 100f)
        assertEquals(0.5f, split.fraction, 0f)
        assertSame(first, of(a.id))
        assertSame(second, of(b.id))
        assertEquals(634f, placeOf(first).bottom, 1.5f)
        assertEquals("the finger wrote nothing", 1 to 1, count(first) to count(second))
        val now = compose.onNodeWithTag(SPLIT_DIVIDER_TAG).fetchSemanticsNode().boundsInWindow.center
        contact(now.x, now.y, 0f, MotionEvent.TOOL_TYPE_FINGER, touchMajor = 40f, dy = 200f)
        assertEquals("the next one has it again", 2f / 3f, split.fraction, 0.001f)
        undo()
        waitUntil(message = "undone") { count(second) == 0 }
    }
}
