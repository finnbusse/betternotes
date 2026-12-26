package de.finnbusse.betternotes.feature.editor.graph

import android.content.res.Resources
import android.icu.text.ListFormatter
import android.view.accessibility.AccessibilityManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import de.finnbusse.betternotes.R

// The curves of a graph in words: a screen reader goes along them from place to place, as a finger does.

/**
 * A curve as it is read to somebody. It counts [places], not what they are: one that is a zero and a point
 * where the curve turns is one.
 *
 * @property places those that are on the axes, from left to right
 * @property others the functions whose crossings with it the places know, in the order of their bits
 * @property number which of [places] is read
 * @property at where that is on the canvas (px), or where the curve is when it has none
 * @property hasCross there is a cross on it
 */
@Immutable
internal class CurveNode(val line: GraphLine, val places: List<CurvePlace>, val others: List<GraphLine>, val number: Int, val at: Offset, val hasCross: Boolean) {
    val place: CurvePlace? get() = places.getOrNull(number)

    /** "Kurve f, 5 Stellen". */
    fun name(resources: Resources): String {
        val function = line.function.letter.toString()
        val name = if (line is GraphLine.Function) function else resources.getString(R.string.graph_spoken_prime, function)
        return resources.getQuantityString(R.plurals.graph_spoken_curve, places.size, name, places.size)
    }

    /** "Tiefpunkt, 1, −2"; "" without a place. */
    fun spoken(resources: Resources, decimal: Char): String {
        val place = place ?: return ""
        return resources.getString(R.string.graph_spoken_place, joined(resources, kinds(place, resources)), number(place.saidX, resources, decimal), number(place.saidY, resources, decimal))
    }

    /** All it is, the most important first. */
    private fun kinds(place: CurvePlace, resources: Resources): List<String> = PlaceKind.entries.filter(place::isA).flatMap { kind ->
        when (kind) {
            PlaceKind.HIGH -> listOf(resources.getString(R.string.graph_place_high))
            PlaceKind.LOW -> listOf(resources.getString(R.string.graph_place_low))
            PlaceKind.BEND -> listOf(resources.getString(if (place.isSaddle) R.string.graph_place_saddle else R.string.graph_place_bend))
            PlaceKind.CROSSING -> others.filterIndexed { i, _ -> place.isOn(i) }.map { resources.getString(R.string.graph_place_crossing, it.function.letter.toString()) }
            PlaceKind.ZERO -> listOf(resources.getString(R.string.graph_place_zero))
            PlaceKind.Y_AXIS -> listOf(resources.getString(R.string.graph_place_y_axis))
        }
    }

    private fun number(said: SaidNumber, resources: Resources, decimal: Char): String {
        val text = said.copy(isRounded = false).written(decimal)
        return if (said.isRounded) resources.getString(R.string.graph_spoken_about, text) else text
    }
}

/** A slider of an open graph as it is read: its knob, or its line when it has none, is at [at] on the canvas (px). */
@Immutable
internal class SliderNode(val slider: Slider, val at: Offset)

/** The functions of a finished graph in words: "Graph von f(x) = x hoch 3 minus 3 x". */
internal fun GraphSession.spokenGraph(resources: Resources): String = resources.getString(
    R.string.graph_spoken_graph,
    joined(resources, lines.filterIsInstance<GraphLine.Function>().map { resources.getString(R.string.graph_spoken_of_x, it.letter.toString(), it.formula.spoken(resources, decimal)) }),
)

private fun joined(resources: Resources, words: List<String>): String = ListFormatter.getInstance(resources.configuration.locales[0]).format(words)

/** Calls [onChange] with whether somebody listens: a screen reader, or a switch that needs to know what is there. */
@Composable
internal fun WhileSomebodyListens(key: Any, onChange: (Boolean) -> Unit) {
    val context = LocalContext.current
    DisposableEffect(key, context) {
        val manager = context.getSystemService(AccessibilityManager::class.java)
        val listener = AccessibilityManager.AccessibilityStateChangeListener { onChange(it) }
        onChange(manager.isEnabled)
        manager.addAccessibilityStateChangeListener(listener)
        onDispose {
            manager.removeAccessibilityStateChangeListener(listener)
            onChange(false)
        }
    }
}
