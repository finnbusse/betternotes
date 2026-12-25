package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.ui.geometry.Rect
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.editor.canvas.InkMap
import de.finnbusse.betternotes.feature.editor.canvas.PageView
import de.finnbusse.betternotes.feature.editor.canvas.PrintedGrid
import kotlin.math.abs
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val CM = 28.3465f
private const val SQUARE = CM / 2

/** Where new axes appear, on a tablet of 1280 x 800 dp and a phone of 412 x 915 dp with two px per dp. */
class PlotPlaceTest {
    private val d = 2f
    private val grid = PrintedGrid.of(PaperTemplate.GRID, SQUARE, 595f, 842f)
    private val tablet = PageView(1.69f * d, (1280 - 595 * 1.69f) / 2 * d, 92f * d)
    private val pills = Rect(0f, 0f, 1280 * d, 72 * d)
    private val toolbar = Rect(12 * d, 180 * d, 68 * d, 620 * d)

    private fun card(left: Float, top: Float, right: Float, bottom: Float) = Rect(left * d, top * d, right * d, bottom * d)

    private fun room(view: PageView, taken: List<Rect>) =
        PlotRoom(Rect(0f, 0f, 1280 * d, 800 * d), view, 595f, 842f, taken, d, isPhone = false)

    /** The place of axes and handles on the screen as [spot] says, [scale] and left/top as they are then. */
    private fun PlotSpot.area(now: PageView, tick: Float = CM): Rect {
        val v = view ?: now
        val a = PlotArea.of(originX, originY, tick, tick, range)
        val h = PlotGuest.roomOfHandles(tick, tick, d, v.scale)
        return Rect(v.left + a.left * v.scale - h[0], v.top + a.top * v.scale - h[1], v.left + a.right * v.scale + h[2], v.top + a.bottom * v.scale + h[3])
    }

    private fun assertOnACrossing(s: PlotSpot) {
        for ((v, first) in listOf(s.originX to grid.x0, s.originY to grid.y0)) {
            val lines = (v - first) / SQUARE
            assertEquals("$v", lines.roundToInt().toFloat(), lines, 0.01f)
        }
    }

    @Test
    fun theyLieWhereNothingIsWritten() {
        val taken = listOf(pills, toolbar, card(904f, 250f, 1264f, 716f))
        val map = InkMap.of(2560, 1600, d)
        val empty = PlotPlace.find(room(tablet, taken), map, grid, CM, CM)
        assertNull("the page stays", empty.view)
        assertEquals(GraphRange(), empty.range)
        assertOnACrossing(empty)
        val a = empty.area(tablet)
        assertTrue("$a", taken.none { it.inflate(12 * d - 0.5f).overlaps(a) })
        // writing in the upper half: they go below it
        val writing = Rect(300 * d, 100 * d, 700 * d, 210 * d)
        map.addBox(writing)
        val below = PlotPlace.find(room(tablet, taken), map, grid, CM, CM)
        assertTrue("${below.area(tablet)}", below.area(tablet).top >= writing.bottom - 2 * map.cell)
    }

    @Test
    fun theyBecomeSmallerBeforeThePageMoves() {
        // the page is zoomed in, and there is less and less room between the pills and the card
        val sizes = listOf(800, 560, 440, 280).map { height ->
            val taken = listOf(pills, card(904f, 250f, 1264f, 716f), card(0f, 84f + height, 1280f, 1600f))
            PlotPlace.find(room(tablet, taken), InkMap.of(2560, 1600, d), grid, CM, CM)
        }
        assertEquals(listOf(4, 4, 3, 2), sizes.map { it.range.top })
        assertEquals("from the middle", listOf(5, 5, 4, 3), sizes.map { -it.range.left })
        assertTrue(sizes.take(3).all { it.view == null })
        val last = sizes.last()
        val view = last.view
        assertNotNull("now it does", view)
        assertTrue("smaller, so that it fits: ${view!!.scale}", view.scale < tablet.scale)
        val a = last.area(tablet)
        assertTrue("$a", a.top >= (72 + 12) * d - 1 && a.bottom <= (84 + 280 - 12) * d + 1)
    }

