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
import de.finnbusse.betternotes.feature.editor.canvas.PagePull
import de.finnbusse.betternotes.feature.editor.canvas.PenHand
import de.finnbusse.betternotes.feature.editor.canvas.Pt
import de.finnbusse.betternotes.feature.editor.canvas.configure
import de.finnbusse.betternotes.feature.editor.canvas.glassMmPerPt
import de.finnbusse.betternotes.feature.editor.canvas.trace
import de.finnbusse.betternotes.testing.Compositions
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.HandLettering
import de.finnbusse.betternotes.testing.HandwrittenPage
import de.finnbusse.betternotes.testing.RealInk
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.core.data.paper
import de.finnbusse.betternotes.core.model.PaperPattern
import de.finnbusse.betternotes.core.model.pattern
import de.finnbusse.betternotes.feature.welcome.tour.figuresOn
import de.finnbusse.betternotes.feature.welcome.tour.wordsOn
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

    private fun start(again: Boolean = false, on: String = "a", pen: Boolean = true, paper: PaperPattern? = null, signed: Boolean = false, tools: (ToolState) -> ToolState = { it }) {
        setUp()
        if (paper != null) runBlocking { app.pages.updatePaper(app.pages.getPages(a.id).map { it.id }, a.id) { it.paper().with(paper, margin = false) } }
        configure(app, tools = tools)
        if (signed) RealInk.fill(app, a.id, runBlocking { app.pages.getPages(a.id) }.single().id) { HandwrittenPage.write(it, listOf(HandwrittenPage.rows.last())) }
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

    /** A triangle in one stroke, and the pen rests at its end. */
    private fun triangle(tool: Int = STYLUS) {
        way(trace(180f, 80f, 180f, 155f) + trace(180f, 155f, 280f, 155f) + trace(280f, 155f, 181f, 81f), tool, lift = false)
        time(700)
        hand.lift(0)
    }

    /** The corner on the right of the last shape, as it is seen. */
    private fun corner(): Pair<Float, Float> = c.figuresOn(c.slots[0]).first().corners.maxBy { it.x + it.y }.let { it.x to it.y }

    /** Rests on the corner and takes it away with it. */
    private fun holdAndPull(tool: Int = STYLUS) {
        val (x, y) = corner()
        hand.touch(left(), 0, tool, x, y)
        time(1_300)
        for (i in 1..20) { hand.slide(left(), 0 to (x + 3f * i to y + 2f * i)); time(STEP) }
        hand.lift(0)
    }

    /** A finger pulls the slider of the last graph. */
    private fun pullSlider(by: Float = 60f) {
        val knob = c.knobs.spotsOf(c.slots[0]).last { it.isPullable }
        val x = c.toScreenX(c.slots[0], knob.x)
        val y = c.toScreenY(c.slots[0], knob.y)
        assertTrue("the knob can be reached: $x $y in ${c.viewport.width} x ${c.viewport.height}, the card is at ${cardTop()}", y > 0 && x > 0 && x < c.viewport.width && y < cardTop())
        hand.touch(left(), 1, FINGER, x, y)
        time(100)
        for (i in 1..12) { hand.slide(left(), 1 to (x + by * i / 12 to y)); time(STEP) }
        hand.lift(1)
        time(200)
    }

    /** Where the card begins, on the canvas; the end of the window without one. */
    private fun cardTop(): Float = seenNow(hasText(text(R.string.tour_skip))).firstOrNull()?.let { node ->
        generateSequence(node) { it.parent }.first { SemanticsProperties.LiveRegion in it.config }.boundsInRoot.top
    } ?: c.viewport.height.toFloat()

    private fun knobs() = c.knobs.spotsOf(c.slots[0]).size

    /** From the first word to the shape. */
    private fun untilTheShape() {
        asks(R.string.tour_write)
        word()
        asks(R.string.tour_scribble)
        scribble()
        asks(R.string.tour_shape)
    }

    private fun untilTheGraph() {
        untilTheShape()
        triangle()
        asks(R.string.tour_change)
        holdAndPull()
        asks(R.string.tour_graph)
    }

    /** What is typed on the keyboard for formulas, and its button that makes ink of it. */
    private fun typeOwn(term: String) {
        press(R.string.tour_graph_own)
        until("the keyboard") { c.graphs.session != null }
        time(600)
        assertFalse("the card has gone out of its way", isThere())
        compose.runOnUiThread { for (char in term) c.graphs.session!!.type(char) }
        time(600)
        compose.runOnUiThread { c.graphs.insert() }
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
        R.string.tour_write, R.string.tour_scribble, R.string.tour_shape, R.string.tour_change, R.string.tour_graph, R.string.tour_pull, R.string.tour_page,
        R.string.tour_page_button, R.string.tour_end,
    ).filter(::isSaid).map { text(it) }

    private fun asks(id: Int) = until("“${text(id)}”") { isSaid(id) }

    private fun press(id: Int, times: Int = 1) {
        val node = seenNow(hasText(text(id))).first { SemanticsActions.OnClick in it.config }
        compose.runOnUiThread { repeat(times) { node.config[SemanticsActions.OnClick].action!!() } }
        time(500)
    }

    private fun trashed(id: String) = runBlocking { app.library.getDocument(id)?.trashedAt } != null

    // ------------------------------------------------------------------ the way through

    @Test
    fun allFiveStepsWithThePenAndThenItIsOver() {
        start()
        assertFalse("one looks at the page first", isThere())
        asks(R.string.tour_write)
        assertTrue(isAt(1))
        assertTrue("its own hint about the scribble stays away", app.settings.settings.value.scratchExplained)
        word()
        asks(R.string.tour_scribble)
        assertTrue("to write and to scribble away is one step", isAt(1))
        scribble()
        until("the answer") { seenNow(hasContentDescription(text(R.string.tour_good_1))).isNotEmpty() }
        assertEquals(0, everything(c))
        asks(R.string.tour_shape)
        assertTrue(isAt(2))
        triangle()
        asks(R.string.tour_change)
        assertTrue(isAt(3))
        holdAndPull()
        asks(R.string.tour_graph)
        assertTrue(isAt(4))
        assertNull("nothing stays selected", c.selection.value)
        assertEquals(1, everything(c))
        press(R.string.tour_graph_example)
        until("the function") { knobs() == 1 }
        asks(R.string.tour_pull)
        assertTrue("to draw a function and to move it is one step", isAt(4))
        time(1_000)
        pullSlider()
        asks(R.string.tour_page)
        assertTrue(isAt(5))
        pull()
        asks(R.string.tour_end)
        assertEquals(2, c.pages.value.size)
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
        triangle(FINGER)
        asks(R.string.tour_change)
        holdAndPull(FINGER)
        asks(R.string.tour_graph)
        press(R.string.tour_graph_example)
        asks(R.string.tour_pull)
        time(1_000)
        pullSlider()
        asks(R.string.tour_page_button)
        val plus = seenNow(hasContentDescription(text(R.string.editor_insert))).single()
        compose.runOnUiThread { plus.config[SemanticsActions.OnClick].action!!() }
        time(500)
        press(R.string.editor_insert_page)
        asks(R.string.tour_end)
    }

    @Test
    @Config(qualifiers = PHONE)
    fun theWholeWayOnAPhone() {
        start()
        untilTheGraph()
        press(R.string.tour_graph_example)
        asks(R.string.tour_pull)
        time(1_200)
        pullSlider(30f)
        asks(R.string.tour_page)
        // Whoever does it while it is still shown goes on where the page is.
        until("the ghost pulls") { c.input.pull.phase == PagePull.Phase.PULLING && c.input.pull.progress > .5f }
        val y = c.viewport.height * .8f
        hand.touch(left(), 1, FINGER, 300f, y)
        for (i in 1..20) { hand.slide(left(), 1 to (300f to y - 9f * i * c.density)); time(STEP) }
        hand.lift(1)
        asks(R.string.tour_end)
    }

    // ------------------------------------------------------------------ the shape

    @Test
    fun aFingerTapsTheShapeAndPullsACornerAndNoBarLiesOverTheCard() {
        start()
        untilTheShape()
        triangle()
        asks(R.string.tour_change)
        time(1_000)
        val side = c.figuresOn(c.slots[0]).first().corners.sortedBy { it.x }.let { (a, b) -> (a.x + b.x) / 2 to (a.y + b.y) / 2 }
        hand.touch(left(), 1, FINGER, side.first, side.second)
        time(STEP * 3)
        hand.lift(1)
        until("the selection") { c.selection.value != null }
        time(800)
        assertBarIsClear()
        val (x, y) = corner()
        hand.touch(left(), 1, FINGER, x, y)
        // It rests there first, as the card says: no menu comes in between.
        repeat(10) { time(100) }
        for (i in 1..20) { hand.slide(left(), 1 to (x + 3f * i to y + 2f * i)); time(STEP) }
        hand.lift(1)
        asks(R.string.tour_graph)
        assertNull("the shape is let go", c.selection.value)
    }

    /** The bar of the selection and the card are both seen, and neither lies over the other. */
    private fun assertBarIsClear() {
        val bar = seenNow(hasContentDescription(text(R.string.action_duplicate))).first().boundsInRoot
        assertTrue("the bar $bar, the card begins at ${cardTop()}", bar.bottom <= cardTop())
    }

    @Test
    fun theBarOfWhatLiesLowKeepsAwayFromTheCard() {
        start()
        untilTheShape()
        val low = FloatArray(4).also(c.viewport::freeArea)[3] - 150f * c.density
        val x = c.viewport.width / 2f
        way(trace(300f, 100f, 300f, 101f))
        draw(left(), List(20) { x + 9f * it to low + (it % 2) * 6f })
        compose.runOnUiThread { c.selectTool(Tool.LASSO) }
        time(200)
        val around = listOf(x - 40f to low - 40f, x + 220f to low - 40f, x + 220f to low + 50f, x - 40f to low + 50f, x - 40f to low - 40f)
        draw(left(), around.zipWithNext().flatMap { (a, b) -> List(12) { i -> a.first + (b.first - a.first) * i / 12 to a.second + (b.second - a.second) * i / 12 } })
        until("the selection") { c.selection.value != null }
        time(900)
        assertBarIsClear()
    }

    @Test
    @Config(qualifiers = LOW)
    fun whatLiesBelowTheCardComesInSightAndGoesBackAfterwards() {
        start()
        asks(R.string.tour_write)
        word()
        asks(R.string.tour_scribble)
        scribble()
        asks(R.string.tour_shape)
        time(1_000)
        val before = c.viewport.ty
        triangle()
        val low = corner().second
        assertTrue("its lower corners lie below the card: $low, ${cardTop()}", low > cardTop())
        asks(R.string.tour_change)
        until("the page makes way") { !c.animator.isRunning && corner().second < cardTop() }
        holdAndPull()
        asks(R.string.tour_graph)
        until("the page is where it was") { !c.animator.isRunning && kotlin.math.abs(c.viewport.ty - before) < 1f }
        press(R.string.tour_graph_example)
        asks(R.string.tour_pull)
        time(1_500)
        pullSlider(25f)
        asks(R.string.tour_page)
    }

    @Test
    fun aShapeThatWasTakenBackIsAskedForAgain() {
        start()
        untilTheShape()
        triangle()
        asks(R.string.tour_change)
        compose.runOnUiThread { while (everything(c) > 0) c.undo() }
        asks(R.string.tour_shape)
        assertTrue("that is still the third one", isAt(3))
        triangle()
        asks(R.string.tour_change)
        holdAndPull()
        asks(R.string.tour_graph)
    }

    /** The next card speaks of a corner, of lengths and of angles: a circle and a line have none. */
    @Test
    fun aCircleOrALineIsNoTriangle() {
        start()
        untilTheShape()
        way(trace(330f, 100f, 420f, 103f), lift = false)
        time(900)
        hand.lift(0)
        time(400)
        way(List(60) { i -> (2f * Math.PI.toFloat() * i / 58f).let { Pt(380f + 40f * kotlin.math.cos(it), 190f + 40f * kotlin.math.sin(it)) } }, lift = false)
        time(900)
        hand.lift(0)
        until("both are clean") { c.figuresOn(c.slots[0]).size == 2 }
        time(2_500)
        assertEquals(listOf(text(R.string.tour_shape)), said())
        triangle()
        asks(R.string.tour_change)
    }

    // ------------------------------------------------------------------ the pen

    @Test
    fun whoeverHasTriedAnotherToolHasThePenAgainForWhatComesNext() {
        start()
        asks(R.string.tour_write)
        compose.runOnUiThread { c.selectTool(Tool.HIGHLIGHTER) }
        word(260f)
        // there is nothing to scribble away yet
        until("the pen") { c.tools.active == Tool.PEN }
        assertEquals(listOf(text(R.string.tour_write)), said())
        word()
        asks(R.string.tour_scribble)
        until("the card before is gone") { !isSaid(R.string.tour_write) }
        compose.runOnUiThread { c.selectTool(Tool.ERASER) }
        way(PenHand.scratch(X - 4f, X + HandLettering.width("Hallo", SIZE) + 3f, Y - SIZE * 1.7f, Y - 1f, glassMmPerPt(c.viewport.scale, c.density)))
        asks(R.string.tour_write)
        assertEquals("who rubs it out can write again at once", Tool.PEN, c.tools.active)
        compose.runOnUiThread { c.updateTools { it.copy(penStyle = PenStyle.PENCIL) } }
        word()
        asks(R.string.tour_scribble)
        assertEquals("a pencil scribbles nothing away", PenStyle.BALLPOINT, c.tools.penStyle)
        scribble()
        asks(R.string.tour_shape)
        press(R.string.tour_skip)
        assertEquals(PenStyle.PENCIL, c.tools.penStyle)
    }

    @Test
    fun whoeverSeesItAgainHasHisOwnToolAfterwards() {
        start(again = true, tools = { it.copy(active = Tool.HIGHLIGHTER) })
        asks(R.string.tour_write)
        assertEquals(Tool.PEN, c.tools.active)
        isOpen = false
        until("the end") { app.tour.docId == null }
        until("the highlighter") { app.settings.toolState.value.active == Tool.HIGHLIGHTER }
    }

    // ------------------------------------------------------------------ the function

    @Test
    fun aFunctionOfOnesOwnWithALetterHasASliderAsWell() {
        start()
        untilTheGraph()
        typeOwn("ax²")
        asks(R.string.tour_pull)
        time(1_000)
        pullSlider()
        asks(R.string.tour_page)
    }

    @Test
    fun aFunctionWithoutALetterIsEnough() {
        start()
        untilTheGraph()
        typeOwn("x²")
        asks(R.string.tour_page)
        assertEquals(0, knobs())
    }

    @Test
    fun whoeverClosesTheKeyboardIsAskedAgain() {
        start()
        untilTheGraph()
        press(R.string.tour_graph_own)
        until("the keyboard") { c.graphs.session != null }
        time(600)
        assertFalse(isThere())
        compose.runOnUiThread { c.graphs.cancel() }
        asks(R.string.tour_graph)
    }

    @Test
    fun theExampleIsOneStepAndNeedsNothingFromElsewhere() {
        animate(0f)
        start()
        untilTheGraph()
        val before = everything(c)
        press(R.string.tour_graph_example, times = 2)
        until("the function") { knobs() > 0 }
        time(1_000)
        assertEquals("a second tap draws no second one", 1, knobs())
        asks(R.string.tour_pull)
        compose.runOnUiThread { c.undo() }
        time(200)
        assertEquals("one step back takes all of it", before, everything(c))
        asks(R.string.tour_graph)
    }

    // ------------------------------------------------------------------ the paper

    @Test
    fun thePageIsSquaredAndTheNextOneHasThePaperThatWasChosen() {
        start(paper = PaperPattern.LINED)
        untilTheGraph()
        assertEquals(PaperPattern.SQUARED, patterns().first())
        press(R.string.tour_graph_example)
        asks(R.string.tour_pull)
        time(1_000)
        pullSlider()
        asks(R.string.tour_page)
        pull()
        asks(R.string.tour_end)
        until("the paper that was chosen") { patterns() == listOf(PaperPattern.SQUARED, PaperPattern.LINED) }
    }

    @Test
    fun whoeverSkipsItHasThePaperThatWasChosen() {
        start(paper = PaperPattern.LINED)
        asks(R.string.tour_write)
        assertEquals(listOf(PaperPattern.SQUARED), patterns())
        press(R.string.tour_skip)
        until("the paper that was chosen") { patterns() == listOf(PaperPattern.LINED) }
    }

    /** A new page has the paper of the one before: the whole notebook would be squared. */
    @Test
    fun whoeverSkipsItLaterHasThePaperThatWasChosenAsWell() {
        start(paper = PaperPattern.LINED)
        untilTheShape()
        triangle()
        asks(R.string.tour_change)
        assertEquals(listOf(PaperPattern.SQUARED), patterns())
        press(R.string.tour_skip)
        until("the paper that was chosen") { patterns() == listOf(PaperPattern.LINED) }
        assertEquals("the shape stays", 1, everything(c))
        runBlocking { app.pages.addPage(a.id) }
        assertEquals(listOf(PaperPattern.LINED, PaperPattern.LINED), patterns())
    }

    private fun patterns() = runBlocking { app.pages.getPages(a.id).map { it.paper().template.pattern } }

    /** What was there before the tour, a signature, is no word to scribble over. */
    @Test
    fun theSignatureIsLeftAlone() {
        start(signed = true)
        val signature = everything(c)
        assertTrue(signature > 0)
        asks(R.string.tour_write)
        word()
        asks(R.string.tour_scribble)
        compose.runOnUiThread { while (everything(c) > signature) c.undo() }
        asks(R.string.tour_write)
        word()
        asks(R.string.tour_scribble)
        scribble()
        asks(R.string.tour_shape)
        assertEquals(signature, everything(c))
    }

    // ------------------------------------------------------------------ what is left out

    @Test
    fun whereNothingIsLeftToScribbleOverAWordIsAskedFor() {
        start()
        asks(R.string.tour_write)
        word()
        asks(R.string.tour_scribble)
        repeat(HandLettering.strokes("Hallo", X, Y, SIZE).size) { compose.runOnUiThread { c.undo() }; time(100) }
        until("the page is empty") { everything(c) == 0 }
        asks(R.string.tour_write)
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
    fun whoeverSeesItAgainHasItsLastCardAsWellAndGoesFromThere() {
        start(again = true)
        untilTheGraph()
        press(R.string.tour_graph_example)
        asks(R.string.tour_pull)
        time(1_000)
        pullSlider()
        asks(R.string.tour_page)
        pull()
        asks(R.string.tour_end)
        time(3_000)
        assertTrue("it stays until it is closed", isSaid(R.string.tour_end))
        assertEquals(0, gone)
        press(R.string.tour_end_close)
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
        assertTrue(isAt(1))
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
            // Whoever does not want to do the first half of a step is not asked for the second.
            for (id in listOf(R.string.tour_write, R.string.tour_shape, R.string.tour_graph, R.string.tour_page)) {
                asks(id)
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
        const val PHONE = "de-w384dp-h830dp-port-xhdpi"
        const val LOW = "de-w915dp-h412dp-land-hdpi"

        /** Where the word stands (pt), and how large it is. */
        const val X = 150f
        const val Y = 130f
        const val SIZE = 14f
    }
}
