package de.finnbusse.betternotes.feature.news

import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.feature.news.stage.Mood
import de.finnbusse.betternotes.feature.news.stage.Prop
import de.finnbusse.betternotes.feature.news.stage.Sheet
import de.finnbusse.betternotes.feature.news.stage.Shot
import de.finnbusse.betternotes.feature.news.stage.after
import de.finnbusse.betternotes.feature.news.stage.hand
import de.finnbusse.betternotes.feature.news.stage.mix
import de.finnbusse.betternotes.feature.news.stage.part
import de.finnbusse.betternotes.feature.news.stage.soft
import de.finnbusse.betternotes.feature.news.stage.spring
import kotlin.math.PI
import kotlin.math.sin

/** The films of version 1.4, by the name of the feature. */
internal val films14: Map<String, () -> Scene> = mapOf(
    "kritzeln" to ::scribble,
)

/** A word is wrong: the pen scribbles through it, it is gone, and the right one is written in its place. */
private fun scribble(): Scene {
    val title = hand(R.string.film_breathing, -160f, Sheet.line(1) + 3f, 42f)
    val first = hand("C₆H₁₂O₆ + 6 O₂", -160f, Sheet.line(3), 32f)
    val place = hand(R.string.film_place, -160f, Sheet.line(5), 32f)
    val wrong = after(place, R.string.film_nucleus)
    val right = after(place, R.string.film_mitochondria)
    val over = Prop { wrong.make(this).let { zigzag(it.x, it.end, Sheet.line(5) - 8f) } }
    val shots = arrayOf(
        Shot(0f, 0f, x = -36f, y = -150f, zoom = 1.08f, tilt = 48f, turn = -10f),
        Shot(.1f, 1.7f, x = -34f, y = -138f, zoom = 1.36f, tilt = 45f, turn = -6f),
        Shot(2.1f, 2.8f, x = -14f, y = -146f, zoom = 1.24f, tilt = 47f, turn = 4f),
    )
    return Scene(Mood.DAWN, 5.4f, 1.72f) { t ->
        camera(t, shots)
        val scribbled = part(t, .85f, 1.8f)
        val gone = part(t, 2.0f, 2.2f)
        val written = soft(t, 2.75f, 4.3f)
        sheet {
            write(title)
            write(first)
            write(place)
            write(wrong, alpha = 1f - gone)
            trace(over(), scribbled, 2.4f, alpha = 1f - gone)
            write(right, written)
        }
        val line = over()
        val at = scribbled * (line.size / 2 - 1)
        val i = at.toInt().coerceAtMost(line.size / 2 - 2)
        val tip = tip(right, written)
        val moves = spring(t - 2.15f, .6f)
        val x = mix(mix(line[2 * i], line[2 * i + 2], at - i), tip[0], moves)
        val y = mix(mix(line[2 * i + 1], line[2 * i + 3], at - i), tip[1], moves)
        val lift = tip[2] * moves + 26f * sin(PI.toFloat() * moves.coerceIn(0f, 1f))
        pen(x, y, lift, here = spring(t - .2f, .7f) - soft(t, 4.5f, 5.2f), sway = t * 5f)
    }
}

/** What a hand draws that scribbles something out, from [x1] to [x2] round the height [y]: up and down, a little further each time. */
private fun zigzag(x1: Float, x2: Float, y: Float): FloatArray {
    val n = 160
    return FloatArray(2 * n) {
        val u = (it / 2) / (n - 1f)
        val w = u * 2f * PI.toFloat() * 6.5f
        val up = sin(w) * (1f - .12f * sin(w * .31f))
        if (it % 2 == 0) mix(x1 - 4f, x2 + 2f, u) + 5f * up else y - 12.5f * up + 1.5f * sin(w * .23f)
    }
}
