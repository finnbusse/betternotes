package de.finnbusse.betternotes.feature.news

import android.graphics.Paint
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.news.stage.Mood
import de.finnbusse.betternotes.feature.news.stage.Painter
import de.finnbusse.betternotes.feature.news.stage.Pencil
import de.finnbusse.betternotes.feature.news.stage.Picture
import de.finnbusse.betternotes.feature.news.stage.Prop
import de.finnbusse.betternotes.feature.news.stage.Role
import de.finnbusse.betternotes.feature.news.stage.Sheet
import de.finnbusse.betternotes.feature.news.stage.Shot
import de.finnbusse.betternotes.feature.news.stage.Words
import de.finnbusse.betternotes.feature.news.stage.hand
import de.finnbusse.betternotes.feature.news.stage.mix
import de.finnbusse.betternotes.feature.news.stage.part
import de.finnbusse.betternotes.feature.news.stage.soft
import de.finnbusse.betternotes.feature.news.stage.spring
import java.text.DecimalFormatSymbols
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

/** The films of version 1.3, by the name of the feature. */
internal val films13: Map<String, () -> Scene> = mapOf(
    "regler" to ::slider,
    "tastatur" to ::formulaKeys,
    "kurve" to ::alongTheCurve,
    "wieder" to ::openAgain,
)

/** One unit of the graphs: two squares. */
private const val UNIT = 2 * Sheet.SQUARE

/** The points of a curve, computed anew in every frame. */
private class Curve(val n: Int = 90) {
    val points = FloatArray(2 * n + 2)

    /** [f] from [from] to [to], its origin at ([x], [y]) of the page. */
    inline fun set(from: Float, to: Float, x: Float, y: Float, f: (Float) -> Float): FloatArray {
        for (i in 0..n) {
            val u = mix(from, to, i / n.toFloat())
            points[2 * i] = x + u * UNIT
            points[2 * i + 1] = y - f(u) * UNIT
        }
        return points
    }
}

/** Two axes through ([x], [y]) with arrows and a tick at every unit; the numbers are units. */
private fun Pencil.axes(x: Float, y: Float, left: Float, right: Float, down: Float, up: Float) {
    val ink = 0xFF3A3F52.toInt()
    line(x - left * UNIT, y, x + right * UNIT, y, 1.7f, ink)
    line(x, y + down * UNIT, x, y - up * UNIT, 1.7f, ink)
    val r = x + right * UNIT
    line(r, y, r - 7f, y - 4f, 1.7f, ink)
    line(r, y, r - 7f, y + 4f, 1.7f, ink)
    val o = y - up * UNIT
    line(x, o, x - 4f, o + 7f, 1.7f, ink)
    line(x, o, x + 4f, o + 7f, 1.7f, ink)
    for (i in -left.toInt()..(right - .5f).toInt()) if (i != 0) line(x + i * UNIT, y - 3f, x + i * UNIT, y + 3f, 1.3f, ink)
    for (i in -down.toInt()..(up - .5f).toInt()) if (i != 0) line(x - 3f, y - i * UNIT, x + 3f, y - i * UNIT, 1.3f, ink)
}

private val comma = Prop { DecimalFormatSymbols.getInstance(context.resources.configuration.locales[0]).decimalSeparator }

/** A letter in the function has a slider on the page. The finger pulls it, and the parabola goes along. */
private fun slider(): Scene {
    val s = Sheet.SQUARE
    val name = hand("f(x) = a·x²", -12f * s, -11f * s, 38f, Mood.PLUM.ink)
    val curve = Curve()
    val value = Prop { Words(16) }
    val shots = arrayOf(
        Shot(0f, 0f, x = -10f, y = -36f, zoom = .98f, tilt = 45f, turn = 10f),
        Shot(.4f, 4f, x = 8f, y = -20f, zoom = 1.08f, tilt = 42f, turn = -7f),
    )
    return Scene(Mood.PLUM, 5.8f, 2.35f) { t ->
        camera(t, shots)
        val a = .4f + 1.0f * soft(t, 1.1f, 2.2f) - 2.0f * soft(t, 2.5f, 3.7f) + 1.1f * soft(t, 3.9f, 4.6f)
        val y0 = 0f
        val x0 = 2f * s
        val low = 9f * s
        val from = -7f * s
        val knob = from + (a + 1f) / 3f * 16f * s
        val held = spring(t - .95f, .35f, .7f) - soft(t, 4.7f, 4.9f)
        sheet(PaperTemplate.GRID) {
            axes(x0, y0, 5f, 5f, 3f, 5f)
            val reach = minOf(4.4f, sqrt((if (a > 0f) 4.6f else 2.8f) / abs(a).coerceAtLeast(.02f)))
            trace(curve.set(-reach, reach, x0, y0) { a * it * it }, 1f, 3.4f, mood.ink)
            write(name)
            // the slider lies on the page as ink
            line(from, low, from + 16f * s, low, 2.2f, INK_SOFT)
            for (i in 0..3) line(from + i * 16f * s / 3f, low - 4f, from + i * 16f * s / 3f, low + 4f, 1.6f, INK_SOFT)
            disc(knob, low, 5f + 5f * held, mood.ink)
            label(value().clear().add("a = ").add(a, 1, comma()), knob, low - 20f - 10f * held, 16f + 5f * held, mood.ink, halo = -0x1)
        }
        finger(knob + 3f, low + 8f, 0f, here = spring(t - .35f, .7f) - soft(t, 4.8f, 5.4f), press = held.coerceIn(0f, 1f), since = t - .97f)
    }
}

