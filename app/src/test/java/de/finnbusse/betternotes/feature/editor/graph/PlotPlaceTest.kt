package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.ui.geometry.Rect
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.editor.canvas.InkMap
import de.finnbusse.betternotes.feature.editor.canvas.PageView
import de.finnbusse.betternotes.feature.editor.canvas.PrintedGrid
import kotlin.math.abs
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    private fun room(view: PageView, width: Float = 1280f, height: Float = 800f) = PlotRoom(Rect(0f, 72 * d, width * d, height * d), view, 595f, 842f)

    /** Something is written on the page from ([left], [top]) to ([right], [bottom]) pt. */
    private fun InkMap.write(view: PageView, left: Float, top: Float, right: Float, bottom: Float) =
        addBox(Rect(view.left + left * view.scale, view.top + top * view.scale, view.left + right * view.scale, view.top + bottom * view.scale))

    private fun PlotSpot.onPage() = PlotArea.of(originX, originY, CM, CM, range)

    private fun assertOnACrossing(s: PlotSpot) {
        for ((v, first) in listOf(s.originX to grid.x0, s.originY to grid.y0)) {
            val lines = (v - first) / SQUARE
            assertEquals("$v", lines.roundToInt().toFloat(), lines, 0.01f)
        }
    }

    private fun assertOnThePage(s: PlotSpot) {
        val a = s.onPage()
        val edge = PlotGuest.EDGE_PT - .5f
        assertTrue("$a", a.left >= edge && a.top >= edge && a.right <= 595 - edge && a.bottom <= 842 - edge)
    }

    @Test
    fun theyLieWhereNothingIsWritten() {
        val room = room(tablet)
        val map = InkMap.of(room.first, d)
        val empty = PlotPlace.find(room, map, grid, CM, CM)
        assertTrue(empty.isFree)
        assertEquals("as large as they are at most", GraphRange(), empty.range)
        assertOnACrossing(empty)
        assertOnThePage(empty)
        assertTrue("with room for a slider beside them", empty.onPage().right + PlotGuest.EDGE_PT + 65 < 595)
        map.write(tablet, 60f, 40f, 260f, 90f)
        val below = PlotPlace.find(room, map, grid, CM, CM)
        assertTrue("${below.onPage()}", below.onPage().top > 90 && below.onPage().top < 90 + 3 * CM)
        assertTrue("flush with it: ${below.onPage()}", abs(below.onPage().left - 60) < SQUARE)
    }

    @Test
    fun aPageThatIsHalfInViewIsFarEnoughInThatForAllOfThem() {
        // only the lowest 5 cm of the page are seen
        val view = PageView(tablet.scale, tablet.left, -(842f - 5 * CM) * tablet.scale + 92 * d)
        val room = room(view)
        val spot = PlotPlace.find(room, InkMap.of(room.first, d), grid, CM, CM)
        assertEquals("there is room for all of them", GraphRange(), spot.range)
        assertOnACrossing(spot)
        assertOnThePage(spot)
    }

    /** All that is in view is written on: they go to the nearest place that is free, further down before further up. */
    @Test
    fun theyLookOnAllOfThePage() {
        // the page has been scrolled by 200 pt
        val view = tablet.copy(top = tablet.top - 200 * tablet.scale)
        val room = room(view)
        fun place(vararg written: ClosedFloatingPointRange<Float>): PlotSpot? {
            val map = InkMap.of(room.whole, d)
            for (y in written) map.write(view, 0f, y.start, 595f, y.endInclusive)
            return PlotPlace.findOnPage(room, map, grid, CM, CM)
        }
        val below = place(0f..500f)!!
        assertTrue(below.isFree)
        assertEquals(GraphRange(), below.range)
        assertOnACrossing(below)
        assertOnThePage(below)
        assertTrue("${below.onPage()}", below.onPage().top > 500 && below.onPage().top < 500 + 1.5f * CM)
        val above = place(300f..842f)!!
        assertTrue("${above.onPage()}", above.onPage().bottom < 300 && above.onPage().bottom > 300 - 1.5f * CM)
        val both = place(300f..500f)!!
        assertTrue("further down: ${both.onPage()}", both.onPage().top > 500)
        val small = place(0f..500f, 690f..842f)!!
        assertEquals("smaller before they cover something", GraphRange(-3, 3, -2, 2), small.range)
        assertNull("there is no such place", place(0f..842f))
    }

    /** What is in view is full, and further down there is room: there too they stand flush with what is written, with room for a slider beside them. */
    @Test
    fun outOfViewTheyBeginWhereTheTextBeginsToo() {
        val room = room(tablet)
        fun place(vararg written: ClosedFloatingPointRange<Float>): PlotArea {
            val map = InkMap.of(room.whole, d)
            for (y in written) map.write(tablet, 54f, y.start, 541f, y.endInclusive)
            val spot = PlotPlace.findOnPage(room, map, grid, CM, CM)!!
            assertTrue(spot.isFree)
            assertEquals(GraphRange(), spot.range)
            assertOnACrossing(spot)
            assertOnThePage(spot)
            return spot.onPage()
        }
        val below = place(40f..420f)
        assertTrue("$below", below.top > 420 && below.top < 420 + 1.5f * CM)
        assertTrue("flush with it: $below", abs(below.left - 54) < SQUARE)
        // of two gaps that both are wide enough the nearer one, whatever a hair's breadth says
        for (end in 107..121) {
            val near = place(40f..end.toFloat(), 412f..440f, 735f..800f)
            assertTrue("$end: $near", near.top > end && near.bottom < 412)
        }
    }

    /** Right below the task and flush with it, wherever it stands, on a phone and on a tablet. */
    @Test
    fun theyBeginWhereTheTaskBegins() {
        for (room in listOf(room(PageView(412f / 595 * d, 0f, 118 * d), 412f, 915f), room(tablet))) {
            for ((from, to) in listOf(37f to 140f, 150f to 260f)) {
                val map = InkMap.of(room.first, d)
                // the heading, and the task below it
                for ((above, below) in listOf(40f to 52f, 72f to 90f)) map.write(room.view, from, above, to, below)
                val spot = PlotPlace.find(room, map, grid, CM, CM)
                assertTrue(spot.isFree)
                assertEquals(GraphRange(), spot.range)
                assertOnACrossing(spot)
                assertOnThePage(spot)
                val a = spot.onPage()
                assertTrue("$from: $a", a.top > 90 && a.top < 90 + 3 * CM)
                assertTrue("$from: $a", abs(a.left - from) < SQUARE)
            }
        }
    }

    /** On a phone that lies only the task is in view: they do not stand beside it for that, but below it, where the page glides to. */
    @Test
    fun whereOnlyAStripIsInViewTheyStandBelowTheTaskToo() {
        val room = room(PageView(1.5f * d, 11 * d, 92 * d), 915f, 412f)
        assertTrue(PlotPlace.isStrip(room, CM, CM))
        assertFalse(PlotPlace.isStrip(room(tablet), CM, CM))
        val map = InkMap.of(room.whole, d)
        map.write(room.view, 36f, 40f, 160f, 66f)
        map.write(room.view, 36f, 96f, 140f, 118f)
        val spot = PlotPlace.findBelow(room, map, grid, CM, CM)!!
        val a = spot.onPage()
        assertOnACrossing(spot)
        assertOnThePage(spot)
        assertEquals(GraphRange(), spot.range)
        assertTrue("$a", a.top > 118 && a.top < 118 + 3 * CM)
        assertTrue("$a", abs(a.left - 36) < SQUARE)
        // where the page is full below, only beside the task there may be room, and then nowhere
        map.write(room.view, 20f, 300f, 570f, 820f)
        assertTrue(PlotPlace.findBelow(room, map, grid, CM, CM)!!.onPage().run { bottom < 300 && left > 140 })
        map.write(room.view, 150f, 20f, 570f, 300f)
        assertNull(PlotPlace.findBelow(room, map, grid, CM, CM))
    }

    @Test
    fun aBoardHasNoEdges() {
        val room = PlotRoom(Rect(0f, 72 * d, 2560f, 1600f), PageView(3.4f, 40f, -900f), 0f, 0f)
        val board = PrintedGrid.of(PaperTemplate.DOTTED, SQUARE, 0f, 0f)
        val spot = PlotPlace.find(room, InkMap.of(room.first, d), board, CM, CM)
        val a = spot.onPage()
        assertEquals("in the middle of what is seen", 1280f, room.view.left + (a.left + a.right) / 2 * room.view.scale, 60f)
        assertEquals((72 * d + 1600) / 2, room.view.top + (a.top + a.bottom) / 2 * room.view.scale, 60f)
    }
}
