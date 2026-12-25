package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.runtime.Immutable

/** The axes of a graph without their place on the page. */
@Immutable
internal data class FitAxes(val range: GraphRange, val unitX: TickUnit, val unitY: TickUnit)

/**
 * What the engine is asked for "Einpassen": which [axes] with as many ticks show all that is worth
 * seeing of the functions [terms], one per line. The question is asked on the main thread
 * ([GraphSession.fitQuestion]) and answered off it, because that can take 40 ms.
 */
@Immutable
internal data class FitQuestion(val terms: String, val axes: FitAxes) {
    fun answer(engine: PlotEngine): FitAnswer {
        val r = axes.range
        val now = doubleArrayOf(r.left.toDouble(), r.right.toDouble(), axes.unitX.value, r.bottom.toDouble(), r.top.toDouble(), axes.unitY.value)
        val out = DoubleArray(6)
        if (!engine.fit(terms, now, out) || out.any { it.isNaN() }) return FitAnswer(this, null)
        // what stays the same is the same unit, whatever became of its last bit
        fun unit(new: Double, old: TickUnit) = if (new == old.value) old else TickUnit.near(new)
        val range = GraphRange(out[0].toInt(), out[1].toInt(), out[3].toInt(), out[4].toInt())
        return FitAnswer(this, FitAxes(range, unit(out[2], axes.unitX), unit(out[5], axes.unitY)))
    }
}

/** @property axes null when no function has a value anywhere near */
@Immutable
internal data class FitAnswer(val question: FitQuestion, val axes: FitAxes?) {
    /** "Einpassen" would do something. */
    val changes: Boolean get() = axes != null && axes != question.axes
}
