package de.finnbusse.betternotes.feature.editor

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.configure
import de.finnbusse.betternotes.feature.editor.graph.AxisEnd
import de.finnbusse.betternotes.testing.HandwrittenPage
import de.finnbusse.betternotes.testing.HandwrittenPage.STEP
import de.finnbusse.betternotes.feature.editor.graph.GraphSession.Companion.CENTIMETRE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.cos
import kotlin.math.sin

/** Fingers on the set square, on a graph and on the line that makes room, also together with the pen and the hand that holds it. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1280dp-h800dp-land-xhdpi")
internal class WiredFingersE2ETest : WiredEditorBase() {
    private fun CanvasEditorController.pose() = setSquare.square!!.pose.toList()
    private fun CanvasEditorController.sight() = viewport.run { listOf(scale, tx, ty) }

    /** [p] turned by [degrees] about [about], clockwise on the screen. */
    private fun turned(p: Pair<Float, Float>, about: Pair<Float, Float>, degrees: Float): Pair<Float, Float> {
        val r = Math.toRadians(degrees.toDouble())
        val x = p.first - about.first
        val y = p.second - about.second
        return (about.first + x * cos(r) - y * sin(r)).toFloat() to (about.second + x * sin(r) + y * cos(r)).toFloat()
    }

    private infix fun Pair<Float, Float>.by(d: Pair<Float, Float>) = first + d.first to second + d.second

    private fun fingersDraw(on: Boolean) {
        configure(app, { s: AppSettings -> s.copy(stylusSeen = true, fingerChosen = true, fingerDrawing = on, palmRejection = true) })
        waitUntil(message = "the canvas knows it") { left().controller.input.classifier.fingerDraws == on }
    }

    // ---------------------------------------------------------------- two fingers

    @Test
    fun twoFingersTurnTheGlassAndTheOneThatStaysMovesIt() {
        val c = open()
        laySetSquare(c)
        val sight = c.sight()
        val before = c.pose()
        val a = c.onGlass(-40f, 12f)
        val b = c.onGlass(40f, 12f)
        val middle = (a.first + b.first) / 2 to (a.second + b.second) / 2
        hand.touch(left(), 0, FINGER, a.first, a.second)
        hand.touch(left(), 1, FINGER, b.first, b.second)
        for (i in 1..40) hand.slide(left(), 0 to turned(a, middle, i * 1f), 1 to turned(b, middle, i * 1f))
        compose.waitForIdle()
        assertEquals("turned as far as the fingers were", 40f, c.pose()[2], 0.6f)
        hand.lift(0)
        val held = c.pose()
        assertEquals("on a whole degree", held[2], Math.round(held[2]).toFloat(), 0.001f)
        // the second one goes on alone, and the angle stays
        val at = turned(b, middle, 40f)
        for (i in 1..30) hand.slide(left(), 1 to (at by (4f * i to 2f * i)))
        repeat(20) { hand.slide(left(), 1 to (at by (120f to 60f))) }
        hand.lift(1)
        rest()
        val now = c.pose()
        assertEquals(held[2], now[2], 0.001f)
        // the first dp only tell that it means to move
        assertEquals("moved with the finger", 120f / c.viewport.scale, now[0] - held[0], 14f / c.viewport.scale)
        assertEquals(60f / c.viewport.scale, now[1] - held[1], 14f / c.viewport.scale)
        assertEquals("the page has not moved", sight, c.sight())
        assertFalse("and it is no step", c.history.canUndo)
        assertTrue(before != now)
        pause()
        draw(left(), c.along(Edge.LONG, -40f, 40f))
        rest()
        assertStraight("along the turned edge", c, Edge.LONG, ids(page(c).handle).single())
        capture("turned")
    }

    @Test
    fun twoFingersBesideTheGlassZoomThePage() {
        val c = open()
        laySetSquare(c)
        val pose = c.pose()
        val scale = c.viewport.scale
        val a = c.onGlass(-20f, -25f)
        val b = c.onGlass(20f, -25f)
        hand.touch(left(), 0, FINGER, a.first, a.second)
        hand.touch(left(), 1, FINGER, b.first, b.second)
        for (i in 1..30) hand.slide(left(), 0 to (a by (-5f * i to 0f)), 1 to (b by (5f * i to 0f)))
        hand.lift(0)
        hand.lift(1)
        rest()
        assertTrue("${c.viewport.scale} was $scale", c.viewport.scale > scale * 1.2f)
        assertEquals("the glass lies where it lay on the page", pose, c.pose())
        // one finger beside it is on the glass, the other is not: the first one has it
        val on = c.onGlass(0f, 10f)
        hand.touch(left(), 0, FINGER, on.first, on.second)
        hand.touch(left(), 1, FINGER, on.first, on.second + 260f)
        hand.lift(1)
        hand.lift(0)
        rest()
        assertEquals(pose[2], c.pose()[2], 0.6f)
    }

    @Test
    fun twoFingersTapOnTheGlassAndUndoWhileItLiesStill() {
        val c = open()
        laySetSquare(c)
        val pose = c.pose()
        repeat(2) { i -> draw(left(), c.along(Edge.LONG, -30f, 30f, out = 1f + i)) }
        rest()
        assertEquals(2, strokes(c))
        pause()
        tap(2, c)
        assertEquals(1, strokes(c))
        assertEquals(pose, c.pose())
        tap(2, c)
        assertEquals(0, strokes(c))
        assertEquals(pose, c.pose())
        // three of them bring it back, as everywhere
        tap(3, c)
        assertEquals("redo", 1, strokes(c))
        assertEquals(pose, c.pose())
        assertTrue(c.setSquare.isOn)
    }

    /** As the arrow of the pill does: the last thing that was done, whether that was typed or written. */
    @Test
    fun twoFingersTakeBackWhatWasTypedToo() {
        val c = open()
        openGraph(c, "2")
        type("x")
        rest()
        val typed = term(c)
        // on the paper beside the axes
        val paper = c.graphs.session!!.let { c.toScreenX(c.slots[0], it.originX + 8 * CENTIMETRE) to c.toScreenY(c.slots[0], it.originY) }
        tapAt(List(2) { paper.first + 80f * it to paper.second + 12f * it })
        assertEquals("2", term(c))
        tapAt(List(3) { paper.first + 70f * it to paper.second + 12f * it })
        assertEquals("and three do it again", typed, term(c))
        assertEquals("nothing of it is ink", 0, strokes(c))
    }

    /** [n] fingers touch the glass for a moment, none of them quite still. */
    private fun tap(n: Int, c: CanvasEditorController) = tapAt(List(n) { c.onGlass(-30f + 25f * it, 12f + 4f * it) })

    private fun tapAt(at: List<Pair<Float, Float>>) {
        val n = at.size
        for (i in at.indices) hand.touch(left(), i, FINGER, at[i].first, at[i].second)
        hand.slide(left(), *Array(n) { it to (at[it] by (3f to 2f)) })
        for (i in at.indices) hand.lift(i)
        rest()
        pause()
    }

    // ---------------------------------------------------------------- the pen comes

    @Test
    fun theFingerLetsGoOfAHandleWhenThePenComes() = penTakesTheHandle(streams = 1)

    @Test
    fun theFingerLetsGoOfAHandleWhenThePenHasAStreamOfItsOwn() = penTakesTheHandle(streams = 2)

    private fun penTakesTheHandle(streams: Int) {
        val c = open()
        shapes(c)
        click("Koordinatensystem")
        waitUntil(message = "the keyboard") { c.graphs.session != null }
        rest()
        pause()
        val s = c.graphs.session!!
        val range = s.range
        val end = c.graphs.guest!!.nodes[AxisEnd.RIGHT.ordinal]
        val tick = s.tickX * c.viewport.scale
        hand.touch(left(), 0, FINGER, end.x, end.y)
        for (i in 1..20) hand.slide(left(), 0 to (end.x - 2 * tick * i / 20 to end.y))
        compose.waitForIdle()
        assertEquals("it is pulled", range.right - 2, s.range.right)
        val slot = c.slots[0]
        val x = c.toScreenX(slot, s.originX - 1.5f * s.tickX)
        val y = c.toScreenY(slot, s.originY + 2.5f * s.tickY)
        if (streams == 2) hand.cancel()
        draw(left(), List(20) { x + 4f * it to y + if (it % 2 == 0) 0f else 9f }, id = 1) { i ->
            // the finger is still there, and moves with the hand
            if (streams == 1) hand.slide(left(), 0 to (end.x - 2 * tick + i * 6f to end.y))
        }
        if (streams == 1) hand.lift(0)
        rest()
        assertEquals("the pull is taken back", range, s.range)
        val id = ids(page(c).handle).single()
        assertEquals("the pen has written where it was", s.originX - 1.5f * s.tickX, bounds(page(c).handle, longArrayOf(id))[0], 1.5f)
        assertEquals(s, c.graphs.session)
    }

    @Test
    fun theFingerLetsGoOfTheLineThatMakesRoomWhenThePenComes() {
        val (c, rows) = openWritten()
        c.view(0, 0f)
        openRoom(c, HandwrittenPage.line(6) + 7.8f)
        val was = bounds(page(c).handle, rows.getValue(7))[1]
        val grip = c.makeRoom.grip
        val x = grip.x
        val y = grip.y
        hand.touch(left(), 0, FINGER, x, y)
        // less than half a line is no pull at all
        for (i in 1..10) hand.slide(left(), 0 to (x to y + 0.2f * STEP * c.viewport.scale * i / 10))
        val at = c.toScreenX(c.slots[0], 90f) to c.toScreenY(c.slots[0], HandwrittenPage.line(2) + 9f)
        draw(left(), List(20) { at by (6f * it to 0f) }, id = 1)
        hand.lift(0)
        rest()
        assertEquals("the lines lie where they lay", was, bounds(page(c).handle, rows.getValue(7))[1], 0.01f)
        assertEquals("the pen has written", rows.values.sumOf { it.size } + 1, everything(c))
        assertFalse("and the line is gone", c.makeRoom.grip.isShown)
        c.undo()
        rest()
        assertFalse("one step", c.history.canUndo)
    }

    // ---------------------------------------------------------------- the palm

    /** The hand that holds the pen lies on the glass: as a finger, as something wider, as a palm the tablet knows. */
    @Test
    fun thePalmOnTheGlassMovesNothingWhileThePenWritesAlongTheEdge() = palmWhileThePenWrites(fingersDraw = false)

    @Test
    fun norWhenFingersDraw() = palmWhileThePenWrites(fingersDraw = true)

    private fun palmWhileThePenWrites(fingersDraw: Boolean) {
        val c = open()
        fingersDraw(fingersDraw)
        laySetSquare(c)
        val pose = c.pose()
        val sight = c.sight()
        for ((tool, major) in listOf(FINGER to 20f, FINGER to 90f, FINGER to 400f, PALM to 200f)) {
            val before = ids(page(c).handle).toSet()
            val palm = c.onGlass(10f, 30f)
            val second = c.onGlass(20f, 15f)
            val way = c.along(Edge.LONG, -40f, 30f)
            draw(left(), way, id = 0) { i ->
                when (i) {
                    5 -> hand.touch(left(), 1, tool, palm.first, palm.second, major)
                    12 -> hand.touch(left(), 2, tool, second.first, second.second, major)
                    in 13..30 -> hand.slide(left(), 1 to (palm by (3f * i to 2f * i)), 2 to (second by (3f * i to 2f * i)))
                    32 -> hand.lift(2)
                }
            }
            // the pen is off, the hand stays a moment longer and slips
            for (i in 1..10) hand.slide(left(), 1 to (palm by (60f + 5f * i to 60f)))
            hand.lift(1)
            rest()
            val what = "$tool, $major px, fingers draw: $fingersDraw"
            assertEquals(what, pose, c.pose())
            assertEquals(what, sight, c.sight())
            val id = (ids(page(c).handle) - before).single()
            assertStraight(what, c, Edge.LONG, id)
            assertEquals("$what: all of it", 30f, c.against(Edge.LONG, id)[2], 3f)
            pause()
        }
    }

    /** It lies there before the pen comes, and has pushed the glass a little already: then that is taken back. */
    @Test
    fun aPalmThatWasThereFirstGivesTheGlassBack() {
        val c = open()
        laySetSquare(c)
        val pose = c.pose()
        for (streams in 1..2) {
            val palm = c.onGlass(10f, 30f)
            hand.touch(left(), 0, FINGER, palm.first, palm.second, 60f)
            for (i in 1..8) hand.slide(left(), 0 to (palm by (2f * i to 1f * i)))
            if (streams == 2) hand.cancel()
            draw(left(), c.along(Edge.LONG, -30f, 30f), id = 1) { i -> if (streams == 1 && i < 20) hand.slide(left(), 0 to (palm by (16f + 3f * i to 8f))) }
            if (streams == 1) hand.lift(0)
            rest()
            assertEquals("$streams: where it lay before the hand came", pose, c.pose())
            assertEquals("$streams: one line", streams, strokes(c))
            pause()
        }
    }

    /** The pen has the line or an end of the axes, and the hand that holds it lies on the page and slips. */
    @Test
    fun thePenPullsWhileTheHandLiesOnThePage() {
        val (c, rows) = openWritten(which = HandwrittenPage.rows.filter { it < 20 })
        c.view(0, 0f)
        openRoom(c, HandwrittenPage.line(6) + 7.8f)
        val was = bounds(page(c).handle, rows.getValue(7))[1]
        val sight = c.sight()
        fun pull(from: Pair<Float, Float>, way: Pair<Float, Float>, tool: Int, major: Float) {
            val palm = from by (-260f to 180f)
            draw(left(), List(31) { from by (way.first * it / 30 to way.second * it / 30) }) { i ->
                when (i) {
                    4 -> hand.touch(left(), 1, tool, palm.first, palm.second, major)
                    in 5..25 -> hand.slide(left(), 1 to (palm by (3f * i to 4f * i)))
                }
            }
            hand.lift(1)
            rest()
            pause()
        }
        for ((i, palm) in listOf(FINGER to 30f, PALM to 200f).withIndex()) {
            pull(c.makeRoom.grip.x to c.makeRoom.grip.y, 0f to STEP * c.viewport.scale, palm.first, palm.second)
            assertEquals("a line lower each time", was + (i + 1) * STEP, bounds(page(c).handle, rows.getValue(7))[1], 0.1f)
            assertEquals("the page lies still", sight, c.sight())
            assertEquals("nothing is written", rows.values.sumOf { it.size }, everything(c))
        }
        shapes(c)
        click("Koordinatensystem")
        waitUntil(message = "the keyboard") { c.graphs.session != null }
        rest()
        pause()
        val s = c.graphs.session!!
        val view = c.sight()
        val right = s.range.right
        val end = c.graphs.guest!!.nodes[AxisEnd.RIGHT.ordinal].let { it.x to it.y }
        pull(end, -2 * s.tickX * c.viewport.scale to 0f, FINGER, 30f)
        assertEquals("two ticks shorter", right - 2, s.range.right)
        assertEquals("the page lies still", view, c.sight())
        assertEquals("nothing is written", rows.values.sumOf { it.size }, everything(c))
    }

    // ---------------------------------------------------------------- drawing with the finger

    @Test
    fun aFingerDrawsAlongTheEdgeAndTwoMoveTheGlass() {
        val c = open()
        fingersDraw(true)
        laySetSquare(c)
        val pose = c.pose()
        for (edge in Edge.entries) {
            val before = ids(page(c).handle).toSet()
            draw(left(), c.along(edge, -30f, 30f, out = 1.5f, shake = 1f), FINGER)
            rest()
            val id = (ids(page(c).handle) - before).single()
            assertStraight("$edge", c, edge, id)
            assertEquals("$edge: the glass lies still", pose, c.pose())
            pause()
        }
        val sight = c.sight()
        val a = c.onGlass(-40f, 12f)
        val b = c.onGlass(40f, 12f)
        hand.touch(left(), 0, FINGER, a.first, a.second)
        hand.touch(left(), 1, FINGER, b.first, b.second)
        for (i in 1..30) hand.slide(left(), 0 to (a by (3f * i to 2f * i)), 1 to (b by (3f * i to 2f * i)))
        hand.lift(1)
        hand.lift(0)
        rest()
        assertEquals("moved, not drawn", 3, strokes(c))
        assertEquals(90f / c.viewport.scale, c.pose()[0] - pose[0], 5f)
        assertEquals(60f / c.viewport.scale, c.pose()[1] - pose[1], 5f)
        assertEquals("the page has not moved", sight, c.sight())
    }

    // ---------------------------------------------------------------- fast repetition

    /** The switch is tapped as fast as somebody can, and pulled about while it still comes: at the end there is what it says. */
    @Test
    fun theSwitchTappedFastIsRightInTheEnd() {
        val c = open()
        repeat(7) { i ->
            compose.runOnUiThread { c.setSquare.set(i % 2 == 0) }
            if (i % 3 == 0) compose.waitForIdle()
        }
        rest()
        assertTrue(c.setSquare.isOn)
        compose.runOnUiThread { c.setSquare.set(false) }
        rest()
        assertFalse(c.setSquare.isOn)
        assertTrue("there was one glass, and nothing is left of it", c.guests.isEmpty)
    }

    /** Pull after pull, without waiting for the lines to come to rest. */
    @Test
    fun pullAfterPullMovesTheLinesByAllOfThem() {
        val (c, rows) = openWritten(which = HandwrittenPage.rows.filter { it < 20 })
        c.view(0, 0f)
        openRoom(c, HandwrittenPage.line(6) + 7.8f)
        val was = bounds(page(c).handle, rows.getValue(7))[1]
        val above = bounds(page(c).handle, rows.getValue(6))[1]
        repeat(4) {
            val grip = c.makeRoom.grip
            val from = grip.y
            hand.touch(left(), 0, FINGER, grip.x, from)
            for (i in 1..6) hand.slide(left(), 0 to (grip.x to from + STEP * c.viewport.scale * i / 6))
            hand.lift(0)
        }
        rest()
        assertEquals(was + 4 * STEP, bounds(page(c).handle, rows.getValue(7))[1], 0.1f)
        assertEquals(above, bounds(page(c).handle, rows.getValue(6))[1], 0f)
        repeat(4) { c.undo() }
        rest()
        assertEquals(was, bounds(page(c).handle, rows.getValue(7))[1], 0f)
        assertFalse("each pull was one step", c.history.canUndo)
    }

    /** A button that is tapped twice before anything could be drawn does what it does once. */
    @Test
    fun aGraphIsInsertedOnceHoweverOftenThatIsTapped() {
        val c = open()
        fun tapTwice(what: SemanticsMatcher) {
            val act = awaitNode(what).fetchSemanticsNode().let { node -> generateSequence(node) { it.parent }.firstNotNullOf { it.config.getOrNull(SemanticsActions.OnClick)?.action } }
            compose.runOnUiThread { repeat(2) { act() } }
            rest()
        }
        shapes(c)
        tapTwice(hasText("Koordinatensystem"))
        waitUntil(message = "the keyboard") { c.graphs.session != null }
        rest()
        assertEquals("one keyboard", 1, compose.onAllNodesWithContentDescription("Fertig").fetchSemanticsNodes().size)
        tapTwice(hasContentDescription("Fertig"))
        assertNull(c.graphs.session)
        val one = everything(c)
        assertTrue(one > 0)
        c.undo()
        rest()
        assertEquals("all of it was one graph", 0, everything(c))
        assertFalse(c.history.canUndo)
        c.redo()
        rest()
        assertEquals(one, everything(c))
    }

    private companion object {
        /** `MotionEvent.TOOL_TYPE_PALM`. */
        const val PALM = 5
    }
}
