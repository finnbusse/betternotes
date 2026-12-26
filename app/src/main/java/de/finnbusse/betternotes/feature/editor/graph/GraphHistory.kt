package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.runtime.mutableStateListOf

/** Whose turn it is with "Rückgängig" or "Wiederherstellen". */
internal enum class Turn {
    /** The graph has gone a step back or forth. */
    GRAPH,

    /** The last thing was ink on the page: the page has to do it. */
    PAGE,
    NOTHING,
}

/**
 * The steps of a graph that is being built, in one row with the ink that was written meanwhile. It
 * lives as long as the keyboard is open. When it is used up, what follows is the ink from before.
 *
 * @param S what a graph looks like between two steps
 */
internal class GraphHistory<S : Any> {
    /** What it was before each step, the last one at the end; null for ink. */
    private val past = mutableStateListOf<S?>()

    /** What it was after each step that was taken back; null for ink. */
    private val future = mutableStateListOf<S?>()

    /** Something new was done: what the page took back before that cannot come again. */
    private var hasGoneOn = false

    /** What the last step has ended, until the next one: it comes back when that step is none ([forget]). */
    private var ended: List<S?> = emptyList()
    private var hadGoneOn = false

    /** How many steps the graph itself has gone and not taken back, also those that are too long ago to be taken back. */
    var own = 0
        private set

    /** It was kept without its steps: there were [own]. */
    fun startAt(own: Int) {
        this.own = own
    }

    /** A step was gone; [before] is what it was. */
    fun add(before: S) {
        push(before)
        own++
    }

    /** Something was written on the page. */
    fun addInk() = push(null)

    private fun push(before: S?) {
        ended = future.toList()
        hadGoneOn = hasGoneOn
        future.clear()
        hasGoneOn = true
        if (past.size == MOST) past.removeAt(0)
        past += before
    }

    /** What it was before the last step, if that was one of the graph. */
    val last: S? get() = past.lastOrNull()

    /** Takes the last step out of the row, as if it had never been gone. */
    fun forget() {
        if (past.removeAt(past.lastIndex) != null) own--
        if (future.isEmpty()) future += ended
        hasGoneOn = hadGoneOn
        ended = emptyList()
    }

    fun canUndo(page: Boolean): Boolean = page || past.any { it != null }
    fun canRedo(page: Boolean): Boolean = future.any { it != null } || page && (future.isNotEmpty() || !hasGoneOn)

    /**
     * Goes a step back.
     *
     * @param page the page has something to take back
     * @param now what the graph is now
     * @param show gets what it is then
     */
    fun undo(page: Boolean, now: S, show: (S) -> Unit): Turn = go(past, future, page, now, show).also { if (it == Turn.GRAPH) own-- }

    /** Goes a step forth, see [undo]. */
    fun redo(page: Boolean, now: S, show: (S) -> Unit): Turn =
        go(future, past, page && (future.isNotEmpty() || !hasGoneOn), now, show).also { if (it == Turn.GRAPH) own++ }

    private fun go(from: MutableList<S?>, to: MutableList<S?>, page: Boolean, now: S, show: (S) -> Unit): Turn {
        // ink the page no longer knows of is no step
        while (!page && from.isNotEmpty() && from.last() == null) from.removeAt(from.lastIndex)
        val step = if (from.isEmpty()) null else from.removeAt(from.lastIndex)
        return when {
            step != null -> {
                to += now
                show(step)
                Turn.GRAPH
            }
            page -> {
                to += null
                Turn.PAGE
            }
            else -> Turn.NOTHING
        }
    }

    private companion object {
        const val MOST = 100
    }
}
