package de.finnbusse.betternotes.feature.search

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.db.SearchKind
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SearchViewModelTest {
    private lateinit var app: AppContainer

    @Before
    fun setUp() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        app = testContainer()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        app.db.close()
    }

    private fun seed(): Pair<String, String> = runBlocking {
        val notes = app.library.createDocument(DocumentType.NOTEBOOK, "Analysis")
        val practice = app.library.createDocument(DocumentType.NOTEBOOK, "Ableitungen üben")
        val page = app.pages.getFirstPage(notes.id)!!
        app.search.setPageText(notes.id, page.id, SearchKind.HANDWRITING, "Die Ableitung von sin x ist cos x")
        notes.id to practice.id
    }

    /** Typing must find words before they are complete – the search is instant, not exact. */
    @Test
    fun partialWordsMatchWhileTyping() = runBlocking {
        val (notes, practice) = seed()
        assertEquals(setOf(notes, practice), app.search.search("Ableit").map { it.document.id }.toSet())
        assertEquals(listOf(practice), app.search.search("ableitungen üb").map { it.document.id })
        assertTrue(app.search.search("xyz").isEmpty())
    }

    @Test
    fun resultsFollowTheQueryAndAreGrouped() = runBlocking {
        val (notes, practice) = seed()
        val vm = SearchViewModel(app)
        vm.setQuery("Ableit")
        val state = withTimeout(10_000) { vm.state.first { it.settled && it.query == "Ableit" && it.groups.isNotEmpty() } }
        // The title match comes first, the page hit carries its page for the thumbnail.
        assertEquals(listOf(practice, notes), state.groups.map { it.document.id })
        assertEquals(2, state.hitCount)
        assertEquals(0, state.groups[1].hits.single().page?.position)

        vm.setQuery("")
        val cleared = withTimeout(10_000) { vm.state.first { it.settled && it.query.isEmpty() } }
        assertTrue(cleared.groups.isEmpty())
    }

    @Test
    fun committedQueriesBecomeRecents() = runBlocking {
        val vm = SearchViewModel(app)
        vm.clearRecents()
        vm.setQuery("Ableitung")
        vm.commit()
        vm.setQuery("sinus")
        vm.commit()
        vm.setQuery("ableitung")
        vm.commit()
        assertEquals(listOf("ableitung", "sinus"), vm.recents.value)
        vm.removeRecent("sinus")
        assertEquals(listOf("ableitung"), vm.recents.value)
    }
}
