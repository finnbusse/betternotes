package de.finnbusse.betternotes.feature.editor.graph

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.AndroidComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.v2.runAndroidComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.editor.canvas.BackdropCanvas
import de.finnbusse.betternotes.feature.editor.canvas.CanvasHarness
import de.finnbusse.betternotes.feature.editor.canvas.PageView
import de.finnbusse.betternotes.feature.editor.canvas.PointerKind
import de.finnbusse.betternotes.feature.editor.canvas.newNotebook
import de.finnbusse.betternotes.feature.editor.canvas.viewOf
import de.finnbusse.betternotes.feature.editor.canvas.waitUntil
import de.finnbusse.betternotes.testing.TestApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The keyboard on the screen and the page beside it, together. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class GraphOnCanvasTest : BackdropCanvas() {
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val keyboard = FormulaKeyboardState(Dispatchers.Unconfined)
    private val c get() = h.controller
    private val graphs get() = c.graphs
    private lateinit var room: GraphRoom

    /** The bar of the system at the lower edge, dp. */
    private var systemBar = 0f

    /** Where the page lay before anything began, and where it rests now. */
    private lateinit var before: PageView
    private val now: PageView get() = c.viewOf(h.slot())

    /** Opens a graph with its keyboard on a window of the size of the test, whose pills end [bars] dp below its edge. */
    private fun onScreen(bars: Float, block: AndroidComposeUiTest<ComponentActivity>.(GraphDesk) -> Unit) {
        docId = newNotebook(app, PaperColors.WHITE, PaperTemplate.GRID).id
        harness = CanvasHarness(app, docId)
        val density = Density(c.density)
        val d = c.density
        val size = IntSize(h.view.width, h.view.height)
        room = GraphRoom(
            isNarrow = size.width / d < 600 || size.height / d < 480, density,
            window = { size },
            canvas = { Rect(0f, 0f, size.width.toFloat(), size.height.toFloat()) },
            sides = { 0f to 0f },
            low = { systemBar * d },
            bars = { (bars - 56) * d..bars * d },
            tabs = { emptyList() },
            bar = { IntSize.Zero },
            keyboard = { IntSize(keyboard.covers.getRight(density, LayoutDirection.Ltr), keyboard.covers.getBottom(density)) },
            isUp = { keyboard.isUp },
            pageWidth = { h.slot().clipW },
        )
        c.setContentPadding(0f, (bars + 8) * d, 0f, 16 * d)
        settle()
        before = now
        val start = scope.async(Dispatchers.Main) { c.graphDesk.start(room.barBottom, room.isNarrow) }
        waitUntil(message = "the place") { start.isCompleted }
        assertTrue(runBlocking { start.await() })
        assertNotNull(graphs.session)
        runAndroidComposeUiTest<ComponentActivity> {
            setContent {
                TestApp(app) {
                    Box(Modifier.fillMaxSize()) {
                        GraphOnCanvas(c.graphDesk, graphs.session, room)
                        FormulaKeyboard(graphs.session, onDone = { graphs.insert() }, onCancel = graphs::cancel, state = keyboard)
                    }
                }
            }
            rest()
            block(c.graphDesk)
        }
    }

    private fun AndroidComposeUiTest<ComponentActivity>.rest() {
        repeat(2) {
            waitForIdle()
            // what the canvas of the editor does when it is laid out
            val covered = keyboard.covers.getBottom(Density(c.density)).toFloat()
            c.setContentPadding(0f, room.barBottom + 8 * c.density, 0f, covered + 16 * c.density, keyboard = covered)
            settle()
        }
        waitForIdle()
    }

    /** The canvas is in another window than the keyboard here, which has no frames of its own. */
    private fun settle() {
        var frames = 0
        h.advance(200)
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
        while (c.guests.step(0.016f)) check(n++ < 400)
    }

    /** All of the axes is seen between the pills and the keyboard, with handles that the back gesture leaves alone. */
    private val isSeen: Boolean
        get() {
            val d = c.density
            val nodes = graphs.guest!!.nodes
            val stage = room.stage()!!
            return nodes[AxisEnd.LEFT.ordinal].x >= (stage.left + 32) * d - 1 && nodes[AxisEnd.RIGHT.ordinal].x <= (stage.right - 32) * d + 1 &&
                nodes[AxisEnd.TOP.ordinal].y > stage.barBottom * d && nodes[AxisEnd.BOTTOM.ordinal].y < stage.bottom * d
        }

    /** The keyboard as it is seen now. */
    private fun AndroidComposeUiTest<ComponentActivity>.keyboardBounds(): Rect =
        onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.PaneTitle)).fetchSemanticsNode().boundsInRoot

    /** A finger pulls the [end] of an axis by [ticks] so far that not all of it is seen, and lets it go. */
    private fun AndroidComposeUiTest<ComponentActivity>.pullOutOfSight(end: AxisEnd, ticks: Int) {
        val guest = graphs.guest!!
        val seen = now
        val at = guest.nodes[end.ordinal]
        val by = ticks * graphs.session!!.tickX * c.viewport.scale
        val to = if (end.horizontal) Offset(at.x + by, at.y) else Offset(at.x, at.y + by)
        assertTrue(guest.claim(at.x, at.y, PointerKind.FINGER))
        guest.move(to.x, to.y)
        rest()
        assertEquals("the page lies still under the finger", seen, now)
        // another thread draws the longer axis
        waitUntil(message = "the end of the axis out of sight") { settle(); !isSeen }
        guest.end(to.x, to.y, 0f, 0f, tap = false, cancelled = false)
        rest()
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-port-xhdpi")
    fun onAPhoneThePageMakesWayAndGoesBack() = onScreen(bars = 64f) { desk ->
        val session = graphs.session!!
        assertTrue(isSeen)
        assertEquals("the keyboard is where the page ends", room.stage()!!.bottom, keyboardBounds().top / c.density, 1f)
        session.press("x² − 3")
        session.addFunction()
        rest()
        assertTrue("also beside a keyboard with two lines", isSeen)
        assertEquals("whatever is said beside a handle knows where the keyboard is", keyboardBounds().top, desk.taken!![1].top, 1.5f)
        graphs.cancel()
        rest()
        assertNull(graphs.session)
        assertNull(desk.taken)
        assertStays("the page lies where it was", before, now)
        onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.PaneTitle)).assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-port-xhdpi")
    fun onAPhoneALongerAxisIsSeen() = onScreen(bars = 64f) {
        pullOutOfSight(AxisEnd.RIGHT, 3)
        assertTrue(isSeen)
        val there = now
        graphs.session!!.setRange(AxisEnd.RIGHT, 2)
        rest()
        assertEquals("what is seen anyway moves nothing", there, now)
    }

    @Test
    @Config(qualifiers = "w1707dp-h971dp-land-hdpi")
    fun aLongerAxisComesOutFromBelowTheKeyboard() = onScreen(bars = 72f) {
        val there = now
        pullOutOfSight(AxisEnd.BOTTOM, 1)
        assertTrue(isSeen)
        assertTrue("up, or it is shown smaller", now.top < there.top || now.scale < there.scale)
    }

    @Test
    @Config(qualifiers = "w1707dp-h971dp-land-hdpi")
    fun whateverIsTypedThePageLiesStill() = onScreen(bars = 72f) {
        val session = graphs.session!!
        val there = now
        assertTrue(isSeen)
        val top = keyboardBounds().top
        session.press("x² − 3")
        session.addFunction()
        session.press("0 , 5 x")
        rest()
        if (keyboardBounds().top == top) assertEquals("no key moves it", there, now)
        graphs.cancel()
        rest()
        assertStays("and it goes back to where it was", before, now)
    }

    @Test
    @Config(qualifiers = "w1707dp-h971dp-land-hdpi")
    fun aPageThatWasMovedByHandStaysWhereItIs() = onScreen(bars = 72f) {
        val vp = c.viewport
        vp.place(vp.scale, 0f, 0f, now.left - c.pageLeft(h.slot()) * vp.scale - 40f, now.top - c.pageTop(h.slot()) * vp.scale - 60f)
        c.onViewportChanged()
        val moved = now
        graphs.session!!.press("x²")
        rest()
        assertStays("while one types", moved, now)
        graphs.cancel()
        rest()
        assertEquals("and at the end, as far as the page may lie there", moved.scale, now.scale, 1e-4f)
        assertEquals(moved.left, now.left, 40f)
    }

    @Test
    @Config(qualifiers = "w915dp-h412dp-land-xhdpi")
    fun onAPhoneThatLiesDownItStandsBesideThePage() = onScreen(bars = 64f) { desk ->
        val d = c.density
        val left = keyboard.covers.getRight(Density(d), LayoutDirection.Ltr)
        assertTrue("$left", left > 300 * d)
        assertTrue(isSeen)
        assertEquals("a gap for writing beside it ends there too", 915 * d - left, desk.keyboardBeside!!, 1f)
        graphs.cancel()
        rest()
        assertStays("the page lies where it was", before, now)
    }

    /** There the page goes on to the end of the window, but in the bar of the system no handle can be taken hold of. */
    @Test
    @Config(qualifiers = "w915dp-h412dp-land-xhdpi")
    fun besideTheKeyboardNoHandleLiesInTheBarOfTheSystem() {
        systemBar = 24f
        // with the bar of a recording below the pills, so that it is as low as it can be
        onScreen(bars = 136f) {
            val handle = graphs.guest!!.nodes[AxisEnd.BOTTOM.ordinal].y / c.density
            assertTrue("$handle of 412", handle in 350f..(412f - 24f))
            assertTrue(isSeen)
        }
    }

    /** Measured by the width of that window alone the page is small, but there is room for every handle. */
    @Test
    @Config(qualifiers = "w915dp-h412dp-land-xhdpi")
    fun onAPhoneThatLiesDownAllFourHandlesAreThere() = onScreen(bars = 136f) {
        val guest = graphs.guest!!
        graphs.session!!.press("a x² + b")
        rest()
        lay(0.39f * c.viewport.baseScale)
        for (end in AxisEnd.entries) {
            val at = guest.nodes[end.ordinal]
            assertTrue("$end", guest.claim(at.x, at.y, PointerKind.STYLUS))
            guest.end(at.x, at.y, 0f, 0f, tap = false, cancelled = true)
        }
    }

    /** Shows the page at [scale] around its middle. */
    private fun lay(scale: Float) {
        c.animator.stop()
        c.viewport.zoomTo(scale, c.viewport.focusX, c.viewport.focusY)
        c.onViewportChanged()
        settle()
    }

    /** The canvas may work out anew where a page lies, and the last bit of a float is no movement. */
    private fun assertStays(what: String, there: PageView, now: PageView) {
        assertEquals(what, there.scale, now.scale, 1e-4f)
        assertEquals(what, there.left, now.left, 0.5f)
        assertEquals(what, there.top, now.top, 0.5f)
    }
}
