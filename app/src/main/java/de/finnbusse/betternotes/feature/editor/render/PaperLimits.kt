package de.finnbusse.betternotes.feature.editor.render

import de.finnbusse.betternotes.core.model.Lengths
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperSize
import de.finnbusse.betternotes.core.model.pattern
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * What can be chosen for a sheet, in pt; every end is a whole millimetre, so that it can be said.
 * The distances follow from the sheet and from what [PaperPainter] draws on it.
 */
object PaperLimits {
    /** Length of a side: from a small card (the short side of A8) to the long side of A0, the largest sheet people print. */
    val side: ClosedFloatingPointRange<Float> = millimetres(52, 1189)

    /** Rulings a sheet still has at the largest distance: fewer are no pattern any more. */
    private const val FEW = 3

    /** Pixels across the screen of an ordinary phone, where a sheet is as wide as the screen. */
    private const val PHONE_WIDTH = 1080f

    /**
     * The distances the ruling of [spec] can have on its sheet; null when there is none to choose.
     * The smallest leaves its lines apart when a phone shows the whole width of the sheet, the
     * largest leaves a few of them on it. A board has no edges and takes what an A4 sheet can have.
     */
    fun distance(spec: PageSpec): ClosedFloatingPointRange<Float>? {
        if (spec.own != null || !spec.template.pattern.hasDistance) return null
        val board = spec.width <= 0f || spec.height <= 0f
        val width = if (board) PaperSize.A4.width else spec.width
        val height = if (board) PaperSize.A4.height else spec.height
        val least = ceil(Lengths.toMillimetres(PaperGeometry.MIN_SCREEN_SPACING * min(width, height) / PHONE_WIDTH)).toInt()
        val longest = Lengths.toMillimetres(side.endInclusive).roundToInt()
        val most = (longest downTo least).firstOrNull { PaperGeometry.rulings(spec.template, Lengths.ofMillimetres(it.toFloat()), width, height) >= FEW }
        return millimetres(least, most ?: least)
    }

    /** [spec] with its size, and then the distance of its ruling, moved into what is possible. */
    fun fit(spec: PageSpec): PageSpec {
        if (spec.own != null) return spec
        val sheet = if (spec.width <= 0f || spec.height <= 0f) spec else spec.copy(width = spec.width.coerceIn(side), height = spec.height.coerceIn(side))
        return distance(sheet)?.let { sheet.copy(spacing = sheet.spacing.coerceIn(it)) } ?: sheet
    }

    private fun millimetres(from: Int, to: Int) = Lengths.ofMillimetres(from.toFloat())..Lengths.ofMillimetres(to.toFloat())
}
