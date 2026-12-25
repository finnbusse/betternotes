package de.finnbusse.betternotes.feature.editor.canvas

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.feature.pdf.NativePdfToolkit
import de.finnbusse.betternotes.feature.pdf.PdfFixtures
import de.finnbusse.betternotes.feature.pdf.PdfTextRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Which strokes follow a line of print, and which stay what the hand drew: a hand that trembles and
 * comes down beside its aim, on the lines of a worksheet (`pdf/worksheet.pdf`).
 */
@RunWith(AndroidJUnit4::class)
class RowCatchTest {
    private companion object {
        /** Millimetres on the glass per pt: a page as wide as a tablet lying, standing, zoomed in, and on a phone. */
        const val LYING = 0.39f
        const val STANDING = 0.27f
        const val ZOOMED = 1.1f
        const val PHONE = 0.115f

        const val BRUSH = 14f

        val sheet: List<PdfTextRow> by lazy { rows(0) }

        fun rows(page: Int): List<PdfTextRow> = NativePdfToolkit.textRows(PdfFixtures.copy("worksheet.pdf").path, listOf(page)).single()
    }

    /** What became of a stroke: the way it was led at the end, null when it is the hand's. */
    private class Mark(val from: Float, val y: Float, val to: Float, val height: Float, val begin: Float, val changes: Int, val caughtAt: Int)

    private val catch = RowCatch()

    /** [lost]: gets the number of the sample at which a caught stroke was let go. */
    private fun mark(pts: List<Pt>, mmPerPt: Float = LYING, brush: Float = BRUSH, rows: List<PdfTextRow> = sheet, lost: (Int) -> Unit = {}): Mark? {
        catch.begin(rows, brush, mmPerPt)
        var changes = 0
        var caughtAt = -1
        for ((i, p) in pts.withIndex()) {
            val before = catch.isCaught
            if (!catch.add(p.x, p.y, i * PrintHand.STEP_MS.toFloat())) continue
            changes++
            if (catch.isCaught && !before) {
                assertEquals("caught once at most", -1, caughtAt)
                caughtAt = i
            }
            if (before && !catch.isCaught) lost(i)
        }
        if (!catch.isCaught) return null.also { catch.end() }
        val g = FloatArray(7)
        catch.guide(g)
        catch.end()
        assertEquals(g[1], g[3], 0f)
        assertEquals(g[1], g[6], 0f)
        assertEquals("it runs away from where it begins", g[5], g[0], 0f)
        return Mark(min(g[0], g[2]), g[1], max(g[0], g[2]), g[4], g[5], changes, caughtAt)
    }

    /** The line whose first word begins at ([l], [t]). */
    private fun row(l: Int, t: Int, rows: List<PdfTextRow> = sheet) = rows.single { abs(it.l - l) < 1 && abs(it.t - t) < 1 }

    private val trifft = row(57, 110)
    private val winkel = row(57, 153)

    private fun assertOn(row: PdfTextRow, mark: Mark?, what: String = "") {
        assertTrue("$what: caught", mark != null)
        assertEquals("$what: at the middle of the line", row.middle, mark!!.y, 0.01f)
        assertEquals("$what: as high as the line", row.height, mark.height, 0.01f)
    }

    // ----------------------------------------------------------------- what is caught

    @Test
    fun whoeverMarksALineMarksThisLine() {
        // a hand hits a line of 11 pt to about a millimetre, whatever the size of the page; on a phone it has zoomed in
        for ((name, mmPerPt) in listOf("lying" to LYING, "standing" to STANDING, "zoomed" to ZOOMED)) {
            var right = 0
            var all = 0
            val wrong = ArrayList<String>()
            for (seed in 1..40) for (r in sheet) {
                if ((r.r - r.l) * mmPerPt < 12) continue // a single short word is marked slowly and well, or not at all
                val hand = PrintHand(mmPerPt, seed * 1000 + sheet.indexOf(r))
                val beside = min(0.4f * r.height, 0.75f / mmPerPt)
                val y = r.middle + hand.gauss(beside)
                val pts = hand.draw(hand.usual(), r.l + hand.gauss(0.5f / mmPerPt), y, r.r + hand.gauss(1f / mmPerPt), y)
                all++
                val m = mark(pts, mmPerPt)
                if (m != null && abs(m.y - r.middle) < 0.01f) right++ else wrong += "${r.l.toInt()}/${r.t.toInt()} seed $seed: ${m?.y ?: "free"}, farthest ${PrintHand.farthest(pts, r.middle) * mmPerPt} mm"
            }
            assertTrue("$name: $right of $all; ${wrong.take(5)}", right >= 0.985 * all)
        }
    }

