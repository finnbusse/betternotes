package de.finnbusse.betternotes.feature.editor.graph

import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import de.finnbusse.betternotes.R

/** What is to be said about a line. */
@Immutable
internal sealed interface LineState {
    /** Nothing typed: no curve, and the line is left out when the graph is inserted. */
    data object Empty : LineState

    data object Valid : LineState

    /** Something has to follow where the cursor is. The last curve that was complete stays as it is. */
    data object Unfinished : LineState

    /**
     * Something is wrong. The last curve that was complete is shown pale.
     *
     * @property sentence one sentence about it, with [words] put in
     * @property signs the signs of the formula it is about
     */
    data class Mistake(@StringRes val sentence: Int, val words: List<String>, val signs: IntRange) : LineState {
        /** Where the cursor helps: in the gap in which something is missing, otherwise behind what is wrong. */
        val gap: Int get() = if (sentence in GAPS) signs.first else signs.last + 1

        private companion object {
            val GAPS = setOf(R.string.graph_mistake_empty, R.string.graph_mistake_exponent, R.string.graph_mistake_between)
        }
    }

    /** Complete, but the curve lies above or below the axes. */
    data object OutOfRange : LineState

    /** Complete, but the function has no value between the ends of the x axis. */
    data object NoValues : LineState

    /** There is no tangent at this place. */
    data object NoTangent : LineState
}

/** A line in which something is written, and what it draws. */
@Stable
internal sealed class GraphLine {
    var state: LineState by mutableStateOf(LineState.Empty)
        internal set

    /** The function it belongs to: itself, or the one it is the derivative or a tangent of. */
    abstract val function: Function

    /** False for a line of which nothing is drawn. */
    abstract val isDrawn: Boolean

    /** What can be typed in it, with the cursor; null for a line that only shows something. */
    open val typed: Formula? get() = null

    /** `f(x) = …` */
    @Stable
    class Function internal constructor(val letter: Char, argb: Int) : GraphLine() {
        override val function get() = this

        /** What stands in the line, with the cursor. */
        var formula by mutableStateOf(Formula.EMPTY)
            internal set

        /** What is drawn: the last formula that was complete. Null while the line is empty. */
        var drawn: Formula? by mutableStateOf(null)
            internal set

        /** What is to be said about [formula] whatever the values and the axes are; null when nothing is. */
        internal var fault: LineState? = null

        /** The same as a term, with its letters; [GraphSession.termOf] has their values too. */
        val term: String? get() = drawn?.term

        /** Colour as it is stored; what the paper shows is [GraphSession.shown]. */
        var argb by mutableStateOf(argb)
            internal set

        override val typed get() = formula
        override val isDrawn get() = drawn != null
    }

    /** `f′(x) = …`, dashed in the colour of its function. */
    @Stable
    class Derivative internal constructor(override val function: Function) : GraphLine() {
        /** The derivative as it is shown; null when it is too long, then the line is only called f′(x). */
        var formula: Formula? by mutableStateOf(null)
            internal set

        /** Drawn with the line `derivative … ` and the term of the function. */
        override val isDrawn get() = function.isDrawn
    }

    /** `x₀ = …`: a tangent, a thin line in the colour of its function. */
    @Stable
    class Tangent internal constructor(override val function: Function) : GraphLine() {
        /** The place as it is typed or as the finger moves it, with the cursor. */
        var formula by mutableStateOf(Formula.EMPTY)
            internal set

        /** The place that is drawn: the last one that was complete. */
        var drawn: Formula? by mutableStateOf(null)
            internal set

        /**
         * The place a finger has caught on the curve, with all its digits: that is where it is drawn while
         * [formula] says it rounded ("x₀ ≈ 0,82"). Null when what is written is the place; the first key or
         * pull in the line makes it so.
         */
        var exact: ExactPlace? by mutableStateOf(null)
            internal set
        val term: String? get() = exact?.term ?: drawn?.term

        /** The same as a number; NaN while there is none. */
        var x0 by mutableStateOf(Double.NaN)
            internal set

        /** `t(x) = slope · x + intercept`, NaN where there is no tangent. */
        var slope by mutableStateOf(Double.NaN)
            internal set
        var intercept by mutableStateOf(Double.NaN)
            internal set

        /** The height of the point it touches. */
        val y0: Double get() = slope * x0 + intercept

        override val typed get() = formula
        override val isDrawn get() = function.isDrawn && drawn != null && !slope.isNaN()
    }

    /**
     * `a = …`: the value of a letter while it is typed. It draws nothing itself, every digit moves the
     * knob and the curves.
     *
     * @property before the line of the slider when typing began: what a value makes of it does not depend on the digits before
     */
    @Stable
    class Value internal constructor(val slider: Slider, function: Function, internal val before: SliderLine) : GraphLine() {
        /** The first function that uses the letter; this line stands below it. */
        override var function by mutableStateOf(function)
            internal set
        var formula by mutableStateOf(Formula.EMPTY)
            internal set

        /** All of it is selected: the next digit takes its place. */
        var isSelected by mutableStateOf(true)
            internal set

        override val typed get() = formula
        override val isDrawn get() = false
    }

    /** "1 cm auf der x-Achse sind …", of the x axis when [isX]. It is there while units are typed. */
    @Stable
    class Axis internal constructor(val isX: Boolean, override val function: Function) : GraphLine() {
        var formula by mutableStateOf(Formula.EMPTY)
            internal set

        override val typed get() = formula
        override val isDrawn get() = false
    }
}

/** A place on the x axis with more digits than a line shows: [x0], and the same as a [term]. */
@Immutable
internal data class ExactPlace(val x0: Double, val term: String)

/** Where the 0 mark of a slider lies, in pt from the origin of the axes. y grows downwards. */
@Immutable
internal data class SliderPlace(val x: Float, val y: Float, val isByHand: Boolean = false)

/** A letter that stands for a number, with the number line on the page on which its knob stands. */
@Stable
internal class Slider internal constructor(val letter: Char) {
    /** What it stands for, and what is written: always one the knob can stand at. */
    var value: Exact by mutableStateOf(LetterRole.ELSEWHERE.value)
        internal set

    /**
     * What knob and curve show. It is [value] but for the time in which a finger holds the knob: then
     * it follows without steps.
     */
    var shown: Exact by mutableStateOf(value)
        internal set
    var line: SliderLine by mutableStateOf(LetterRole.ELSEWHERE.line)
        internal set

    /** It goes in whole numbers, because of where the letter stands. */
    var isWhole by mutableStateOf(false)
        internal set

    /** Null until the page has found a place for it. */
    var place: SliderPlace? by mutableStateOf(null)
        internal set

    /** How much longer than it was drawn it lies on the page, when somebody has stretched its ink. */
    var stretch = 1f
        internal set

    /** Its value was pulled or typed. Before that it follows from where the letter stands in the term. */
    internal var isChosen = false

    /** What was rubbed out of its ink counts no more: somebody has taken its letter in hand. */
    internal var isWholeAgain by mutableStateOf(false)

    val step: Exact get() = line.step(isWhole)
}
