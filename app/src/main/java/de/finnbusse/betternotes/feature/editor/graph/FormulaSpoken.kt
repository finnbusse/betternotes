package de.finnbusse.betternotes.feature.editor.graph

import android.content.res.Resources
import de.finnbusse.betternotes.R

/**
 * The formula in words, as a screen reader says it: "x Quadrat minus 3". Every bracket and the end
 * of an exponent are named, so that it can only be understood in one way; brackets that are
 * still open are read as closed, as they count.
 *
 * @param isWhole false for a piece of a formula: what is open in it is not read as closed
 */
internal fun Formula.spoken(resources: Resources, decimal: Char, isWhole: Boolean = true): String {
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
                val up = Formula.raisedAt(sign.name)
                when (val name = if (up == null) sign.name else sign.name.dropLast(1)) {
                    "" -> Unit
                    Formula.ROOT -> say(R.string.graph_key_root)
                    Formula.BAR -> say(R.string.graph_key_bar)
                    "sin" -> say(R.string.graph_key_sin)
                    "cos" -> say(R.string.graph_key_cos)
                    "tan" -> say(R.string.graph_key_tan)
                    "ln" -> say(R.string.graph_key_ln)
                    else -> words += name
                }
                if (up == 2) {
                    say(R.string.graph_spoken_squared)
                } else if (up != null) {
                    say(R.string.graph_spoken_power)
                    words += up.toString()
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
    if (isWhole) close(openAt(signs.size))
    return words.joinToString(" ")
}

/** What is said after a key: how the formula ends in front of the cursor, "x Quadrat minus". */
internal fun Formula.spokenEnd(resources: Resources, decimal: Char): String = beforeCursor().spoken(resources, decimal, isWhole = false)

/** What [line] is, in words. */
internal fun GraphLine.spoken(resources: Resources, decimal: Char): String {
    val name = function.letter.toString()
    return when (this) {
        is GraphLine.Function -> resources.getString(R.string.graph_spoken_function, name, formula.spoken(resources, decimal))
        is GraphLine.Derivative -> formula?.let { resources.getString(R.string.graph_spoken_derivative, name, it.spoken(resources, decimal)) }
            ?: resources.getString(R.string.graph_spoken_derivative_alone, name)
        is GraphLine.Tangent -> resources.getString(R.string.graph_spoken_tangent, name, formula.spoken(resources, decimal))
        is GraphLine.Value -> slider.spoken(resources, formula.spoken(resources, decimal), decimal)
        is GraphLine.Axis -> resources.getString(if (isX) R.string.graph_units_x else R.string.graph_units_y) + " " + formula.spoken(resources, decimal)
    }
}

/** A slider with its value: "Regler a, 1,5, von −3 bis 3". */
internal fun Slider.spoken(resources: Resources, decimal: Char): String = spoken(resources, value.written(decimal), decimal)

private fun Slider.spoken(resources: Resources, value: String, decimal: Char): String =
    resources.getString(R.string.graph_spoken_slider, letter.toString(), value, line.low.written(decimal), line.high.written(decimal))

/**
 * What can be counted in a line: "3, Zahl in f(x)", "a gleich 1,5, in f(x)" for a letter with the slider
 * [slider], "Wert von a, 1,5" in its own line, or "1, Einheit der x-Achse".
 */
internal fun Grip.spoken(resources: Resources, decimal: Char, slider: Slider?): String {
    val place = if (line is GraphLine.Tangent) "t(x)" else "${line.function.letter}(x)"
    val number = line.typed!!.text(signs).removePrefix("+").replace(',', decimal)
    return when {
        line is GraphLine.Value -> resources.getString(R.string.graph_spoken_value, line.slider.letter.toString(), number)
        line is GraphLine.Axis -> resources.getString(if (line.isX) R.string.graph_spoken_unit_x else R.string.graph_spoken_unit_y, number)
        slider != null -> resources.getString(R.string.graph_spoken_letter, slider.letter.toString(), slider.value.written(decimal), place)
        else -> resources.getString(R.string.graph_spoken_number, number, place)
    }
}
