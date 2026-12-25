package de.finnbusse.betternotes.feature.editor.graph

import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import de.finnbusse.betternotes.R

/** What stands at the left of the row between the lines and the keys: never more than one of these. */
@Immutable
internal sealed interface SlotContent {
    data object Nothing : SlotContent

    /** The colours for the function of [line]. */
    data class Colors(val line: GraphLine) : SlotContent
    data class Sentence(@StringRes val text: Int, val words: List<String> = emptyList()) : SlotContent

    /** t(x) = [slope] · x + [intercept] */
    data class Equation(val slope: Double, val intercept: Double) : SlotContent

    /**
     * What can be added: the function [next], and what belongs to [function].
     *
     * @property derivative it has none yet
     */
    data class Chips(val function: GraphLine.Function, val next: Char?, val derivative: Boolean) : SlotContent

    /** What the axis of [line] can have for a unit without typing. */
    data class Units(val line: GraphLine.Axis, val choices: List<TickUnit>) : SlotContent
}

/** "Einpassen" beside "Einheiten". */
internal enum class FitChip { GONE, OFF, ON }

/**
 * What stands in the slot of the keyboard. While something is held ([GraphSession.isHeld]) it is not
 * asked: then the row stays as it is.
 *
 * @param isRoomy the choices of units have a row of their own
 * @param showsNext the next function has a line of its own
 * @param isRested nothing has changed for a moment ([RESTS_MS]). Until then nobody is told that there is no
 *   value, so it does not flash up when a value goes through 0
 */
internal fun slotOf(session: GraphSession, isRoomy: Boolean, isRested: Boolean, showsNext: Boolean = isRoomy): SlotContent {
    session.coloring?.let { return SlotContent.Colors(it) }
    val line = session.current
    val state = if (line is GraphLine.Derivative) line.function.state else line.state
    return when {
        state is LineState.Mistake -> SlotContent.Sentence(state.sentence, state.words)
        line is GraphLine.Axis -> if (isRoomy) SlotContent.Nothing else SlotContent.Units(line, line.choices)
        line is GraphLine.Value -> SlotContent.Nothing
        session.unitX == null || session.unitY == null -> SlotContent.Sentence(R.string.graph_units_unreadable)
        state == LineState.NoTangent -> SlotContent.Sentence(R.string.graph_no_tangent)
        line is GraphLine.Tangent -> if (line.isDrawn) SlotContent.Equation(line.slope, line.intercept) else SlotContent.Nothing
        state == LineState.OutOfRange -> SlotContent.Sentence(R.string.graph_outside)
        state == LineState.NoValues && isRested -> SlotContent.Sentence(R.string.graph_no_values)
        !line.function.isDrawn -> SlotContent.Nothing
        else -> SlotContent.Chips(line.function, session.nextLetter.takeIf { !showsNext }, !session.hasDerivative(line.function))
    }
}

/**
 * Whether "Einpassen" is there: while units are typed always, where the choices leave it room. Beside a
 * mistake it is of no use, and what is wrong needs the room.
 */
internal fun fitChipOf(session: GraphSession, isRoomy: Boolean): FitChip = when {
    session.adding || session.current.state is LineState.Mistake -> FitChip.GONE
    session.typesUnits -> if (!isRoomy) FitChip.GONE else if (session.fitChanges) FitChip.ON else FitChip.OFF
    session.offersFit -> FitChip.ON
    else -> FitChip.GONE
}

/** What is offered for this axis. */
internal val GraphLine.Axis.choices: List<TickUnit> get() = if (isX) TickUnit.CHOICES_X else TickUnit.CHOICES_Y

/** So long nothing changes before the engine is asked about the axes ([GraphSession.fitQuestion]) and [slotOf] says that there is no value. */
internal const val RESTS_MS = 120L
