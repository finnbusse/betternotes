package de.finnbusse.betternotes.feature.welcome.tour

import androidx.annotation.StringRes
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.ToolState

/** What the hand learns, in the order in which it comes. Each is one stroke in the tally of the card. */
internal enum class TourStep { WRITE, SHAPE, CHANGE, MATHS, PAGE }

/** What the card asks for: most steps are one move, some are two that belong together. */
internal enum class TourMove(val step: TourStep, @StringRes val title: Int, @StringRes val text: Int) {
    WRITE(TourStep.WRITE, R.string.tour_write, R.string.tour_write_text),
    SCRIBBLE(TourStep.WRITE, R.string.tour_scribble, R.string.tour_scribble_text),
    SHAPE(TourStep.SHAPE, R.string.tour_shape, R.string.tour_shape_text),
    CHANGE(TourStep.CHANGE, R.string.tour_change, R.string.tour_change_text),
    GRAPH(TourStep.MATHS, R.string.tour_graph, R.string.tour_graph_text),
    PULL(TourStep.MATHS, R.string.tour_pull, R.string.tour_pull_text),
    PAGE(TourStep.PAGE, R.string.tour_page, R.string.tour_page_text),
    ;

    /** The one that puts on the page what this one is done with; null when nothing has to be there. */
    val first: TourMove?
        get() = when (this) {
            SCRIBBLE -> WRITE
            CHANGE -> SHAPE
            PULL -> GRAPH
            else -> null
        }

    /** A finger does it, also for somebody who writes with a pen. */
    val isByFinger: Boolean get() = this == PULL || this == PAGE

    /** Only a pen does it: a highlighter, an eraser or a pencil does something else. */
    val isByPen: Boolean get() = step == TourStep.WRITE || step == TourStep.SHAPE || step == TourStep.CHANGE

    companion object {
        /** Those that work with [tools]: nobody is asked for what is switched off. A whiteboard ([infinite]) has no pages. */
        fun of(tools: ToolState, infinite: Boolean): List<TourMove> = entries.filter {
            when (it) {
                SCRIBBLE -> tools.scratchToErase
                SHAPE, CHANGE -> tools.holdToShape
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

    private val steps = moves.map { it.step }.distinct()

    /** The move that is asked for, as a place in [moves]; behind the last one at the end. */
    var at by mutableIntStateOf(at.coerceIn(0, moves.size))
        private set

    var says by mutableStateOf(if (at < moves.size) Says.MOVE else Says.END)
        private set

    val move: TourMove? get() = moves.getOrNull(at)

    /** What [move] is done with is not on the page: this one is asked for instead, which puts it there. */
    var needed: TourMove? by mutableStateOf(null)

    /** What the card asks for now. */
    val asked: TourMove? get() = needed ?: move

    /** So many steps there are, and at this one one is. */
    val stepCount: Int get() = steps.size
    val stepAt: Int get() = move?.let { steps.indexOf(it.step) } ?: steps.size

    /** So many are done. */
    val done: Int get() = if (says == Says.GOOD) stepAt + 1 else stepAt

    /** One has looked at the page for a moment: the card may come. */
    var isBegun by mutableStateOf(false)

    /** The step ends with the move that is asked for. */
    val isLastOfStep: Boolean get() = moves.getOrNull(at + 1)?.step != move?.step

    /** The step is done: the card answers. */
    fun good() {
        if (says == Says.MOVE) says = Says.GOOD
    }

    /** What comes next: another move of the same step, or the next step when this one is done. */
    fun next() {
        if (says == Says.END) return
        needed = null
        val step = move?.step
        do at++ while (says == Says.GOOD && at < moves.size && move?.step == step)
        says = if (at < moves.size) Says.MOVE else Says.END
    }
}