private const val INK_SOFT = 0xFF4A4F63.toInt()

private const val KEYS = 372f

/** Where the middle of the keyboard is. */
private const val KEYS_Y = 142f

private val KEY_ROWS = listOf("x  x²  xⁿ  7  8  9  ⌫", "√  (  )  4  5  6  /", "sin  cos  tan  1  2  3  ·", "e  ln  π  0  ,  +  −").map { it.split("  ") }

private fun keyX(column: Int) = -KEYS / 2f + 32f + column * 51.3f
private fun keyY(row: Int) = -70f + row * 44f

/** The keys of the formula keyboard with the line above them; [pressed] is painted as if a finger were on it. */
private fun Painter.keyCap(column: Int, row: Int, isPressed: Boolean) {
    val sign = KEY_ROWS[row][column]
    val isDigit = column in 3..5 && sign != ","
    val cap = if (colors.dark) (if (isDigit) 0xFF504E49 else 0xFF43413D) else (if (isDigit) 0xFFFFFFFF else 0xFFD3CFC6)
    round(keyX(column), keyY(row), 47f, 39f, 13f, if (isPressed) colors.accent else cap.toInt())
    val ink = if (isPressed) colors.onAccent else colors.text
    if (sign == "⌫") icon(R.drawable.ms_backspace, keyX(column), keyY(row), 20f, ink)
    else text(if (sign == ",") DecimalFormatSymbols.getInstance(context.resources.configuration.locales[0]).decimalSeparator.toString() else sign, keyX(column), keyY(row), if (sign.length > 2) 15f else 18f, ink, 550, Paint.Align.CENTER)
}

