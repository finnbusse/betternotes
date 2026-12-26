package de.finnbusse.betternotes.feature.editor.canvas

import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.model.PaperTemplate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** What a pull at the lines of a page does, in numbers. */
@RunWith(AndroidJUnit4::class)
class RoomPullTest {
    private val ruled = RoomPaper.of(PaperTemplate.RULED, RULED, 595f, 842f)
    private val squared = RoomPaper.of(PaperTemplate.GRID, FIVE_MM, 595f, 842f)
    private val dotted = RoomPaper.of(PaperTemplate.DOTTED, FIVE_MM, 595f, 842f)
    private val blank = RoomPaper.of(PaperTemplate.BLANK, 0f, 595f, 842f)

    /** The k-th printed line of ruled A4. */
    private fun ln(k: Int) = 76.5f + RULED * k

    private fun block(id: Long, end: Float, height: Float = 14f, isLine: Boolean = true) =
        RoomBlock(longArrayOf(id), end, 54f, end - height, 300f, end + 3f, isLine)

    /** Lines of writing on [rows] of [paper] (they end a little below their line), with the gap above the first of them. */
    private fun written(paper: RoomPaper, vararg rows: Int, above: Float = Float.NaN, objects: Set<Int> = emptySet()): RoomPull {
        val blocks = rows.mapIndexed { i, row -> block(i + 1L, paper.first + row * paper.step + 2f, isLine = row !in objects) }
        val split = blocks.first().end - 2f - paper.step + 7.8f
        return RoomPull(paper, RoomPlan(split, above, blocks.first().top, Float.NaN, Float.NaN, blocks))
    }

    @Test
    fun aPullRestsAroundEveryLineAndRunsFasterInBetween() {
        val pull = written(ruled, 7, 8, 9)
        // in lines: how far the finger has pulled, where the lines are shown
        val table = listOf(
            0f to 0f, 0.1f to 0f, 0.25f to 0f, 0.3f to 0.1f, 0.4f to 0.3f, 0.5f to 0.5f, 0.6f to 0.7f, 0.7f to 0.9f, 0.75f to 1f,
            1f to 1f, 1.2f to 1f, 1.25f to 1f, 1.375f to 1.25f, 1.5f to 1.5f, 1.75f to 2f, 2f to 2f, 2.24f to 2f, 7.5f to 7.5f,
        )
        for ((u, shown) in table) assertEquals("$u", shown, pull.shown(u * RULED) / RULED, 1e-3f)
    }

    @Test
    fun aPullNeverJumpsAndStaysWithinAQuarterOfALineOfTheFinger() {
        val pull = written(ruled, 12, above = ln(8))
        var last = pull.shown(pull.up)
        var y = pull.up
        while (y <= pull.down) {
            val shown = pull.shown(y)
            assertTrue("$y", abs(shown - y) <= RULED / 4 + 1e-3f)
            assertTrue("$y", shown >= last - 1e-3f && shown - last <= 2.01f * 0.05f)
            last = shown
            y += 0.05f
        }
    }

    @Test
    fun lettingGoAlwaysEndsOnALine() {
        val pull = written(ruled, 7)
        for ((u, line) in listOf(0.2f to 0, 0.49f to 0, 0.51f to 1, 1.4f to 1, 1.6f to 2, 5.1f to 5)) {
            assertEquals("$u", line * RULED, pull.kept(u * RULED), 1e-3f)
            assertEquals("$u", line, pull.amount(u * RULED))
        }
        assertEquals(1, pull.restsOn(1.2f * RULED))
        assertEquals(RoomPull.BETWEEN, pull.restsOn(1.3f * RULED))
    }

