package de.finnbusse.betternotes.feature.editor

import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.editor.canvas.SetSquareShape
import de.finnbusse.betternotes.feature.editor.graph.GraphLine
import de.finnbusse.betternotes.testing.HandwrittenPage
import de.finnbusse.betternotes.testing.HandwrittenPage.STEP
import de.finnbusse.betternotes.testing.HandwrittenPage.line
import de.finnbusse.betternotes.testing.RealInk
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The set square, the graph and the room that is made, in the real editor: touches and keys go to the window. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1280dp-h800dp-land-xhdpi")
internal class WiredEditorE2ETest : WiredEditorBase() {
    @Test
    fun theSetSquareLiesOnThePage() {
        val c = open()
        shapes(c)
        capture("shapes")
        compose.onNodeWithText("Geodreieck").performClick()
        compose.waitForIdle()
        waitUntil(message = "the pen is back") { c.tools.active == Tool.PEN }
        assertTrue(c.setSquare.isOn)
        compose.onNodeWithText("Koordinatensystem").assertDoesNotExist()
        rest()
        capture("setsquare")
        val square = c.setSquare.square!!
        val slot = c.slots[0]
        // a place on the glass: along its long edge from the zero mark, and below that edge
        fun at(mm: Float, below: Float): Pair<Float, Float> {
            val (x, y, turned) = square.pose
            val r = Math.toRadians(turned.toDouble())
            val along = mm * SetSquareShape.PT_PER_MM
            val across = below * SetSquareShape.PT_PER_MM
            return c.toScreenX(slot, (x + along * cos(r) - across * sin(r)).toFloat()) to c.toScreenY(slot, (y + along * sin(r) + across * cos(r)).toFloat())
        }
        val (x0, y0) = at(-40f, 1f)
        val (x1, y1) = at(40f, 2.5f)
        pen(left(), x0, y0, x1, y1)
        rest()
        assertEquals(1, strokes(c))
        val ink = FloatArray(4).also { NativeEngine.pageContentBounds(slot.engine!!.handle, it) }
        assertTrue("caught by its edge: a level line, ${ink[3] - ink[1]} pt high", ink[3] - ink[1] < 4f)
        capture("setsquare_line")
        // a finger moves it; the line of the pen stays
        val was = square.pose.copyOf()
        val (gx, gy) = at(0f, -30f)
        finger(left(), gx, gy, gx + 120f, gy + 40f)
        rest()
        assertTrue(hypot(square.pose[0] - was[0], square.pose[1] - was[1]) > 10f)
        assertEquals("only the line was a step", listOf(true, false), listOf(c.history.canUndo, c.history.canRedo))
        c.undo()
        rest()
        assertEquals(0, strokes(c))
        assertTrue(c.setSquare.isOn)
        shapes(c)
        compose.onNodeWithText("Geodreieck").performClick()
        rest()
        assertFalse(c.setSquare.isOn)
        compose.onNodeWithText("Koordinatensystem").assertIsDisplayed()
    }

    @Test
    fun aGraphIsBuiltThrownAwayBroughtBackAndInserted() {
        val c = open()
        shapes(c)
        click("Koordinatensystem")
        waitUntil(message = "the keyboard") { c.graphs.session != null }
        waitUntil(message = "the pen is back") { c.tools.active == Tool.PEN }
        rest()
        capture("graph")
        fun term() = (c.graphs.session!!.lines[0] as GraphLine.Function).term
        compose.onRoot().performKeyInput { for (key in listOf(Key.Zero, Key.Comma, Key.Five, Key.X)) pressKey(key) }
        rest()
        val typed = term()
        assertTrue("$typed", typed!!.contains('x') && typed.contains('5'))
        compose.onRoot().performKeyInput { pressKey(Key.Escape) }
        rest()
        assertNull(c.graphs.session)
        awaitNode(hasText("Graph verworfen"))
        click("Rückgängig")
        waitUntil(message = "it is back") { c.graphs.session != null }
        rest()
        assertEquals(typed, term())
        capture("graph_back")
        assertTrue("the pill of a handle keeps clear of the keyboard", c.pillObstacles().any { it.top > c.viewport.height / 2 && it.bottom >= c.viewport.height })
        tapKey("Fertig")
        rest()
        assertNull(c.graphs.session)
        assertTrue(strokes(c) > 10)
        capture("graph_done")
        c.undo()
        rest()
        assertEquals("one step", 0, strokes(c))
        assertFalse(c.history.canUndo)
    }

