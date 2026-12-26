package de.finnbusse.betternotes.feature.editor.graph

/**
 * The special places of curves that are ink, as crosses on them need them.
 *
 * @param functions each with its term, without the values of its letters, in the order of the ink
 */
internal class InkPlaces(
    val functions: List<Pair<GraphLine.Function, String>>,
    private val range: GraphRange,
    private val unitX: TickUnit,
    private val unitY: TickUnit,
    private val asks: GraphInk.Asks,
) {
    /** The functions the curve of [line] can cross. */
    fun others(line: GraphLine): List<Pair<GraphLine.Function, String>> = if (line is GraphLine.Function) functions.filter { it.first !== line } else emptyList()

    fun termOf(line: GraphLine): String = functions.first { it.first === line.function }.second

    /** With these [values] of the letters. */
    inner class At(private val values: Map<Char, Exact>) {
        private val asked = HashMap<GraphLine, Pair<PlacesQuestion, CurvePlaces>?>()

        /** [term] with the values of its letters. */
        fun valued(term: String): String = asks.letters(term).map { "$it=${values.getValue(it).term}|" }.joinToString("") + term

        /** The places on the curve of [line], a function or a derivative; null when it has none. */
        fun placesOf(line: GraphLine): Pair<PlacesQuestion, CurvePlaces>? = asked.getOrPut(line) {
            val function = valued(termOf(line))
            val question = PlacesQuestion(
                if (line is GraphLine.Function) function else asks.derivative(function) ?: return@getOrPut null,
                others(line).map { valued(it.second) }, range.left * unitX.value, range.right * unitX.value, STEPS,
                decimalsOf(unitX), decimalsOf(unitY), unitX.isPi,
            )
            question to asks.places(question)
        }

        fun hasTangent(term: String, place: String): Boolean = asks.hasTangent(valued(term), asks.number(place))
        fun hasValues(term: String, from: Double, to: Double): Boolean = asks.hasValues(valued(term), from, to)
    }

    private companion object {
        const val STEPS = 1024
    }
}
