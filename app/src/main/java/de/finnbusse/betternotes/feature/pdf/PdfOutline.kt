package de.finnbusse.betternotes.feature.pdf

import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.data.isImported

/**
 * One line of a document's table of contents, already mapped onto the document: [pageIndex] is
 * the position of the page to jump to, [level] the nesting depth (0 = top level).
 */
data class TocEntry(val title: String, val level: Int, val pageIndex: Int)

/** Deeper outline levels are shown at this indentation. */
const val MAX_TOC_LEVEL = 4

/**
 * Maps the outlines of the PDFs behind [pages] (keyed by asset name) onto page positions.
 *
 * Pages may have been reordered, deleted or mixed with other pages since the import, so an
 * outline item points at the page that now shows its PDF page. When that page was deleted the
 * entry points at the next remaining page of its section (up to the next heading on the same or a
 * higher level); when nothing of the section is left the entry is dropped. Several PDFs inserted into one document contribute their outlines in the
 * order they first appear. An own paper has none: it is written on, not read. Pure, for tests.
 */
fun tableOfContents(outlines: Map<String, List<PdfOutlineItem>>, pages: List<PageEntity>): List<TocEntry> {
    val assets = pages.filter { it.isImported }.mapNotNull { it.pdfAsset }.distinct()
    return assets.flatMap { asset ->
        // PDF page index -> document position; the first occurrence wins (duplicated pages).
        val positions = sortedMapOf<Int, Int>()
        pages.forEachIndexed { index, page ->
            if (page.pdfAsset == asset) positions.putIfAbsent(page.pdfPageIndex, index)
        }
        val items = outlines[asset].orEmpty()
        items.withIndex().mapNotNull { (i, item) ->
            val title = item.title.trim()
            if (title.isEmpty()) return@mapNotNull null
            // The section runs up to the next heading on the same or a higher level; a heading that
            // shares its page with the next one still owns that page.
            val next = items.asSequence().drop(i + 1).firstOrNull { it.level <= item.level }?.page ?: Int.MAX_VALUE
            val end = maxOf(next, item.page + 1)
            val target = positions[item.page] ?: positions.subMap(item.page, end).values.firstOrNull() ?: return@mapNotNull null
            TocEntry(title, item.level.coerceIn(0, MAX_TOC_LEVEL), target)
        }
    }
}

/**
 * Index in [entries] of the section [currentPage] belongs to: the deepest entry that starts at or
 * before it, or -1 before the first entry.
 */
fun currentTocEntry(entries: List<TocEntry>, currentPage: Int): Int {
    var best = -1
    entries.forEachIndexed { index, entry ->
        if (entry.pageIndex <= currentPage && (best < 0 || entry.pageIndex >= entries[best].pageIndex)) best = index
    }
    return best
}
