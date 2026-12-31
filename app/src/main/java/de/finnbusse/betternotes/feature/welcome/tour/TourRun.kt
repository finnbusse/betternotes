package de.finnbusse.betternotes.feature.welcome.tour

import androidx.annotation.StringRes
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.ToolState

/** What the hand learns, in the order in which it comes. */
internal enum class TourMove(@StringRes val title: Int, @StringRes val text: Int) {
    WRITE(R.string.tour_write, R.string.tour_write_text),
    SCRIBBLE(R.string.tour_scribble, R.string.tour_scribble_text),
    SHAPE(R.string.tour_shape, R.string.tour_shape_text),
    LOOP(R.string.tour_loop, R.string.tour_loop_text),
    PAGE(R.string.tour_page, R.string.tour_page_text),
    ;

    companion object {
        /** Those that work with [tools]: nobody is asked for what is switched off. A whiteboard ([infinite]) has no pages. */
        fun of(tools: ToolState, infinite: Boolean): List<TourMove> = entries.filter {
            when (it) {
                SCRIBBLE -> tools.scratchToErase
                SHAPE -> tools.holdToShape
                PAGE -> !infinite
                else -> true
            }
        }
    }
}

/** One time through the tour: where one is, and what its card says. The number of what is done only grows. */
@Stable
internal class TourRun(val docId: String, val isAgain: Boolean, val moves: List<TourMove>, at: Int = 0) {
    enum class Says { MOVE, GOOD, END }

    /** The move that is asked for, as a place in [moves]; behind the last one at the end. */
    var at by mutableIntStateOf(at.coerceIn(0, moves.size))
        private set

    var says by mutableStateOf(if (at < moves.size) Says.MOVE else Says.END)
        private set

    val move: TourMove? get() = moves.getOrNull(at)

    /** So many are done. */
    val done: Int get() = if (says == Says.GOOD) at + 1 else at

    /** One has looked at the page for a moment: the card may come. */
    var isBegun by mutableStateOf(false)

    /** There is nothing on the page that the move could be done with: a word is asked for first. */
    var needsWord by mutableStateOf(false)

    /** Something is selected and only has to be moved. */
    var holds by mutableStateOf(false)

    /** The move is done: the card answers. */
    fun good() {
        if (says == Says.MOVE) says = Says.GOOD
    }

    fun next() {
        if (says == Says.END) return
        needsWord = false
        at++
        says = if (at < moves.size) Says.MOVE else Says.END
    }
}
