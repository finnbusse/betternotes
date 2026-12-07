package de.finnbusse.betternotes.feature.editor.render

import android.text.Layout

/** Web and mail links in typed text (tapping one opens it). */
object TextLinks {
    private val PATTERN = Regex("""(?i)\b(?:https?://|mailto:)[^\s<>"]+""")

    /** Trailing characters that end a sentence rather than the link. */
    private const val TRAILING = ".,;:!?)]}'"

    /** Character ranges `[start, end)` and URLs of the links in [text]. */
    fun find(text: CharSequence): List<Pair<IntRange, String>> =
        PATTERN.findAll(text).mapNotNull { m ->
            var end = m.range.last + 1
            while (end > m.range.first && text[end - 1] in TRAILING) {
                // keep a closing bracket that belongs to the URL, e.g. https://en.wikipedia.org/wiki/X_(Y)
                if (text[end - 1] == ')' && text.subSequence(m.range.first, end - 1).count { it == '(' } > text.subSequence(m.range.first, end - 1).count { it == ')' }) break
                end--
            }
            val url = text.subSequence(m.range.first, end).toString()
            if (url.endsWith("//") || url.endsWith(":")) null else (m.range.first until end) to url
        }.toList()

    /**
     * The URL at the layout-local point ([x], [y]) of [layout] showing [text], or null. The point
     * must lie on a line and within the horizontal extent of the link's characters.
     */
    fun at(layout: Layout, text: CharSequence, x: Float, y: Float): String? {
        if (y < 0f || y > layout.height) return null
        val line = layout.getLineForVertical(y.toInt())
        if (x < layout.getLineLeft(line) - 2f || x > layout.getLineRight(line) + 2f) return null
        val offset = layout.getOffsetForHorizontal(line, x)
        for ((range, url) in find(text)) {
            if (offset !in range.first..range.last + 1) continue
            // the character under the point must be part of the link (not just next to it)
            val l = layout.getPrimaryHorizontal(range.first.coerceAtLeast(layout.getLineStart(line)))
            val endOnLine = (range.last + 1).coerceAtMost(layout.getLineEnd(line))
            val r = layout.getPrimaryHorizontal(endOnLine).let { if (endOnLine == layout.getLineEnd(line)) layout.getLineRight(line) else it }
            if (x >= minOf(l, r) - 2f && x <= maxOf(l, r) + 2f) return url
        }
        return null
    }
}
