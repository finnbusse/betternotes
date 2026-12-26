package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.runtime.Immutable
import kotlin.math.abs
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
 * the left. Where its place is gone it is not drawn, also when there are others of its kind, and it comes
 * back with it: a value that is pulled there and back again leaves everything as it was.
 *
 * @property id what it is known by, whatever becomes of it
 * @property line a function or a derivative
 * @property x NaN while nobody knows more than the [number] of a place that is not there
 * @property place [x] as a term, as exactly as it is known
 * @property other the function that is crossed
 * @property on the curves for which [x] is right ([PlacesQuestion.on]); "" when nobody has looked yet
 * @property isThere false while its place does not exist
 * @property count how many places of its kind there were when it was there last; 0 when nobody has looked
 * @property before the place of its kind next to it on the left, and
 * @property after on the right; without an end when there is none
 * @property loss how its place went away, until it is on it again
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
    val count: Int = 0,
    val before: Double = Double.NEGATIVE_INFINITY,
    val after: Double = Double.POSITIVE_INFINITY,
    val loss: Loss? = null,
) {
    /**
     * Its place went away between two values.
     *
     * @property cross as it was with the last value at which it was there
     * @property on the curves without it
     * @property wasAlone since then there was a moment without any place of its kind
     */
    @Immutable
    internal data class Loss(val cross: GraphCross, val on: String, val wasAlone: Boolean) {
        /** The value that has taken it away is where it was before, or on the other side of that. */
        fun isOver(now: String): Boolean {
            val then = numbers(cross.on)
            val gone = numbers(on)
            val here = numbers(now)
            val letter = then.keys.singleOrNull { then[it] != gone[it] } ?: return then == here
            if (then.keys.any { it != letter && then[it] != here[it] }) return false
            val back = here[letter]!! - then[letter]!!
            return back == 0.0 || back > 0 != gone[letter]!! > then[letter]!!
        }

        private fun numbers(on: String): Map<String, Double> =
            on.split('\n').flatMap(PlotTerms::values).associate { it.substringBefore('=') to it.substringAfter('=').toDouble() }
    }

    /** Whether it is the same cross as [other] for whoever set it: what the curve makes of it does not count. */
    fun isLike(other: GraphCross): Boolean =
        line === other.line && kind == other.kind && this.other === other.other && if (kind == null) x == other.x else number == other.number || on != other.on

    /** As a word for the ink; null for one that is where it is with every value. The numbers are those of the functions. */
    fun word(numberOf: (GraphLine?) -> Int): KeptWord.Cross? {
        if (kind?.word == null || kind == PlaceKind.CROSSING && numberOf(other) < 0) return null
        return KeptWord.Cross(kind, number, numberOf(line.function), numberOf(other), line !is GraphLine.Function, count)
    }

    /**
     * The cross on its curve as it is now.
     *
     * @param places those of the curve, for [question]
     * @param crossed which of [PlacesQuestion.others] is [other]
     */
    fun on(places: CurvePlaces, question: PlacesQuestion, crossed: Int): GraphCross {
        if (kind == null || kind == PlaceKind.CROSSING && crossed < 0) return this
        val all = places.of(kind, crossed)
        val isSameFormula = bare(on) == bare(question.on)
        val loss = loss?.takeIf { isSameFormula }
        val before = loss?.takeIf { it.isOver(question.on) }?.cross
        val again = before?.along(all)
        val found = again ?: when {
            on == question.on -> places.at(x, question.same)?.takeIf { it.isA(kind) } ?: returned(all, loss).takeIf { !isThere }
            // only values have changed: it goes along with the place it is on
            isThere && isSameFormula -> along(all)
            isThere -> all.getOrNull(number)
            else -> returned(all, loss)
        }
        if (found == null) return gone(question.on, all.isEmpty(), isSameFormula)
        // what is right stays the same object: nobody has to draw it anew
        if (isThere && again == null && found.x == x && on == question.on) return this
        return copy(loss = if (again == null) loss else null).placed(found, all, question.on)
    }

    /** Which of [all] is the one it was on. When another one was nearer to that it is not, unless all of them have gone a long way at once. */
    private fun along(all: List<CurvePlace>): CurvePlace? {
        val near = all.minByOrNull { abs(it.x - x) } ?: return null
        val rival = if (near.x > x) after else before
        val theirs = abs(rival - near.x)
        if (theirs >= abs(x - near.x)) return near
        return if (all.size == count && theirs > abs(rival - x) / FAR) all[number] else null
    }

    /** Where it is again when nobody knows from where it went away: there are as many of its kind as there were. */
    private fun returned(all: List<CurvePlace>, loss: Loss?): CurvePlace? = if (loss?.wasAlone == false || all.size < count) null else all.getOrNull(number)

    private fun gone(on: String, isAlone: Boolean, isSameFormula: Boolean): GraphCross = when {
        isThere -> copy(isThere = false, loss = loss?.takeIf { isSameFormula }?.copy(wasAlone = isAlone) ?: Loss(this, on, isAlone))
        isAlone && loss?.wasAlone == false -> copy(loss = loss.copy(wasAlone = true))
        else -> this
    }

    private fun placed(found: CurvePlace, all: List<CurvePlace>, on: String): GraphCross {
        val number = all.indexOf(found)
        return copy(
            x = found.x, place = found.term, number = number, on = on, isThere = true, count = all.size,
            before = all.getOrNull(number - 1)?.x ?: Double.NEGATIVE_INFINITY, after = all.getOrNull(number + 1)?.x ?: Double.POSITIVE_INFINITY,
        )
    }

    private fun bare(on: String) = on.split('\n').map(PlotTerms::bare)

    companion object {
        /** No more than so many in one graph. */
        const val MOST = 24

        /** Whoever goes less than this part of the way to the next one in one step is still the same. */
        private const val FAR = 4

        /** One on [place], one of [places] of the curve of [line]; [other] is the function that is crossed there, and [crossed] its index. */
        fun at(place: CurvePlace, places: CurvePlaces, line: GraphLine, other: GraphLine.Function?, crossed: Int, on: String, id: Any = Any()): GraphCross =
            GraphCross(id, line, place.x, place.term, place.kind, other).placed(place, places.of(place.kind, crossed), on)
    }
}