    @Test
    fun itIsCaughtWithinTheFirstMillimetres() {
        var latest = 0f
        for (seed in 1..200) {
            val hand = PrintHand(LYING, seed)
            val pts = hand.draw(hand.usual().copy(drift = 0f), winkel.l, winkel.middle + 1.5f, winkel.r, winkel.middle + 1.5f)
            val m = mark(pts)
            assertOn(winkel, m, "seed $seed")
            latest = maxOf(latest, (pts[m!!.caughtAt].x - pts[0].x) * LYING)
        }
        assertTrue("$latest mm", latest < 5.2f)
    }

    @Test
    fun theMarkBeginsAtTheBeginningOfTheWord() {
        fun begin(x: Float, to: Float = x + 60) = mark(PrintHand(LYING).draw(PrintHand.Way(tremble = 0f), x, winkel.middle, to, winkel.middle))!!.begin
        // Winkel zwischen dem …: 57–88, 91–132, 134–154
        val words = winkel.w
        assertEquals("before the line", words[0], begin(words[0] - 5), 0f)
        assertEquals("in the first letter", words[2], begin(words[2] + 4), 0f)
        assertEquals("between two words", words[2], begin(words[2] - 1.5f), 0f)
        assertEquals("on the last bit of the word before", words[2], begin(words[1] - 1), 0f)
        assertEquals("further in only the rest is meant", words[2] + 20, begin(words[2] + 20), 0.05f)
        // from the right to the left it is the end of the word
        assertEquals(words[5], begin(words[5] - 4, words[5] - 70), 0f)
        assertEquals(words[5], begin(words[5] + 1.5f, words[5] - 70), 0f)
        assertEquals(words[5] - 9, begin(words[5] - 9, words[5] - 70), 0.05f)
        val m = mark(PrintHand(LYING).draw(PrintHand.Way(), words[5] - 4, winkel.middle, words[1], winkel.middle))!!
        assertTrue("and goes to the left", m.from < winkel.l && m.to == words[5])
    }

    @Test
    fun headingsAndSmallPrintAreMarkedAsHighAsTheyAre() {
        for ((l, t, height) in listOf(Triple(57, 77, 20f), Triple(57, 799, 9f))) {
            val r = row(l, t)
            val m = mark(PrintHand(LYING, 3).draw(PrintHand.Way(), r.l, r.middle + 1, r.r, r.middle))
            assertOn(r, m)
            assertEquals(height, m!!.height, 0.05f)
        }
        val slide = rows(1)
        val title = slide.maxBy { it.height }
        assertOn(title, mark(PrintHand(STANDING).draw(PrintHand.Way(), title.l, title.middle + 4, title.r, title.middle + 2), STANDING, rows = slide))
    }

    @Test
    fun aHandThatDriftsKeepsItsLine() {
        for (drift in listOf(-4f, 4f)) for (seed in 1..50) {
            // 16 cm along the last task, 0.4 mm down to the next line: nobody notices that
            val r = row(57, 570)
            val pts = PrintHand(LYING, seed).draw(PrintHand.Way(tremble = 0.2f, drift = drift), r.l, r.middle, r.r, r.middle)
            assertOn(r, mark(pts), "drift $drift, seed $seed")
        }
    }

    @Test
    fun theWayAPenIsLiftedChangesNothing() {
        for (seed in 1..100) {
            val hand = PrintHand(LYING, seed)
            val way = PrintHand.Way(flickX = hand.gauss(2f), flickY = if (seed % 2 == 0) 4f else -4f, speed = 180f)
            assertOn(trifft, mark(hand.draw(way, trifft.l, trifft.middle, 230f, trifft.middle)), "seed $seed")
        }
    }

    @Test
    fun goingOverALineAgainMakesOneMark() {
        val hand = PrintHand(LYING, 5)
        val y = winkel.middle
        val m = mark(hand.draw(PrintHand.Way(), 134f, y, 214f, y + 3, 100f, y - 2, 210f, y + 2, 94f, y))
        assertOn(winkel, m)
        assertEquals("as far back as the pen went", 94f, m!!.from, 1f)
        // the pen starts to the left of the word by a hair, or slips back when it lands: that is no way back
        val slipped = mark(hand.draw(PrintHand.Way(hookX = 1.2f), 134f, y, 214f, y))
        assertEquals(134f, slipped!!.from, 0.5f)
    }

    // ----------------------------------------------------------------- where it ends

