package de.finnbusse.betternotes.feature.editor.render

import android.text.Layout
import de.finnbusse.betternotes.core.model.ParagraphFormat
import de.finnbusse.betternotes.core.model.TextPayload
import de.finnbusse.betternotes.core.model.TextSpan

/**
 * Pagination of page text (pure; the line layout comes in through [Lines]):
 * splitting rich text at a line boundary that fits a height, joining page slices back into one
 * story and mapping caret offsets across splits.
 *
 * A story is the concatenation of its slices. A slice whose [de.finnbusse.betternotes.core.model.TextFlow.joined]
 * is set continues the paragraph of the previous slice; otherwise a paragraph break (`'\n'`,
 * not stored in either slice) separates them. Character and paragraph formatting are carried
 * through splits and joins unchanged; numbered lists keep counting across slices.
 */
object Pagination {
    /** Line starts (char offsets) and line bottoms (pt from the top) of a laid-out slice. */
    class Lines(val starts: IntArray, val bottoms: FloatArray) {
        val count: Int get() = starts.size

        companion object {
            fun of(layout: Layout): Lines = Lines(
                IntArray(layout.lineCount) { layout.getLineStart(it) },
                FloatArray(layout.lineCount) { layout.getLineBottom(it).toFloat() },
            )
        }
    }

    /**
     * Where a story is cut: the first part ends at [endA], the second starts at [startB]. They
     * differ by one when the cut is at a paragraph break (the `'\n'` belongs to neither part).
     */
    data class Cut(val endA: Int, val startB: Int) {
        val joined: Boolean get() = endA == startB
    }

    /** Result of [paginate]: the slices, one per page, and the cuts between them (story offsets). */
    class Result(val slices: List<TextPayload>, val cuts: List<Cut>)

    /** Number of lines (at least one) whose bottom lies within [capacity]. */
    fun fit(lines: Lines, capacity: Float): Int {
        var n = 0
        while (n < lines.count && lines.bottoms[n] <= capacity + 0.5f) n++
        return n.coerceAtLeast(1).coerceAtMost(lines.count)
    }

    /** The cut before the line starting at [lineStart]. */
    fun cutAt(text: CharSequence, lineStart: Int): Cut =
        if (lineStart > 0 && text[lineStart - 1] == '\n') Cut(lineStart - 1, lineStart) else Cut(lineStart, lineStart)

    /** True for a slice that holds nothing (a vacant frame): empty and not even a paragraph of its own. */
    fun isVacant(p: TextPayload): Boolean = p.text.isEmpty() && p.flow?.joined == true

    // ------------------------------------------------------------------ paragraphs

    private fun paragraphCount(text: String): Int = text.count { it == '\n' } + 1

    /** Index of the paragraph containing [offset]. */
    fun paragraphIndex(text: CharSequence, offset: Int): Int {
        var n = 0
        for (i in 0 until offset.coerceIn(0, text.length)) if (text[i] == '\n') n++
        return n
    }

    /** Start offsets of the paragraphs of [text]. */
    private fun paragraphStarts(text: CharSequence): IntArray {
        val out = IntArray(text.count { it == '\n' } + 1)
        var n = 1
        for (i in text.indices) if (text[i] == '\n') out[n++] = i + 1
        return out
    }

    /** `(align, list)` of every paragraph, as [RichText.toSpannable] applies [TextPayload.paragraphs]. Linear in the text. */
    fun paragraphFormats(p: TextPayload): Array<IntArray> {
        val text = p.text
        val starts = paragraphStarts(text)
        val out = Array(starts.size) { IntArray(2) }
        for (f in p.paragraphs) {
            val start = f.start.coerceIn(0, text.length)
            val end = f.end.coerceIn(start, text.length)
            // the paragraph containing start: the last paragraph start <= start
            var i = java.util.Arrays.binarySearch(starts, start).let { if (it >= 0) it else -it - 2 }.coerceAtLeast(0)
            while (i < out.size) {
                val pe = if (i + 1 < starts.size) starts[i + 1] - 1 else text.length
                out[i][0] = f.align
                out[i][1] = f.list
                if (pe >= end || pe >= text.length) break
                i++
            }
        }
        return out
    }

    private fun paragraphs(text: String, formats: List<IntArray>): List<ParagraphFormat> {
        val out = ArrayList<ParagraphFormat>()
        var ps = 0
        var i = 0
        while (ps <= text.length) {
            val pe = RichText.paragraphEnd(text, ps)
            val f = formats.getOrNull(i)
            if (f != null && (f[0] != 0 || f[1] != 0)) out += ParagraphFormat(ps, pe, f[0], f[1])
            if (pe >= text.length) break
            ps = pe + 1
            i++
        }
        return out
    }

    /**
     * Number of every paragraph in its numbered list (0 = not numbered), continuing the count
     * of the previous slice ([TextFlow.listCarry]/[TextFlow.joined]) like [RichText.renumber].
     */
    fun listNumbers(p: TextPayload): IntArray {
        val formats = paragraphFormats(p)
        val out = IntArray(formats.size)
        var counter = p.flow?.listCarry ?: 0
        for (i in formats.indices) {
            if (formats[i][1] == 2) {
                if (!(i == 0 && p.flow?.joined == true && counter > 0)) counter++
                out[i] = counter
            } else {
                counter = 0
            }
        }
        return out
    }

    // ------------------------------------------------------------------ slice / split / join

