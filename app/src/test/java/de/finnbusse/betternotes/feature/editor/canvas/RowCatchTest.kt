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

    /** What became of a stroke: the mark on its line, null when it is the hand's. */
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
        val lifted = catch.lift()
        if (lifted) {
            assertTrue(catch.isCaught)
            changes++
            if (caughtAt < 0) caughtAt = pts.size
        }
        if (!catch.isCaught) return null.also { catch.end() }
        val g = FloatArray(7)
        catch.guide(g)
        catch.end()
        assertEquals(g[1], g[3], 0f)
        assertEquals(g[1], g[6], 0f)
        assertEquals("it runs away from where it begins", g[5], g[0], 0f)
        val end = if (lifted) g[2] else if (g[2] > g[0]) min(g[2], pts.maxOf { it.x }) else max(g[2], pts.minOf { it.x })
        return Mark(min(g[0], end), g[1], max(g[0], end), g[4], g[5], changes, caughtAt)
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
    fun aPenThatRestsFirstOrIsSlowIsCaughtTheSame() {
        for (seed in 1..60) for (way in listOf(PrintHand.Way(restMs = 300f), PrintHand.Way(restMs = 900f), PrintHand.Way(speed = 12f), PrintHand.Way(restMs = 500f, speed = 25f))) {
            val pts = PrintHand(STANDING, seed).draw(way.copy(noise = 0.03f), winkel.l + 2, winkel.middle, winkel.r, winkel.middle)
            assertOn(winkel, mark(pts, STANDING), "seed $seed, $way")
        }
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
        assertTrue("and goes to the left, as far as the pen was in a word", m.from == words[2] && m.to == words[5])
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

    /** A task whose number is as high as three lines, and its text beside it. */
    @Test
    fun theLineBesideALargeNumberIsMeant() {
        val number = PdfTextRow(71f, 90.2f, 102.8f, 129.5f, floatArrayOf(71f, 102.8f))
        val lines = List(3) { PdfTextRow(106f, 98.4f + 12 * it, 341.5f, 108.4f + 12 * it, floatArrayOf(106f, 210f, 213f, 341.5f)) }
        for (seed in 1..60) for ((i, line) in lines.withIndex()) {
            val hand = PrintHand(LYING, seed)
            val y = line.middle + hand.gauss(0.8f)
            val m = mark(hand.draw(hand.usual().copy(drift = 0f), 74f, y, 340f, y), rows = lines + number)
            assertOn(line, m, "line $i, seed $seed")
            assertEquals("with the number", number.l, m!!.from, 0f)
            assertEquals(line.r, m.to, 0f)
            // and from the line into the number
            val back = mark(hand.draw(hand.usual().copy(drift = 0f), 340f, y, 72f, y), rows = lines + number)
            assertOn(line, back, "back, line $i, seed $seed")
            assertEquals(number.l, back!!.from, 0f)
        }
        // what is large and long is a heading: the small print behind it changes nothing
        val heading = PdfTextRow(71f, 90f, 200f, 110f, floatArrayOf(71f, 130f, 135f, 200f))
        val small = PdfTextRow(206f, 98f, 260f, 107f, floatArrayOf(206f, 260f))
        val m = mark(PrintHand(LYING).draw(PrintHand.Way(), 72f, heading.middle, 258f, heading.middle), rows = listOf(heading, small))
        assertOn(heading, m)
        assertEquals(small.r, m!!.to, 0f)
    }

    /** Words of two and three letters, and the end of a word that was left out before. */
    @Test
    fun aShortStrokeIsLookedAtWhenThePenIsLifted() {
        var words = 0
        for (mmPerPt in listOf(LYING, STANDING)) for (seed in 1..20) for (r in sheet) for (i in r.w.indices step 2) {
            val (a, b) = r.w[i] to r.w[i + 1]
            if (r.height > 12 || (b - a) * mmPerPt !in 2.8f..5f) continue
            words++
            val hand = PrintHand(mmPerPt, seed)
            val y = r.middle + hand.gauss(0.3f / mmPerPt)
            val way = PrintHand.Way(tremble = 0.1f, hookX = hand.gauss(0.2f), hookY = hand.gauss(0.2f), flickY = hand.gauss(0.3f), speed = 40f)
            val m = mark(hand.draw(way, a + 1, y, b - 1, y), mmPerPt)
            assertOn(r, m, "$a/${r.t}, seed $seed")
            assertEquals("$a/${r.t}, seed $seed: from its first letter", a, m!!.from, 0f)
            assertEquals("$a/${r.t}, seed $seed: to its last one", b, m.to, 0f)
        }
        assertTrue("$words words", words > 200)
        // the last letters of a long word: the rest of it stays as it is
        val end = winkel.w[3]
        val m = mark(PrintHand(LYING).draw(PrintHand.Way(tremble = 0.05f, speed = 40f), end - 7, winkel.middle + 1, end + 1, winkel.middle + 1))
        assertOn(winkel, m)
        assertEquals(end - 7, m!!.from, 0.3f)
        assertEquals(end, m.to, 0f)
        // and in the middle of a long word it is as long as the stroke, to either side
        val a = winkel.w[2] + 9
        for (to in listOf(a + 5, a - 5)) {
            val part = mark(PrintHand(LYING).draw(PrintHand.Way(tremble = 0f, noise = 0f, speed = 40f), a, winkel.middle + 1, to, winkel.middle + 1), rows = listOf(PdfTextRow(57f, winkel.t, 285f, winkel.b, floatArrayOf(57f, 285f))))
            assertOn(winkel, part)
            assertEquals("from", min(a, to), part!!.from, 0.1f)
            assertEquals("to", max(a, to), part.to, 0.1f)
        }
    }

    // ----------------------------------------------------------------- where it ends

    /** Nobody lifts the pen exactly behind the last letter. */
    @Test
    fun theMarkEndsWithTheWord() {
        var all = 0
        var misses = 0
        val rows = sheet.filter { it.w.size >= 8 && it.height < 12 }
        for (mmPerPt in listOf(LYING, STANDING)) for (seed in 1..40) for (r in rows) {
            val hand = PrintHand(mmPerPt, seed * 100 + rows.indexOf(r))
            val first = hand.random.nextInt(r.w.size / 2 - 1)
            val last = first + 1 + hand.random.nextInt(r.w.size / 2 - first - 1)
            val (a, b) = r.w[2 * first] to r.w[2 * last + 1]
            if ((b - a) * mmPerPt < 12) continue
            val leftwards = seed % 4 == 0
            val begin = (if (leftwards) b else a) + hand.gauss(0.4f / mmPerPt)
            val end = (if (leftwards) a else b) + hand.gauss(0.4f / mmPerPt)
            val m = mark(hand.draw(hand.usual().copy(drift = 0f, flickX = hand.gauss(0.3f)), begin, r.middle, end, r.middle), mmPerPt)
            assertOn(r, m, "seed $seed")
            val off = if (leftwards) abs(m!!.from - a) else abs(m!!.to - b)
            assertTrue("${r.l}/${r.t} seed $seed: the last letter is cut off, or the next one is touched: $off", off <= 0.1f || off >= 0.5f * r.height)
            all++
            if (off > 0.1f) misses++
        }
        assertTrue("$misses of $all end elsewhere", misses <= 0.02 * all)
    }

    @Test
    fun inTheMiddleOfAWordItEndsWhereThePenDoes() {
        // Winkelsumme or the like: a pen that stops far before the end means only the beginning
        val i = trifft.w.indices.step(2).maxBy { trifft.w[it + 1] - trifft.w[it] }
        val stop = trifft.w[i] + 0.55f * (trifft.w[i + 1] - trifft.w[i])
        val m = mark(PrintHand(LYING).draw(PrintHand.Way(tremble = 0f, noise = 0f), trifft.w[0], trifft.middle, stop, trifft.middle))
        assertEquals(stop, m!!.to, 0.05f)
    }

    @Test
    fun itStopsWhereThePrintStops() {
        val hand = PrintHand(LYING, 2)
        val m = mark(hand.draw(PrintHand.Way(), trifft.l, trifft.middle, trifft.r + 8 / LYING, trifft.middle))
        assertOn(trifft, m)
        assertEquals("at its last letter", trifft.r, m!!.to, 0f)
        assertEquals("told once where it goes", 1, m.changes)
    }

    @Test
    fun aColumnIsLeftOnlyOnPurpose() {
        val beside = row(310, 110)
        val hand = PrintHand(LYING, 4)
        fun to(x: Float) = mark(hand.draw(PrintHand.Way(), trifft.l + 100, trifft.middle, x, trifft.middle))!!.to
        assertEquals("into the gap", trifft.r, to(beside.l - 3), 0f)
        assertEquals("a letter of the other column", trifft.r, to(beside.l + 9), 0f)
        val words = beside.w
        assertEquals("on in the other column", words[5], to(words[5] - 1), 0f)
    }

    @Test
    fun aRowOfATableIsMarkedFromCellToCell() {
        val cells = listOf(row(64, 405), row(167, 405), row(275, 405), row(435, 405))
        val hand = PrintHand(LYING, 6)
        val y = cells[0].middle
        fun to(x: Float) = mark(hand.draw(PrintHand.Way(), cells[0].l, y, x, y))!!.to
        assertEquals("one cell", cells[0].r, to(cells[0].r + 6), 0f)
        assertEquals("two of them", cells[1].r, to(cells[1].r), 0f)
        assertEquals("all of them", cells[3].r, to(cells[3].r + 4), 0f)
        // and back
        val m = mark(hand.draw(PrintHand.Way(), cells[2].r, y, cells[0].l, y))!!
        assertTrue(m.to == cells[2].r && m.from == cells[0].l)
    }

    @Test
    fun whatIsWrittenBehindThePrintCanBeMarkedWithIt() {
        // "Name:" and what stands on the line behind it
        val name = row(300, 42)
        val m = mark(PrintHand(LYING, 8).draw(PrintHand.Way(), name.l, name.middle, 420f, name.middle))
        assertOn(name, m)
        assertTrue("${m!!.to}", m.to > 419)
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
        assertFree("across, steep", never = true) { draw(it, 60f, 112f, 230f, 300f) }
        // one hand in some hundred comes down in a way that looks like a line for the first millimetres
        assertFree("across") { draw(it, 60f, 112f, 280f, 300f) }
        assertFree("under a picture", never = true) { draw(it, 340f, 345f, 520f, 346f) }
        assertFree("beside the text, away from it", never = true) { draw(it, 240f, 187f, 280f, 188f) }
        assertFree("from far beside the text", never = true) { draw(it, 25f, trifft.middle, 200f, trifft.middle) }
        assertFree("a hook", never = true) { draw(it, 90f, 130f, 96f, 140f, 112f, 112f) }
    }

    @Test
    fun aLineUnderTheWordsWithAThinPenStaysUnderThem() {
        // under the letters of the last task, where the next line is far enough away to say what is meant
        val r = row(57, 549)
        val baseline = r.b - 0.21f * r.height
        for (brush in listOf(5f, 6f, 8f)) {
            for (below in 1..4) assertFree("underlined $below pt below the letters with $brush pt", brush = brush) { draw(it.copy(hookY = 0f), r.l, baseline + below, r.r, baseline + below) }
            for (seed in 1..60) assertOn(r, mark(PrintHand(LYING, seed).draw(PrintHand.Way(), r.l, r.middle, r.r, r.middle), brush = brush), "the same pen on the letters")
        }
    }

    @Test
    fun aWideBrushBetweenTwoLinesMarksBoth() {
        val lines = List(8) { PdfTextRow(60f, 100f + 12 * it, 400f, 110f + 12 * it, floatArrayOf(60f, 100f, 103f, 400f)) }
        val between = 111f + 3 * 12
        for (brush in listOf(24f, 30f)) for (seed in 1..60) {
            val hand = PrintHand(LYING, seed)
            assertNull("$brush, seed $seed", mark(hand.draw(PrintHand.Way(tremble = 0.1f), 60f, between + hand.gauss(0.8f), 300f, between), brush = brush, rows = lines))
            val y = lines[3].middle + hand.gauss(0.8f)
            assertOn(lines[3], mark(hand.draw(PrintHand.Way(tremble = 0.1f), 60f, y, 300f, y), brush = brush, rows = lines), "$brush, seed $seed")
        }
    }

    /** Two lines that belong together, there and back without lifting the pen: a bar over the first one would be half of it. */
    @Test
    fun twoLinesInOneGoAreFree() {
        for (mmPerPt in listOf(STANDING, LYING)) {
            assertFree("two lines", mmPerPt) { draw(it, 60f, 159f, 296f, 159f, 294f, 173.5f, 60f, 173.5f) }
            assertFree("and to the left first", mmPerPt) { draw(it, 296f, 173.5f, 60f, 173.5f, 60f, 159f, 296f, 159f) }
            assertFree("three lines", mmPerPt) { draw(it, 60f, 159f, 296f, 159f, 294f, 173.5f, 60f, 173.5f, 62f, 188f, 290f, 188f) }
            for (from in listOf(180f, 200f, 270f)) {
                assertFree("around a phrase from $from", mmPerPt) { around(176f, 144.8f, 100f, 11f, from, it) }
                assertFree("around some words from $from", mmPerPt) { around(170f, 144.8f, 80f, 11f, from, it) }
            }
        }
        // over the same words again it is the same line
        for (mmPerPt in listOf(STANDING, LYING)) for (seed in 1..100) {
            val hand = PrintHand(mmPerPt, seed)
            fun y() = winkel.middle + hand.gauss(0.4f / mmPerPt)
            assertOn(winkel, mark(hand.draw(hand.usual().copy(drift = 0f), 58f, y(), 230f, y(), 60f, y(), 228f, y()), mmPerPt), "there and back, seed $seed")
        }
    }

    @Test
    fun aFormulaWithFractionsIsNotCutInHalf() {
        val above = row(374, 187)
        // through the middle of it, a little above the bars
        for (mmPerPt in listOf(STANDING, LYING)) assertFree("the whole formula", mmPerPt) { draw(it.copy(hookY = 0f), 366f, 200f, 473f, 200f) }
        for (seed in 1..60) assertOn(above, mark(PrintHand(LYING, seed).draw(PrintHand.Way(), above.l, above.middle - 1, above.r, above.middle - 1)), "only what is above, seed $seed")
        // a line with a fraction in it goes straight through it
        val rows = listOf(
            PdfTextRow(60f, 100f, 110f, 111f, floatArrayOf(60f, 85f, 88f, 110f)),
            PdfTextRow(114f, 92f, 150f, 103f, floatArrayOf(114f, 150f)), PdfTextRow(114f, 108f, 150f, 119f, floatArrayOf(114f, 150f)),
            PdfTextRow(154f, 100f, 300f, 111f, floatArrayOf(154f, 200f, 203f, 300f)),
        )
        for (to in listOf(150f, 299f)) {
            val m = mark(PrintHand(LYING).draw(PrintHand.Way(), 60f, 105.5f, to, 105.5f), rows = rows)
            assertOn(rows[0], m)
            assertEquals(to, m!!.to, 1.1f)
        }
    }

    @Test
    fun dotsAndTicksAreFree() {
        for (mmPerPt in listOf(STANDING, LYING, ZOOMED)) {
            val mm = 1 / mmPerPt
            val x = winkel.w[2] + 12
            assertFree("a point", mmPerPt, never = true) { draw(it.copy(hookX = it.hookX / 2, flickX = 0f, flickY = 0f), x, winkel.middle, x + 0.5f * mm, winkel.middle) }
            assertFree("a tick", mmPerPt) { draw(it.copy(hookX = 0f, hookY = 0f, flickX = 0f, flickY = 0f), x, winkel.middle, x + mm, winkel.middle + 1.5f * mm, x + 4 * mm, winkel.middle - 3 * mm) }
            assertFree("a stroke down a letter", mmPerPt) { draw(it.copy(hookX = 0f, flickX = 0f), x, winkel.t, x + 0.5f * mm, winkel.t + 3 * mm) }
        }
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
