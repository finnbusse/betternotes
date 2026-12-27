package de.finnbusse.betternotes.feature.editor.graph

import android.os.SystemClock
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Where the graphs lie that somebody was building, or had just thrown away, when they went to another
 * tab or to the library, or that were open when the system ended the app. Each belongs to its notebook, and that closes with all that is in it;
 * this lives as long as the way through the app does. Main thread.
 *
 * One that nobody has finished lies here until it is offered. One that was thrown away is offered for the short time in
 * which that can have been a mistake: next week its notebook does not remind of it.
 *
 * @param now ms that only go up
 */
@Stable
internal class GraphShelf(private val now: () -> Long = SystemClock::elapsedRealtime) {
    /** [until] then it is offered; null: whenever its notebook is open. */
    private class Lying(val graph: KeptGraph, var until: Long? = null)

    /** The one that is being built now; asked when the state of the app is saved. */
    var open: () -> KeptGraph? = { null }

    /** The one whose keyboard has to stand there again as soon as its notebook does. */
    var wanted: KeptGraph? by mutableStateOf(null)
        private set

    /** Those that were left with their notebooks, the last one at the end. */
    private var left: List<Lying> by mutableStateOf(emptyList())

    /** Of those before somebody was in the library: only its own notebook reminds of each. */
    private var away: List<Lying> by mutableStateOf(emptyList())

    /** The notebook of [desk] goes, and nobody has said "Fertig". */
    fun leave(desk: GraphDesk) {
        val graph = desk.graphs.graph ?: return
        if (graph.session.isWorthKeeping) lay(desk.kept(graph), isThrownAway = false)
    }

    /** The notebook of [desk] goes, and [graph], thrown away there, is still offered. */
    fun leave(desk: GraphDesk, graph: OpenGraph) = lay(desk.kept(graph), isThrownAway = true)

    fun lay(graph: KeptGraph, isThrownAway: Boolean) {
        left += Lying(graph, if (isThrownAway) now() + SHORT_MS else null)
    }

    /** Somebody has gone to the library. */
    fun goAway() {
        away = (away + left).filter(::isStillOffered)
        left = emptyList()
    }

    /** The one that is to be offered while the notebooks [shown] are open; it stays here until [want] or [forget] is called. */
    fun offer(shown: Collection<String>): KeptGraph? =
        (left.lastOrNull(::isStillOffered) ?: away.lastOrNull { it.graph.docId in shown && isStillOffered(it) })?.graph

    private fun isStillOffered(lying: Lying): Boolean = lying.until.let { it == null || now() < it }

    /** [say] offers [graph]. It has all the time that takes, and when the notebook goes meanwhile it is still to be had for a while. */
    suspend fun <T> whileOffered(graph: KeptGraph, say: suspend () -> T): T {
        fun until(ms: Long) = (left + away).forEach { if (it.graph == graph && it.until != null) it.until = ms }
        until(Long.MAX_VALUE)
        try {
            return say()
        } finally {
            until(now() + SHORT_MS)
        }
    }

    /** It is to come back. */
    fun want(graph: KeptGraph) {
        forget(graph)
        wanted?.let { away += Lying(it) }
        wanted = graph
    }

    /** It was offered, and nobody wanted it. */
    fun forget(graph: KeptGraph) {
        left = left.filter { it.graph != graph }
        away = away.filter { it.graph != graph }
    }

    /** The keyboard stands there with [wanted] again, or ([isBack] is false) that was not possible: then it goes on lying here. */
    fun settle(isBack: Boolean) {
        if (!isBack) wanted?.let { away += Lying(it) }
        wanted = null
    }

    /** All that nobody has thrown away, for the state of the app that the system keeps. */
    fun saved(): List<String> =
        listOfNotNull(open(), wanted).take(1).flatMap { listOf(OPEN) + it.toList() } + (away + left).filter { it.until == null }.flatMap { listOf(LEFT) + it.graph.toList() }

    /** Puts there what [saved] has said: a graph that was open comes back by itself. */
    fun restore(saved: List<String>) {
        for (entry in saved.chunked(1 + KeptGraph.PARTS)) {
            val kept = KeptGraph.of(entry.drop(1)) ?: return
            if (entry[0] == OPEN) wanted = kept else away += Lying(kept)
        }
    }

    private companion object {
        /** Long enough to look for something in the library and to come back. */
        const val SHORT_MS = 60_000L

        const val OPEN = "open"
        const val LEFT = "left"
    }
}
