package de.finnbusse.betternotes.feature.editor

import android.os.Looper
import android.view.MotionEvent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.db.RecordingEntity
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.audio.AudioController
import de.finnbusse.betternotes.feature.audio.AudioState
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.Pt
import de.finnbusse.betternotes.feature.editor.canvas.SetSquare
import de.finnbusse.betternotes.feature.editor.canvas.trace
import de.finnbusse.betternotes.feature.editor.graph.AxisEnd
import de.finnbusse.betternotes.feature.editor.graph.press
import de.finnbusse.betternotes.testing.Compositions
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.WindowHand
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration
import kotlin.math.abs

/**
 * What the pen, a running recording, a selection that is dragged and a save compose around the
 * canvas: nothing of the shell. `EditorScaffold` and the layout in it are about a thousand lines;
 * on a slow tablet running them is the difference between a frame kept and a frame lost, and the
 * first dot of a stroke is in the same frame.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
internal class ShellCompositionTest : SplitViewTestBase() {
    /** Says it records or plays, as the test wants. */
    private class StandInAudio(real: AudioController, override val state: MutableStateFlow<AudioState>) : AudioController by real

    private val audio = MutableStateFlow<AudioState>(AudioState.Idle)

    @Before
    fun setUp() {
        setUp(ink = true)
        AppContainer::class.java.getDeclaredField("audio\$delegate").apply { isAccessible = true }
            .set(app, lazyOf(StandInAudio(app.audio, audio)))
    }

    /** The pen is away for a while: every clock goes on. */
    private fun rest(ms: Long = 2_000) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        compose.mainClock.advanceTimeBy(ms)
        compose.waitForIdle()
    }

    /** A stroke with a frame after each of its events. */
    private fun writeSlowly(points: List<Pt>) = write(left(), points) { compose.waitForIdle() }

    private fun assertShellStays(what: String, block: () -> Unit): Compositions {
        val ran = Compositions.during {
            block()
            compose.waitForIdle()
        }
        assertEquals("$what:\n$ran\n", listOf(0, 0), listOf(ran.of(SHELL), ran.of("$SHELL.<anonymous>")))
        return ran
    }

    @Test
    fun aStrokeComposesNothingOfTheShell() {
        show(SplitViewState())
        // The first stroke lights up "undo".
        write(left(), line(100f))
        rest()
        val before = count(left())
        val ran = assertShellStays("ten strokes") {
            repeat(10) { i ->
                writeSlowly(line(120f + 15f * i))
                rest()
            }
        }
        assertEquals(before + 10, count(left()))
        assertEquals("and nothing in the shell either", "", ran.toString())
    }

    @Test
    fun aRunningRecordingComposesNothingOfTheShell() {
        show(SplitViewState())
        val recording = RecordingEntity("r", a.id, null, title = "", fileName = "r.m4a", startedAt = 1_000, durationMs = 60_000)
        for (tick in listOf<(Int) -> AudioState>(
            { AudioState.Recording(a.id, "r", 1_000, 50L * it, it / 20f) },
            { AudioState.Playing(recording, 50L * it, true, 1f) },
        )) {
            audio.value = tick(0)
            rest()
            assertShellStays("20 ticks") {
                for (i in 1..20) {
                    audio.value = tick(i)
                    compose.mainClock.advanceTimeBy(50)
                    compose.waitForIdle()
                }
            }
        }
    }

    @Test
    fun aSelectionComposesNothingOfTheShellWhileItIsDragged() {
        show(SplitViewState())
        val c = left().controller
        c.selectTool(Tool.LASSO)
        c.selectAllOnCurrentPage()
        waitUntil(message = "selection") { c.selection.value != null }
        rest()
        val delete = text(R.string.action_delete)
        compose.onNodeWithContentDescription(delete).assertIsDisplayed()
        val bounds = c.selection.value!!.bounds
        val bar = barBounds(delete)
        assertShellStays("a drag") { writeSlowly(trace(200f, 200f, 200f, 270f)) }
        assertNotEquals(bounds, c.selection.value!!.bounds)
        rest()
        // The bar is back, and it is where the selection is now.
        compose.onNodeWithContentDescription(delete).assertIsDisplayed()
        val now = barBounds(delete)
        assertNotEquals(bar.top, now.top)
        assertTrue("$now above ${c.selection.value!!.bounds}", c.selection.value!!.bounds.top - now.bottom in 0f..80f)
        assertShellStays("the page scrolls under the selection") {
            repeat(20) { c.viewport.panBy(0f, -4f); c.onViewportChanged(); compose.waitForIdle() }
        }
        val at = c.viewport.ty
        assertShellStays("the pages move on at the edge it is pulled to") { contact(500f, 500f, 0f, MotionEvent.TOOL_TYPE_STYLUS, dy = 200f) { compose.waitForIdle() } }
        assertTrue("$at -> ${c.viewport.ty}", c.viewport.ty < at - 100f)
    }

    private fun barBounds(button: String): Rect = compose.onNodeWithContentDescription(button).fetchSemanticsNode().boundsInRoot

    @Test
    fun aSaveComposesNothingOfTheShell() {
        show(SplitViewState())
        val c = left().controller
        write(left(), line(100f))
        runBlocking { app.pageStore.flushAll() }
        rest()
        repeat(5) { i ->
            write(left(), line(120f + 15f * i))
            rest(700)
            val version = c.pages.value[0].thumbVersion
            assertShellStays("save $i") {
                runBlocking { app.pageStore.flushAll() }
                waitUntil(message = "saved") { c.pages.value[0].thumbVersion > version }
                rest()
            }
        }
    }

    // ---------------------------------------------------------------- what lies on the page

    private val hand = WindowHand { compose.activity }

    /** A finger takes what is at ([x], [y]) px and pulls it by ([dx], [dy]) dp in each of 30 frames. */
    private fun pull(x: Float, y: Float, dx: Float, dy: Float, frame: () -> Unit = { compose.waitForIdle() }) {
        val step = left().controller.density
        hand.touch(left(), 0, MotionEvent.TOOL_TYPE_FINGER, x, y)
        frame()
        for (i in 1..30) {
            hand.slide(left(), 0 to (x + i * dx * step to y + i * dy * step))
            frame()
        }
        hand.lift(0)
        frame()
    }

    private fun laySetSquare(c: CanvasEditorController): SetSquare {
        compose.runOnUiThread { c.setSquare.set(true) }
        waitUntil(message = "the set square") { c.setSquare.square != null }
        rest(5_000)
        return c.setSquare.square!!
    }

    @Test
    fun aStrokeWithTheSetSquareOnThePageComposesNothingOfTheShell() {
        show(SplitViewState())
        val c = left().controller
        write(left(), line(100f))
        val square = laySetSquare(c)
        val (x, y, turned) = square.pose
        assertEquals(0f, turned)
        // the paper below its long edge is where the toolbar is not
        compose.runOnUiThread { c.viewport.panBy(0f, 400f - c.toScreenY(square.ps, y)); c.onViewportChanged() }
        rest()
        val before = count(left())
        val beside = assertShellStays("ten strokes beside it") {
            repeat(10) { i ->
                writeSlowly(trace(x - 150f, y + 20f + 8f * i, x + 150f, y + 22f + 8f * i))
                rest()
            }
        }
        assertOnly("nothing but the page overview, when a save has been", beside, "feature.editor.chrome.PageOverviewPanel", "$SHELL.<anonymous>.<anonymous>")
        assertEquals("all of them are written", before + 10, count(left()))
        // the first one along the edge: the pill is there with its first number
        val along = assertShellStays("ten lines along its edge") {
            repeat(10) {
                var said = false
                write(left(), trace(x - 150f, y + 3f, x + 150f, y + 4f)) {
                    compose.waitForIdle()
                    said = said || c.pill.isShown
                }
                assertTrue("the pill says the length", said)
                rest()
            }
        }
        assertEquals(before + 20, count(left()))
        assertOnly("nothing but the pill", along, "feature.editor.chrome.MeasurePill", "feature.editor.chrome.pillStyle", "core.ui.theme.BnTheme")
    }

    /** All that ran in [ran] belongs to [parts]. */
    private fun assertOnly(what: String, ran: Compositions, vararg parts: String) {
        val others = ran.toString().lines().filter { it.isNotEmpty() && parts.none { part -> it.substringAfter(" x ").startsWith(part) } }
        assertEquals("$what:\n$ran\n", emptyList<String>(), others)
    }

    @Test
    fun theSetSquareIsMovedAndTurnedWithoutTheShell() {
        show(SplitViewState())
        val c = left().controller
        val square = laySetSquare(c)
        val slot = c.slots[0]
        val x = c.toScreenX(slot, square.pose[0])
        val y = c.toScreenY(slot, square.pose[1]) - 60 * c.density
        val was = square.pose.copyOf()
        assertShellStays("30 frames under a finger") { pull(x, y, 1f, -1f) }
        assertTrue(square.pose[0] > was[0] + 5f)
        rest()
        // two fingers, and a number that is another one in most frames
        val left = c.toScreenX(slot, square.pose[0]) - 80 * c.density
        val right = left + 160 * c.density
        val high = c.toScreenY(slot, square.pose[1]) - 40 * c.density
        assertShellStays("30 frames under two") {
            hand.touch(left(), 0, MotionEvent.TOOL_TYPE_FINGER, left, high)
            hand.touch(left(), 1, MotionEvent.TOOL_TYPE_FINGER, right, high)
            for (i in 1..30) {
                hand.slide(left(), 0 to (left to high + 2f * i), 1 to (right to high - 2f * i))
                compose.waitForIdle()
            }
            assertTrue("the pill says the angle", c.pill.isShown)
            hand.lift(1)
            hand.lift(0)
        }
        assertTrue("turned by ${square.pose[2]}", abs(square.pose[2]) > 5f)
    }

    @Test
    fun aHandleOfAGraphIsPulledWithoutTheShell() {
        show(SplitViewState())
        val c = left().controller
        c.scope.launch { c.graphDesk.start(barBottom = 0f, isNarrow = false) }
        waitUntil(message = "the keyboard") { c.graphs.session != null }
        rest()
        val session = c.graphs.session!!
        session.press("x²")
        rest()
        val was = session.range
        val handle = c.graphs.guest!!.nodes[AxisEnd.LEFT.ordinal]
        val ran = assertShellStays("a handle in 30 frames") { pull(handle.x, handle.y, 3f, 0f) }
        assertNotEquals("$ran", was, session.range)
        rest()
        // the page is moved by a finger beside the axes, and the keyboard stays above it
        val top = c.viewport.ty
        val beside = c.toScreenY(c.slots[0], session.originY)
        assertShellStays("the page in 30 frames") { pull(40f * c.density, beside, 0f, -3f) }
        assertTrue("$top -> ${c.viewport.ty}", c.viewport.ty < top - 20)
        assertTrue(c.graphs.session === session)
    }

    @Test
    fun roomIsMadeWithoutTheShell() {
        show(SplitViewState())
        val c = left().controller
        val slot = c.slots[0]
        write(left(), line(100f))
        rest()
        c.makeRoom.look(c.toScreenX(slot, 300f), c.toScreenY(slot, 20f))
        waitUntil(message = "a gap") { c.makeRoom.canOpen }
        compose.runOnUiThread { c.makeRoom.open() }
        waitUntil(message = "the line") { c.makeRoom.grip.isShown && c.makeRoom.isIdle }
        rest()
        val grip = c.makeRoom.grip
        val ran = assertShellStays("30 frames") { pull(grip.x, grip.y, 0f, 2f) }
        rest()
        assertTrue("$ran", c.history.canUndo)
    }

    private companion object {
        const val SHELL = "feature.editor.EditorScaffold"
    }
}