    @Test
    fun theKeyboardStaysWhileTheOtherPaneIsWrittenIn() {
        val c = open(second = true)
        shapes(c)
        click("Koordinatensystem")
        waitUntil(message = "the keyboard") { c.graphs.session != null }
        rest()
        val other = right()
        pen(other, 300f, 300f, 420f, 380f)
        rest()
        assertEquals(1, strokes(other.controller))
        assertTrue(c.graphs.session != null)
        capture("graph_split")
        other.controller.readOnly = true
        rest()
        assertTrue(c.graphs.session != null)
        c.readOnly = true
        rest()
        assertNull("nothing is drawn while it is read", c.graphs.session)
    }

    @Test
    fun roomIsMadeOnThePageAndOnANewOne() {
        setUp()
        val pages = runBlocking {
            repeat(2) { app.pages.addPage(a.id, spec = PageSpec(595f, 842f, PaperTemplate.RULED, PaperColors.WHITE)) }
            app.pages.getPages(a.id)
        }
        RealInk.fill(app, a.id, pages[0].id) { HandwrittenPage.write(it) }
        RealInk.fill(app, a.id, pages[1].id) { HandwrittenPage.write(it, listOf(HandwrittenPage.NEXT_PAGE)) }
        show(SplitViewState())
        rest()
        val c = left().controller
        val slot = c.slots[0]
        val vp = c.viewport
        vp.scale = 1.69f * c.density
        vp.tx = (vp.width - 595f * vp.scale) / 2 - c.pageLeft(slot) * vp.scale
        vp.ty = 92f * c.density - c.pageTop(slot) * vp.scale
        c.onViewportChanged()
        c.onViewportSettled()
        rest()
        fun open() {
            c.emit(EditorEvent.ContextMenu(Offset(c.toScreenX(slot, 330f), c.toScreenY(slot, line(6) + 7.8f)), false))
            awaitNode(hasText("Platz schaffen"))
            rest()
            capture("room_menu")
            click("Platz schaffen")
            waitUntil(message = "the line") { c.makeRoom.grip.isShown }
            rest()
        }
        fun pull(by: Float) {
            val grip = c.makeRoom.grip
            finger(left(), grip.x, grip.y, grip.x, grip.y + by * vp.scale, lift = false)
        }
        open()
        pull(3 * STEP)
        capture("room_over")
        hand.send(left(), MotionEvent.ACTION_UP, MotionEvent.TOOL_TYPE_FINGER, c.makeRoom.grip.x to c.makeRoom.grip.y)
        waitUntil(message = "the new page") { c.slots.size == 4 }
        rest()
        awaitNode(hasText("2 Zeilen auf Seite 2"))
        capture("room_new_page")
        click("Anzeigen")
        rest()
        capture("room_shown")
        c.undo()
        waitUntil(message = "undone") { c.slots.size == 3 }
        rest()
        assertEquals(listOf(false, true), listOf(c.history.canUndo, c.history.canRedo))
        c.redo()
        waitUntil(message = "redone") { c.slots.size == 4 }
        rest()
        // whoever writes on is done with it
        pen(left(), 900f, 500f, 1000f, 520f)
        rest()
        assertFalse(c.makeRoom.grip.isShown)
    }

    @Test
    fun theLassoHasTheRowToo() {
        setUp()
        RealInk.fill(app, a.id, runBlocking { app.pages.getFirstPage(a.id)!!.id }) { HandwrittenPage.write(it) }
        show(SplitViewState())
        rest()
        val c = left().controller
        c.updateTools { it.copy(active = Tool.LASSO) }
        rest()
        compose.onNodeWithContentDescription("Lasso", substring = true).performClick()
        awaitNode(hasText("Platz schaffen"))
        capture("lasso")
        compose.onNodeWithText(app.context.getString(R.string.editor_lasso_hint)).assertDoesNotExist()
        click("Platz schaffen")
        waitUntil(message = "the line") { c.makeRoom.grip.isShown }
    }

    /** On an empty page the second tap on the lasso has nothing to offer that is not in the toolbar already. */
    @Test
    fun anEmptyPageHasNoOptionsForTheLasso() {
        setUp()
        show(SplitViewState())
        rest()
        left().controller.updateTools { it.copy(active = Tool.LASSO) }
        rest()
        val before = compose.onAllNodes(isRoot()).fetchSemanticsNodes().single().let(::allTexts)
        compose.onNodeWithContentDescription("Lasso", substring = true).performClick()
        rest()
        assertEquals("nothing opens", before, compose.onAllNodes(isRoot()).fetchSemanticsNodes().single().let(::allTexts))
    }

    private fun allTexts(node: SemanticsNode): List<String> =
        node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + node.children.flatMap(::allTexts)
}