    /** A slider whose graph stays above the gap goes as far down as the page does, whatever lies below it. */
    @Test
    fun whatHasToStayOnThePageEndsThePull() {
        fun pull(paper: RoomPaper, kept: Float) = RoomPull(paper, RoomPlan(300f, Float.NaN, 320f, Float.NaN, Float.NaN, listOf(block(1, 334f), block(2, kept, isLine = false), block(3, 780f)), kept))
        val low = pull(ruled, ln(20) + 2f)
        assertEquals("until it ends on the last line", 9f, low.down / RULED, 1e-3f)
        assertEquals("only what is below it goes", 2, low.firstGoing(1000f))
        assertEquals("the same after a pull", 6f, low.movedBy(3 * RULED).down / RULED, 1e-3f)
        assertEquals("the line itself is farther down than it", pull(ruled, Float.NaN).down, pull(ruled, 320f).down, 1e-3f)
        assertEquals(842f - RoomPaper.EDGE - 700f, pull(blank, 700f).down, 1e-3f)
        assertEquals("it is as low as it can be", 0f, pull(blank, 830f).down, 0f)
        assertTrue(RoomPaper.of(PaperTemplate.RULED, RULED, 0f, 0f).down(300f, 700f).isInfinite())
    }

    @Test
    fun onBlankPaperTheLinesFollowTheFinger() {
        val pull = RoomPull(blank, RoomPlan(300f, 280f, 320f, Float.NaN, Float.NaN, listOf(block(1, 334f))))
        for (y in listOf(-30f, -10f, 3.3f, 51f, 100.1f)) assertEquals(y, pull.shown(y), 1e-3f)
        assertEquals(18, pull.amount(51f))
        assertEquals(51f, pull.kept(51f), 0f)
        assertEquals("nothing one could see", 0f, pull.kept(1.2f), 0f)
        assertEquals(0, pull.amount(1.2f))
    }

    @Test
    fun roomClosesUntilTheLastWholeLineBeforeWhatStays() {
        // 60 pt lie between them; 2 mm of them stay, two lines fit into the rest
        val pull = written(ruled, 10, above = ln(10) + 2 - 14 - 60)
        assertEquals(-2 * RULED, pull.up, 1e-3f)
        assertEquals("it stands there", -2 * RULED, pull.shown(-500f), 1e-3f)
        assertEquals(-2, pull.amount(-500f))
        val plain = RoomPull(blank, RoomPlan(300f, 280f, 320f, Float.NaN, Float.NaN, listOf(block(1, 334f))))
        assertEquals(-(40 - 5.7f), plain.up, 1e-3f)
        // what touches already cannot come closer
        assertEquals(0f, RoomPaper.of(PaperTemplate.BLANK, 0f, 595f, 842f).up(above = 320f, below = 318f), 0f)
        assertEquals("with nothing above it up to the edge of the page", -(100 - 5.7f), blank.up(Float.NaN, 100f), 1e-3f)
    }

    @Test
    fun theDashedLineStopsAtTheLastPrintedLine() {
        for ((row, lines) in listOf(7 to 23, 20 to 10, 28 to 2, 29 to 1)) {
            val pull = written(ruled, row)
            assertEquals("row $row", lines * RULED, pull.down, 1e-2f)
            assertEquals("row $row", lines * RULED, pull.shown(2000f), 1e-2f)
        }
        assertEquals("nothing below the last line can be pulled down", 0f, ruled.down(ln(29) + 4f), 0f)
        assertEquals(842f - 28.35f - 300f, blank.down(300f), 1e-3f)
        val dots = dotted.down(300f)
        assertEquals("whole steps on dotted paper", (dots / FIVE_MM).roundToInt() * FIVE_MM, dots, 0.02f)
        assertTrue(300f + dots <= 842f - 28.35f && 300f + dots + FIVE_MM > 842f - 28.35f)
    }