    @Test
    fun theyMakeWayForACardThatGrows() {
        fun session(x: Float, y: Float) = testSession().apply { moveOrigin(x, y) }
        val taken = listOf(pills, card(904f, 358f, 1264f, 716f))
        val grown = listOf(pills, card(904f, 262f, 1264f, 716f))
        val room = room(tablet, taken)
        // beside the card nothing happens, however high it is
        assertNull(PlotPlace.viewOf(room(tablet, grown), session(270f, 250f)))
        // above it they are in its way
        val above = testSession(range = GraphRange(-3, 3, -2, 2)).apply { moveOrigin(430f, 40f) }
        val far = tablet.copy(left = tablet.left + 200 * d, top = 270 * d)
        assertTrue(PlotPlace.isClear(room(far, listOf(pills, card(904f, 490f, 1264f, 716f))), above))
        val view = PlotPlace.viewOf(room(far, grown), above)!!
        assertEquals("the page keeps its size", far.scale, view.scale, 0f)
        assertTrue(PlotPlace.isClear(room(view, grown), above))
        assertTrue(PlotPlace.isClear(room, session(270f, 250f)))
    }

    @Test
    fun aPageThatIsHalfInViewComesTheRestOfTheWay() {
        // only the lowest 5 cm of the page are seen
        val view = PageView(tablet.scale, tablet.left, -(842f - 5 * CM) * tablet.scale + 92 * d)
        val taken = listOf(pills, toolbar)
        val spot = PlotPlace.find(room(view, taken), InkMap.of(2560, 1600, d), grid, CM, CM)
        assertEquals("there is room for all of them", GraphRange(), spot.range)
        assertOnACrossing(spot)
        val a = PlotArea.of(spot.originX, spot.originY, CM, CM, spot.range)
        assertTrue("on the page: $a", a.top >= 0 && a.bottom <= 842 && a.left >= 0 && a.right <= 595)
        assertEquals("only up or down", view.scale, spot.view!!.scale, 0f)
        assertTrue(taken.none { it.inflate(12 * d - 1f).overlaps(spot.area(view)) })
    }

    /** All that is in view is written on: they go to the nearest place that is free, further down before further up, and take the page along. */
    @Test
    fun theyLookOnAllOfThePage() {
        val taken = listOf(pills, card(904f, 250f, 1264f, 716f))
        // the page has been scrolled by 200 pt
        val room = room(tablet.copy(top = tablet.top - 200 * tablet.scale), taken)
        fun place(vararg written: ClosedFloatingPointRange<Float>): PlotSpot? {
            val map = InkMap.of(room.whole, d)
            for (y in written) map.addBox(Rect(room.whole.left, room.view.top + y.start * room.view.scale, room.whole.right, room.view.top + y.endInclusive * room.view.scale))
            return PlotPlace.findOnPage(room, map, grid, CM, CM)
        }
        fun PlotSpot.onPage() = PlotArea.of(originX, originY, CM, CM, range)
        val below = place(0f..500f)!!
        assertTrue(below.isFree)
        assertEquals(GraphRange(), below.range)
        assertOnACrossing(below)
        assertTrue("${below.onPage()}", below.onPage().top > 500 && below.onPage().top < 500 + CM && below.onPage().bottom < 842)
        assertTrue("all of it is seen", taken.none { it.inflate(12 * d - 1f).overlaps(below.area(room.view)) })
        val above = place(300f..842f)!!
        assertTrue("${above.onPage()}", above.onPage().bottom < 300 && above.onPage().bottom > 300 - CM)
        val both = place(300f..500f)!!
        assertTrue("further down: ${both.onPage()}", both.onPage().top > 500)
        val small = place(0f..500f, 690f..842f)!!
        assertEquals("smaller before they cover something", GraphRange(-3, 3, -2, 2), small.range)
        assertNull("there is no such place", place(0f..842f))
    }

