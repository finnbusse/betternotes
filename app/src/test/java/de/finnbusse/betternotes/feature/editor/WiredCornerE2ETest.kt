package de.finnbusse.betternotes.feature.editor

import androidx.compose.ui.test.hasContentDescription
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.testing.Figures
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

/** A corner of a shape in the whole editor: what is said at it, and the bar of the selection, frame by frame. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1707dp-h971dp-land-hdpi")
internal class WiredCornerE2ETest : WiredEditorBase() {
    private val bar get() = seenNow(hasContentDescription("Duplizieren")).isNotEmpty()

    /** A triangle that is selected, and its bar; time stands still from then on. */
    private fun selected(): CanvasEditorController {
        val c = open()
        tool(c, Tool.PEN)
        val page = page(c).handle
        val d = FloatArray(4)
        val id = Figures.put(page, NativeEngine.SHAPE_TRIANGLE, 0xFF1F1F1F.toInt(), *CORNERS)
        compose.runOnUiThread {
            c.applied(c.slots[0], floatArrayOf(0f, 0f, 595f, 842f), 1)
            NativeEngine.selectIds(page, longArrayOf(id), d)
            c.selectionState.refresh(c.slots[0], new = true)
        }
        rest()
        compose.mainClock.autoAdvance = false
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(FRAME))
        frame(30)
        assertTrue(bar)
        return c
    }

    @After
    fun time() = ShadowChoreographer.setPaused(false)

    private fun CanvasEditorController.at(corner: Int) = toScreenX(slots[0], CORNERS[2 * corner]) to toScreenY(slots[0], CORNERS[2 * corner + 1])

    /** The [corner] is pulled a little, and let go. */
    private fun pull(c: CanvasEditorController, corner: Int) {
        val (x, y) = c.at(corner)
        hand.touch(left(), 0, STYLUS, x, y)
        for (i in 1..14) {
            hand.slide(left(), 0 to (x + i to y + i))
            frame()
        }
        assertTrue("it is said while the corner is in the hand", c.marks.isSaid)
        assertFalse("the bar is gone meanwhile", bar)
        hand.lift(0)
    }

    /** What is measured can be read before the bar comes there. */
    @Test
    fun theBarWaitsForWhatIsSaidAtTheCorner() {
        val c = selected()
        pull(c, 2)
        val covered = ArrayList<Int>()
        var said = 0
        while (c.marks.isSaid && said < 200) {
            frame()
            said++
            if (c.marks.isSaid && bar) covered += said
        }
        assertTrue("it was there to be read for a moment: $said frames", said * FRAME in 700..2_400)
        assertEquals("the bar came while it was still said, in these frames", emptyList<Int>(), covered)
        frame(20)
        assertTrue("and there it is", bar)
    }

    @Test
    fun aTouchBringsItAtOnce() {
        val c = selected()
        pull(c, 2)
        frame(10)
        assertTrue(c.marks.isSaid)
        // on the side below, which was not pulled
        val (x0, y0) = c.at(0)
        val (x1, _) = c.at(1)
        hand.touch(left(), 0, STYLUS, (x0 + x1) / 2, y0)
        hand.lift(0)
        assertFalse(c.marks.isSaid)
        frame(12)
        assertTrue(bar)
    }

    @Test
    fun theNextCornerIsSaidInItsPlace() {
        val c = selected()
        pull(c, 2)
        frame(10)
        assertFalse(bar)
        pull(c, 0)
        frame(10)
        assertTrue(c.marks.isSaid)
        assertFalse(bar)
        frame(160)
        assertFalse(c.marks.isSaid)
        assertTrue(bar)
    }

    private companion object {
        val CORNERS = floatArrayOf(220f, 280f, 350f, 280f, 285f, 180f)
    }
}
