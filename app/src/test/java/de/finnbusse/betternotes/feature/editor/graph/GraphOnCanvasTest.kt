package de.finnbusse.betternotes.feature.editor.graph

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.AndroidComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.v2.runAndroidComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.ToolbarAnchor
import de.finnbusse.betternotes.feature.editor.canvas.BackdropCanvas
import de.finnbusse.betternotes.feature.editor.canvas.CanvasHarness
import de.finnbusse.betternotes.feature.editor.canvas.PageGuests
import de.finnbusse.betternotes.feature.editor.canvas.PointerKind
import de.finnbusse.betternotes.feature.editor.canvas.newNotebook
import de.finnbusse.betternotes.feature.editor.canvas.viewOf
import de.finnbusse.betternotes.feature.editor.canvas.waitUntil
import de.finnbusse.betternotes.feature.editor.chrome.MeasurePillState
import de.finnbusse.betternotes.testing.TestApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The card on the screen and the page below it, together. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class GraphOnCanvasTest : BackdropCanvas() {
    private val guests = PageGuests({ false }, {})
    private val pill = MeasurePillState()
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val graphs = GraphBuilder(scope, guests, pill, {}, {}) { g -> PlotGuest(g.session, g.canvas, pill, g.grid, g.drawn, g.exact, AtOnce, AtOnce) }

    /** Opens a graph with its card on a window of the size of the test. */
    private fun onScreen(compact: Boolean, block: AndroidComposeUiTest<ComponentActivity>.(GraphDesk, GraphRoom) -> Unit) {
        docId = newNotebook(app, PaperColors.WHITE, PaperTemplate.GRID).id
        harness = CanvasHarness(app, docId)
        val c = h.controller
        val desk = GraphDesk(c, graphs)
        val d = c.density
        val area = Rect(0f, 0f, h.view.width.toFloat(), h.view.height.toFloat())
        val size = DpSize((area.width / d).dp, (area.height / d).dp)
        val place = GraphCardPlace.of(size, compact, low = size.height < GraphCardPlace.LowWindow, ToolbarAnchor.BOTTOM, top = 72.dp, dock = 64.dp)
        val room = GraphRoom(place, area, compact, Density(d)) { listOf(Rect(0f, 0f, area.right, 64 * d)) }
        if (compact) c.setContentPadding(0f, 72 * d, 0f, area.bottom - room.taken(2).last().top)
        val start = scope.async { desk.start(room.taken(1), room.isPhone) }
        waitUntil(message = "the place") { start.isCompleted }
        runAndroidComposeUiTest<ComponentActivity> {
            setContent {
                TestApp(app) { Box(Modifier.fillMaxSize()) { GraphOnCanvas(desk, rememberGraphCard(graphs), room) } }
            }
            rest()
            block(desk, room)
        }
    }

    private fun AndroidComposeUiTest<ComponentActivity>.rest() {
        waitForIdle()
        // the canvas is in another window here, which has no frames of its own
        val c = h.controller
        var frames = 0
        while (c.animator.isRunning) {
            check(frames++ < 400)
            c.animator.step(0.016f)
            c.onViewportChanged()
            if (!c.animator.isRunning) c.onViewportSettled()
        }
        graphs.guest?.let {
            it.sync()
            it.onViewSettled()
        }
        var n = 0
        while (guests.step(0.016f)) check(n++ < 400)
        waitForIdle()
    }

    /** The card as it is seen now. */
    private fun AndroidComposeUiTest<ComponentActivity>.card(): Rect =
        onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.PaneTitle)).fetchSemanticsNode().boundsInRoot

    private fun assertSame(what: String, wanted: Rect, seen: Rect) {
        assertEquals(what, wanted.left, seen.left, 1.5f)
        assertEquals(what, wanted.top, seen.top, 1.5f)
        assertEquals(what, wanted.right, seen.right, 1.5f)
        assertEquals(what, wanted.bottom, seen.bottom, 1.5f)
    }

    /** All that belongs to the axes is above the card or beside it. */
    private fun assertClear(room: GraphRoom, lines: Int) = assertTrue("clear of $lines lines", isClear(room, lines))

    private fun isClear(room: GraphRoom, lines: Int): Boolean {
        val c = h.controller
        return PlotPlace.isClear(PlotPlace.roomOf(c, h.slot(), c.viewOf(h.slot()), room.taken(lines), room.isPhone), graphs.session!!)
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-port-xhdpi")
    fun onAPhoneThePageMakesWayAndGoesBack() = onScreen(compact = true) { _, room ->
        val session = graphs.session!!
        assertSame("one line", room.taken(1).last(), card())
        assertClear(room, 1)
        val seen = h.controller.viewOf(h.slot())
        session.press("x² − 3")
        session.addFunction()
        rest()
        assertSame("two lines", room.taken(2).last(), card())
        assertClear(room, 2)
        assertEquals("only as far as it has to", seen.scale, h.controller.viewport.scale, seen.scale * 0.3f)
        graphs.cancel()
        rest()
        assertNull(graphs.session)
        assertTrue("back at the zoom from before", h.controller.viewport.scale < seen.scale * 1.001f)
        onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.PaneTitle)).assertDoesNotExist()
    }

    /** A finger pulls the x axis so far to the right that not all of it is seen, and lets it go. */
    private fun AndroidComposeUiTest<ComponentActivity>.pullTheAxisOutOfSight(room: GraphRoom) {
        val c = h.controller
        val guest = graphs.guest!!
        val seen = c.viewOf(h.slot())
        val at = guest.nodes[AxisEnd.RIGHT.ordinal]
        assertTrue(guest.claim(at.x, at.y, PointerKind.FINGER))
        guest.move(at.x + 3 * graphs.session!!.tickX * c.viewport.scale, at.y)
        rest()
        assertEquals("the page lies still under the finger", seen, c.viewOf(h.slot()))
        assertFalse(isClear(room, 1))
        guest.end(at.x, at.y, 0f, 0f, tap = false, cancelled = false)
        rest()
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-port-xhdpi")
    fun onAPhoneALongerAxisIsSeen() = onScreen(compact = true) { _, room ->
        pullTheAxisOutOfSight(room)
        assertClear(room, 1)
        val now = h.controller.viewOf(h.slot())
        graphs.session!!.setRange(AxisEnd.RIGHT, 2)
        rest()
        assertEquals("what is seen anyway moves nothing", now, h.controller.viewOf(h.slot()))
    }

    @Test
    @Config(qualifiers = "w1280dp-h720dp-land-xhdpi")
    fun onATabletALongerAxisComesOutFromBelowTheCard() = onScreen(compact = false) { _, room ->
        val seen = h.controller.viewOf(h.slot())
        pullTheAxisOutOfSight(room)
        assertClear(room, 1)
        val now = h.controller.viewOf(h.slot())
        assertEquals("only to the side", seen.copy(left = now.left), now)
        graphs.session!!.setRange(AxisEnd.RIGHT, 2)
        rest()
        assertEquals("what is seen anyway moves nothing", now, h.controller.viewOf(h.slot()))
    }

    @Test
    @Config(qualifiers = "w1280dp-h720dp-land-xhdpi")
    fun onATabletItStandsBesideTheAxes() {
        var before: Any? = null
        onScreen(compact = false) { desk, room ->
            before = h.controller.viewOf(h.slot())
            assertSame("one line", room.taken(1).last(), card())
            assertClear(room, 1)
            val session = graphs.session!!
            repeat(2) {
                session.press("x²")
                session.addFunction()
            }
            session.press("x")
            session.lines.filterIsInstance<GraphLine.Function>().forEach(session::addTangent)
            rest()
            assertEquals(6, session.lines.size)
            assertSame("it has grown to the pills and no further", room.taken(6).last(), card())
            assertEquals("whatever is said beside a handle knows where the card is", room.taken(6), desk.taken)
            assertEquals("a gap to them", 72 * h.controller.density, card().top, 1.5f)
            graphs.cancel()
            rest()
            assertEquals("the page lies where it was", before, h.controller.viewOf(h.slot()))
            assertNull(desk.taken)
        }
    }

    @Test
    @Config(qualifiers = "w915dp-h412dp-land-xhdpi")
    fun onAPhoneThatLiesDownItIsAsHighAsTheWindow() = onScreen(compact = false) { _, room ->
        val session = graphs.session!!
        session.press("x²")
        session.addFunction()
        rest()
        assertSame("two lines", room.taken(2).last(), card())
        assertEquals(8 * h.controller.density, card().top, 1.5f)
    }
}