    @Test
    fun itStopsWhereThePrintStops() {
        val hand = PrintHand(LYING, 2)
        val m = mark(hand.draw(PrintHand.Way(), trifft.l, trifft.middle, trifft.r + 8 / LYING, trifft.middle))
        assertOn(trifft, m)
        assertEquals("a millimetre behind the last word", trifft.r + 1 / LYING, m!!.to, 0.01f)
        assertEquals("told once where it goes", 1, m.changes)
    }

    @Test
    fun aColumnIsLeftOnlyOnPurpose() {
        val beside = row(310, 110)
        val hand = PrintHand(LYING, 4)
        fun to(x: Float) = mark(hand.draw(PrintHand.Way(), trifft.l + 100, trifft.middle, x, trifft.middle))!!.to
        assertEquals("into the gap", trifft.r + 1 / LYING, to(beside.l - 3), 0.01f)
        assertEquals("a letter of the other column", trifft.r + 1 / LYING, to(beside.l + 9), 0.01f)
        assertEquals("on in the other column", beside.r + 1 / LYING, to(beside.l + 60), 0.01f)
    }

    @Test
    fun aRowOfATableIsMarkedFromCellToCell() {
        val cells = listOf(row(64, 405), row(167, 405), row(275, 405), row(435, 405))
        val hand = PrintHand(LYING, 6)
        val y = cells[0].middle
        fun to(x: Float) = mark(hand.draw(PrintHand.Way(), cells[0].l, y, x, y))!!.to
        assertEquals("one cell", cells[0].r + 1 / LYING, to(cells[0].r + 6), 0.01f)
        assertEquals("two of them", cells[1].r + 1 / LYING, to(cells[1].r), 0.01f)
        assertEquals("all of them", cells[3].r + 1 / LYING, to(cells[3].r + 4), 0.01f)
        // and back
        val m = mark(hand.draw(PrintHand.Way(), cells[2].r, y, cells[0].l, y))!!
        assertTrue(m.to == cells[2].r && m.from < cells[0].l)
    }

    @Test
    fun whatIsWrittenBehindThePrintCanBeMarkedWithIt() {
        // "Name:" and what stands on the line behind it
        val name = row(300, 42)
        val m = mark(PrintHand(LYING, 8).draw(PrintHand.Way(), name.l, name.middle, 420f, name.middle))
        assertOn(name, m)
        assertTrue("$m", m!!.to > 420)
    }

    // ----------------------------------------------------------------- what is not caught

    /** None of the strokes of 60 hands is caught, or stays caught. */
    private fun assertFree(what: String, mmPerPt: Float = LYING, brush: Float = BRUSH, never: Boolean = false, stroke: PrintHand.(PrintHand.Way) -> List<Pt>) {
        for (seed in 1..60) {
            val hand = PrintHand(mmPerPt, seed)
            var lost = -1
            val m = mark(hand.stroke(hand.usual().copy(drift = 0f)), mmPerPt, brush) { lost = it }
            assertNull("$what, seed $seed: led on the line at ${m?.y}", m)
            if (never) assertEquals("$what, seed $seed: was caught for a moment", -1, lost)
        }
    }

    @Test
    fun strokesAcrossAndBesideTheLinesAreFree() {
        assertFree("straight down", never = true) { draw(it, 150f, 112f, 151f, 240f) }
        assertFree("up through three lines", never = true) { draw(it, 150f, 240f, 158f, 180f) }
        assertFree("a line in the margin", never = true) { draw(it, 46f, 110f, 46f, 300f) }
        assertFree("across", never = true) { draw(it, 60f, 112f, 280f, 300f) }
        assertFree("under a picture", never = true) { draw(it, 340f, 345f, 520f, 346f) }
        assertFree("beside the text, away from it", never = true) { draw(it, 240f, 187f, 280f, 188f) }
        assertFree("from far beside the text", never = true) { draw(it, 25f, trifft.middle, 200f, trifft.middle) }
        assertFree("a dot", never = true) { draw(it.copy(flickX = 0f, flickY = 0f), 100f, trifft.middle, 102f, trifft.middle) }
        assertFree("a hook", never = true) { draw(it, 90f, 130f, 96f, 140f, 112f, 112f) }
    }

    @Test
    fun aLineUnderTheWordsWithAThinPenStaysUnderThem() {
        // under the letters of the last task, where the next line is far enough away to say what is meant
        val r = row(57, 549)
        assertFree("underlined", brush = 5f, never = true) { draw(it.copy(hookY = 0f), r.l, r.b + 1, r.r, r.b + 1) }
        assertOn(r, mark(PrintHand(LYING).draw(PrintHand.Way(), r.l, r.middle, r.r, r.middle), brush = 5f), "the same pen on the letters")
    }

