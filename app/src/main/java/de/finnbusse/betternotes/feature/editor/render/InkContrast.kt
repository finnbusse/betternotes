package de.finnbusse.betternotes.feature.editor.render

import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.PaperColors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Keeps neutral ink readable on its paper: near-black ink on dark paper is drawn near-white and
 * near-white ink on light paper near-black. Only this extreme case changes; coloured inks (and
 * greys that still contrast with the paper) stay exactly as chosen.
 *
 * The rule is applied twice. When something is written, the pen colour is adapted to the paper
 * and stored ([forPaper] in `CanvasInput`). And whenever stored ink or text is drawn onto a
 * paper it is applied again, without storing anything ([shown], the engine's
 * `NativeEngine.RENDER_PAPER`): a page that gets a different paper afterwards stays readable,
 * and going back to the old paper shows it exactly as before. The engine implements the same
 * arithmetic (`bn-core/src/render.rs`, `Paper::ink`); `InkOnPaperTest` holds the two together.
 */
object InkContrast {
    /** Contrasting neutral on dark paper. */
    const val ON_DARK = 0xFFF1EFEA.toInt()

    /** Contrasting neutral on light paper. */
    const val ON_LIGHT = 0xFF1F1F1F.toInt()

    /** In place of a paper: draw colours as they are stored. Never a paper (those are opaque). */
    const val AS_STORED = 0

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

    /**
     * The paper the ink and text of [page] are seen on, always opaque. A page with a PDF
     * background counts as white paper whatever its paper colour is.
     */
    fun paperOf(page: PageEntity): Int = (if (page.pdfAsset != null) PaperColors.WHITE else page.paperColor) or OPAQUE

    /** The colour stored ink or text [argb] is drawn with on [paper] ([AS_STORED]: as it is). */
    fun shown(argb: Int, paper: Int): Int = if (paper == AS_STORED) argb else forPaper(argb, paper)

    /**
     * Engine render flags that make tiles follow the same rule on [paper] ([AS_STORED]: none);
     * `NativeEngine.renderPaper` built from its constants, so the rule needs no loaded engine.
     */
    fun renderFlags(paper: Int): Int =
        if (paper == AS_STORED) 0 else NativeEngine.RENDER_PAPER or ((paper and 0x00FFFFFF) shl NativeEngine.RENDER_PAPER_SHIFT)

    /**
     * What text is seen on when [fill] (a box background or a text marker, any alpha) lies
     * between it and [paper]: the fill composited over the paper. [AS_STORED] stays [AS_STORED].
     */
    fun under(fill: Int, paper: Int): Int {
        val a = fill ushr 24
        if (paper == AS_STORED || a == 0) return paper
        if (a == 0xFF) return fill
        val r = (((fill shr 16) and 0xFF) * a + ((paper shr 16) and 0xFF) * (255 - a) + 127) / 255
        val g = (((fill shr 8) and 0xFF) * a + ((paper shr 8) and 0xFF) * (255 - a) + 127) / 255
        val b = ((fill and 0xFF) * a + (paper and 0xFF) * (255 - a) + 127) / 255
        return OPAQUE or (r shl 16) or (g shl 8) or b
    }

    private const val OPAQUE = 0xFF000000.toInt()

    /** Default text colour on [paper]. */
    fun textColor(paper: Int): Int = if (PaperColors.isDark(paper)) ON_DARK else ON_LIGHT
}
