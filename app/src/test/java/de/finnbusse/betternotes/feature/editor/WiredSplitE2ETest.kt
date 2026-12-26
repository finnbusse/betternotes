package de.finnbusse.betternotes.feature.editor

import android.view.MotionEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.CanvasHostView
import de.finnbusse.betternotes.feature.editor.canvas.differentPixels
import de.finnbusse.betternotes.feature.editor.canvas.saveForInspection
import de.finnbusse.betternotes.feature.editor.chrome.PillRoom
import de.finnbusse.betternotes.feature.editor.graph.GraphSession.Companion.CENTIMETRE
import de.finnbusse.betternotes.feature.editor.graph.PlotArea
import de.finnbusse.betternotes.feature.editor.graph.UPRIGHT
import de.finnbusse.betternotes.feature.editor.graph.press
import de.finnbusse.betternotes.testing.HandwrittenPage
import de.finnbusse.betternotes.testing.HandwrittenPage.STEP
import de.finnbusse.betternotes.testing.HandwrittenPage.line
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

/** The set square, the graph and making room with two notebooks side by side: each half has its own, and there is one keyboard for both. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1280dp-h800dp-land-xhdpi")
internal class WiredSplitE2ETest : WiredEditorBase() {
    private lateinit var split: SplitViewState
    private var route by mutableStateOf("")

    /** The editor as the app hosts it, with two notebooks: another one of the two is followed when the first is closed. */
    private fun host(second: String = b.id) {
        split = SplitViewState(second)
        route = a.id
        show(split) {
            EditorScreen(route, null, onBack = {}, onSwitchDocument = { switched += it; route = it }, split = split)
        }
        rest()
    }

    /** px of the window: where [view] is. */
    private fun place(view: CanvasHostView): Rect {
        val at = IntArray(2).also(view::getLocationInWindow)
        return Rect(at[0].toFloat(), at[1].toFloat(), (at[0] + view.width).toFloat(), (at[1] + view.height).toFloat())
    }

    /** A half is the active one once it was touched. */
    private fun activate(view: CanvasHostView) {
        val second = view === right()
        if (split.secondActive == second) return
        pause()
        val y = view.height * 0.6f
        finger(view, view.width / 2f, y, view.width / 2f, y - 40f)
        waitUntil(message = "the half is active") { split.secondActive == second }
        rest()
        pause()
    }

    private fun keyboard() = compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Formeltastatur"))

    /** The keyboard, in px of the window. */
    private fun keyboardPlace(): Rect = keyboard().fetchSemanticsNode().boundsInWindow

    /** The axes from end to end, in px of the window. */
    private fun axes(view: CanvasHostView): Rect {
        val c = view.controller
        val s = c.graphs.session!!
        val slot = c.slot(c.graphs.pageId!!)!!
        val area = PlotArea.of(s.originX, s.originY, s.tickX, s.tickY, s.range)
        return Rect(c.toScreenX(slot, area.left), c.toScreenY(slot, area.top), c.toScreenX(slot, area.right), c.toScreenY(slot, area.bottom)).translate(place(view).topLeft)
    }

    private fun assertSame(what: String, wanted: Rect, seen: Rect) =
        assertTrue("$what: $wanted, $seen", listOf(wanted.left - seen.left, wanted.top - seen.top, wanted.right - seen.right, wanted.bottom - seen.bottom).all { abs(it) < 1.5f })

    // ---------------------------------------------------------------- the glass

    @Test
    fun theGlassLiesInBothHalvesAndThePillOfEachStaysInItsHalf() {
        setUp()
        host()
        for (view in listOf(left(), right())) {
            activate(view)
            laySetSquare(view.controller)
        }
        val (one, other) = canvases().map { it.controller }
        assertNotSame(one.setSquare.square, other.setSquare.square)
        capture("glass_in_both")

        for ((mine, theirs) in listOf(left() to right(), right() to left())) {
            val c = mine.controller
            val still = theirs.controller.setSquare.square!!.pose.copyOf()
            // the glass is pushed to the divider first, where its pill would have room only in the other half
            val towards = if (mine === left()) mine.width * 0.9f else mine.width * 0.1f
            val (x, y) = c.onGlass(0f, 20f)
            finger(mine, x, y, towards, y)
            rest()
            pause()
            assertTrue("still there", c.setSquare.isOn)
            val beside = seen(theirs, Rect(0f, 0f, theirs.width.toFloat(), theirs.height.toFloat()))
            // two fingers turn it and stay
            val (x0, y0) = c.onGlass(-20f, 15f)
            val (x1, y1) = c.onGlass(20f, 15f)
            fun Pair<Float, Float>.inside() = first.coerceIn(4f, mine.width - 4f) to second
            val from = (x0 to y0).inside()
            val to = (x1 to y1).inside()
            hand.touch(mine, 0, FINGER, from.first, from.second)
            hand.touch(mine, 1, FINGER, to.first, to.second)
            for (i in 1..12) hand.slide(mine, 0 to (from.first to from.second + 6f * i), 1 to (to.first to to.second - 6f * i))
            compose.waitForIdle()
            assertTrue("the pill says the angle", c.pill.isShown)
            assertFalse("and only here", theirs.controller.pill.isShown)
            val whole = Rect(0f, 0f, mine.width.toFloat(), mine.height.toFloat())
            val room = PillRoom(whole, c.pillObstacles(), Density(c.density))
            val size = IntSize((72 * c.density).toInt(), (36 * c.density).toInt())
            val at = c.pill.place!!.at(size, room)
            assertTrue("$at in $whole", at.x >= 0f && at.x + size.width <= whole.right && at.y >= 0f && at.y + size.height <= whole.bottom)
            capture(if (mine === left()) "glass_turned_left" else "glass_turned_right")
            val now = seen(theirs, Rect(0f, 0f, theirs.width.toFloat(), theirs.height.toFloat()))
            val d = differentPixels(beside, now, 24)
            if (d != 0) {
                saveForInspection(beside, "split_beside")
                saveForInspection(now, "split_now")
            }
            assertEquals("nothing of it in the other half", 0, d)
            hand.lift(1)
            hand.lift(0)
            rest()
            pause()
            assertEquals("the other glass lies still", still.toList(), theirs.controller.setSquare.square!!.pose.toList())
        }
    }

    // ---------------------------------------------------------------- the keyboard

    private fun assertClear(what: String, view: CanvasHostView) {
        val axes = axes(view)
        val keyboard = keyboardPlace()
        assertFalse("$what: the axes $axes lie below the keyboard $keyboard", axes.overlaps(keyboard))
        val handles = view.controller.graphs.guest!!.nodes
        for (taken in view.controller.graphDesk.taken!!) assertTrue("$what: a handle lies below $taken", handles.none { taken.contains(Offset(it.x, it.y)) })
        val half = place(view)
        assertTrue("$what: all of the axes $axes is in its half $half", axes.left >= half.left && axes.right <= half.right && axes.top >= half.top && axes.bottom <= half.bottom)
    }

    private fun theDividerIsDragged(from: () -> CanvasHostView) {
        setUp()
        host()
        activate(from())
        val c = from().controller
        openGraph(c, "0,5x")
        val place = keyboardPlace()
        val window = compose.activity.window.decorView
        assertEquals("over the whole width of the window", window.width.toFloat(), place.width, 1f)
        assertClear("at first", from())
        val gap = place(right()).left
        for ((name, by) in listOf("third" to -200f, "two_thirds" to 400f, "half" to -200f)) {
            drag(by * c.density)
            var at = Float.NaN
            waitUntil(message = "the divider has settled") {
                compose.waitForIdle()
                val now = place(right()).left
                (now == at).also { at = now }
            }
            val far = 100f * c.density
            assertTrue("$name: from $gap to $at", if (name == "third") at < gap - far else if (name == "two_thirds") at > gap + far else abs(at - gap) < 1.5f)
            pause()
            rest()
            assertSame("$name: the keyboard stays", place, keyboardPlace())
            assertClear(name, from())
            capture("divider_${if (c === left().controller) "left" else "right"}_$name")
        }
        assertEquals("what was typed is there", "0,5x", term(c))
    }

    @Test
    fun theDividerIsDraggedWithAGraphInTheLeftHalf() = theDividerIsDragged { left() }

    @Test
    fun theDividerIsDraggedWithAGraphInTheRightHalf() = theDividerIsDragged { right() }

    /** One above the other the lower half has only what the keyboard leaves of it; the graph is seen beside the task in both. */
    @Test
    @Config(qualifiers = UPRIGHT)
    fun inAWindowThatStandsTheGraphIsSeenInBothHalves() {
        setUp()
        host()
        for ((name, view) in listOf<Pair<String, () -> CanvasHostView>>("upper" to ::left, "lower" to ::right)) {
            activate(view())
            val c = view().controller
            val was = place(view())
            val lay = c.viewport.run { listOf(scale, tx, ty) }
            openGraph(c, "0,5x")
            pause()
            rest()
            capture("stacked_$name")
            assertClear(name, view())
            tapKey("Abbrechen")
            rest()
            pause()
            rest()
            assertSame("$name: the half is as large as before", was, place(view()))
            val lies = c.viewport.run { listOf(scale, tx, ty) }
            assertTrue("$name: and the page lies where it lay: $lay, $lies", lay.indices.all { abs(lay[it] - lies[it]) < 0.01f })
        }
    }

    @Test
    fun theKeyboardLiesAboveTheOtherHalfWhereOneWritesOn() {
        setUp()
        host()
        activate(left())
        val c = left().controller
        val other = right()
        openGraph(c, "0,5x")
        val keyboard = keyboardPlace()
        val half = place(other)
        val lay = other.controller.viewport.run { listOf(scale, tx, ty) }
        // above the keyboard, which lies over both halves
        pen(other, 60f, 300f, 200f, 380f)
        rest()
        assertEquals(1, strokes(other.controller))
        assertTrue("that half is the active one", split.secondActive)
        assertEquals("and its page lies still", lay, other.controller.viewport.run { listOf(scale, tx, ty) })
        assertSame("the keyboard stays", keyboard, keyboardPlace())
        // where the keyboard is the pen types and leaves nothing on the page below
        val x = keyboard.center.x - half.left
        pen(other, x, keyboard.top + 40f, x, keyboard.bottom - 30f)
        rest()
        assertEquals("nothing goes through the keyboard", 1, strokes(other.controller))
        // the keyboard still belongs to it
        type("x")
        rest()
        assertTrue("${term(c)}", term(c)!!.count { it == 'x' } == 2)
        // a step back is one of the half he writes in, not of the graph
        compose.onNodeWithContentDescription("Rückgängig").performClick()
        rest()
        assertEquals(0, strokes(other.controller))
        assertTrue(c.graphs.session != null)
        tapKey("Fertig")
        rest()
        assertTrue("it is on the page it was made for", strokes(c) > 10)
        assertEquals(0, everything(other.controller))
        assertEquals(listOf(true, false), listOf(c.history.canUndo, other.controller.history.canUndo))
    }

    // ---------------------------------------------------------------- a half is closed

    /** The graph is offered in the notebook that is left, as when another tab was chosen. */
    private fun assertGone(kept: CanvasEditorController, closed: String) {
        waitForCanvases(1)
        rest()
        assertTrue("the other one stays as it is", canvases().single().controller.docId == kept.docId)
        keyboard().assertDoesNotExist()
        awaitNode(hasText("Graph verworfen"))
        val page = runBlocking { app.pages.getFirstPage(closed)!!.id }
        runBlocking { app.pageStore.flushAll() }
        assertEquals("nothing was written", emptyList<Any>(), app.files.pageFiles(closed, page).filter { it.length() > 0L && ink(it.path) > 0 })
        // and it can be gone on with
        val c = canvases().single().controller
        openGraph(c, "x")
        tapKey("Fertig")
        rest()
        assertTrue(strokes(c) > 10)
    }

    private fun ink(path: String): Int {
        val page = NativeEngine.pageOpen(path)
        return NativeEngine.pageElementCount(page, NativeEngine.KIND_ALL).also { NativeEngine.pageClose(page) }
    }

    @Test
    fun theRightHalfIsClosedWithItsGraph() {
        setUp()
        host()
        activate(right())
        openGraph(right().controller, "0,5x")
        val kept = left().controller
        drag(compose.activity.window.decorView.width * 0.6f)
        assertGone(kept, closed = b.id)
    }

    @Test
    fun theLeftHalfIsClosedWithItsGraph() {
        setUp()
        host()
        activate(left())
        openGraph(left().controller, "0,5x")
        val kept = right().controller
        drag(-compose.activity.window.decorView.width * 0.6f)
        assertGone(kept, closed = a.id)
    }

    @Test
    fun theHalfBesideTheGraphIsClosed() {
        setUp()
        host()
        activate(left())
        val c = left().controller
        openGraph(c, "0,5x")
        val keyboard = keyboardPlace()
        drag(compose.activity.window.decorView.width * 0.6f)
        waitForCanvases(1)
        pause()
        rest()
        assertTrue("the graph is still there", canvases().single().controller === c && c.graphs.session != null)
        assertSame("the keyboard stays", keyboard, keyboardPlace())
        capture("half_beside_closed")
        assertClear("alone", canvases().single())
        tapKey("Fertig")
        rest()
        assertTrue(strokes(c) > 10)
        assertEquals("the keyboard is gone", c.viewport.width / 2f, middle(c), 1f)
        assertFalse(c.viewport.isOutOfBounds())

        // moved by hand it stays where it is
        openGraph(c, "x")
        pause()
        val view = canvases().single()
        // on the paper beside the axes, which lie below the first ones
        val session = c.graphs.session!!
        val left = PlotArea.of(session.originX, session.originY, session.tickX, session.tickY, session.range).left - 50f
        val lay = c.viewport.ty
        val x = c.toScreenX(c.slots[0], left)
        val y = c.toScreenY(c.slots[0], session.originY)
        // upwards: the notebook lies at its beginning, as it did beside the other one
        finger(view, x, y, x - 200f, y - 200f)
        rest()
        pause()
        val height = c.viewport.ty
        assertTrue("the page was moved: from $lay to $height", lay - height > 100f)
        tapKey("Abbrechen")
        rest()
        val reach = FloatArray(2).also { c.viewport.tyRange(c.viewport.scale, it) }
        assertEquals("as far up as the notebook goes without a keyboard", height.coerceAtLeast(reach[0]), c.viewport.ty, 1f)
        assertEquals(c.viewport.width / 2f, middle(c), 1f)
    }

    /** The middle of the page from side to side, px of the canvas. */
    private fun middle(c: CanvasEditorController) = c.toScreenX(c.slots[0], c.slots[0].entity.width / 2f)

    // ---------------------------------------------------------------- the same notebook twice

    @Test
    fun roomMadeOnTheLeftMovesThePageOnTheRight() {
        setUp()
        val rows = writtenNotebook(3, HandwrittenPage.rows.filter { it < 26 })
        split = SplitViewState(a.id, secondActive = false)
        show(split)
        rest()
        val c = left().controller
        val other = right().controller
        for (each in listOf(c, other)) each.view(0, line(4), scale = 0.9f)
        val before = draw(other)
        val lower = rows.filterKeys { it >= 7 }.values.flatMap { it.asList() }.toLongArray()
        val was = bounds(page(c).handle, lower)

        openRoom(c, line(6) + 7.8f)
        pullRoom(c, 2 * STEP, lift = false)
        rest()
        capture("room_in_both_pulled")
        assertEquals("while it is pulled the other half shows the page as it is", 0, differentPixels(before, draw(other), 8))
        hand.send(left(), MotionEvent.ACTION_UP, FINGER, c.makeRoom.grip.x to c.makeRoom.grip.y)
        rest()
        assertEquals(was[1] + 2 * STEP, bounds(page(c).handle, lower)[1], 0.01f)
        compose.runOnUiThread { c.makeRoom.close(atOnce = true) }
        rest()
        capture("room_in_both")
        val after = draw(other)
        assertTrue("the ink has moved there too", differentPixels(before, after, 60) > 2_000)
        assertEquals("both show the same page", 0, differentPixels(draw(c), after, 8))

        // undo in the half that has only looked on
        compose.runOnUiThread { other.undo() }
        rest()
        assertEquals("as it was", 0, differentPixels(before, draw(other), 8))
        assertEquals(0, differentPixels(before, draw(c), 8))
        assertFalse(c.history.canUndo)
    }

    // ---------------------------------------------------------------- the line of one half and a graph in the other

    /** The notebook in both halves, three lines at its beginning and one at its end. */
    private fun twice(): Pair<CanvasEditorController, CanvasEditorController> {
        setUp()
        writtenNotebook(2, listOf(1, 3, 26))
        host(a.id)
        return left().controller to right().controller
    }

    /** What is not ink yet does not go with the writing, whichever half it is in: the line that waits above it goes. */
    @Test
    fun theLineOfOneHalfGoesWhenAGraphComesInTheOther() {
        val (one, two) = twice()
        activate(left())
        openRoom(one, line(3) + 7.8f)
        activate(right())
        assertTrue("it waits while one only looks at the other half", one.makeRoom.grip.isShown)
        openGraph(two, "0,5x")
        capture("line_beside_a_new_graph")
        assertFalse(one.makeRoom.grip.isShown)
    }

    /** The other way round: the menu with the gap is open, and the graph comes before the line does. */
    @Test
    fun aGapThatWasFoundBeforeTheGraphIsNoneAnyMore() {
        val (one, two) = twice()
        one.makeRoom.look(one.toScreenX(one.slots[0], 330f), one.toScreenY(one.slots[0], line(3) + 7.8f))
        waitUntil(message = "the gap") { one.makeRoom.canOpen }
        activate(right())
        openGraph(two, "0,5x")
        assertFalse(compose.runOnUiThread { one.makeRoom.open() })
        rest()
        assertFalse(one.makeRoom.grip.isShown)
    }

    /** A pull would take the ink of the open graph from under it, and what was typed with it. */
    @Test
    fun theLineOfOneHalfGoesWhenAFinishedGraphIsOpenedInTheOther() {
        val (one, two) = twice()
        val cm = CENTIMETRE
        val x = 300f
        val y = line(14)
        val spec = "origin $x $y\nticks $cm $cm\nunits 1 1\narea ${x - 3 * cm} ${y - 3 * cm} ${x + 3 * cm} ${y + 3 * cm}\naxes ff1f1f1f 0.95\ngraph ff1b4fd8 1.9 solid x^(2)-2\n"
        compose.runOnUiThread {
            val dirty = FloatArray(4)
            assertTrue(NativeEngine.plotCommit(page(one).handle, spec, 1L, dirty) > 0)
            one.applied(one.slots[0], dirty, 1)
        }
        rest()
        activate(left())
        openRoom(one, line(3) + 7.8f)
        activate(right())
        val at = two.toScreenX(two.slots[0], x) to two.toScreenY(two.slots[0], y + 2 * cm)
        draw(right(), listOf(at, at), FINGER)
        pause()
        rest()
        compose.runOnUiThread { two.graphs.session!!.press("⌫ 1") }
        rest()
        assertFalse(one.makeRoom.grip.isShown)
        tapKey("Fertig")
        rest()
        val text = NativeEngine.plotAt(page(two).handle, x, y + cm, 8f, FloatArray(11))
        assertTrue("what was typed is ink: $text", text.orEmpty().contains("x^(2)-1"))
    }
}
