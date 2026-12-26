package de.finnbusse.betternotes.feature.audio

import java.util.Locale

/** `m:ss`, or `h:mm:ss` from one hour on. Negative values clamp to zero. */
internal fun formatClock(ms: Long): String {
    val total = (ms.coerceAtLeast(0) / 1000)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s) else String.format(Locale.ROOT, "%d:%02d", m, s)
}

/** No clock of a recording that is so long takes more room: `00:00`, `0:00:00` from one hour on. */
internal fun widestClock(durationMs: Long): String = formatClock(durationMs).map { if (it.isDigit()) '0' else it }.joinToString("").padStart(5, '0')

/** `1×`, `1.5×`, `0.5×` (decimal separator of the user's locale). */
internal fun formatSpeed(speed: Float, locale: Locale = Locale.getDefault()): String =
    if (speed % 1f == 0f) String.format(locale, "%d×", speed.toInt()) else String.format(locale, "%.1f×", speed)
