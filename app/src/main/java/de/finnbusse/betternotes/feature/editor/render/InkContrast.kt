package de.finnbusse.betternotes.feature.editor.render

import de.finnbusse.betternotes.core.model.PaperColors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Keeps neutral ink readable on its paper: near-black ink on dark paper is drawn near-white and
 * near-white ink on light paper near-black. Only this extreme case changes; coloured inks (and
 * greys that still contrast with the paper) stay exactly as chosen.
 */
object InkContrast {
    /** Contrasting neutral on dark paper. */
    const val ON_DARK = 0xFFF1EFEA.toInt()

    /** Contrasting neutral on light paper. */
    const val ON_LIGHT = 0xFF1F1F1F.toInt()

    /** Max channel spread of a colour counted as neutral (black/white/grey). */
    private const val NEUTRAL_SPREAD = 36

    /** Min luminance distance (0..1) between neutral ink and paper. */
    private const val MIN_CONTRAST = 0.4f

    /** Relative luminance 0..1 (sRGB weights, no gamma). */
    fun luminance(argb: Int): Float {
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        return (0.2126f * r + 0.7152f * g + 0.0722f * b) / 255f
    }

    fun isNeutral(argb: Int): Boolean {
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        return max(r, max(g, b)) - min(r, min(g, b)) <= NEUTRAL_SPREAD
    }

    /** The colour to draw neutral ink/text [argb] with on [paper] (alpha of [argb] kept). */
    fun forPaper(argb: Int, paper: Int): Int {
        if (!isNeutral(argb)) return argb
        if (abs(luminance(argb) - luminance(paper)) >= MIN_CONTRAST) return argb
        val neutral = if (PaperColors.isDark(paper)) ON_DARK else ON_LIGHT
        return (argb and 0xFF000000.toInt()) or (neutral and 0x00FFFFFF)
    }

    /** Default text colour on [paper]. */
    fun textColor(paper: Int): Int = if (PaperColors.isDark(paper)) ON_DARK else ON_LIGHT
}
