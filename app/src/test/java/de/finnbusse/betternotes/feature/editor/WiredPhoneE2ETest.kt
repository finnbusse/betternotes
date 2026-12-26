package de.finnbusse.betternotes.feature.editor

import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.CanvasHostView
import de.finnbusse.betternotes.feature.editor.graph.PlotArea
import de.finnbusse.betternotes.testing.HandwrittenPage.STEP
import de.finnbusse.betternotes.testing.HandwrittenPage.line
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

private const val UPRIGHT = "de-w412dp-h915dp-port-xhdpi"
private const val LYING = "de-w915dp-h412dp-land-xhdpi"

/** The formula keyboard on a phone, held upright and lying: the page makes way for it and goes back to where it was. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = UPRIGHT)
internal class WiredPhoneE2ETest : WiredEditorBase() {
    private fun keyboard() = compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Formeltastatur"))
    private fun keyboardPlace(): Rect = keyboard().fetchSemanticsNode().boundsInWindow.let { all ->
        // of a window that lies down it has the right part only
        val beside = left().controller.graphDesk.keyboardBeside ?: return@let all
        all.copy(left = place(left()).left + beside)
    }

    private fun place(view: CanvasHostView): Rect {
        val at = IntArray(2).also(view::getLocationInWindow)
        return Rect(at[0].toFloat(), at[1].toFloat(), (at[0] + view.width).toFloat(), (at[1] + view.height).toFloat())
    }

    /** The axes from end to end, px of the window. */
    private fun axes(c: CanvasEditorController): Rect {
        val s = c.graphs.session!!
        val slot = c.slot(c.graphs.pageId!!)!!
        val area = PlotArea.of(s.originX, s.originY, s.tickX, s.tickY, s.range)
        val at = IntArray(2).also(c.host!!::getLocationInWindow)
        return Rect(c.toScreenX(slot, area.left), c.toScreenY(slot, area.top), c.toScreenX(slot, area.right), c.toScreenY(slot, area.bottom)).translate(at[0].toFloat(), at[1].toFloat())
    }

    private fun CanvasEditorController.where() = viewport.run { floatArrayOf(scale, tx, ty) }

    /** The pills at the top end here, px. */
    private fun pills() = compose.onNodeWithContentDescription("Mehr").fetchSemanticsNode().boundsInWindow.bottom

    private fun assertSeenBeside(what: String, c: CanvasEditorController, top: Float) {
        val axes = axes(c)
        val keyboard = keyboardPlace()
        assertFalse("$what: the axes $axes lie below the keyboard $keyboard", axes.overlaps(keyboard))
        val window = Rect(0f, top, c.viewport.width.toFloat(), c.viewport.height.toFloat())
        assertTrue("$what: all of the axes $axes is in $window", axes.left >= window.left && axes.right <= window.right && axes.top >= window.top && axes.bottom <= window.bottom)
    }

    /** The page has room everywhere: the graph stands right below the task, and what has to be copied is still seen above it. */
    @Test
    fun aGraphStandsBelowItsTask() {
        val (c, _) = openWritten(which = listOf(1, 3))
        val task = bounds(page(c).handle, ids(page(c).handle).toLongArray())
        for (scale in listOf(412f / 595f, 1.17f)) {
            c.view(scale = scale)
            openGraph(c, "0,5x")
            if (scale < 1f) capture("phone_below_task")
            val s = c.graphs.session!!
            val top = PlotArea.of(s.originX, s.originY, s.tickX, s.tickY, s.range).top
            assertTrue("the axes begin at $top, the writing ends at ${task[3]}", top > task[3] && top < task[3] + 3 * STEP)
            assertTrue("its last line is seen", c.toScreenY(c.slots[0], task[3] - STEP) > pills())
            assertTrue("from its beginning on: ${c.toScreenX(c.slots[0], task[0])}", c.toScreenX(c.slots[0], task[0]) >= 0f)
            assertSeenBeside("a page $scale dp per pt", c, pills())
            tapKey("Abbrechen")
            rest()
        }
    }

    @Test
    fun uprightThePageLiesAboveTheKeyboardAndGoesBack() {
        val (c, _) = openWritten()
        c.view(0, line(9), below = 80f, scale = 1.17f)
        val was = c.where()
        openGraph(c, "0,5x")
        capture("phone_card")
        val keyboard = keyboardPlace()
        assertEquals("as wide as the window", c.viewport.width.toFloat(), keyboard.width, 1f)
        assertEquals("at its lower edge", c.viewport.height.toFloat(), keyboard.bottom, 1f)
        compose.onNodeWithContentDescription("Formen").assertDoesNotExist()
        assertSeenBeside("upright", c, pills())
        assertFalse("the page has made way", was.contentEquals(c.where()))
        // the notebook ends above the keyboard, and all of it can be reached
        pause()
        repeat(2) { finger(left(), 200f, keyboard.top - 40f, 200f, 200f) }
        c.viewport.ty = -100_000f
        c.viewport.clampNow()
        c.onViewportChanged()
        c.onViewportSettled()
        rest()
        val last = c.slots.last()
        val end = c.toScreenY(last, last.entity.height)
        assertTrue("the last page ends at $end, the keyboard begins at ${keyboard.top}", end <= keyboard.top)
        pause()

        tapKey("Abbrechen")
        rest()
        assertNull(c.graphs.session)
        keyboard().assertDoesNotExist()
        compose.onNodeWithContentDescription("Formen").assertExists()
        assertTrue("somebody has leafed on: the page stays there", abs(c.viewport.ty - was[2]) > 200f)

        // the same without a hand on the page
        c.view(0, line(9), below = 80f, scale = 1.17f)
        openGraph(c, "0,5x")
        tapKey("Abbrechen")
        rest()
        assertArrayEquals("back where it was", was, c.where(), 0.5f)
        capture("phone_cancelled")
        click("Rückgängig")
        waitUntil(message = "the keyboard") { c.graphs.session != null }
        rest()
        assertSeenBeside("brought back", c, pills())
        tapKey("Abbrechen")
        rest()
        assertArrayEquals("and back again", was, c.where(), 0.5f)
        assertFalse(c.history.canUndo)
    }

    @Test
    @Config(qualifiers = LYING)
    fun lyingTheKeyboardIsBesideThePage() {
        val (c, _) = openWritten()
        c.view(0, line(9), below = 40f, scale = 1.3f)
        val was = c.where()
        openGraph(c, "0,5x")
        capture("phone_lying_card")
        val keyboard = keyboardPlace()
        assertTrue("at the right edge: $keyboard", keyboard.right == c.viewport.width.toFloat() && keyboard.left > c.viewport.width / 2)
        assertTrue("all of it is in the window: $keyboard", keyboard.top >= 0f && keyboard.bottom <= c.viewport.height)
        assertSeenBeside("lying", c, 0f)
        tapKey("Abbrechen")
        rest()
        keyboard().assertDoesNotExist()
        assertArrayEquals("back where it was", was, c.where(), 0.5f)
        capture("phone_lying_cancelled")
    }

    /** The phone is turned with the keyboard open: the window has another size, as it does without being made anew. */
    @Test
    @Config(qualifiers = "de-w915dp-h915dp-port-xhdpi")
    fun turnedWithTheKeyboardOpen() {
        var size by mutableStateOf(DpSize(412.dp, 915.dp))
        setUp()
        writtenNotebook(3)
        show(SplitViewState()) {
            EditorScreen(a.id, null, onBack = {}, onSwitchDocument = {}, modifier = Modifier.requiredSize(size), split = SplitViewState())
        }
        rest()
        val c = left().controller
        val start = c.where()
        openGraph(c, "0,5x")
        fun assertFits(what: String) {
            val at = IntArray(2).also(c.host!!::getLocationInWindow)
            val window = Rect(0f, 0f, c.viewport.width.toFloat(), c.viewport.height.toFloat()).translate(at[0].toFloat(), at[1].toFloat())
            val keyboard = keyboardPlace()
            val axes = axes(c)
            assertTrue("$what: the keyboard $keyboard in $window", keyboard.left >= window.left && keyboard.right <= window.right && keyboard.top >= window.top && keyboard.bottom <= window.bottom)
            assertTrue("$what: the axes $axes in $window", axes.left >= window.left && axes.right <= window.right && axes.top >= window.top && axes.bottom <= window.bottom)
            assertFalse("$what: the axes $axes lie below the keyboard $keyboard", axes.overlaps(keyboard))
        }
        assertFits("upright")
        val was = c.where()
        for (turned in listOf(DpSize(915.dp, 412.dp), DpSize(412.dp, 915.dp))) {
            size = turned
            compose.waitForIdle()
            waitUntil(message = "the window is turned") { c.viewport.width == (turned.width.value * c.density).toInt() }
            pause()
            rest()
            capture(if (turned.width > turned.height) "phone_turned" else "phone_turned_back")
            assertFits("$turned")
            assertEquals("what was typed is there", 1, term(c)!!.count { it == 'x' })
        }
        assertEquals("as large as it was", was[0], c.where()[0], 0.01f)
        tapKey("Fertig")
        rest()
        assertTrue(strokes(c) > 10)
        assertArrayEquals("back where it was before all of this", start, c.where(), 2f)
    }
}