/** With every key the formula grows, and the curve on the page is another one at once. */
private fun formulaKeys(): Scene {
    val s = Sheet.SQUARE
    val keyboard = Picture(KEYS + 4f, 288f, 30f) {
        surface(KEYS, 284f, 30f)
        for (row in 0..3) for (column in 0..6) keyCap(column, row, false)
        round(keyX(0), keyY(4), 47f, 39f, 13f, colors.chosen)
        text("abc", keyX(0), keyY(4), 15f, weight = 550, align = Paint.Align.CENTER)
        round((keyX(1) + keyX(2)) / 2f, keyY(4), 98f, 39f, 13f, colors.chosen)
        icon(R.drawable.ms_chevron_left, keyX(1), keyY(4), 20f)
        icon(R.drawable.ms_chevron_right, keyX(2), keyY(4), 20f)
        round((keyX(5) + keyX(6)) / 2f, keyY(4), 98f, 39f, 13f, colors.accent)
        text(string(R.string.action_done), (keyX(5) + keyX(6)) / 2f, keyY(4), 15f, colors.onAccent, 600, Paint.Align.CENTER)
    }
    // x, x², −, 2: where they are and when they are pressed
    val columns = intArrayOf(0, 1, 6, 4)
    val rows = intArrayOf(0, 0, 3, 2)
    val times = floatArrayOf(.95f, 1.85f, 2.75f, 3.45f)
    val pressed = List(4) { Picture(KEYS + 4f, 288f, shadow = false) { keyCap(columns[it], rows[it], true) } }
    val lines = listOf("f(x) =", "f(x) = x", "f(x) = x²", "f(x) = x² −", "f(x) = x² − 2").map(::Words)
    val line = Curve()
    val shots = arrayOf(
        Shot(0f, 0f, x = 6f, y = 4f, z = 16f, zoom = .90f, tilt = 47f, turn = -9f),
        Shot(.6f, 4f, x = 0f, y = -4f, z = 16f, zoom = .95f, tilt = 43f, turn = 6f),
    )
    return Scene(Mood.NIGHT, 5.4f, 2.5f) { t ->
        camera(t, shots)
        var typed = 0
        while (typed < 4 && t >= times[typed] + .06f) typed++
        val square = soft(t, times[1] + .06f, times[1] + .5f)
        val lower = soft(t, times[3] + .06f, times[3] + .5f)
        val drawn = soft(t, times[0] + .06f, times[0] + .55f)
        sheet(PaperTemplate.GRID, y = -4 * UNIT) {
            axes(0f, 0f, 5f, 5f, 2.6f, 4.5f)
            // x turns into x², and that goes down by 2
            val reach = mix(3f, 2.1f + .3f * lower, square)
            trace(line.set(-reach, reach, 0f, 0f) { mix(it, it * it, square) - 2f * lower }, drawn, 3.4f, mood.ink)
        }
        layer(Role.CARD, keyboard, y = KEYS_Y, z = 44f) {
            var i = 0
            while (i < 4) {
                val down = part(t, times[i] - .06f, times[i]) - part(t, times[i] + .12f, times[i] + .36f)
                if (down > 0f) picture(pressed[i], alpha = down)
                i++
            }
            label(lines[typed], -KEYS / 2f + 24f, -116f, 23f, colors.text, align = Paint.Align.LEFT)
        }
        // from key to key in small arcs
        var x = keyX(columns[0])
        var y = keyY(rows[0])
        var lift = 0f
        var press = 0f
        for (i in 0..3) {
            if (i > 0) {
                val go = soft(t, times[i] - .55f, times[i] - .08f)
                x = mix(x, keyX(columns[i]), go)
                y = mix(y, keyY(rows[i]), go)
                lift = maxOf(lift, 20f * sin(PI.toFloat() * go))
            }
            press = maxOf(press, part(t, times[i] - .1f, times[i]) - part(t, times[i] + .1f, times[i] + .25f))
        }
        val since = if (typed > 0) t - times[typed - 1] - .06f else -1f
        finger(x + 4f, KEYS_Y + y + 9f, 44f + lift + 5f * (1f - press), here = spring(t - .2f, .7f) - soft(t, 4f, 4.6f), press = press, since = since)
    }
}

/** A finger runs along a curve. At its high point it is held for a moment, and a tap leaves a cross there. */
private fun alongTheCurve(): Scene {
    val curve = Curve(140)
    val name = hand("f(x) = x³ - 3x", .5f * UNIT, 3.6f * UNIT, 29f, Mood.SEA.ink)
    val pill = Picture(124f, 46f, 21f) { surface(120f, 42f, 21f) }
    val said = Prop { Words(24) }
    val shots = arrayOf(
        Shot(0f, 0f, x = 22f, y = -34f, zoom = 1.0f, tilt = 45f, turn = -10f),
        Shot(.5f, 2.6f, x = 4f, y = -36f, zoom = 1.12f, tilt = 42f, turn = 2f),
        Shot(3.7f, 1.6f, x = 6f, y = -30f, zoom = 1.08f, tilt = 45f, turn = 8f),
    )
    return Scene(Mood.SEA, 5.6f, 2.6f) { t ->
        camera(t, shots)
        // it comes up to the high point, rests, and goes on
        val at = -2.05f + 1.05f * soft(t, 1f, 2.1f)
        val f = at * at * at - 3f * at
        val x = at * UNIT
        val y = -f * UNIT
        val holds = part(t, 2.0f, 2.15f)
        val tap = part(t, 2.95f, 3.05f) - part(t, 3.1f, 3.25f)
        val cross = spring(t - 3.05f, .4f, .65f)
        sheet(PaperTemplate.GRID) {
            axes(0f, 0f, 4f, 4.5f, 3.4f, 4f)
            trace(curve.set(-2.18f, 2.18f, 0f, 0f) { it * it * it - 3f * it }, 1f, 3.4f, mood.ink)
            write(name)
            val on = part(t, .9f, 1.05f) - part(t, 3.5f, 3.8f)
            if (holds > 0f && t < 2.8f) ring(x, y, 6f + 16f * part(t, 2.05f, 2.5f), 2f, mood.ink, 1f - part(t, 2.05f, 2.5f))
            handle(x, y, 1.15f * on, mood.ink)
            if (cross > 0f) {
                line(x - 6f * cross, y - 6f * cross, x + 6f * cross, y + 6f * cross, 2.6f)
                line(x - 6f * cross, y + 6f * cross, x + 6f * cross, y - 6f * cross, 2.6f)
            }
        }
        val told = part(t, 1f, 1.2f) - part(t, 3.6f, 3.9f)
        if (told > 0f) {
            layer(Role.CHIP, pill, x - 4f, y - 62f, z = 26f + 8f * told, scale = .9f + .1f * told, alpha = told) {
                val isGerman = comma() == ','
                val words = said().clear()
                if (holds >= 1f) words.add(if (isGerman) "H" else "Max")
                words.add('(').add(at, if (holds >= 1f) 0 else 1, comma()).add(if (isGerman) " | " else ", ").add(f, if (holds >= 1f) 0 else 1, comma()).add(')')
                label(words, 0f, 0f, 16f, colors.text)
            }
        }
        val touch = part(t, .85f, .95f) - part(t, 2.65f, 2.8f)
        finger(
            x + 5f, y + 16f, 26f * (part(t, 2.65f, 2.85f) - part(t, 2.88f, 3.02f)), here = spring(t - .25f, .7f) - soft(t, 3.35f, 4f),
            press = maxOf(touch, tap), since = if (t < 2.5f) t - .92f else t - 3.03f,
        )
    }
}

