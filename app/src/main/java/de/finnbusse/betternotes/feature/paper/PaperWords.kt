package de.finnbusse.betternotes.feature.paper

import android.content.res.Resources
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.Lengths
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperPattern
import de.finnbusse.betternotes.core.model.PaperSize
import de.finnbusse.betternotes.core.model.PaperStandards
import de.finnbusse.betternotes.core.model.pattern
import de.finnbusse.betternotes.core.model.withMargin
import de.finnbusse.betternotes.feature.editor.render.PaperLimits
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

// ---------------------------------------------------------------------------------------------
// What is being chosen. The sheets hold it as [PaperStandards]: so it remembers by itself what was
// set for another pattern or the other side while one looks around.
// ---------------------------------------------------------------------------------------------

/** The paper these say, for a page or for the ground of a whiteboard ([board]), inside of what is possible. */
internal fun PaperStandards.chosen(board: Boolean = false): PageSpec = PaperLimits.fit(if (board) board() else spec { true })

internal fun PaperStandards.with(pattern: PaperPattern, board: Boolean): PaperStandards =
    if (board) copy(boardPattern = pattern) else copy(pattern = pattern, own = null)

internal fun PaperStandards.withSide(dark: Boolean, board: Boolean): PaperStandards =
    if (board) copy(boardDark = dark) else copy(dark = dark)

/** With this colour of paper, which also says whether it is light or dark. */
internal fun PaperStandards.withTone(argb: Int, board: Boolean): PaperStandards {
    val dark = PaperColors.isDark(argb)
    return (if (dark) copy(darkTone = argb) else copy(lightTone = argb)).withSide(dark, board)
}

/** The same without an own paper that is not there any more. */
internal fun PaperStandards.available(has: (String) -> Boolean): PaperStandards = if (own != null && !has(own.paper)) copy(own = null) else this

/** The patterns in front of a new notebook; all others stand behind "Adjust paper". */
internal val EverydayPatterns = listOf(PaperPattern.DOTTED, PaperPattern.SQUARED, PaperPattern.LINED, PaperPattern.BLANK)

/** The steps of − and + for a length whose usual value is [usual] (pt): about a tenth of it, as round as people count. */
internal object LengthSteps {
    /** In mm: 1, 2 or 5 of a power of ten. */
    fun size(usual: Float): Double {
        val tenth = Lengths.toMillimetres(usual) / 10.0
        val power = 10.0.pow(floor(log10(tenth)))
        return listOf(1.0, 2.0, 5.0, 10.0).minBy { abs(log10(tenth / (it * power))) } * power
    }

    /** The next round length above ([up]) or below [value], not beyond [range]. */
    fun next(value: Float, usual: Float, up: Boolean, range: ClosedFloatingPointRange<Float>): Float {
        val step = size(usual)
        val count = Lengths.toMillimetres(value) / step
        val to = if (up) floor(count + 0.01) + 1 else ceil(count - 0.01) - 1
        return Lengths.ofMillimetres((to * step).toFloat()).coerceIn(range)
    }
}

// ---------------------------------------------------------------------------------------------
// Words
// ---------------------------------------------------------------------------------------------

@get:StringRes
internal val PaperPattern.label: Int
    get() = when (this) {
        PaperPattern.DOTTED -> R.string.paper_dotted
        PaperPattern.SQUARED -> R.string.paper_squared
        PaperPattern.LINED -> R.string.paper_lined
        PaperPattern.BLANK -> R.string.paper_blank
        PaperPattern.CORNELL -> R.string.paper_cornell
        PaperPattern.MILLIMETRE -> R.string.paper_millimetre
        PaperPattern.ISOMETRIC -> R.string.paper_isometric
        PaperPattern.MUSIC -> R.string.paper_music
    }

/** What its distance is the distance of. */
@get:StringRes
internal val PaperPattern.distanceLabel: Int
    get() = when (this) {
        PaperPattern.SQUARED -> R.string.paper_square_size
        PaperPattern.DOTTED -> R.string.paper_dot_spacing
        PaperPattern.ISOMETRIC -> R.string.paper_side_length
        else -> R.string.paper_line_spacing
    }

/** The last place in the row of its distances, in the gender of [distanceLabel]. */
@get:StringRes
internal val PaperPattern.ownDistanceLabel: Int
    get() = when (this) {
        PaperPattern.SQUARED, PaperPattern.ISOMETRIC -> R.string.paper_own_size
        else -> R.string.paper_own_distance
    }

