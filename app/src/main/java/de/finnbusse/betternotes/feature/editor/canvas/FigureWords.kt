package de.finnbusse.betternotes.feature.editor.canvas

import android.content.res.Resources
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.feature.editor.chrome.measureNumber
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.roundToInt

/** What TalkBack says about a figure when the hand lets go of it: its name and its measures, as they stand on it. */
internal object FigureWords {
    fun of(resources: Resources, f: FigureRead): String {
        val measures = FigureMeasures()
        measures.begin()
        measures.read(f, -1)
        val said = ArrayList<String>()
        for (i in 0 until measures.count) {
            val m = measures[i]
            if (m.kind == MeasureKind.LENGTH && m.twin != i) continue
            if (m.isSaid || m.isRight || measures.isSingle) said += of(resources, m)
        }
        if (measures.isSingle) {
            val m = measures[0]
            val degrees = if (m.kind == MeasureKind.RADIUS) Arc.opening(f.x[m.a], f.y[m.a], f.x[m.at], f.y[m.at], f.x[m.b], f.y[m.b])
            else Math.toDegrees(atan2(abs(f.y[m.b] - f.y[m.a]), abs(f.x[m.b] - f.x[m.a])).toDouble()).toFloat()
            said += degrees(resources, degrees.roundToInt())
        }
        return (listOf(name(resources, f, measures)) + said).joinToString(", ")
    }

    private fun of(resources: Resources, m: Measure): String {
        val cm = "${measureNumber(m.value / 100.0, decimals = 2, always = 1)} cm"
        return when (m.kind) {
            MeasureKind.LENGTH -> cm
            MeasureKind.ANGLE -> degrees(resources, m.value)
            MeasureKind.RADIUS -> resources.getString(R.string.figure_radius, cm)
            MeasureKind.AXIS_A, MeasureKind.AXIS_B -> resources.getString(R.string.figure_half_axis, cm)
        }
    }

    private fun degrees(resources: Resources, value: Int) = resources.getQuantityString(R.plurals.figure_degrees, value, value)

    private fun name(resources: Resources, f: FigureRead, measures: FigureMeasures): String = when {
        f.isRound -> resources.getString(if (measures.count == 1) R.string.figure_circle else R.string.editor_shape_ellipse)
        f.code == NativeEngine.SHAPE_ARROW -> resources.getString(R.string.editor_shape_arrow)
        f.code == NativeEngine.SHAPE_RECTANGLE -> resources.getString(R.string.editor_shape_rectangle)
        f.code == NativeEngine.SHAPE_TRIANGLE -> resources.getString(R.string.editor_shape_triangle)
        f.code == NativeEngine.SHAPE_LINE && f.count == 2 -> resources.getString(R.string.editor_shape_line)
        measures.isSingle -> resources.getString(R.string.figure_arc)
        (0 until f.count).any(f::isSmooth) -> resources.getString(R.string.figure_curve)
        f.isClosed -> resources.getQuantityString(R.plurals.figure_polygon, f.count, f.count)
        else -> resources.getString(R.string.figure_path)
    }
}
