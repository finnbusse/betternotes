package de.finnbusse.betternotes.feature.search

import de.finnbusse.betternotes.core.data.SearchHit
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.data.db.SearchKind
import de.finnbusse.betternotes.core.model.DocumentType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SearchLogicTest {
    private fun doc(id: String) = DocumentEntity(id, null, DocumentType.NOTEBOOK, id, 0, 0, 0, null)
    private fun hit(doc: String, kind: String, page: Int, snippet: String = "x") =
        SearchHit(doc(doc), if (kind == SearchKind.TITLE) "" else "$doc-p$page", page, kind, snippet, null)

    private val s = SearchHit.HIT_START
    private val e = SearchHit.HIT_END

    @Test
    fun snippetMarkersBecomeRanges() {
        val snippet = SearchLogic.parseSnippet("…die ${s}Ableitung${e} von f\nist die ${s}Ableit${e}ung…")
        assertEquals("…die Ableitung von f ist die Ableitung…", snippet.text)
        assertEquals(listOf(5..13, 29..34), snippet.highlights)
        assertEquals("Ableitung", snippet.text.substring(snippet.highlights[0]))
    }

    @Test
    fun snippetWithoutMarkers() {
        val snippet = SearchLogic.parseSnippet("plain\t\ttext ")
        assertEquals("plain text", snippet.text)
        assertEquals(emptyList<IntRange>(), snippet.highlights)
    }

    @Test
    fun snippetToleratesUnbalancedMarkers() {
        assertEquals("ab", SearchLogic.parseSnippet("a${e}b$s").text)
    }

    @Test
    fun groupsByDocumentKeepingFirstAppearance() {
        val groups = SearchLogic.group(
            listOf(
                hit("b", SearchKind.TITLE, -1, "${s}b$e"),
                hit("a", SearchKind.HANDWRITING, 4),
                hit("b", SearchKind.PDF, 2),
                hit("a", SearchKind.TEXT, 1),
                hit("b", SearchKind.TEXT, 2),
            ),
        )
        assertEquals(listOf("b", "a"), groups.map { it.document.id })
        assertEquals("${s}b$e", groups[0].titleSnippet)
        // Ordered by page, typed text before PDF text on the same page.
        assertEquals(listOf(SearchKind.TEXT, SearchKind.PDF), groups[0].hits.map { it.hit.kind })
        assertNull(groups[1].titleSnippet)
        assertEquals(listOf(1, 4), groups[1].hits.map { it.hit.pageIndex })
    }

    @Test
    fun hitCountIncludesTitleMatches() {
        val state = SearchUiState("b", SearchLogic.group(listOf(hit("b", SearchKind.TITLE, -1), hit("b", SearchKind.TEXT, 0), hit("a", SearchKind.TEXT, 0))))
        assertEquals(3, state.hitCount)
    }

    @Test
    fun recentsAreDeduplicatedAndCapped() {
        assertEquals(listOf("Mathe", "bio"), SearchLogic.addRecent(listOf("bio", "mathe"), " Mathe "))
        assertEquals(listOf("bio"), SearchLogic.addRecent(listOf("bio"), "   "))
        val many = (1..12).fold(emptyList<String>()) { list, i -> SearchLogic.addRecent(list, "q$i") }
        assertEquals(SearchLogic.MAX_RECENTS, many.size)
        assertEquals("q12", many.first())
    }
}