    @Test
    fun whatIsCircledStaysACircle() {
        // a word, three words, a paragraph; begun at the left, on top, at the right and below
        for (from in listOf(180f, 215f, 270f, 300f, 0f, 90f)) {
            assertFree("a word from $from") { around(158f, 144.8f, 34f, 11f, from, it) }
            assertFree("some words from $from") { around(170f, 144.8f, 70f, 16f, from, it) }
            assertFree("a paragraph from $from") { around(171f, 222f, 125f, 30f, from, it) }
            assertFree("a word, zoomed in, from $from", mmPerPt = ZOOMED) { around(158f, 144.8f, 34f, 11f, from, it) }
        }
    }

    @Test
    fun scribblesAndWavesAreFree() {
        assertFree("scribbled over a paragraph") { draw(it, *FloatArray(24) { i -> if (i % 2 == 0) (if (i % 4 == 0) 80f else 200f) else 115f + 3 * i }) }
        assertFree("a wave") { draw(it, *FloatArray(60) { i -> if (i % 2 == 0) 60f + 3 * i else 130f + if (i % 4 == 1) 4 else -4 }) }
        assertFree("an arrow to the next paragraph") { draw(it, 60f, 145f, 200f, 144f, 262f, 215f) }
    }

    @Test
    fun aStrokeThatLeavesItsLineIsTheHandsAtOnce() {
        for (seed in 1..60) for (down in listOf(-1, 1)) {
            var lost = -1
            val hand = PrintHand(LYING, seed)
            // 4 cm along the line, then away from it at 45 degrees
            val line = row(57, 167)
            val y = line.middle
            val pts = hand.draw(hand.usual().copy(drift = 0f), 60f, y, 163f, y, 223f, y + 60 * down)
            assertNull("seed $seed", mark(pts) { lost = it })
            assertTrue("it was on a line before", lost > 0)
            // a line and a half away: from there on it has to be quick, whatever the speed of the hand
            val left = pts.indexOfLast { abs(it.y - y) < 1.5f * line.height } + 1
            val late = (lost - left) * PrintHand.STEP_MS
            assertTrue("seed $seed: let go $late ms after it had left", late <= 60)
        }
    }

    @Test
    fun aHandThatFindsAnotherLineIsNotLedOnTheFirst() {
        // It comes down high up on a line and goes on along the next one: whatever is made of that, no mark on the first.
        val next = row(57, 167)
        for (seed in 1..100) {
            val hand = PrintHand(LYING, seed)
            val pts = hand.draw(PrintHand.Way(tremble = 0.15f), 60f, winkel.middle + 3, 72f, next.middle - 2, 130f, next.middle, 270f, next.middle)
            val m = mark(pts)
            if (m != null) assertOn(next, m, "seed $seed")
        }
    }

    @Test
    fun withoutPrintNothingIsCaught() {
        val pts = PrintHand(LYING).draw(PrintHand.Way(), 60f, 200f, 300f, 200f)
        assertNull(mark(pts, rows = rows(2)))
        assertTrue(rows(2).isEmpty())
        catch.begin(emptyList(), BRUSH, LYING)
        assertTrue("and nothing is looked at", catch.isFree)
    }

    @Test
    fun aStrokeKnowsNothingOfTheOneBefore() {
        val y = trifft.middle
        val along = PrintHand(LYING).draw(PrintHand.Way(), trifft.l, y, trifft.r, y)
        val first = mark(along)!!
        catch.begin(sheet, BRUSH, LYING)
        for ((i, p) in along.take(along.size / 2).withIndex()) catch.add(p.x, p.y, i * 4f)
        assertTrue(catch.isCaught)
        // taken back in the middle; the next one is across
        assertNull(mark(PrintHand(LYING).draw(PrintHand.Way(), 100f, 100f, 100f, 200f)))
        assertFalse(catch.isCaught)
        val again = mark(along)!!
        assertEquals(listOf(first.from, first.y, first.to, first.height, first.begin), listOf(again.from, again.y, again.to, again.height, again.begin))
    }

    @Test
    fun onAPhoneTheZoomedPageIsLikeAnyOther() {
        val r = row(57, 549)
        // seen as a whole a line is a millimetre high there: the nearest one is meant
        assertOn(r, mark(PrintHand(PHONE, 1).draw(PrintHand.Way(tremble = 0.05f), r.l, r.middle, r.r, r.middle), PHONE))
        assertOn(r, mark(PrintHand(ZOOMED, 1).draw(PrintHand.Way(tremble = 0.3f), r.l, r.middle + 2, r.l + 60, r.middle - 2), ZOOMED))
    }
}
