package de.finnbusse.betternotes.feature.news.stage

import android.graphics.Paint
import java.text.DecimalFormatSymbols

/** One unit of the graphs: two squares. */
internal const val UNIT = 2 * Sheet.SQUARE

/** The points of a curve, computed anew in every frame. */
internal class Curve(val n: Int = 90) {
    val points = FloatArray(2 * n + 2)

    /** [f] from [from] to [to], its origin at ([x], [y]) of the page; one of its units is [unit] long there. */
    inline fun set(from: Float, to: Float, x: Float, y: Float, unit: Float = UNIT, f: (Float) -> Float): FloatArray {
        for (i in 0..n) {
            val u = mix(from, to, i / n.toFloat())
            points[2 * i] = x + u * unit
            points[2 * i + 1] = y - f(u) * unit
        }
        return points
    }
}

/** Two axes through ([x], [y]) with arrows and a tick at every unit; the numbers are units, each [unit] long. */
internal fun Pencil.axes(x: Float, y: Float, left: Float, right: Float, down: Float, up: Float, unit: Float = UNIT, alpha: Float = 1f) {
    val ink = 0xFF3A3F52.toInt()
    line(x - left * unit, y, x + right * unit, y, 1.7f, ink, alpha)
    line(x, y + down * unit, x, y - up * unit, 1.7f, ink, alpha)
    val r = x + right * unit
    line(r, y, r - 7f, y - 4f, 1.7f, ink, alpha)
    line(r, y, r - 7f, y + 4f, 1.7f, ink, alpha)
    val o = y - up * unit
    line(x, o, x - 4f, o + 7f, 1.7f, ink, alpha)
    line(x, o, x + 4f, o + 7f, 1.7f, ink, alpha)
    for (i in -left.toInt()..(right - .5f).toInt()) if (i != 0) line(x + i * unit, y - 3f, x + i * unit, y + 3f, 1.3f, ink, alpha)
    for (i in -down.toInt()..(up - .5f).toInt()) if (i != 0) line(x - 3f, y - i * unit, x + 3f, y - i * unit, 1.3f, ink, alpha)
}

/** What stands between the whole and the parts of a number in the language of the app. */
internal val comma = Prop { DecimalFormatSymbols.getInstance(context.resources.configuration.locales[0]).decimalSeparator }

/** Words of the interface that are typed letter by letter, with the mark that says where one is. */
internal class Typed(val text: String, private val size: Float = 24f) {
    private val shown = List(text.length + 1) { Words(text.take(it)) }
    private val letters = List(text.length) { Words(text.substring(it, it + 1)) }

    /** Where each letter ends. */
    private val ends = Prop { FloatArray(shown.size) { width(text.take(it), size, 550) } }

    /** The first [count] letters from [x] on, in the middle of the line at [y]; the last one is just coming. */
    fun Pencil.type(count: Float, x: Float, y: Float, color: Int, mark: Int) {
        val at = count.coerceIn(0f, text.length.toFloat())
        val n = at.toInt()
        val coming = part(at - n, 0f, .5f)
        label(shown[n], x, y, size, color, align = Paint.Align.LEFT)
        if (n < text.length) label(letters[n], x + ends()[n], y, size, color, coming, Paint.Align.LEFT)
        rect(x + mix(ends()[n], ends()[(n + 1).coerceAtMost(text.length)], coming) + 6f, y, 2f, size * 1.15f, 1f, mark)
    }
}