@get:StringRes
internal val PaperSize.label: Int
    get() = when (this) {
        PaperSize.A4 -> R.string.editor_paper_size_a4
        PaperSize.A5 -> R.string.editor_paper_size_a5
        PaperSize.A3 -> R.string.editor_paper_size_a3
        PaperSize.LETTER -> R.string.editor_paper_size_letter
        PaperSize.TABLET -> R.string.editor_paper_size_tablet
        PaperSize.SQUARE -> R.string.editor_paper_size_square
    }

/** What a colour of paper is called. */
@StringRes
internal fun paperColorLabel(color: Int): Int = when (color) {
    PaperColors.WHITE -> R.string.editor_paper_white
    PaperColors.IVORY -> R.string.editor_paper_ivory
    PaperColors.SAND -> R.string.editor_paper_sand
    PaperColors.MINT -> R.string.editor_paper_mint
    PaperColors.SKY -> R.string.editor_paper_sky
    PaperColors.ROSE -> R.string.editor_paper_rose
    PaperColors.MIST -> R.string.editor_paper_mist
    PaperColors.SLATE -> R.string.editor_paper_slate
    PaperColors.INK -> R.string.editor_paper_ink
    else -> R.string.paper_own_colour
}

/** The side of a sheet in mm: one in whole points is a rounded one, and A4 is 210 mm wide and not 209.9. */
internal fun sideInMillimetres(pt: Float, locale: Locale): String {
    val whole = Lengths.ofMillimetres(Lengths.toMillimetres(pt).roundToInt().toFloat())
    return Lengths.millimetres(if (pt == pt.roundToInt().toFloat() && abs(whole - pt) <= 0.5f) whole else pt, locale)
}

/** Paper in words, the same ones everywhere and always in the same order: margin, distance, format. */
internal class PaperWords(private val resources: Resources) {
    private val locale: Locale = resources.configuration.locales[0] ?: Locale.getDefault()

    fun pattern(pattern: PaperPattern): String = resources.getString(pattern.label)

    /** "7,5" */
    fun number(pt: Float): String = Lengths.millimetres(pt, locale)

    /** "7,5 mm" */
    fun millimetres(pt: Float): String = resources.getString(R.string.paper_mm, number(pt))

    /** "A4", "A5 quer", "200 × 260 mm". */
    fun format(width: Float, height: Float): String {
        val size = PaperSize.of(width, height)
            ?: return resources.getString(R.string.paper_size_mm, sideInMillimetres(width, locale), sideInMillimetres(height, locale))
        val name = resources.getString(size.label)
        return if (width > height + 1f) resources.getString(R.string.paper_lying, name) else name
    }

    private fun margin(spec: PageSpec) = resources.getString(if (spec.template.withMargin) R.string.paper_with_margin else R.string.paper_without_margin)

    /** Everything besides the pattern and the colour, which one sees: "mit Rand, 9 mm, A4". */
    fun details(spec: PageSpec): String = listOfNotNull(
        margin(spec).takeIf { spec.template.pattern.hasMargin && spec.isSheet },
        millimetres(spec.spacing).takeIf { spec.template.pattern.hasDistance },
        format(spec.width, spec.height).takeIf { spec.isSheet },
    ).joinToString()

    /** "Liniert mit Rand, 9 mm, A4". */
    fun summary(spec: PageSpec): String = listOfNotNull(
        listOfNotNull(pattern(spec.template.pattern), margin(spec).takeIf { spec.template.withMargin }).joinToString(" "),
        millimetres(spec.spacing).takeIf { spec.template.pattern.hasDistance },
        format(spec.width, spec.height),
    ).joinToString()

    /** What is otherwise than on the [usual] paper of the same pattern: "Ohne Rand, 7,5 mm, A5 quer"; empty when nothing is. */
    fun differences(spec: PageSpec, usual: PageSpec): String {
        if (spec.own != null) return ""
        return listOfNotNull(
            margin(spec).takeIf { spec.isSheet && spec.template != usual.template },
            millimetres(spec.spacing).takeIf { spec.template.pattern.hasDistance && !Lengths.same(spec.spacing, usual.spacing) },
            format(spec.width, spec.height).takeIf { spec.isSheet && it != format(usual.width, usual.height) },
        ).joinToString().replaceFirstChar { it.titlecase(locale) }
    }
}

/** Not the ground of a whiteboard. */
internal val PageSpec.isSheet: Boolean get() = width > 0f && height > 0f

@Composable
internal fun rememberPaperWords(): PaperWords {
    val resources = LocalContext.current.resources
    val configuration = LocalConfiguration.current
    return remember(resources, configuration) { PaperWords(resources) }
}
