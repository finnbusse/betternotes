package de.finnbusse.betternotes.feature.editor.render

import de.finnbusse.betternotes.core.model.ParagraphFormat
import de.finnbusse.betternotes.core.model.TextFlow
import de.finnbusse.betternotes.core.model.TextPayload
import de.finnbusse.betternotes.core.model.TextSpan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pure pagination core of page text. */
class PaginationTest {
    private val flow = TextFlow(story = "s", pitch = 10f)

    /** Monospace fake layout: [width] chars per line, lines of 10 pt, breaking after spaces like StaticLayout. */
    private fun measure(width: Int): (Int, TextPayload) -> Pagination.Lines = { _, p ->
        val starts = ArrayList<Int>()
        val text = p.text
        var i = 0
        starts += 0
        var lineStart = 0
        while (i < text.length) {
            if (text[i] == '\n') {
                lineStart = i + 1
                starts += lineStart
            } else if (i - lineStart >= width) {
                // break after the last space of the line, else hard
                val space = text.lastIndexOf(' ', i).takeIf { it >= lineStart } ?: (i - 1)
                lineStart = space + 1
                starts += lineStart
            }
            i++
        }
        Pagination.Lines(starts.toIntArray(), FloatArray(starts.size) { (it + 1) * 10f })
    }

    /** Character style of every non-newline character (what formatting "survives" means). */
    private fun styles(p: TextPayload): List<String> = p.text.indices.filter { p.text[it] != '\n' }.map { i ->
        val s = p.spans.filter { i >= it.start && i < it.end }.map { it.copy(start = 0, end = 0) }.toSet()
        "${p.text[i]}$s"
    }

    private fun paragraphs(p: TextPayload): List<List<Int>> = Pagination.paragraphFormats(p).map { it.toList() }

    private val story = TextPayload(
        text = "Alpha beta gamma delta epsilon zeta eta theta.\nFirst item here\nSecond item that is rather long indeed\nThird\nPlain closing words of the story",
        spans = listOf(TextSpan(6, 30, bold = true), TextSpan(40, 75, italic = true, color = 0xFF0000FF.toInt())),
        paragraphs = listOf(ParagraphFormat(48, 105, align = 0, list = 2), ParagraphFormat(0, 46, align = 1)),
        flow = flow,
    )

    @Test
    fun paginateThenJoinGivesTheStoryBack() {
        val result = Pagination.paginate(story, { 30f }, measure(14))
        assertTrue("several pages (${result.slices.size})", result.slices.size >= 3)
        // every slice fits its page
        for (s in result.slices.dropLast(1)) assertTrue(measure(14)(0, s).count <= 3)
        val joined = Pagination.joinAll(result.slices)
        assertEquals(story.text, joined.text)
        assertEquals(styles(story), styles(joined))
        assertEquals(paragraphs(story), paragraphs(joined))
    }

    @Test
    fun splitInsideAParagraphContinuesItWithoutABreak() {
        val cut = Pagination.cutAt(story.text, 17)
        assertTrue(cut.joined)
        val (a, b) = Pagination.split(story, cut)
        assertEquals(story.text.substring(0, 17), a.text)
        assertEquals(story.text.substring(17), b.text)
        assertTrue(b.flow!!.joined)
        // the centred first paragraph is centred on both pages; the bold run continues
        assertEquals(1, Pagination.paragraphFormats(a)[0][0])
        assertEquals(1, Pagination.paragraphFormats(b)[0][0])
        assertTrue(b.spans.first().bold && b.spans.first().start == 0)
        assertEquals(story.text, Pagination.join(a, b).text)
    }

    @Test
    fun splitAtAParagraphBreakDropsTheBreakAndJoinRestoresIt() {
        val at = story.text.indexOf('\n') + 1
        val cut = Pagination.cutAt(story.text, at)
        assertFalse(cut.joined)
        assertEquals(at - 1, cut.endA)
        val (a, b) = Pagination.split(story, cut)
        assertFalse(a.text.endsWith("\n"))
        assertTrue(b.text.startsWith("First"))
        assertFalse(b.flow!!.joined)
        assertEquals(story.text, Pagination.join(a, b).text)
    }

    @Test
    fun numberedListKeepsCountingAcrossPages() {
        val numbers = Pagination.listNumbers(story)
        assertEquals(listOf(0, 1, 2, 3, 0), numbers.toList())
        // cut inside the second item: the next page continues item 2 (no new number), then 3
        val inSecond = story.text.indexOf("rather")
        val (_, b) = Pagination.split(story, Pagination.Cut(inSecond, inSecond))
        assertEquals(2, b.flow!!.listCarry)
        assertTrue(b.flow!!.joined)
        assertEquals(listOf(2, 3, 0), Pagination.listNumbers(b).toList())
        // cut before the third item: it is numbered 3 on the next page
        val third = story.text.indexOf("Third")
        val (_, c) = Pagination.split(story, Pagination.cutAt(story.text, third))
        assertEquals(2, c.flow!!.listCarry)
        assertEquals(listOf(3, 0), Pagination.listNumbers(c).toList())
    }

    @Test
    fun caretMapsAcrossCuts() {
        val cuts = listOf(Pagination.Cut(10, 10), Pagination.Cut(19, 20))
        assertEquals(0 to 5, Pagination.locate(5, cuts))
        // exactly at a cut inside a paragraph: end of the first page unless the caret is already on the next one
        assertEquals(0 to 10, Pagination.locate(10, cuts))
        assertEquals(1 to 0, Pagination.locate(10, cuts, prefer = 1))
        assertEquals(1 to 1, Pagination.locate(11, cuts))
        // around a paragraph break
        assertEquals(1 to 9, Pagination.locate(19, cuts))
        assertEquals(2 to 0, Pagination.locate(20, cuts))
        assertEquals(2 to 3, Pagination.locate(23, cuts))
        for (o in listOf(3, 12, 25)) {
            val (page, off) = Pagination.locate(o, cuts)
            assertEquals(o, Pagination.storyOffset(page, off, cuts))
        }
    }

    @Test
    fun vacantSlicesJoinToNothingAndEverySliceHoldsALine() {
        val vacant = story.copy(text = "", spans = emptyList(), paragraphs = emptyList(), flow = flow.copy(joined = true))
        assertTrue(Pagination.isVacant(vacant))
        assertEquals(story, Pagination.join(story, vacant))
        // a capacity smaller than one line still makes progress
        val r = Pagination.paginate(story.copy(text = "aaaa bbbb cccc", spans = emptyList(), paragraphs = emptyList()), { 1f }, measure(4))
        assertEquals("aaaa bbbb cccc", Pagination.joinAll(r.slices).text)
        assertTrue(r.slices.all { it.text.isNotEmpty() })
    }

    @Test
    fun fitCountsWholeLines() {
        val lines = Pagination.Lines(intArrayOf(0, 5, 10), floatArrayOf(10f, 20f, 30f))
        assertEquals(2, Pagination.fit(lines, 25f))
        assertEquals(3, Pagination.fit(lines, 30f))
        assertEquals(1, Pagination.fit(lines, 2f))
    }
}
