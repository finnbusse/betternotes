package de.finnbusse.betternotes.feature.editor

import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.ViewGroup
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedDispatcher
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.graph.AxisEnd
import de.finnbusse.betternotes.feature.editor.graph.GraphLine
import de.finnbusse.betternotes.feature.editor.graph.GraphSession
import de.finnbusse.betternotes.feature.editor.graph.UPRIGHT
import de.finnbusse.betternotes.feature.editor.graph.WINDOW
import de.finnbusse.betternotes.feature.editor.graph.inkRows
import de.finnbusse.betternotes.feature.editor.graph.press
import de.finnbusse.betternotes.feature.editor.graph.seen
import de.finnbusse.betternotes.testing.Compositions
import de.finnbusse.betternotes.testing.HandwrittenPage
import java.time.Duration
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

/** What the window looks like beside the formula keyboard: what gives way to it, what stays, and what takes its place. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = WINDOW)
internal class WiredChromeE2ETest : WiredEditorBase() {
    private val dp get() = compose.activity.resources.displayMetrics.density

    private fun places(what: SemanticsMatcher) = compose.onAllNodes(what).fetchSemanticsNodes().map { it.boundsInWindow }
    private fun place(what: SemanticsMatcher) = places(what).single()
    private fun keyboard() = places(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Formeltastatur")).singleOrNull()

    /** The pages in their panel at the right: they reach down to where that ends. */
    private fun panel() = places(hasScrollAction()).single { it.left > compose.activity.window.decorView.width / 2 }
    private val number = hasText(" / ", substring = true)

    private fun formula(c: CanvasEditorController) = seen((c.graphs.session!!.lines[0] as GraphLine.Function).formula)

    /** px of the canvas where the knob of [letter] is. */
    private fun CanvasEditorController.knob(letter: Char): Pair<Float, Float> {
        val s = graphs.session!!
        val slider = s.sliders.first { it.letter == letter }
        val slot = slots[0]
        return toScreenX(slot, s.originX + slider.place!!.x + slider.value.value.toFloat() * GraphSession.CENTIMETRE) to toScreenY(slot, s.originY + slider.place!!.y)
    }

    /** One frame, for Compose, for the views and for the page that glides. */
    private fun frame(count: Int = 1) = repeat(count) {
        compose.mainClock.advanceTimeByFrame()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(FRAME))
    }

    /** "Koordinatensystem" is tapped, and the clock stands at the frame in which the keyboard begins to come. Nothing may wait for rest until [end]. */
    private fun begin(c: CanvasEditorController) {
        shapes(c)
        val tap = awaitNode(hasText("Koordinatensystem")).fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        compose.mainClock.autoAdvance = false
        // otherwise a frame that is asked for comes at once, and the page is there before the first one
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(FRAME))
        tap()
        val end = System.nanoTime() + 10_000_000_000
        while (c.graphs.session == null && System.nanoTime() < end) {
            Thread.sleep(2)
            frame()
        }
        frame()
    }

    /** From here on time goes by itself again. */
    private fun end() {
        frame(60)
        ShadowChoreographer.setPaused(false)
        compose.mainClock.autoAdvance = true
        frame()
        rest()
    }

    private fun imeIs(height: Int) {
        val ime = WindowInsetsCompat.Type.ime()
        val insets = WindowInsetsCompat.Builder().setInsets(ime, Insets.of(0, 0, 0, height)).setVisible(ime, height > 0).build()
        compose.runOnUiThread {
            val content = compose.activity.findViewById<ViewGroup>(android.R.id.content)
            ViewCompat.setOnApplyWindowInsetsListener(content) { _, _ -> insets }
            ViewCompat.dispatchApplyWindowInsets(content, insets)
        }
        rest()
    }

    // ---------------------------------------------------------------- what gives way and what stays

    @Test
    fun theToolsGiveWayAndThePanelEndsAboveIt() {
        val (c, _) = openWritten(pages = 12, which = listOf(1))
        tapKey("Seiten")
        rest()
        val panel = panel()
        val tools = place(hasContentDescription("Formen"))
        assertEquals(1, places(number).size)
        openGraph(c, "x")
        val keyboard = keyboard()!!
        assertEquals("as wide as the window", compose.activity.window.decorView.width.toFloat(), keyboard.width, 1f)
        assertEquals("344 dp high", 344 * dp, keyboard.height, 1f)
    /** Every slider takes room below the graph or beside it, and the page goes up or gets smaller for them. */
    @Test
    fun norWhenThePageMakesRoomForSliders() {
        val (c, _) = openWritten(which = listOf(1, 3))
        assertNoLineIsCut(c)
        for (typed in listOf(" + a x", " + b", " + c x²", " + d", " + k")) {
            compose.runOnUiThread { c.graphs.session!!.press(typed) }
            rest()
            linesSeen(c)
        }
        assertEquals(5, c.graphs.session!!.sliders.size)
    }

        assertTrue("no tools", places(hasContentDescription("Formen")).isEmpty())
        assertTrue("no number", places(number).isEmpty())
        assertTrue("one at least is seen", linesSeen(c) >= 1)
    }

    /** How many lines are seen below the pills; none of them is cut. */
    private fun linesSeen(c: CanvasEditorController): Int {
        val short = panel()
        assertEquals("the panel ends 16 dp above it", keyboard.top - 16 * dp, short.bottom, 1f)
        assertEquals("and has not moved", panel.topLeft, short.topLeft)
        assertEquals("the tabs are there", 1, places(hasText("Mechanik") and hasClickAction()).size)
        assertEquals("and so is undo", 1, places(hasContentDescription("Rückgängig")).size)
        tapKey("Abbrechen")
        rest()
        assertNull(keyboard())
        assertEquals("all is as it was", listOf(panel, tools), listOf(panel(), place(hasContentDescription("Formen"))))
        assertEquals(1, places(number).size)
    }

    @Test
    fun whatIsSaidIsSaidAboveIt() {
        val c = open()
        openGraph(c, "0,5x")
        compose.runOnUiThread { c.emit(EditorEvent.Message("Hinweis")) }
        awaitNode(hasText("Hinweis"))
        rest()
        val said = place(hasText("Hinweis"))
        val top = keyboard()!!.top
        assertTrue("$said is above $top", said.bottom < top && said.bottom > top - 96 * dp)
    }

    /** One whole line of what was written stays above the graph, and none is cut. He writes on every other line. */
    @Test
    fun noLineOfWritingIsCut() {
        val (c, _) = openWritten(which = HandwrittenPage.rows.filter { it <= 5 && it % 2 == 1 })
        assertNoLineIsCut(c)
    }

    @Test
    @Config(qualifiers = UPRIGHT)
    fun norOnATabletThatStandsUpright() = assertNoLineIsCut(openWritten(which = HandwrittenPage.rows.filter { it <= 9 }).first)

    private fun assertNoLineIsCut(c: CanvasEditorController) {
        openGraph(c, "x")
        val slot = c.slots[0]
        val rows = c.graphs.session!!.run { runBlocking { c.inkRows(slot, originX, originY) } }
        assertTrue("$rows", rows.size > 1)
        val bars = c.graphDesk.taken!![0].bottom
        val end = c.graphDesk.taken!![1].top
        return rows.count { row ->
            val top = c.toScreenY(slot, row.top)
            val bottom = c.toScreenY(slot, row.bottom)
            assertTrue("the line from $top to $bottom is not cut by the pills that end at $bars", bottom <= bars + 1 || top >= bars - 1)
            assertTrue("nor by the keyboard at $end", bottom <= end + 1)
            top >= bars - 1
        }
    }

    /** One thing with every Back, the uppermost first; a gesture that is taken back closes nothing. */
    @Test
    fun backClosesTheUnitsThenTheKeyboardAndOnlyThenThePanel() {
        val (c, _) = openWritten(which = listOf(1))
        tapKey("Seiten")
        rest()
        openGraph(c, "x")
        tapKey("Einheiten")
        rest()
        assertTrue(c.graphs.session!!.typesUnits)
        fun back(way: OnBackPressedDispatcher.() -> Unit) {
            compose.runOnUiThread { compose.activity.onBackPressedDispatcher.way() }
            rest()
        }
        back { onBackPressed() }
        assertFalse("first the units", c.graphs.session!!.typesUnits)
        val at = keyboard()
        back { dispatchOnBackStarted(BackEventCompat(0f, 400f, 0f, BackEventCompat.EDGE_LEFT)) }
        back { dispatchOnBackProgressed(BackEventCompat(200f, 400f, .9f, BackEventCompat.EDGE_LEFT)) }
        back { dispatchOnBackCancelled() }
        assertEquals("he has thought better of it", "x" to at, formula(c) to keyboard())
        back { onBackPressed() }
        assertNull("then the keyboard", c.graphs.session)
        assertNull(keyboard())
        assertEquals("the panel is there", 1, places(hasScrollAction()).count { it.left > compose.activity.window.decorView.width / 2 })
        back { onBackPressed() }
        assertEquals("and then that", 0, places(hasScrollAction()).count { it.left > compose.activity.window.decorView.width / 2 })
        assertTrue("the notebook is open", !compose.activity.isFinishing && left().controller === c)
    }

    /** Nothing that is not seen lies over the page beside it. */
    @Test
    @Config(qualifiers = UPRIGHT)
    fun thePenWritesCloseAboveIt() {
        val c = open()
        openGraph(c, "x")
        val y = keyboard()!!.top - 30 * dp
        val handle = c.graphs.guest!!.nodes[AxisEnd.BOTTOM.ordinal]
        val from = generateSequence(20 * dp) { it + 64 * dp }.takeWhile { it < c.viewport.width - 60 * dp }.filter { abs(it - handle.x) > 48 * dp }.toList()
        for (x in from) pen(left(), x, y, x + 30 * dp, y - 4 * dp)
        rest()
        assertEquals("from $from at $y", from.size, strokes(c))
    }

    // ---------------------------------------------------------------- how it comes and goes

    /**
     * From the frame of the tap on it rises with the time and the curve of the keyboard of the system; what
     * stands above it goes along, and the tools are gone before it reaches them. No frame composes the
     * window or lays it out: it was done once, when all of it began.
     */
    @Test
    fun itComesOverAWindowThatIsLaidOutOnce() {
        val c = open()
        tapKey("Seiten")
        rest()
        val scale = c.viewport.scale
        begin(c)
        val slot = c.slots[0]
        val origin = c.graphs.session!!.originY
        val seen = mutableListOf<Float>()
        val laid = mutableListOf<Int>()
        var page = 0
        val ran = Compositions.during {
            c.host!!.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> page++ }
            compose.activity.window.decorView.viewTreeObserver.addOnGlobalLayoutListener { laid += seen.size }
            repeat(14) {
                frame()
                seen += c.toScreenY(slot, origin)
            }
        }
        assertEquals("$ran", 0, ran.of(SHELL))
        assertEquals("the page is not laid out on its way", 0, page)
        assertTrue("the window at most once, when what has faded is taken away: $laid", laid.size <= 1)
        assertTrue("the page glides from the first frame on: $seen", c.viewport.scale != scale && seen.distinct().size > 8)
        end()
        assertEquals("a key works", "x", c.also { type("x") }.let(::formula))
    }

    /** Who knows where a key will be need not wait for it: it writes from the first frame on. */
    @Test
    fun aKeyThatIsTappedWhereItWillBeWritesWhileTheKeyboardStillComes() {
        val c = open()
        openGraph(c)
        fun key() = place(hasContentDescription("x") and hasClickAction()).center
        val at = key()
        tapKey("Abbrechen")
        rest()
        begin(c)
        frame()
        val from = SystemClock.uptimeMillis()
        fun touch(action: Int) {
            val event = MotionEvent.obtain(from, SystemClock.uptimeMillis(), action, at.x, at.y, 0)
            compose.activity.window.decorView.dispatchTouchEvent(event)
            event.recycle()
            frame()
        }
        touch(MotionEvent.ACTION_DOWN)
        touch(MotionEvent.ACTION_UP)
        assertEquals("three frames after it began to come", "x", formula(c))
        end()
        assertEquals("it is where it was", at, key())
    }

    /** What is typed and what is pulled composes the keyboard and the page, never the window around them. */
    @Test
    fun typingAndPullingComposeNothingOfTheWindow() {
        val c = open()
        openGraph(c)
        val typed = Compositions.during {
            compose.runOnUiThread { c.graphs.session!!.press("a x² − 3") }
            rest()
        }
        assertEquals("$typed", 0, typed.of(SHELL))
        val (x, y) = c.knob('a')
        val pulled = Compositions.during {
            finger(left(), x, y, x + 60, y)
            rest()
        }
        assertTrue("it was pulled", c.graphs.session!!.sliders.single().value.value > 1.0)
        assertEquals("$pulled", 0, pulled.of(SHELL))
    }

    // ---------------------------------------------------------------- undo, and the keyboard of the system

    /** One row of steps, whatever took them: a key, a knob on the page, the pen. */
    @Test
    fun typedPulledWrittenPulledAreFourStepsBack() {
        val c = open()
        openGraph(c)
        fun pull(dp: Float) {
            val (x, y) = c.knob('a')
            finger(left(), x, y, x + dp * this.dp, y)
            rest()
            pause()
        }
        fun state() = Triple(formula(c), c.graphs.session!!.sliders.singleOrNull()?.value?.term, strokes(c))
        fun undo() = tapKey("Rückgängig").also { rest() }
        compose.runOnUiThread { c.graphs.session!!.press("a") }
        rest()
        val typed = state()
        pull(40f)
        val pulled = state()
        val (x, y) = c.toScreenX(c.slots[0], 60f) to c.graphDesk.taken!![0].bottom + 60f
        pen(left(), x, y, x + 200f, y + 4f)
        rest()
        pause()
        val written = state()
        pull(-80f)
        assertEquals(listOf(0, 0, 1), listOf(typed.third, pulled.third, written.third))
        assertFalse(pulled.second == typed.second || state().second == written.second)
        undo()
        assertEquals("the second pull", written, state())
        undo()
        assertEquals("the line of the pen", pulled, state())
        undo()
        assertEquals("the first pull", typed, state())
        undo()
        assertEquals("the letter", "", formula(c))
        assertTrue("it is still there", c.graphs.session != null)
    }

    /** Something is typed in a text field of this window: the keyboard of the system takes the place and gives it back, and the page lies still. */
    @Test
    fun theKeyboardOfTheSystemTakesItsPlaceAndGivesItBack() {
        val c = open()
        openGraph(c, "0,5x")
        val session = c.graphs.session
        fun where() = c.viewport.run { listOf(scale, tx, ty) }
        val lay = where()
        for (height in listOf(420, 300)) {
            imeIs((height * dp).toInt())
            assertTrue("it is still being built", c.graphs.session === session)
            assertEquals("below a keyboard $height dp high", lay, where())
        }
        imeIs(0)
        assertEquals("and without it", lay, where())
        assertEquals("0,5x", formula(c))
        type("2")
        assertEquals("one types on", "0,5x2", formula(c))
    }

    // ---------------------------------------------------------------- a real keyboard

    /** It has keys of its own, so only the row with the line is there, until a finger wants the others. */
    @Test
    @Config(qualifiers = "$WINDOW-keysexposed-qwerty")
    fun besideARealKeyboardOnlyTheLineIsThere() {
        val c = open()
        openGraph(c, "0,5x")
        assertEquals(104 * dp, keyboard()!!.height, 1f)
        assertTrue(places(hasContentDescription("Sinus")).isEmpty())
        val scale = c.viewport.scale
        compose.runOnUiThread { c.graphs.session!!.addFunction() }
        rest()
        assertEquals("80 dp for a second line", 184 * dp, keyboard()!!.height, 1f)
        val line = keyboard()!!.let { Offset(120 * dp, it.top + 40 * dp) }
        contact(line.x, line.y, 0f, FINGER)
        rest()
        assertEquals("a finger on the lines brings the keys", 344 * dp, keyboard()!!.height, 1f)
        assertTrue("and the page is smaller beside them", c.viewport.scale < scale)
    }

    private companion object {
        const val SHELL = "feature.editor.EditorScaffold"
        const val FRAME = 16L
    }
}