    @Test
    fun aPageCanBeWrittenDownToItsLastLine() {
        val pull = written(ruled, 28, 29)
        assertEquals("nothing leaves the page as long as nothing is pulled", 2, pull.firstGoing(0f))
        assertEquals("line 28 goes down to the last one, that on the last one leaves", 1, pull.firstGoing(RULED))
        assertEquals(0, pull.firstGoing(2 * RULED))
        // writing in the lower margin stays as well, until something is pulled down
        val margin = RoomPull(ruled, RoomPlan(700f, Float.NaN, 715f, Float.NaN, Float.NaN, listOf(block(1, ln(25)), block(2, 835f))))
        assertEquals(2, margin.firstGoing(0f))
        assertEquals(2, margin.firstGoing(-RULED))
        assertEquals(1, margin.firstGoing(RULED))
        // letters that hang below their line do not move it to the next one
        assertEquals(29, ruled.lineOf(ln(29) + 9f))
        assertEquals(29, ruled.lineOf(ln(29) - 6f))
    }

    @Test
    fun oneLineThenThreeThenAllOfThemLeaveThePage() {
        val pull = written(ruled, 25, 26, 27, 28, 29)
        assertEquals(listOf(0, 1, 2, 3, 4, 5), (0..5).map { pull.going(it * RULED) })
        assertEquals("pulled back they are here again", 0, pull.going(0f))
        assertEquals("closing room loses nothing", 0, pull.going(-RULED))
    }

    @Test
    fun whatStandsBelowTheFirstThatLeavesLeavesTooEvenAnObjectThatWouldFit() {
        // an image that ends high beside a drawing that ends low: by their ends, from top to bottom
        val pull = RoomPull(ruled, RoomPlan(500f, Float.NaN, 510f, Float.NaN, Float.NaN, listOf(block(1, 600f), block(2, 815f, 200f, false), block(3, 830f))))
        assertEquals(1, pull.firstGoing(RULED))
        assertEquals(listOf(2L, 3L), pull.plan.idsFrom(1).toList())
        assertTrue(!pull.onlyLines(1) && pull.onlyLines(2))
    }

    @Test
    fun withoutPrintedLinesNothingComesCloserThanACentimetreToTheEdge() {
        val end = 842f - 28.35f - 40f
        val pull = RoomPull(blank, RoomPlan(600f, Float.NaN, 700f, Float.NaN, Float.NaN, listOf(block(1, 720f), block(2, end))))
        assertEquals(0, pull.going(39.9f))
        assertEquals(1, pull.going(40.5f))
        assertEquals(2, pull.going(200f))
        val low = RoomPull(blank, RoomPlan(600f, Float.NaN, 700f, Float.NaN, Float.NaN, listOf(block(1, 838f))))
        assertEquals("what is lower already stays until it is pulled down", 0, low.going(-20f))
        assertEquals(1, low.going(5f))
        assertTrue(!dotted.holds(842f - 28.35f - FIVE_MM + 1f, FIVE_MM) && dotted.holds(842f - 28.35f - FIVE_MM - 1f, FIVE_MM))
    }

    @Test
    fun linesBeginOnTheFirstLineOfTheNewPageWithATwoCentimetreHead() {
        // rows 27 and 28 come to lie on the first and the second line
        val pull = written(ruled, 26, 27, 28)
        assertEquals(27 * RULED, pull.rise(1), 1e-2f)
        assertEquals("the last one alone begins there too", 28 * RULED, pull.rise(2), 1e-2f)
        // on squared paper the first line is close to the edge: the fifth one leaves two centimetres
        val squares = written(squared, 50, 52)
        val first = squares.plan.blocks[0].end - squares.rise(0)
        val line = squared.lineOf(first)
        assertTrue(squared.first + line * FIVE_MM >= 56.7f && squared.first + (line - 1) * FIVE_MM < 56.7f)
        assertEquals("whole squares", 0f, (squares.rise(0) / FIVE_MM) % 1f, 1e-2f)
    }