/** A graph lies in the notebook as ink. A tap on its curve, and its formula is open again and can be changed. */
private fun openAgain(): Scene {
    val curve = Curve()
    val room = Pencil.frame(0f, -UNIT, 11f * UNIT, 9f * UNIT, 1f)
    val text = hand(R.string.film_parabolas, -5f * Sheet.SQUARE, -14f * Sheet.SQUARE, 38f)
    val panel = Picture(304f, 64f, 26f) { surface(300f, 60f, 26f) }
    val said = listOf("f(x) = x² − 2", "f(x) = x² − 1", "f(x) = x² + 1")
    val lines = said.map(::Words)
    val ends = Prop { FloatArray(said.size) { width(said[it], 24f, 550) } }
    val shots = arrayOf(
        Shot(0f, 0f, x = -8f, y = -62f, zoom = .96f, tilt = 47f, turn = -10f),
        Shot(.8f, 3.6f, x = 6f, y = -10f, zoom = 1.12f, tilt = 42f, turn = 7f),
    )
    return Scene(Mood.CLAY, 5.4f, 2.9f) { t ->
        camera(t, shots)
        val open = spring(t - 1.15f, .6f) - soft(t, 4.4f, 4.8f)
        val c = -2f + soft(t, 2.35f, 2.75f) + 2f * soft(t, 3.2f, 3.65f)
        sheet(PaperTemplate.GRID) {
            write(text)
            axes(0f, 0f, 5f, 5f, 3f, 5f)
            if (open > 0f) {
                rect(0f, -UNIT, 11f * UNIT, 9f * UNIT, 0f, mood.ink, .06f * open.coerceIn(0f, 1f))
                trace(room, 1f, 1.4f, mood.ink, .5f * open.coerceIn(0f, 1f), closed = true)
            }
            val reach = sqrt(4.7f - c)
            trace(curve.set(-reach, reach, 0f, 0f) { it * it + c }, 1f, 3.2f + .8f * open, if (open > .5f) mood.ink else 0)
            val dots = open.coerceIn(0f, 1f)
            if (dots > 0f) handles(0f, -UNIT, 11f * UNIT, 9f * UNIT, dots, mood.ink)
        }
        if (open > 0f) {
            layer(Role.CARD, panel, y = mix(120f, 148f, open), z = 10f + 40f * open, scale = .8f + .2f * open, alpha = part(open, 0f, .4f)) {
                val now = if (t < 2.35f) 0 else if (t < 3.2f) 1 else 2
                label(lines[now], -124f, 0f, 24f, colors.text, align = Paint.Align.LEFT)
                rect(-124f + ends()[now] + 7f, 0f, 2f, 28f, 1f, if (colors.dark) mood.pale else mood.ink)
            }
        }
        finger(1.55f * UNIT, -.35f * UNIT + 9f, 0f, here = spring(t - .3f, .7f) - soft(t, 1.35f, 1.9f), press = part(t, .92f, 1.02f) - part(t, 1.12f, 1.25f), since = t - 1f)
    }
}
