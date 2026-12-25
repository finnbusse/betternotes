package de.finnbusse.betternotes.feature.editor.graph

import android.content.res.Resources
import de.finnbusse.betternotes.R

/**
 * The formula in words, as a screen reader says it: "x Quadrat minus 3". Every bracket and the end
 * of an exponent are named, so that it can only be understood in one way; brackets that are
 * still open are read as closed, as they count.
 */
internal fun Formula.spoken(resources: Resources, decimal: Char): String {
    if (isEmpty) return resources.getString(R.string.graph_spoken_empty)
    val words = ArrayList<String>()
    val number = StringBuilder()
    fun say(word: Int) {
        words += resources.getString(word)
    }
    fun close(open: List<Sign.Open>) = repeat(open.size) { say(R.string.graph_key_close) }
    var i = 0
    while (i < signs.size) {
        val sign = signs[i]
        if (sign is Sign.Plain && (sign.char.isDigit() || sign.char == ',')) {
            // digits are one number, not one after the other
            number.append(if (sign.char == ',') decimal else sign.char)
            i++
            continue
        }
        if (number.isNotEmpty()) {
            words += number.toString()
            number.clear()
        }
        if (isTimesBefore(i)) say(R.string.graph_key_times)
        when (sign) {
            is Sign.Plain -> when (sign.char) {
                '+' -> say(R.string.graph_key_plus)
                '−' -> say(R.string.graph_key_minus)
                '·' -> say(R.string.graph_key_times)
                '/' -> say(R.string.graph_key_over)
                'π' -> say(R.string.graph_key_pi)
                else -> words += sign.char.toString()
            }
            is Sign.Open -> {
                when (sign.name) {
                    "" -> Unit
                    Formula.ROOT -> say(R.string.graph_key_root)
                    Formula.BAR -> say(R.string.graph_key_bar)
                    "sin" -> say(R.string.graph_key_sin)
                    "cos" -> say(R.string.graph_key_cos)
                    "tan" -> say(R.string.graph_key_tan)
                    "ln" -> say(R.string.graph_key_ln)
                    else -> words += sign.name
                }
                say(R.string.graph_key_open)
            }
            is Sign.Close -> say(R.string.graph_key_close)
            Sign.Up -> if (partner(i) == i + 2 && signs[i + 1] == Sign.Plain('2')) {
                say(R.string.graph_spoken_squared)
                i += 2
            } else {
                say(R.string.graph_spoken_power)
            }
            Sign.Down -> {
                close(openAt(i))
                if (i < signs.lastIndex) say(R.string.graph_spoken_power_end)
            }
        }
        i++
    }
    if (number.isNotEmpty()) words += number.toString()
    close(openAt(signs.size))
    return words.joinToString(" ")
}

/** What [line] is, in words. */
internal fun GraphLine.spoken(resources: Resources, decimal: Char): String {
    val name = function.letter.toString()
    return when (this) {
        is GraphLine.Function -> resources.getString(R.string.graph_spoken_function, name, formula.spoken(resources, decimal))
        is GraphLine.Derivative -> formula?.let { resources.getString(R.string.graph_spoken_derivative, name, it.spoken(resources, decimal)) }
            ?: resources.getString(R.string.graph_spoken_derivative_alone, name)
        is GraphLine.Tangent -> resources.getString(R.string.graph_spoken_tangent, name, formula.spoken(resources, decimal))
    }
}