    /** The part `[start, end)` of [p] with its formatting (box properties and flow kept). */
    fun slice(p: TextPayload, start: Int, end: Int): TextPayload {
        val len = p.text.length
        val s = start.coerceIn(0, len)
        val e = end.coerceIn(s, len)
        val text = p.text.substring(s, e)
        val spans = p.spans.mapNotNull { sp ->
            val a = maxOf(sp.start, s)
            val b = minOf(sp.end, e)
            if (b > a) sp.copy(start = a - s, end = b - s) else null
        }
        val all = paragraphFormats(p)
        val first = paragraphIndex(p.text, s)
        val count = paragraphCount(text)
        val formats = List(count) { all.getOrElse(first + it) { IntArray(2) } }
        return p.copy(text = text, spans = spans, paragraphs = paragraphs(text, formats))
    }

    /** Splits [p] at [cut]; the second part records whether it continues a paragraph and the list number running into it. */
    fun split(p: TextPayload, cut: Cut): Pair<TextPayload, TextPayload> {
        val a = slice(p, 0, cut.endA)
        val bRaw = slice(p, cut.startB, p.text.length)
        val numbers = listNumbers(p)
        val carry = numbers.getOrElse(paragraphIndex(p.text, cut.endA)) { 0 }
        val b = bRaw.copy(flow = p.flow?.copy(joined = cut.joined, listCarry = carry))
        return a to b
    }

    /**
     * Joins [b] to the end of [a] (box properties and flow of [a]). A joined [b] continues the
     * last paragraph of [a], which keeps its paragraph format; otherwise a paragraph break is inserted.
     */
    fun join(a: TextPayload, b: TextPayload): TextPayload {
        if (isVacant(b)) return a
        if (isVacant(a)) return b.copy(flow = a.flow ?: b.flow, font = a.font, fontSize = a.fontSize, color = a.color)
        val joined = b.flow?.joined == true
        val sep = if (joined) "" else "\n"
        val offset = a.text.length + sep.length
        val text = a.text + sep + b.text
        val spans = ArrayList<TextSpan>(a.spans.size + b.spans.size)
        spans += a.spans
        for (sp in b.spans) {
            val shifted = sp.copy(start = sp.start + offset, end = sp.end + offset)
            val last = spans.lastOrNull()
            // a span running across the cut (or the paragraph break) becomes one span again
            if (last != null && last.end == a.text.length && shifted.start == offset &&
                last.copy(start = 0, end = 0) == shifted.copy(start = 0, end = 0)
            ) {
                spans[spans.size - 1] = last.copy(end = shifted.end)
            } else {
                spans += shifted
            }
        }
        val fa = paragraphFormats(a).toMutableList()
        val fb = paragraphFormats(b).toList()
        val formats = if (joined) fa + fb.drop(1) else fa + fb
        return a.copy(text = text, spans = spans, paragraphs = paragraphs(text, formats))
    }

    /** Joins slices into one story (vacant slices contribute nothing). */
    fun joinAll(slices: List<TextPayload>): TextPayload {
        var acc = slices.first()
        for (i in 1 until slices.size) acc = join(acc, slices[i])
        return acc
    }

    /**
     * Where [p] has to be cut so that its first part fits [capacity] when laid out by [measure],
     * or null when all of it fits. Only a prefix of whole paragraphs (starting with about [hint]
     * characters, growing as needed) is laid out, so the cost follows the page, not the story.
     * A cut is only taken from a prefix when the line deciding it is not the prefix's last line
     * (whose height may differ from the same line in the whole text).
     */
    fun cutFor(p: TextPayload, capacity: Float, measure: (TextPayload) -> Lines, hint: Int = 3000): Cut? {
        val text = p.text
        var limit = hint.coerceAtLeast(64)
        while (true) {
            val end = if (limit >= text.length) text.length else RichText.paragraphEnd(text, limit)
            val whole = end >= text.length
            val lines = measure(if (whole) p else slice(p, 0, end))
            val n = fit(lines, capacity)
            if (n < lines.count && (whole || n < lines.count - 1)) return cutAt(text, lines.starts[n])
            if (whole) return null
            limit = end + 1 + limit
        }
    }

    /**
     * Breaks [story] into slices that fit [capacity] (pt, per page index) when laid out by
     * [measure] (page index, slice). Every slice holds at least one line. Stops after [maxPages] pages (the rest
     * stays in the last slice).
     */
    fun paginate(story: TextPayload, capacity: (Int) -> Float, measure: (Int, TextPayload) -> Lines, maxPages: Int = 200): Result {
        val slices = ArrayList<TextPayload>()
        val cuts = ArrayList<Cut>()
        var rest = story
        var base = 0
        while (true) {
            val i = slices.size
            val cut = if (i + 1 >= maxPages) null else cutFor(rest, capacity(i), { measure(i, it) })
            if (cut == null) {
                slices += rest
                break
            }
            val (a, b) = split(rest, cut)
            slices += a
            cuts += Cut(base + cut.endA, base + cut.startB)
            base += cut.startB
            rest = b
        }
        return Result(slices, cuts)
    }

    /**
     * The slice (index) and offset within it of story offset [offset]. An offset exactly at a
     * cut inside a paragraph belongs to both slices (end of one, start of the next); it stays in
     * slice [prefer] when that is one of them, else it goes to the earlier one.
     */
    fun locate(offset: Int, cuts: List<Cut>, prefer: Int = 0): Pair<Int, Int> {
        var page = 0
        var base = 0
        for ((k, cut) in cuts.withIndex()) {
            val ambiguous = cut.joined && offset == cut.endA
            if (offset > cut.endA || (!cut.joined && offset >= cut.startB) || (ambiguous && prefer > k)) {
                page = k + 1
                base = cut.startB
            } else {
                break
            }
        }
        return page to (offset - base).coerceAtLeast(0)
    }

    /** Story offset of [offset] in slice [index] (inverse of [locate]). */
    fun storyOffset(index: Int, offset: Int, cuts: List<Cut>): Int = if (index <= 0) offset else cuts[index - 1].startB + offset
}
