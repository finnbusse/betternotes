package de.finnbusse.betternotes.core.model

import kotlinx.serialization.Serializable
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.NumberFormat
import java.util.Locale

/**
 * What is printed on a sheet, as a user chooses it, in the order it is offered. Whether it has a
 * margin is a quality of its own ([hasMargin]); both together are stored as a [PaperTemplate].
 */
enum class PaperPattern {
    DOTTED, SQUARED, LINED, BLANK, CORNELL, MILLIMETRE, ISOMETRIC, MUSIC;

    /** How this pattern is stored; the margin only counts where there is one. The way back are [pattern] and [withMargin]. */
    fun template(margin: Boolean): PaperTemplate = when (this) {
        DOTTED -> PaperTemplate.DOTTED
        SQUARED -> if (margin) PaperTemplate.GRID_MARGIN else PaperTemplate.GRID
        LINED -> if (margin) PaperTemplate.RULED_MARGIN else PaperTemplate.RULED
        BLANK -> PaperTemplate.BLANK
        CORNELL -> PaperTemplate.CORNELL
        MILLIMETRE -> PaperTemplate.GRAPH_MM
        ISOMETRIC -> PaperTemplate.ISOMETRIC
        MUSIC -> PaperTemplate.MUSIC
    }

    /** Whether it comes with and without a margin. */
    val hasMargin: Boolean get() = template(margin = true) != template(margin = false)

    /** Whether its distance can be chosen: blank paper has none, and a millimetre is a millimetre. */
    val hasDistance: Boolean get() = suggestions.isNotEmpty()

    /** The distance it has by itself, in pt. */
    val distance: Float get() = template(margin = false).defaultSpacing

    /** The usual distances in pt, its own among them; any other can be typed. */
    val suggestions: List<Float>
        get() = when (this) {
            LINED, CORNELL -> listOf(7f, 9f, 11f)
            SQUARED, DOTTED -> listOf(4f, 5f, 7f)
            ISOMETRIC -> listOf(5f, 6f, 8f)
            MUSIC -> listOf(1.6f, 2f, 2.4f)
            BLANK, MILLIMETRE -> emptyList()
        }.map { mm -> Lengths.ofMillimetres(mm).let { if (Lengths.same(it, distance)) distance else it } }
}

val PaperTemplate.pattern: PaperPattern
    get() = when (this) {
        PaperTemplate.BLANK -> PaperPattern.BLANK
        PaperTemplate.RULED, PaperTemplate.RULED_MARGIN -> PaperPattern.LINED
        PaperTemplate.GRID, PaperTemplate.GRID_MARGIN -> PaperPattern.SQUARED
        PaperTemplate.DOTTED -> PaperPattern.DOTTED
        PaperTemplate.CORNELL -> PaperPattern.CORNELL
        PaperTemplate.GRAPH_MM -> PaperPattern.MILLIMETRE
        PaperTemplate.ISOMETRIC -> PaperPattern.ISOMETRIC
        PaperTemplate.MUSIC -> PaperPattern.MUSIC
    }

val PaperTemplate.withMargin: Boolean get() = this == PaperTemplate.RULED_MARGIN || this == PaperTemplate.GRID_MARGIN

/**
 * Lengths the way people write and read them. Everything in the app is pt (1/72 inch); this is
 * the only place that turns it into millimetres and back.
 */
object Lengths {
    private const val PT_PER_INCH = 72.0
    private const val PT_PER_MM = PT_PER_INCH / 25.4
    private val Written = Regex("""(\d+(?:[.,]\d*)?|[.,]\d+)\s*(mm|cm|in|pt|"|″)?""", RegexOption.IGNORE_CASE)

    /**
     * The length in pt that [text] says: a number with a comma or a dot, in millimetres unless mm,
     * cm, in or pt follows. Null when it says none. Nothing is rounded: 0.75 cm is 21.26 pt.
     */
    fun parse(text: String): Float? {
        // A keyboard may write other digits than 0 to 9.
        val plain = text.trim().map { if (it.isDigit()) '0' + it.digitToInt() else it }.joinToString("")
        val (number, unit) = Written.matchEntire(plain)?.destructured ?: return null
        val value = number.replace(',', '.').toDoubleOrNull() ?: return null
        val pt = value * when (unit.lowercase(Locale.ROOT)) {
            "cm" -> PT_PER_MM * 10
            "in", "\"", "″" -> PT_PER_INCH
            "pt" -> 1.0
            else -> PT_PER_MM
        }
        return pt.toFloat().takeIf(Float::isFinite)
    }

    /** [pt] in millimetres as one reads it, without the unit: "9", "7,5", "6,25". */
    fun millimetres(pt: Float, locale: Locale = Locale.getDefault()): String = NumberFormat.getNumberInstance(locale).run {
        isGroupingUsed = false
        maximumFractionDigits = PLACES
        format(BigDecimal.valueOf(hundredths(pt), PLACES))
    }

    /** Whether two lengths read the same; then they are, for whoever chooses one. */
    fun same(a: Float, b: Float): Boolean = hundredths(a) == hundredths(b)

    fun ofMillimetres(mm: Float): Float = (mm * PT_PER_MM).toFloat()
    fun toMillimetres(pt: Float): Float = (pt / PT_PER_MM).toFloat()

    private const val PLACES = 2
    private fun hundredths(pt: Float): Long = BigDecimal(pt / PT_PER_MM).setScale(PLACES, RoundingMode.HALF_UP).unscaledValue().toLong()
}

/**
 * One page of an own paper: a PDF the user keeps to write on. [paper] is the id of the paper
 * ([OwnPaper]); the size in pt is that of the PDF page and cannot be chosen.
 */
@Serializable
data class OwnSheet(val paper: String, val page: Int, val width: Float, val height: Float) {
    /** This sheet as the paper of a page. It brings its size and its colours; apart from that it is a blank white page. */
    fun spec(): PageSpec = PageSpec(width, height, PaperTemplate.BLANK, PaperColors.WHITE, own = this)
}

/** An own paper in the collection of the user, with one sheet per page of its PDF. */
data class OwnPaper(
    val id: String,
    val name: String,
    val sheets: List<OwnSheet>,
    /** Index of the sheet to begin with. */
    val chosen: Int = 0,
    val addedAt: Long = 0,
) {
    val sheet: OwnSheet get() = sheets[chosen.coerceIn(sheets.indices)]

    companion object {
        private val Asset = Regex("""paper-([0-9a-f]+)\.pdf""")

        /**
         * What the PDF of the own paper [id] is called among the assets of a notebook. For every
         * version of the app a page on it is a page with a PDF behind it; the name is the only mark.
         */
        fun asset(id: String): String = "paper-$id.pdf"

        /** The id of the own paper that [asset] belongs to; null for imported PDFs and everything else. */
        fun of(asset: String?): String? = asset?.let { Asset.matchEntire(it)?.groupValues?.get(1) }
    }
}
