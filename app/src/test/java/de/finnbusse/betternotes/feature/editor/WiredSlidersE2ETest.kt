package de.finnbusse.betternotes.feature.editor

import android.view.accessibility.AccessibilityManager
import androidx.compose.runtime.Recomposer
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.PointerKind
import de.finnbusse.betternotes.feature.editor.graph.GraphLine
import de.finnbusse.betternotes.feature.editor.graph.KnobSpot
import de.finnbusse.betternotes.testing.Compositions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The sliders of finished graphs in the whole editor: touches go to the window, Back to the activity, and a screen reader finds them. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1280dp-h800dp-land-xhdpi")
internal class WiredSlidersE2ETest : WiredEditorBase() {
    /** f(x) = a·x² − 2 with a slider from −3 to 3 below the axes. */
    private fun CanvasEditorController.graph(term: String = "a*x^(2)-2", scale: Float = 1.69f) {
        val spec = """
            origin 200 200
            ticks 28.3465 28.3465
            units 1 1
            area 109.96 100.96 299.04 290.04
            let a 1.5
            axes ff1f1f1f 0.95
            graph ff1b4fd8 1.9 solid $term
            slider ff1f1f1f 1.9 a -3 3 1 200 330
        """.trimIndent() + "\n"
        val d = FloatArray(4)
        compose.runOnUiThread {
            assertTrue(NativeEngine.plotCommit(page(this).handle, spec, 1L, d) > 0)
            applied(slots[0], d, 1)
        }
        view(scale = scale)
        waitUntil(message = "the slider is known") { knobs.spotsOf(slots[0]).size == 1 }
        pause()
        rest()
    }

    private fun CanvasEditorController.knob(): KnobSpot = knobs.spotsOf(slots[0]).single()
    private fun CanvasEditorController.value() = NativeEngine.plotKnobs(page(this).handle)[1]

    /** A finger takes the knob, goes 9 dp to the side, and then by [ticks]. */
    private fun pull(c: CanvasEditorController, ticks: Float, lift: Boolean = true) {
        val k = c.knob()
        val x = c.toScreenX(c.slots[0], k.x)
        val y = c.toScreenY(c.slots[0], k.y)
        val way = ticks * 28.3465f * c.viewport.scale
        val from = 9 * c.density
        draw(c.host!!, listOf(x to y, x + from / 2 to y, x + from to y) + (1..8).map { x + from + way * it / 8 to y } + List(20) { x + from + way to y }, FINGER, lift = lift)
    }

    @Test
    fun backTakesAPullBackAndDoesNothingElse() {
        val c = open()
        c.graph()
        pull(c, -1f, lift = false)
        assertTrue(c.knobs.isPulled)
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        assertFalse(c.knobs.isPulled)
        hand.lift(0)
        rest()
        assertEquals(1.5f, c.value(), 0f)
        assertEquals("the notebook is still open", 1, canvases().size)
        // the page can be pulled again, and undone in one step
        pull(c, -1f)
        rest()
        assertEquals(0.5f, c.value(), 1e-6f)
        compose.runOnUiThread { c.undo() }
        rest()
        assertEquals(1.5f, c.value(), 0f)
    }

    @Test
    fun aPullComposesNothing() {
        val c = open()
        val opened = c.document.value!!.modifiedAt to c.pages.value[0].modifiedAt
        c.graph()
        // the graph is saved a little later, and what the library says about it then is composed once
        waitUntil(message = "the graph is saved") { c.document.value!!.modifiedAt > opened.first && c.pages.value[0].modifiedAt > opened.second }
        val changes = { Recomposer.runningRecomposers.value.sumOf { it.changeCount } }
        pull(c, 0f)
        rest()
        val before = changes()
        val ran = Compositions.during { pull(c, -1f, lift = false) }
        assertTrue(c.knobs.isPulled)
        assertEquals("compositions in a pull: $ran", 0L, changes() - before)
        hand.lift(0)
        rest()
        assertEquals(0.5f, c.value(), 1e-6f)
    }

    @Test
    fun inTheRightNotebookTheKnobIsWhereItIsSeen() {
        open(second = true)
        waitForCanvases(2)
        val c = right().controller
        // all of the page is seen, so a stroke to the side does not move it
        c.graph(scale = 1f)
        pull(c, -1f)
        rest()
        assertEquals(0.5f, c.value(), 1e-6f)
        assertEquals("nothing happened on the left", 0, everything(left().controller))
    }

