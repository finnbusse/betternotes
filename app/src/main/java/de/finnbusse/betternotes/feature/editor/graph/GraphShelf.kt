package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Where a graph lies that somebody was building when they went to another tab or to the library, or
 * when the system ended the app. It belongs to its notebook, and that closes with all that is in it;
 * this lives as long as the way through the app does. Main thread.
 */
@Stable
internal class GraphShelf {
    /** The one that is being built now; asked when the state of the app is saved. */
    var open: () -> KeptGraph? = { null }

    /** The one that was left with its notebook. It can be brought back until that was offered. */
    var left: KeptGraph? by mutableStateOf(null)

    /** The one whose keyboard has to stand there again as soon as its notebook does. */
    var wanted: KeptGraph? by mutableStateOf(null)

    /** Somebody has been in the library since: only its own notebook reminds of [left] now. */
    var isAway = false

    /** The notebook of [desk] goes, and nobody has said "Fertig". */
    fun leave(desk: GraphDesk) {
        if (desk.graphs.session?.isWorthKeeping != true) return
        left = desk.kept() ?: return
        isAway = false
    }

    /** All of it for the state of the app that the system keeps. */
    fun saved(): List<String> {
        val open = open() ?: wanted
        return if (open != null) listOf(OPEN) + open.toList() else left?.let { listOf(LEFT) + it.toList() }.orEmpty()
    }

    /** Puts there what [saved] has said: a graph that was open comes back by itself. */
    fun restore(saved: List<String>) {
        val kept = KeptGraph.of(saved.drop(1)) ?: return
        if (saved[0] == OPEN) {
            wanted = kept
        } else {
            left = kept
            isAway = true
        }
    }

    private companion object {
        const val OPEN = "open"
        const val LEFT = "left"
    }
}