    @Test
    fun nothingLiesHigherThanACentimetreBelowTheEdgeOfTheNewPageAndNothingLowerThanBefore() {
        val drawing = RoomPull(ruled, RoomPlan(400f, Float.NaN, 420f, Float.NaN, Float.NaN, listOf(block(1, ln(28), height = 330f, isLine = false))))
        val top = drawing.plan.blocks[0].top - drawing.rise(0)
        assertTrue("$top", top >= 28.35f && top < 28.35f + RULED)
        val high = RoomPull(ruled, RoomPlan(10f, Float.NaN, 20f, Float.NaN, Float.NaN, listOf(block(1, 800f, height = 780f, isLine = false))))
        assertEquals("it cannot rise at all", 0f, high.rise(0), 0f)
        val plain = RoomPull(blank, RoomPlan(500f, Float.NaN, 600f, Float.NaN, Float.NaN, listOf(block(1, 640f, 40f), block(2, 700f))))
        assertEquals("its upper edge at two centimetres", 56.7f, plain.plan.blocks[0].top - plain.rise(0), 1e-3f)
        assertEquals(0f, blank.rise(end = 80f, top = 40f), 0f)
    }

    @Test
    fun aBoardHasNoLowerEdge() {
        val board = RoomPaper.of(PaperTemplate.GRID, FIVE_MM, 0f, 0f)
        val pull = RoomPull(board, RoomPlan(3000f, Float.NaN, 3010f, Float.NaN, Float.NaN, listOf(block(1, 3024f))))
        assertEquals(500 * FIVE_MM, pull.shown(500.1f * FIVE_MM), 0.1f)
        assertEquals(500, pull.amount(500.1f * FIVE_MM))
        assertEquals(0, pull.going(5000f))
        assertEquals(-300, pull.amount(-300 * FIVE_MM))
        assertEquals(RoomUnit.SQUARES, board.unit)
    }

    @Test
    fun everyPaperKnowsItsLines() {
        assertEquals(29, ruled.last)
        assertEquals(76.5f, ruled.first, 0f)
        val cornell = RoomPaper.of(PaperTemplate.CORNELL, RULED, 595f, 842f)
        assertEquals(102f, cornell.first, 1e-3f)
        assertEquals("the last one above the summary", 21, cornell.last)
        // what is written into the summary has no lines; it stays as long as there is page below it
        assertTrue(cornell.holds(700f, RULED) && !cornell.holds(800f, RULED))
        assertTrue(!cornell.holds(cornell.first + cornell.last * RULED, RULED))
        assertTrue("the summary can be pulled apart too", cornell.down(700f) >= 4 * RULED)
        assertEquals(842f % FIVE_MM / 2, squared.first, 1e-3f)
        assertTrue(squared.first + squared.last * FIVE_MM <= 842f && squared.first + (squared.last + 1) * FIVE_MM > 842f)
        val mm = RoomPaper.of(PaperTemplate.GRAPH_MM, 2.8346f, 595f, 842f)
        assertEquals("half centimetres", 14.173f, mm.step, 1e-2f)
        val music = RoomPaper.of(PaperTemplate.MUSIC, 5.6693f, 595f, 842f)
        assertEquals("the lowest line of the first staff", 60f + 4 * 5.6693f, music.first, 1e-3f)
        assertTrue(music.first + music.last * music.step <= 812f)
        assertEquals(RoomUnit.LINES, music.unit)
        assertEquals("a page of a PDF has no lines", 0f, blank.step, 0f)
    }

    @Test
    fun aSecondPullGoesOnWhereTheFirstOneEnded() {
        val first = written(ruled, 25, 26, above = ln(23))
        val second = first.movedBy(2 * RULED)
        assertEquals(first.up - 2 * RULED, second.up, 1e-2f)
        assertEquals(first.down - 2 * RULED, second.down, 1e-2f)
        assertEquals(first.going(4 * RULED), second.going(2 * RULED))
        assertEquals(first.going(3 * RULED), second.going(1 * RULED))
    }

