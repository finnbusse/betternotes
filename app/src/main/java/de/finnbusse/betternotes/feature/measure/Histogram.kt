package de.finnbusse.betternotes.feature.measure

import kotlin.math.ln
import kotlin.math.pow

/**
 * How long many things took: how often each of 64 lengths came, every one a little longer than the
 * one before. From half a millisecond to an eighth of a second it is right to a tenth.
 */
internal class Histogram {
    private val classes = IntArray(64)

    var count = 0
        private set

    @Synchronized
    fun add(ms: Double) {
        val at = if (ms <= FIRST_MS) 0 else (ln(ms / FIRST_MS) / ln(2.0) * PER_DOUBLING).toInt()
        classes[at.coerceAtMost(classes.size - 1)]++
        count++
    }

    /** What [share] of all stayed below, ms; null while there is nothing. */
    @Synchronized
    fun below(share: Double): Double? {
        if (count == 0) return null
        var n = 0
        val at = classes.indexOfFirst {
            n += it
            n >= share * count
        }
        return FIRST_MS * 2.0.pow((at + 1.0) / PER_DOUBLING)
    }

    private companion object {
        const val FIRST_MS = 0.5
        const val PER_DOUBLING = 8
    }
}