    @Test
    fun aScreenReaderSaysTheValueAndCountsIt() {
        val c = open()
        c.graph()
        assertTrue("nobody listens", c.knobs.nodes.all.isEmpty())
        shadowOf(compose.activity.getSystemService(AccessibilityManager::class.java)).setEnabled(true)
        val at = awaitNode(hasContentDescription("Regler a, 1,5, von −3 bis 3")).fetchSemanticsNode()
        val k = c.knob()
        assertEquals("it lies on the knob", c.toScreenX(c.slots[0], k.x) + at(c).first, at.boundsInWindow.center.x, 1f)
        assertEquals(c.toScreenY(c.slots[0], k.y) + at(c).second, at.boundsInWindow.center.y, 1f)
        assertEquals(48f * c.density, at.boundsInWindow.width, 1f)
        val range = at.config[SemanticsProperties.ProgressBarRangeInfo]
        assertEquals("tenths", 15f, range.current, 0f)
        assertEquals(-30f..30f, range.range)
        // one step up, as a swipe does
        awaitNode(hasContentDescription("Regler a, 1,5, von −3 bis 3")).performSemanticsAction(SemanticsActions.SetProgress) { it(16f) }
        rest()
        assertEquals(1.6f, c.value(), 1e-6f)
        awaitNode(hasContentDescription("Regler a, 1,6, von −3 bis 3"))
        compose.runOnUiThread { c.undo() }
        rest()
        assertEquals("one step of undo", 1.5f, c.value(), 0f)
        awaitNode(hasContentDescription("Regler a, 1,5, von −3 bis 3"))

        val enter = awaitNode(hasContentDescription("Regler a, 1,5, von −3 bis 3")).fetchSemanticsNode().config[SemanticsActions.CustomActions].single()
        assertEquals("Wert eingeben", enter.label)
        compose.runOnUiThread { assertTrue(enter.action()) }
        waitUntil(message = "the graph is open") { c.graphs.session != null }
        assertEquals("with the cursor in the value", 'a', (c.graphs.session!!.current as GraphLine.Value).slider.letter)
        compose.runOnUiThread { c.graphs.cancel() }
    }

    @Test
    fun whileAnotherGraphIsOpenTheSlidersAreInk() {
        val c = open()
        c.graph()
        shadowOf(compose.activity.getSystemService(AccessibilityManager::class.java)).setEnabled(true)
        val slider = hasContentDescription("Regler a, 1,5, von −3 bis 3")
        awaitNode(slider)
        openGraph(c, "x")
        compose.onNode(slider).assertDoesNotExist()
        compose.runOnUiThread { assertFalse(c.knobs.count(c.slots[0], c.knob(), 1)) }
        val k = c.knob()
        assertFalse(c.knobs.claim(c.toScreenX(c.slots[0], k.x), c.toScreenY(c.slots[0], k.y), PointerKind.FINGER))
        assertEquals(1.5f, c.value(), 0f)
        compose.runOnUiThread { c.graphs.cancel() }
        awaitNode(slider)
    }

    @Test
    fun aScreenReaderFindsAFinishedGraphAndChangesIt() {
        val c = open()
        c.graph(term = "a*x^(2)-3")
        shadowOf(compose.activity.getSystemService(AccessibilityManager::class.java)).setEnabled(true)
        val node = awaitNode(hasContentDescription("Graph von f(x) = a mal x Quadrat minus 3")).fetchSemanticsNode()
        val slider = awaitNode(hasContentDescription("Regler a, 1,5, von −3 bis 3")).fetchSemanticsNode()
        assertTrue("as large as its axes: ${node.boundsInWindow}", node.boundsInWindow.width > 200 && node.boundsInWindow.height > 200)
        val change = node.config[SemanticsActions.OnClick]
        assertEquals("Graph ändern", change.label)
        compose.runOnUiThread { assertTrue(change.action!!()) }
        rest()
        assertNotNull(c.graphs.session)
        assertEquals(slider.config[SemanticsProperties.ProgressBarRangeInfo].current, awaitNode(hasContentDescription("Regler a, 1,5, von −3 bis 3")).fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current, 0f)
        awaitNode(hasContentDescription("Kurve f, ", substring = true))
        compose.runOnUiThread { c.graphs.cancel() }
        awaitNode(hasContentDescription("Graph von f(x) = a mal x Quadrat minus 3"))
    }

    @Test
    fun aScreenReaderSaysThatThereIsNoCurve() {
        val c = open()
        c.graph(term = "sqrt(0-a)*x")
        shadowOf(compose.activity.getSystemService(AccessibilityManager::class.java)).setEnabled(true)
        awaitNode(hasContentDescription("Regler a, 1,5, von −3 bis 3. Hat hier keine Werte"))
    }

    private fun at(c: CanvasEditorController): Pair<Int, Int> = IntArray(2).also(c.host!!::getLocationInWindow).let { it[0] to it[1] }
}
