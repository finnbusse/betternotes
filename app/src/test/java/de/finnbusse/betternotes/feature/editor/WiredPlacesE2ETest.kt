package de.finnbusse.betternotes.feature.editor

import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.SetSquare
import de.finnbusse.betternotes.feature.editor.canvas.SetSquareShape
import de.finnbusse.betternotes.feature.editor.graph.AxisEnd
import de.finnbusse.betternotes.feature.editor.graph.GraphRange
import de.finnbusse.betternotes.feature.editor.graph.PlotArea
import de.finnbusse.betternotes.testing.HandwrittenPage
import de.finnbusse.betternotes.testing.HandwrittenPage.STEP
import de.finnbusse.betternotes.testing.HandwrittenPage.line
import de.finnbusse.betternotes.testing.testContainer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Where the set square, the graph and making room come to lie: beside what is written, beside each other and beside the card. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1280dp-h800dp-land-xhdpi")
internal class WiredPlacesE2ETest : WiredEditorBase() {
    private fun CanvasEditorController.where() = viewport.run { listOf(scale, tx, ty) }
    private fun CanvasEditorController.card(): Rect = graphDesk.taken!!.last()
    private fun CanvasEditorController.handle(end: AxisEnd): Offset = graphs.guest!!.nodes[end.ordinal]

    /** The axes on their page, in pt. */
    private fun CanvasEditorController.axes(): Rect = graphs.session!!.run { PlotArea.of(originX, originY, tickX, tickY, range) }.let { Rect(it.left, it.top, it.right, it.bottom) }

    private fun CanvasEditorController.onScreen(area: Rect): Rect = slot(graphs.pageId!!)!!.let { Rect(toScreenX(it, area.left), toScreenY(it, area.top), toScreenX(it, area.right), toScreenY(it, area.bottom)) }

    /** The strokes of page [page] that lie below [area] (pt). */
    private fun CanvasEditorController.inkBelow(area: Rect, page: Int = 0): Int {
        val handle = page(this, page).handle
        return ids(handle).map { bounds(handle, longArrayOf(it)) }.count { (l, t, r, b) -> l < area.right && r > area.left && t < area.bottom && b > area.top }
    }

    /** All of the axes with their handles is in view and beside everything that floats. */
    private fun assertSeen(c: CanvasEditorController) {
        val all = AxisEnd.entries.map { c.handle(it) }
        val area = Rect(all.minOf { it.x }, all.minOf { it.y }, all.maxOf { it.x }, all.maxOf { it.y })
        val window = Rect(0f, 0f, c.viewport.width.toFloat(), c.viewport.height.toFloat())
        assertEquals("in the window", area, area.intersect(window))
        for (it in c.graphDesk.taken!!) assertFalse("$area below $it", it.overlaps(area))
    }

    private fun putSetSquareAway(c: CanvasEditorController) {
        shapes(c)
        click("Geodreieck")
        assertFalse(c.setSquare.isOn)
        press(listOf(Key.Escape))
        tool(c, Tool.PEN)
    }

    // ---------------------------------------------------------------- the page stays

    /** The line of making room is far down in the window: what it moved reaches to the end of the page, and little of that is seen. */
    @Test
    fun undoingRoomMovesNoPage() {
        val (c, _) = openWritten(which = HandwrittenPage.rows.filter { it <= 23 })
        for (below in listOf(560f, 400f, 600f)) {
            c.view(0, line(10) + 7.8f, below)
            openRoom(c, line(10) + 7.8f)
            pullRoom(c, 2 * STEP)
            rest()
            pause()
            val was = c.where()
            for (step in listOf(c::undo, c::redo, c::undo)) {
                step()
                rest()
                assertEquals("the line $below dp below the upper edge", was, c.where())
            }
        }
    }
}
