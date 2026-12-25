package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.runtime.Immutable
import kotlin.math.max

/** What the places of a curve are asked for: its own term, the functions it can cross, and the axes. */
@Immutable
internal data class PlacesQuestion(
    val term: String, val others: List<String>, val from: Double, val to: Double, val steps: Int, val decimalsX: Int, val decimalsY: Int, val isPi: Boolean,
) {
    /** All that decides where the places lie, but not how much of the curve is seen. */
    val on: String get() = (listOf(term) + others).joinToString("\n")

    /** Two places nearer to each other than this are one. */
    val same: Double get() = max(SAME, (to - from) / steps / 2)

    private companion object {
        const val SAME = 1e-9
    }
}

/**
 * A small cross on a curve.
 *
 * On an ordinary point it keeps its [x]. On a place with a name ([kind]) it belongs to that place: when a
 * value changes it goes with it, and with another formula it is on the place with the same [number] from
 * the left. Where there is none it is not drawn, and comes back with it.
 *
 * @property id what it is known by, whatever becomes of it
 * @property line a function or a derivative
 * @property place [x] as a term, as exactly as it is known
 * @property other the function that is crossed
 * @property on the curves for which [x] is right ([PlacesQuestion.on]); "" when nobody has looked yet
 * @property isThere false while its place does not exist
 */
@Immutable
internal data class GraphCross(
    val id: Any,
    val line: GraphLine,
    val x: Double,
    val place: String,
    val kind: PlaceKind? = null,
    val other: GraphLine.Function? = null,
    val number: Int = 0,
    val on: String = "",
    val isThere: Boolean = true,
) {
    /** Whether it is the same cross as [other] for whoever set it: what the curve makes of it does not count. */
    fun isLike(other: GraphCross): Boolean =
        line === other.line && kind == other.kind && this.other === other.other && if (kind == null) x == other.x else number == other.number || on != other.on

    /**
     * The cross on its curve as it is now.
     *
     * @param places those of the curve, for [question]
     * @param crossed which of [PlacesQuestion.others] is [other]
     */
    fun on(places: CurvePlaces, question: PlacesQuestion, crossed: Int): GraphCross {
        if (kind == null || kind == PlaceKind.CROSSING && crossed < 0) return this
        val found = when {
            on == question.on -> places.at(x, question.same)?.takeIf { it.isA(kind) }
            // only values have changed: it goes along with the place it is on
            isThere && bare(on) == bare(question.on) -> places.nearest(kind, crossed, x)
            else -> places.nth(kind, crossed, number)
        } ?: return if (isThere) copy(isThere = false) else this
        val next = places.numberOf(found, kind, crossed)
        // what is right stays the same object: nobody has to draw it anew
        if (isThere && found.x == x && next == number && on == question.on) return this
        return copy(x = found.x, place = found.term, number = next, on = question.on, isThere = true)
    }

    private fun bare(on: String) = on.split('\n').map(PlotTerms::bare)

    companion object {
        /** No more than so many in one graph. */
        const val MOST = 24
    }
}
