package de.finnbusse.betternotes.feature.editor.graph

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** Which graph that was left with its notebook is offered, where, and for how long. */
class GraphShelfTest {
    private var now = 0L
    private val shelf = GraphShelf { now }
    private val minute = 60_000L

    private fun graph(notebook: String) = KeptGraph(notebook, "the lines of it", isChange = false)

    private fun left(notebook: String, isThrownAway: Boolean) = graph(notebook).also { shelf.lay(it, isThrownAway) }

    @Test
    fun oneThatWasThrownAwayIsOfferedForAShortTime() {
        val graph = left("Physik", isThrownAway = true)
        assertSame("in the tab that is shown now, whichever that is", graph, shelf.offer(setOf("Mathe")))
        shelf.goAway()
        now = minute - 1
        assertNull(shelf.offer(setOf("Mathe")))
        assertSame(graph, shelf.offer(setOf("Physik")))
        now = minute
        assertNull(shelf.offer(setOf("Physik")))
    }

    @Test
    fun oneThatNobodyFinishedIsOfferedWheneverItsNotebookIsOpen() {
        val graph = left("Physik", isThrownAway = false)
        shelf.goAway()
        now = 7 * 24 * 60 * minute
        assertSame(graph, shelf.offer(setOf("Physik")))
        val another = GraphShelf { now }.apply { restore(shelf.saved()) }
        assertEquals("also when the system ended the app meanwhile", graph.text, another.offer(setOf("Physik"))?.text)
    }

    @Test
    fun anOlderOneIsNotCoveredByOneThatWasThrownAwayLongAgo() {
        val unfinished = left("Physik", isThrownAway = false)
        left("Physik", isThrownAway = true)
        now = minute
        assertSame(unfinished, shelf.offer(setOf("Physik")))
        shelf.goAway()
        assertSame(unfinished, shelf.offer(setOf("Physik")))
    }

    @Test
    fun whatIsBeingOfferedHasItsTimeAndAWhileAfterwards() = runBlocking {
        val graph = left("Physik", isThrownAway = true)
        now = minute - 1
        val answer = CompletableDeferred<Unit>()
        val offer = launch(start = CoroutineStart.UNDISPATCHED) { shelf.whileOffered(graph) { answer.await() } }
        now = 10 * minute
        assertSame("somebody who hears it instead of seeing it takes longer", graph, shelf.offer(setOf("Physik")))
        offer.cancel()
        offer.join()
        now += minute - 1
        assertSame(graph, shelf.offer(setOf("Physik")))
        now++
        assertNull(shelf.offer(setOf("Physik")))
    }

    @Test
    fun oneThatIsWantedBackLiesHereAgainWhenThatIsNotPossible() {
        val graph = left("Physik", isThrownAway = true)
        shelf.want(graph)
        assertNull(shelf.offer(setOf("Physik")))
        shelf.settle(isBack = false)
        now = 10 * minute
        assertSame(graph, shelf.offer(setOf("Physik")))
        shelf.want(graph)
        shelf.settle(isBack = true)
        assertNull(shelf.offer(setOf("Physik")))
    }
}
