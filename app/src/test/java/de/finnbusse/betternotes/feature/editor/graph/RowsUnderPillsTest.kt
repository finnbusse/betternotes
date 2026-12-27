package de.finnbusse.betternotes.feature.editor.graph

import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the pills and the bar of a recording do to the lines on the page, asked for thousands of places at once. */
class RowsUnderPillsTest {
    private val stage = PlotStage(0f, 1000f, 40f, 168f, 600f, false, 595f)
    private val pills = Cover(40f, 96f, listOf(Reach(0f, 16f), Reach(700f, 740f), Reach(984f, 1000f)))
    private val bar = Cover(104f, 168f, listOf(Reach(0f, 332f), Reach(668f, 1000f)))
    private val covers = listOf(pills, bar)

    /** The harm of one line from 100 to 120 pt, a word from 100 to 200 pt in it, with the page at ([left], [top]) at 1 dp per pt. */
    private fun harm(left: Float, top: Float, row: InkRow = InkRow(100f, 120f, listOf(Reach(100f, 200f))), below: Boolean = true): Float =
        RowsUnderPills(stage, listOfNotNull(row, InkRow(700f, 720f).takeIf { below }), covers).run {
            size(1f, floatArrayOf(left))
            lay(top)
            harm(0, Float.MAX_VALUE)
        }

    @Test
    fun aWordThatIsCutCountsMost() {
        assertEquals("below the pills", 0f, harm(0f, 100f), 0f)
        assertEquals("below them, but close", 1f, harm(0f, 70f), 0f)
        assertEquals("behind the bar", 0f, harm(300f, 10f), 0f)
        assertEquals("beside the bar", 1f, harm(0f, 10f), 0f)
        assertEquals("beside it, but close", 2f, harm(130f, 10f), 0f)
        assertEquals("the bar cuts it at its side", 10f, harm(200f, 10f), 0f)
        assertEquals("half of the line stands below the bar", 14f, harm(300f, 50f), 0f)
        assertEquals("above the pills", 1f, harm(300f, -90f), 0f)
        assertEquals("by the upper edge of the window", 10f, harm(300f, -110f), 0f)
        assertEquals("above the window", 0f, harm(300f, -130f), 0f)
        assertEquals("by the side of the window", 10f, harm(-150f, 100f), 0f)
        assertEquals("beyond it", 0f, harm(-200f, 100f), 0f)
    }

    @Test
    fun aPictureMayGoOnBehindThePillsButDoesNotLookOutBelowThem() {
        val picture = InkRow(100f, 200f, listOf(Reach(100f, 200f)))
        assertEquals(0f, harm(0f, -40f, picture), 0f)
        assertEquals(10f, harm(0f, 10f, picture), 0f)
    }

    @Test
    fun aPlaceWhereNothingIsReadIsABadOne() {
        assertEquals(6f, harm(300f, 10f, below = false), 0f)
        assertEquals(0f, harm(300f, 10f, below = true), 0f)
    }

    /** Lines as somebody writes them: [count] of them [pitch] apart, with [words] words each. */
    private fun page(count: Int, words: Int, pitch: Float) = List(count) { r ->
        val top = 30f + r * pitch
        InkRow(top, top + pitch * .95f, List(words) { w -> (20f + w * 560f / words + r * 7 % 11).let { Reach(it, it + 560f / words * .8f) } })
    }

    private val lefts = FloatArray(37) { 210f + (if (it % 2 == 1) (it + 1) / 2 else -it / 2) * 8f }

    /** What is remembered from one place for the next one never makes a difference. */
    @Test
    fun aPlaceCostsTheSameWhateverWasAskedBefore() {
        val random = Random(5)
        for (rows in listOf(page(24, 9, 24f), page(40, 14, 14f), page(6, 3, 60f))) for (stage in listOf(stage, stage.copy(right = 700f, isNarrow = true))) {
            val all = RowsUnderPills(stage, rows, covers)
            for (scale in floatArrayOf(1.4f, 1.35f, .8f)) {
                all.size(scale, lefts)
                repeat(30) {
                    val top = random.nextFloat() * 700 - 600
                    all.lay(top)
                    for (n in lefts.indices.shuffled(random).take(9)) {
                        val alone = RowsUnderPills(stage, rows, covers).apply { size(scale, floatArrayOf(lefts[n])) }.apply { lay(top) }.harm(0, Float.MAX_VALUE)
                        assertEquals("$scale, ${lefts[n]}, $top", alone, all.harm(n, Float.MAX_VALUE), 0f)
                        // no more than that it is too bad has to be known
                        assertTrue(all.harm(n, alone / 2) >= alone / 2)
                    }
                }
            }
        }
    }

    /** The keyboard comes in while the main thread looks at the places of a page: at a full one it looks at each word less than once for ten of them. */
    @Test
    fun aFullPageIsNoWork() {
        for (rows in listOf(page(24, 9, 24f), page(40, 14, 14f), page(60, 16, 9f))) {
            val all = RowsUnderPills(stage, rows, covers)
            all.size(1.3f, lefts)
            for (n in 0..20) {
                all.lay(-400f + n * 5)
                for (left in lefts.indices) all.harm(left, Float.MAX_VALUE)
            }
            val places = 21 * lefts.size
            assertTrue("${all.looks} looks for $places places of ${rows.sumOf { it.words.size }} words", all.looks < places * rows.sumOf { it.words.size } / 10)
        }
    }
}