    @Test
    fun onAPhoneTheyAreAsWideAsTheWindow() {
        val view = PageView(412f / 595 * d, 0f, 118 * d)
        val taken = listOf(Rect(8 * d, 8 * d, 404 * d, 64 * d), Rect(336 * d, 72 * d, 404 * d, 114 * d), card(8f, 541f, 404f, 907f))
        val room = PlotRoom(Rect(0f, 0f, 412 * d, 915 * d), view, 595f, 842f, taken, d, isPhone = true)
        val spot = PlotPlace.find(room, InkMap.of(824, 1830, d), grid, CM, CM)
        assertEquals(GraphRange(), spot.range)
        assertOnACrossing(spot)
        // the measure of the design: (412 - 64 - 30) / (F.right - F.left + 3.4 + .52 h)
        val s = spot.view!!.scale
        assertEquals((412 - 64 - 30) / (10 * CM + 19f + 3.4f + 0.52f * 7.0866f * 1.15f), s / d, 0.001f)
        val left = spot.view.left + (spot.originX - 5 * CM - 5f) * s - 15 * d
        assertEquals("the centre of the left handle", 32f * d, left, 0.5f)
        val a = spot.area(view)
        assertEquals("in the middle between the page number and the card", (114 + 12 + 541 - 12) / 2f * d, a.center.y, 1f)
        assertTrue(abs(a.center.x - 206 * d) < 1f)
    }

    /** Right below the task and flush with it, wherever it stands, but never so far out that the page would have to come off the edge of the window. */
    @Test
    fun onAPhoneTheyBeginWhereTheTaskBegins() {
        val view = PageView(412f / 595 * d, 0f, 118 * d)
        val taken = listOf(Rect(8 * d, 8 * d, 404 * d, 64 * d), card(8f, 541f, 404f, 907f))
        val room = PlotRoom(Rect(0f, 0f, 412 * d, 915 * d), view, 595f, 842f, taken, d, isPhone = true)
        for ((from, to) in listOf(37f to 140f, 150f to 260f, 400f to 560f)) {
            val map = InkMap.of(824, 1830, d)
            // the heading, and the task below it
            for ((above, below) in listOf(40 to 52, 72 to 90)) {
                map.addBox(Rect(view.left + from * view.scale, view.top + above * view.scale, view.left + to * view.scale, view.top + below * view.scale))
            }
            val spot = PlotPlace.find(room, map, grid, CM, CM)
            assertTrue(spot.isFree)
            assertOnACrossing(spot)
            val top = spot.originY - 4 * CM
            assertTrue("$from: $top", top > 90 && top < 90 + 4 * CM)
            val there = spot.view!!
            assertTrue("$from: the page is as wide as the window, ${there.left}", there.left <= 1f && there.left + 595 * there.scale >= room.window.right - 1f)
            val begin = there.left + from * there.scale
            assertTrue("$from: it begins at $begin", begin >= 0f && begin + (to - from) * there.scale <= room.window.right)
        }
    }

    @Test
    fun aBoardHasNoEdges() {
        val room = PlotRoom(Rect(0f, 0f, 2560f, 1600f), PageView(3.4f, 40f, -900f), 0f, 0f, listOf(pills), d, isPhone = false)
        val board = PrintedGrid.of(PaperTemplate.DOTTED, SQUARE, 0f, 0f)
        val spot = PlotPlace.find(room, InkMap.of(2560, 1600, d), board, CM, CM)
        assertNull(spot.view)
        val a = spot.area(room.view)
        assertTrue("$a", abs(a.center.x - 1280) < 60 && abs(a.center.y - (72 * d + 1600) / 2) < 60)
    }
}
