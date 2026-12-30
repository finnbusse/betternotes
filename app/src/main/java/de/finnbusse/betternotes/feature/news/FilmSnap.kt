package de.finnbusse.betternotes.feature.news

import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.news.stage.Mood
import de.finnbusse.betternotes.feature.news.stage.Pencil
import de.finnbusse.betternotes.feature.news.stage.Sheet
import de.finnbusse.betternotes.feature.news.stage.Shot
import de.finnbusse.betternotes.feature.news.stage.mix
import de.finnbusse.betternotes.feature.news.stage.part
import de.finnbusse.betternotes.feature.news.stage.soft
import de.finnbusse.betternotes.feature.news.stage.spring
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * A circle drawn a little beside the squares settles on them, and a line drawn near its middle and its edge settles on both.
 * The line ends where the circle goes through a corner of the squares: three across and four up are five from the middle.
 */
internal fun shapesSnap(): Scene {
    val s = Sheet.SQUARE
    val r = 5f * s
    val n = 120
    val circleByHand = FloatArray(2 * n) {
        val u = (it / 2) / (n - 1f)
        val w = 2f * PI.toFloat() * 1.02f * u - .5f * PI.toFloat()
        val off = 1.015f + .045f * sin(2f * w + .5f) + .026f * sin(3f * w + 2.1f) + .008f * sin(9f * w) + .03f * u
        if (it % 2 == 0) .55f * s + r * off * cos(w) else -.45f * s + r * off * sin(w)
    }
    val circle = FloatArray(2 * n) {
        val w = 2f * PI.toFloat() * (it / 2) / (n - 1f) - .5f * PI.toFloat()
        if (it % 2 == 0) r * cos(w) else r * sin(w)
    }
    val m = 40
    val endX = 3f * s
    val endY = -4f * s
    val lineByHand = FloatArray(2 * m) {
        val u = (it / 2) / (m - 1f)
        val off = 1.7f * sin(PI.toFloat() * u) + .5f * sin(11f * u)
        if (it % 2 == 0) mix(-.35f * s, 3.45f * s, u) + .8f * off else mix(.40f * s, -3.45f * s, u) + .6f * off
    }
    val line = FloatArray(2 * m) {
        val u = (it / 2) / (m - 1f)
        if (it % 2 == 0) endX * u else endY * u
    }
    val circleNow = FloatArray(2 * n)
    val lineNow = FloatArray(2 * m)
    val at = FloatArray(2)
    val shots = arrayOf(
        Shot(0f, 0f, x = 8f, y = 4f, zoom = 1.42f, tilt = 41f, turn = 9f),
        Shot(.2f, 2.2f, x = 4f, y = -2f, zoom = 1.62f, tilt = 35f, turn = 0f),
        Shot(2.7f, 2.2f, x = 8f, y = -10f, zoom = 1.76f, tilt = 29f, turn = -6f),
    )
    return Scene(Mood.NIGHT, 6f, 4.72f) { t ->
        camera(t, shots)
        val round = mix(part(t, .55f, 1.75f), soft(t, .55f, 1.75f), .6f)
        val firstRest = part(t, 1.82f, 2.3f)
        val clean = spring(t - 2.3f, .5f, .62f)
        val along = soft(t, 3.15f, 3.7f)
        val secondRest = part(t, 3.77f, 4.2f)
        val straight = spring(t - 4.2f, .5f, .62f)
        sheet(PaperTemplate.GRID) {
            if (clean > 0f) trace(circleByHand, 1f, 2.4f, alpha = .2f * (1f - part(t, 2.7f, 3.2f)))
            trace(mix(circleByHand, circle, clean, circleNow), round, mix(2.4f, 2.9f, clean.coerceIn(0f, 1f)), if (clean > 0f) mood.ink else 0)
            if (straight > 0f) trace(lineByHand, 1f, 2.4f, alpha = .2f * (1f - part(t, 4.7f, 5.2f)))
            trace(mix(lineByHand, line, straight, lineNow), along, mix(2.4f, 2.9f, straight.coerceIn(0f, 1f)), if (straight > 0f) mood.ink else 0)
            // what has caught, as the app says it: a ring round the point
            caught(0f, 0f, soft(t, 2.36f, 2.5f) - soft(t, 3f, 3.3f), mood.ink)
            val both = soft(t, 4.26f, 4.4f) - soft(t, 5.35f, 5.7f)
            caught(0f, 0f, both, mood.ink)
            caught(endX, endY, both, mood.ink)
            rests(handAt(circleByHand, 1f, at), firstRest, part(t, 2.3f, 2.8f), mood.ink)
            rests(handAt(lineByHand, 1f, at), secondRest, part(t, 4.2f, 4.7f), mood.ink)
        }
        // from the end of the circle to where the line begins, a little above the paper
        val over = soft(t, 2.62f, 3.12f)
        handAt(circleByHand, round, at)
        val x = at[0]
        val y = at[1]
        handAt(lineByHand, along, at)
        pen(
            mix(x, at[0], over), mix(y, at[1], over), 20f * sin(PI.toFloat() * over),
            here = spring(t - .05f, .7f) - soft(t, 4.85f, 5.5f), sway = 6f * round + 2f * along,
        )
    }
}

/** The pen rests at [at]: a ring fills [held], and when it is full it goes out as far as [sent]. */
private fun Pencil.rests(at: FloatArray, held: Float, sent: Float, color: Int) {
    if (held > 0f && held < 1f) {
        ring(at[0], at[1], 5f + 4f * held, 1.1f, color, .3f)
        arc(at[0], at[1], 9f, held, 2f, color)
    }
    if (sent > 0f && sent < 1f) ring(at[0], at[1], 9f + 19f * sent, 2.2f * (1f - sent) + .3f, color, 1f - sent)
}

/** The ring round a point that has caught, [seen] so far. */
private fun Pencil.caught(x: Float, y: Float, seen: Float, color: Int) {
    if (seen > 0f) ring(x, y, mix(9f, 5.6f, seen), 1.7f, color, seen)
}
