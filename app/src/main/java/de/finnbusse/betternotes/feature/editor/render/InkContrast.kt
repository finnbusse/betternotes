package de.finnbusse.betternotes.feature.editor.render

import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.PaperColors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Keeps neutral ink readable on its ground: near-black ink on dark ground is drawn near-white and
 * near-white ink on light ground near-black. Only this extreme case changes; coloured inks (and
 * greys that still contrast with the ground) stay exactly as chosen.
 *
 * The rule is applied only when stored ink or text is drawn ([shown], the engine's
 * `NativeEngine.RENDER_PAPER`). What is stored is always the colour the user chose, so a page
 * that gets a different paper, or an image that is moved away, shows its ink as if it had been
 * written there. (Versions 1.0 and 1.1 stored the adapted colour; that is a neutral like any
 * other and is shown by the same rule.)
 *
 * The ground is the paper ([paperOf]) and, where images, filled boxes or a printed PDF page lie
 * on it, their light and dark areas ([Backdrop]). On ground of the other kind than the paper the
 * colour is [flipped]; the area that counts for it depends on the colour ([level]). The engine
 * implements the same arithmetic (`bn-core/src/render.rs`, `Paper::ink` and `Paper::tone`);
 * `InkOnPaperTest` and `BackdropTest` hold the two together.
 *
 * The user can overrule all of it: everywhere (`AppSettings.adaptInk`), for what is written from
 * now on (`ToolState.adaptInk`) and for single strokes and texts (`NativeEngine.STROKE_EXACT`,
 * `TextPayload.exactColor`). What is overruled is drawn [AS_STORED].
 */
object InkContrast {
    /** Contrasting neutral on dark paper. */
    const val ON_DARK = 0xFFF1EFEA.toInt()

    /** Contrasting neutral on light paper. */
    const val ON_LIGHT = 0xFF1F1F1F.toInt()

    /** In place of a paper: draw colours as they are stored. Never a paper (those are opaque). */
    const val AS_STORED = 0

    /** Ground that stands for everything dark, in between and light ([Backdrop]). */
    const val DARK_GROUND = 0xFF141414.toInt()
    const val MIDDLE_GROUND = 0xFF7C7C7C.toInt()
    const val LIGHT_GROUND = PaperColors.WHITE

    /** The luminance that separates the two sides of [NativeEngine.LEVEL_DARK] and [NativeEngine.LEVEL_LIGHT]. */
    private const val DARK_BELOW = 110f / 255f
    private const val LIGHT_FROM = 0.54f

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

    /** True when ground of colour [argb] lies on the dark side of [level]. */
    fun isBelow(argb: Int, level: Int): Boolean = luminance(argb) < if (level == NativeEngine.LEVEL_DARK) DARK_BELOW else LIGHT_FROM

    /**
     * The level of a [Backdrop] whose area decides about ink of the stored colour [argb]: on
     * middle ground it looks either like on light or like on dark ground.
     */
    fun level(argb: Int): Int {
        val middle = forPaper(argb, MIDDLE_GROUND)
        return if (middle != forPaper(argb, LIGHT_GROUND) && middle == forPaper(argb, DARK_GROUND)) NativeEngine.LEVEL_LIGHT else NativeEngine.LEVEL_DARK
    }

    /** The colour of ink stored as [argb] inside the area of its [level], on ground of the other kind than [paper]. */
    fun flipped(argb: Int, paper: Int): Int = forPaper(argb, if (isBelow(paper, level(argb))) LIGHT_GROUND else DARK_GROUND)

    /**
     * The paper the ink and text of [page] are seen on, always opaque. A page with a PDF
     * background is white paper; what is printed on it is part of its [Backdrop].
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

    /**
     * The colour the ink of a pen set to [argb] will have on [paper], for its preview, the
     * swatches and the cursor: [adapt] is the pen's own switch and the one of the app together.
     */
    fun preview(argb: Int, paper: Int, adapt: Boolean): Int = if (adapt) forPaper(argb, paper) else argb

    /** Default text colour on [paper]. */
    fun textColor(paper: Int): Int = if (PaperColors.isDark(paper)) ON_DARK else ON_LIGHT
}