    @Test
    fun oneMovementIsOneTick() {
        val pull = written(ruled, 27, 28, above = ln(25) - 15f)
        val feel = RoomFeel(pull)
        fun at(u: Float) = feel.moved(u * RULED)
        assertNull(at(0.1f))
        assertNull("not there yet", at(0.6f))
        assertEquals(Tick.SNAP, at(0.8f))
        assertNull("still there", at(1.1f))
        assertNull("trembling at the edge of a line", at(1.3f) ?: at(1.2f) ?: at(1.3f))
        assertEquals("the last line would leave the page", Tick.THRESHOLD, at(1.55f))
        assertEquals(Tick.SNAP, at(2f))
        assertNull(at(1.6f))
        assertEquals(Tick.SNAP, at(1f))
        assertEquals(Tick.SNAP, at(0f))
        assertEquals("one line can be closed", -1, pull.amount(-500f))
        assertEquals(Tick.SNAP, at(-1f))
        assertEquals(Tick.REJECT, at(-1.4f))
        assertNull("once per contact", at(-1.8f) ?: at(-1.3f) ?: at(-1.2f) ?: at(-1.4f))
        assertNull(at(-0.9f))
        assertEquals("it meets the text again", Tick.REJECT, at(-1.4f))
    }

    @Test
    fun blocksComeOutOfThePlanFromTopToBottom() {
        val out = floatArrayOf(300f, 280f, 310f, 2f, Float.NaN, Float.NaN, Float.NaN, 350f, 324f, 350f, 324f)
        val blocks = RoomPlan.blocksOf(longArrayOf(7, 8, 9, 12), out)
        assertEquals(listOf(324f, 350f), blocks.map { it.first })
        assertEquals(listOf(listOf(8L, 12L), listOf(7L, 9L)), blocks.map { it.second.toList() })
    }

    @Test
    fun itIsSaidInTheWordsOfThePaper() {
        fun words(tag: String) = ApplicationProvider.getApplicationContext<android.content.Context>()
            .let { it.createConfigurationContext(Configuration(it.resources.configuration).apply { setLocale(Locale.forLanguageTag(tag)) }) }
            .let { RoomWords(it.resources) }
        val de = words("de")
        val en = words("en")
        assertEquals(listOf("+1 Zeile", "+2 Zeilen", "−1 Zeile", "−3 Zeilen"), listOf(1, 2, -1, -3).map { de.amount(RoomUnit.LINES, it) })
        assertEquals(listOf("+1 line", "+2 lines", "−1 line"), listOf(1, 2, -1).map { en.amount(RoomUnit.LINES, it) })
        assertEquals(listOf("+1 Kästchen", "+3 Kästchen"), listOf(1, 3).map { de.amount(RoomUnit.SQUARES, it) })
        assertEquals(listOf("+1 square", "+3 squares"), listOf(1, 3).map { en.amount(RoomUnit.SQUARES, it) })
        assertEquals("+1,5 cm", de.amount(RoomUnit.CENTIMETRES, written(dotted, 10).amount(3 * FIVE_MM)))
        assertEquals("+1.8 cm", en.amount(RoomUnit.CENTIMETRES, 18))
        assertEquals("−2,0 cm", de.amount(RoomUnit.CENTIMETRES, -20))
        assertEquals("2 auf neue Seite", de.going(RoomUnit.LINES, 2, onlyLines = true))
        assertEquals("1 to new page", en.going(RoomUnit.LINES, 1, onlyLines = true))
        assertEquals("1 Zeile auf neue Seite", de.going(RoomUnit.SQUARES, 1, onlyLines = true))
        assertEquals("2 Zeilen auf neue Seite", de.going(RoomUnit.CENTIMETRES, 2, onlyLines = true))
        assertEquals("2 Teile auf neue Seite", de.going(RoomUnit.LINES, 2, onlyLines = false))
        assertEquals("2 items to new page", en.going(RoomUnit.SQUARES, 2, onlyLines = false))
        assertEquals("1 Zeile auf Seite 8", de.moved(1, onlyLines = true, page = 8))
        assertEquals("2 lines on page 8", en.moved(2, onlyLines = true, page = 8))
    }

    private companion object {
        const val RULED = 25.5f
        const val FIVE_MM = 14.17f
    }
}
