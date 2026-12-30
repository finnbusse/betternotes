package de.finnbusse.betternotes.feature.news.stage

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

// Everything on the stage is a function of the time: no state, no clock of its own. So every moment can be drawn by itself.

/** From [a] to [b]. */
fun mix(a: Float, b: Float, u: Float): Float = a + (b - a) * u

/** How far [t] has come between [from] and [to], 0..1. */
fun part(t: Float, from: Float, to: Float): Float = ((t - from) / (to - from)).coerceIn(0f, 1f)

/** The same, setting off and arriving softly: for alpha, and for a hand that draws. */
fun soft(t: Float, from: Float, to: Float): Float {
    val u = part(t, from, to)
    return u * u * (3f - 2f * u)
}

/** Seen from [from] on until [to], coming and going within [within]. */
fun shown(t: Float, from: Float, to: Float, within: Float = .25f): Float = soft(t, from, from + within) * (1f - soft(t, to, to + within))

/**
 * What a spring makes of a step at t = 0: 0 before, 1 when it has arrived, which takes about [seconds]. Below a [damping] of 1 it
 * goes a little beyond.
 */
fun spring(t: Float, seconds: Float = .5f, damping: Float = 1f): Float {
    if (t <= 0f) return 0f
    val w = 2f * PI.toFloat() / seconds
    if (damping > .995f) return 1f - exp(-w * t) * (1f + w * t)
    val swing = w * sqrt(1f - damping * damping)
    return 1f - exp(-damping * w * t) * (cos(swing * t) + damping * w / swing * sin(swing * t))
}

/** Where the camera is, and the way it goes: every shot begins at its time and takes [over] seconds, also when the one before is still on its way. */
class Shot(
    val at: Float,
    val over: Float,
    /** The place it looks at, … */
    val x: Float = 0f,
    val y: Float = 0f,
    val z: Float = 0f,
    /** … how near it is, … */
    val zoom: Float = 1f,
    /** … how flat it looks over the layers (0: from above), and how far they are turned, in degrees. */
    val tilt: Float = 40f,
    val turn: Float = 0f,
)

/** Every number of [a] on its way to that of [b], put into [out]. */
internal fun mix(a: FloatArray, b: FloatArray, u: Float, out: FloatArray): FloatArray {
    for (i in out.indices) out[i] = mix(a[i], b[i], u)
    return out
}
