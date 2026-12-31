package de.finnbusse.betternotes.feature.welcome

import android.animation.ValueAnimator
import android.os.Looper
import android.view.accessibility.AccessibilityManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.AccentColor
import de.finnbusse.betternotes.core.model.PenStyle
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.core.model.ToolState
import de.finnbusse.betternotes.feature.editor.EditorScreen
import de.finnbusse.betternotes.feature.editor.SplitViewState
import de.finnbusse.betternotes.feature.editor.WiredEditorBase
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.PenHand
import de.finnbusse.betternotes.feature.editor.canvas.Pt
import de.finnbusse.betternotes.feature.editor.canvas.configure
import de.finnbusse.betternotes.feature.editor.canvas.glassMmPerPt
import de.finnbusse.betternotes.feature.editor.canvas.trace
import de.finnbusse.betternotes.testing.Compositions
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.HandLettering
import de.finnbusse.betternotes.testing.TestApp
import java.time.Duration
import kotlinx.coroutines.runBlocking
import org.junit.After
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

/** The tour in the real editor: the pen writes on the real page, and the card is read as it stands there. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
internal class WelcomeTourTest : WiredEditorBase() {
    private var gone = 0
    private var isOpen by mutableStateOf(true)
    private val c: CanvasEditorController get() = left().controller

    @After
    fun animationsAreBack() = animate(1f)

    private fun animate(scale: Float) {
        ValueAnimator::class.java.getMethod("setDurationScale", Float::class.javaPrimitiveType).invoke(null, scale)
    }

    // ------------------------------------------------------------------ the hand and the clock

    /** So much time goes by, frame by frame, for the window and for what is composed. */
    private fun time(ms: Long) = repeat((ms / STEP).toInt()) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(STEP))
        compose.mainClock.advanceTimeBy(STEP)
    }

    /** Lets time go by until [until]: some of it happens beside the frames, in the time of the computer. */
    private fun until(what: String, ms: Long = 15_000, until: () -> Boolean) {
        var left = ms
        while (left > 0) {
            if (until()) return
            time(STEP)
            left -= STEP
            Thread.sleep(1)
        }
        assertTrue("$what never came; the card says ${said()}", until())
    }

    private fun start(again: Boolean = false, on: String = "a", pen: Boolean = true, tools: (ToolState) -> ToolState = { it }) {
        setUp()
        configure(app, tools = tools)
        runBlocking { app.settings.update { it.copy(stylusSeen = pen, fingerDrawing = !pen, scratchExplained = false) } }
        app.tour.begin(if (on == "a") a.id else b.id, again)
        show(SplitViewState(), content = { Editor() })
        compose.mainClock.autoAdvance = false
    }

    @Composable
    private fun Editor() {
        if (isOpen) EditorScreen(a.id, null, onBack = { gone++ }, onSwitchDocument = { switched += it })
    }

    private fun way(at: List<Pt>, tool: Int = STYLUS, lift: Boolean = true) =
        draw(left(), at.map { c.toScreenX(c.slots[0], it.x) to c.toScreenY(c.slots[0], it.y) }, tool, lift = lift)

    private fun word(y: Float = Y) {
        for (s in HandLettering.strokes("Hallo", X, y, SIZE)) {
            way(s.xs.indices.map { Pt(s.xs[it], s.ys[it]) })
            time(48)
        }
    }

    private fun scribble(y: Float = Y) {
        // What is scribbled away has been there for a while, by the clock on the wall.
        Thread.sleep(700)
        way(PenHand.scratch(X - 4f, X + HandLettering.width("Hallo", SIZE) + 3f, y - SIZE * 1.7f, y - 1f, glassMmPerPt(c.viewport.scale, c.density)))
    }

    private fun circle() {
        way(PenHand.ellipse(180f, 80f, 250f, 150f), lift = false)
        time(700)
        hand.lift(0)
    }

    private fun encircle(drag: Boolean = true) {
        way(PenHand.ellipse(163f, 64f, 270f, 168f), lift = false)
        time(1_300)
        assertNotNull("the circle in the circle is held", c.selection.value)
        if (drag) {
            val x = c.toScreenX(c.slots[0], 207f)
            val y = c.toScreenY(c.slots[0], 64f)
            for (i in 1..20) hand.slide(left(), 0 to (x + 9f * i to y + 5f * i))
        }
        hand.lift(0)
    }

    /** A finger pulls the page up, first to its end and then further. */
    private fun pull() {
        val x = c.viewport.width / 2f
        val y = c.viewport.height * .8f
        val end = FloatArray(2).also { c.viewport.tyRange(c.viewport.scale, it) }[0]
        fun drag(by: Float) {
            hand.touch(left(), 1, FINGER, x, y)
            for (i in 1..20) { hand.slide(left(), 1 to (x to y - by * i / 20)); time(STEP) }
            repeat(6) { hand.slide(left(), 1 to (x to y - by)); time(STEP) }
            hand.lift(1)
            time(700)
        }
        while (c.viewport.ty - end > 1f) drag(c.viewport.height * .6f)
        drag(180f * c.density)
    }

    // ------------------------------------------------------------------ the card

    private fun isSaid(id: Int) = seenNow(hasText(text(id))).isNotEmpty()
    private fun isAt(n: Int) = seenNow(hasContentDescription(compose.activity.getString(R.string.tour_progress, n, 5))).isNotEmpty()
    private fun isThere() = (1..5).any(::isAt)

    private fun said(): List<String> = listOf(
        R.string.tour_write, R.string.tour_scribble, R.string.tour_shape, R.string.tour_loop, R.string.tour_page, R.string.tour_end,
    ).filter(::isSaid).map { text(it) }

    private fun asks(id: Int) = until("“${text(id)}”") { isSaid(id) }

    private fun press(id: Int) {
        val node = seenNow(hasText(text(id))).first { SemanticsActions.OnClick in it.config }
        compose.runOnUiThread { node.config[SemanticsActions.OnClick].action!!() }
        time(500)
    }

    private fun trashed(id: String) = runBlocking { app.library.getDocument(id)?.trashedAt } != null

    // ------------------------------------------------------------------ the way through

    @Test
    fun allFiveMovesWithThePenAndThenItIsOver() {
        start()
        assertFalse("one looks at the page first", isThere())
        asks(R.string.tour_write)
        assertTrue(isAt(1))
        assertTrue("its own hint about the scribble stays away", app.settings.settings.value.scratchExplained)
        word()
        until("the answer") { seenNow(hasContentDescription(text(R.string.tour_good_1))).isNotEmpty() }
        asks(R.string.tour_scribble)
        assertTrue(isAt(2))
        scribble()
        assertEquals(0, everything(c))
        asks(R.string.tour_shape)
        circle()
        asks(R.string.tour_loop)
        encircle()
        asks(R.string.tour_page)
        assertNull("what was moved is let go", c.selection.value)
        assertEquals(1, everything(c))
        assertTrue(isAt(5))
        pull()
        asks(R.string.tour_end)
        assertEquals(2, c.pages.value.size)
        assertEquals("no bar about what the scribble did", 0, seenNow(hasText(text(R.string.action_undo))).size)
        assertEquals("the tour asks for its end", a.id, app.tour.docId)
        // Whoever writes on needs no button for that.
        time(1_500)
        draw(left(), List(12) { i -> c.viewport.width * .5f + 6f * i to c.viewport.height * .5f + 3f * i })
        until("the end") { app.tour.docId == null }
        until("the card is gone") { said().isEmpty() }
        assertEquals("nobody is sent away from his own notebook", 0, gone)
        assertFalse(trashed(a.id))
    }

    @Test
    fun aFingerThatDrawsGetsANewPageWithTheButton() {
        start(pen = false)
        asks(R.string.tour_write)
        for (s in HandLettering.strokes("Hallo", X, Y, SIZE)) way(s.xs.indices.map { Pt(s.xs[it], s.ys[it]) }, FINGER)
        asks(R.string.tour_scribble)
        Thread.sleep(700)
        way(PenHand.scratch(X - 4f, X + HandLettering.width("Hallo", SIZE) + 3f, Y - SIZE * 1.7f, Y - 1f, glassMmPerPt(c.viewport.scale, c.density)), FINGER)
        asks(R.string.tour_shape)
        way(PenHand.ellipse(180f, 80f, 250f, 150f), FINGER, lift = false)
        time(700)
        hand.lift(0)
        asks(R.string.tour_loop)
        way(PenHand.ellipse(163f, 64f, 270f, 168f), FINGER, lift = false)
        time(1_300)
        hand.slide(left(), 0 to (c.toScreenX(c.slots[0], 260f) to c.toScreenY(c.slots[0], 110f)))
        hand.slide(left(), 0 to (c.toScreenX(c.slots[0], 280f) to c.toScreenY(c.slots[0], 130f)))
        hand.lift(0)
        asks(R.string.tour_page_button)
        val plus = seenNow(hasContentDescription(text(R.string.editor_insert))).single()
        compose.runOnUiThread { plus.config[SemanticsActions.OnClick].action!!() }
        time(500)
        press(R.string.editor_insert_page)
        asks(R.string.tour_end)
    }

    @Test
    fun theLassoIsAsGoodForMovingSomething() {
        start()
        asks(R.string.tour_write)
        word()
        asks(R.string.tour_scribble)
        scribble()
        asks(R.string.tour_shape)
        circle()
        asks(R.string.tour_loop)
        compose.runOnUiThread { c.selectTool(Tool.LASSO) }
        time(200)
        way(PenHand.ellipse(163f, 64f, 270f, 168f))
        time(400)
        assertNotNull(c.selection.value)
        assertTrue("to hold it is only half of it", isSaid(R.string.tour_loop))
        way(trace(215f, 115f, 260f, 160f))
        asks(R.string.tour_page)
    }

    @Test
    fun whereNothingIsLeftToScribbleOverAWordIsAskedFor() {
        start()
        asks(R.string.tour_write)
        word()
        asks(R.string.tour_scribble)
        repeat(HandLettering.strokes("Hallo", X, Y, SIZE).size) { compose.runOnUiThread { c.undo() }; time(100) }
        until("the page is empty") { everything(c) == 0 }
        asks(R.string.tour_write)
        assertTrue("that is still the second one", isAt(2))
        word()
        asks(R.string.tour_scribble)
        scribble()
        asks(R.string.tour_shape)
    }

    @Test
    fun aPencilBecomesAPenForTheTour() {
        start(tools = { it.copy(active = Tool.HIGHLIGHTER, penStyle = PenStyle.PENCIL) })
        asks(R.string.tour_write)
        assertEquals(Tool.PEN, c.tools.active)
        assertEquals("a pencil scribbles nothing away", PenStyle.BALLPOINT, c.tools.penStyle)
        press(R.string.tour_skip)
        assertEquals(PenStyle.PENCIL, c.tools.penStyle)
        until("the app may explain the scribble again") { !app.settings.settings.value.scratchExplained }
    }

    // ------------------------------------------------------------------ its end

    @Test
    fun skippingLeavesOnesOwnNotebookWhereItIs() {
        start()
        asks(R.string.tour_write)
        press(R.string.tour_skip)
        assertNull(app.tour.docId)
        time(600)
        assertTrue(said().isEmpty())
        assertEquals(0, gone)
        assertFalse(trashed(a.id))
    }

    @Test
    fun aNotebookForTheTourOnlyGoesIntoTheTrash() {
        start(again = true)
        asks(R.string.tour_write)
        press(R.string.tour_skip)
        assertNull(app.tour.docId)
        assertEquals("back in the library", 1, gone)
        until("the trash") { trashed(a.id) }
        assertFalse(trashed(b.id))
    }

    @Test
    fun leavingTheNotebookEndsItAsWell() {
        start(again = true)
        asks(R.string.tour_write)
        isOpen = false
        until("the end") { app.tour.docId == null }
        until("the trash") { trashed(a.id) }
        assertFalse(trashed(b.id))
    }

    @Test
    fun nothingHappensInAnotherNotebook() {
        start(again = true, on = "b")
        val before = app.settings.settings.value
        time(4_000)
        assertFalse(isThere())
        word()
        time(2_000)
        assertFalse(isThere())
        assertEquals(b.id, app.tour.docId)
        assertEquals(before.scratchExplained, app.settings.settings.value.scratchExplained)
        isOpen = false
        time(1_500)
        assertEquals("whoever leaves another one leaves no tour", b.id, app.tour.docId)
        assertFalse(trashed(a.id) || trashed(b.id))
    }

    @Test
    fun itGoesOnWhereItWasWhenTheSystemHasEndedTheApp() {
        setUp()
        runBlocking { app.settings.update { it.copy(stylusSeen = true, fingerDrawing = false) } }
        app.tour.begin(a.id, isAgain = true)
        val restoration = StateRestorationTester(compose)
        restoration.setContent { TestApp(app, false, AccentColor.INK) { Editor() } }
        waitForCanvases(1)
        compose.mainClock.autoAdvance = false
        asks(R.string.tour_write)
        word()
        asks(R.string.tour_scribble)
        app.tour.end()
        compose.mainClock.autoAdvance = true
        restoration.emulateSavedInstanceStateRestore()
        waitForCanvases(1)
        compose.mainClock.autoAdvance = false
        asks(R.string.tour_scribble)
        assertTrue(isAt(2))
        assertEquals(a.id, app.tour.docId)
        assertTrue(app.tour.isAgain)
    }

    // ------------------------------------------------------------------ for everybody

    @Test
    fun whoHearsTheScreenIsLedThroughWithAButton() {
        val manager = compose.activity.getSystemService(AccessibilityManager::class.java)
        shadowOf(manager).setTouchExplorationEnabled(true)
        try {
            start()
            for (id in listOf(R.string.tour_write, R.string.tour_scribble, R.string.tour_shape, R.string.tour_loop, R.string.tour_page)) {
                // Nothing is on the page: two of them ask for a word first.
                asks(if (id == R.string.tour_scribble || id == R.string.tour_loop) R.string.tour_write else id)
                press(R.string.welcome_next)
            }
            asks(R.string.tour_end)
            press(R.string.tour_end_close)
            assertNull(app.tour.docId)
        } finally {
            shadowOf(manager).setTouchExplorationEnabled(false)
        }
    }

    @Test
    fun theCardIsReadAloudWhenItChanges() {
        start()
        asks(R.string.tour_write)
        val title = seenNow(hasText(text(R.string.tour_write)) and isHeading()).single()
        assertTrue(generateSequence(title.parent) { it.parent }.any { SemanticsProperties.LiveRegion in it.config })
    }

    @Test
    fun withoutAnimationsTheMovesAreRecognisedAllTheSame() {
        animate(0f)
        start()
        asks(R.string.tour_write)
        time(4_000)
        word()
        asks(R.string.tour_scribble)
        time(4_000)
        scribble()
        asks(R.string.tour_shape)
    }

    @Test
    fun neitherThePenNorTheGhostComposesTheTourOrTheShell() {
        start()
        asks(R.string.tour_write)
        word()
        asks(R.string.tour_scribble)
        time(1_000)
        way(trace(300f, 300f, 340f, 320f))
        time(400)
        val pen = Compositions.during {
            for (i in 1..5) {
                way(trace(300f, 300f + 12f * i, 340f, 320f + 12f * i))
                time(200)
            }
        }
        assertStays("the pen", pen)
        assertStays("the ghost", Compositions.during { time(9_000) })
    }

    /** Nothing of the tour and nothing of the shell has been composed. */
    private fun assertStays(what: String, ran: Compositions) {
        assertEquals("$what:\n$ran\n", 0, ran.of("feature.editor.EditorScaffold") + ran.of("feature.editor.EditorScaffold.<anonymous>"))
        assertFalse("$what:\n$ran\n", "feature.welcome" in ran.toString())
    }

    private companion object {
        const val STEP = 16L

        /** Where the word stands (pt), and how large it is. */
        const val X = 150f
        const val Y = 130f
        const val SIZE = 14f
    }
}
