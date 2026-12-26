package de.finnbusse.betternotes.feature.editor.chrome

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextPainter
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.sp
import de.finnbusse.betternotes.R
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/** How a pill sets what it says. */
internal enum class PillForm {
    /** An angle, a length, words: as everything in the app. */
    WORDS,

    /** Mathematics: "T(1 | −2)", "m = 2". */
    MATHS,
}

/** Something that writes what a pill says: into the middle of a place that begins at the origin of the canvas. */
internal interface PillWriter {
    fun size(text: String): IntSize
    fun write(canvas: Canvas, text: String, width: Float)
}

/**
 * Sets mathematics for a pill, as a book does: letters are italic, digits, brackets and the words of
 * places upright. The bar in the pair of a point is a line exactly as high as the brackets, and a sign in
 * front of a number stands close to it, at the height of its middle. All digits are equally wide, so a pill
 * whose numbers run does not tremble.
 */
internal class PillMaths(private val measurer: TextMeasurer, private val density: Density, color: Color) : PillWriter {
    private class Placed(val glyphs: TextLayoutResult, val x: Float, val raise: Float)
    private class Set(val signs: List<Placed>, val bars: FloatArray, val width: Float)

    private val em = with(density) { SIZE.toPx() }
    private val height = with(density) { LINE.toPx() }.roundToInt()
    private val upright = STYLE.copy(color = color)
    private val italic = upright.copy(fontStyle = FontStyle.Italic)
    private val other = TextStyle(fontFamily = FontFamily.Serif, fontSize = SIZE, color = color)
    private val bar = Paint().apply {
        this.color = color
        isAntiAlias = true
    }

    private var last = ""
    private var lastSet: Set? = null

    private fun set(text: String): Set = lastSet?.takeIf { last == text } ?: arrange(text).also {
        last = text
        lastSet = it
    }

    override fun size(text: String) = IntSize(ceil(set(text).width).toInt(), height)

    override fun write(canvas: Canvas, text: String, width: Float) {
        val set = set(text)
        val left = ((width - set.width) / 2).roundToInt().toFloat()
        // the middle of the digits lies in the middle of the line
        val base = height / 2f + DIGITS / 2 * em
        for (sign in set.signs) {
            canvas.save()
            canvas.translate(left + sign.x, base - sign.raise - sign.glyphs.firstBaseline)
            TextPainter.paint(canvas, sign.glyphs)
            canvas.restore()
        }
        for (x in set.bars) canvas.drawRect(Rect(Offset(left + x - BAR_WIDTH / 2 * em, base - BAR_TOP * em), Size(BAR_WIDTH * em, BAR_HEIGHT * em)), bar)
    }

    private fun arrange(text: String): Set {
        val signs = ArrayList<Placed>()
        val bars = ArrayList<Float>(1)
        var x = 0f
        fun put(run: String, style: TextStyle, raise: Float = 0f) {
            val glyphs = measurer.measure(run, style, density = density, softWrap = false, maxLines = 1)
            signs += Placed(glyphs, x, raise * em)
            x += glyphs.multiParagraph.maxIntrinsicWidth
        }
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c == '|' -> {
                    bars += x + BAR_ROOM / 2 * em
                    x += BAR_ROOM * em
                }
                // the room of the bar is its own
                c == ' ' && (text.getOrNull(i + 1) == '|' || text.getOrNull(i - 1) == '|') -> Unit
                c == ' ' -> x += SPACE * em
                c in SIGNS && text.getOrNull(i + 1)?.let { it.isDigit() || it in SIGNS } == true -> {
                    put(c.toString(), upright, SIGN_RAISE)
                    x -= SIGN_CLOSE * em
                }
                c == 'π' -> put("π", other)
                c.isLetter() -> {
                    var end = i + 1
                    while (end < text.length && text[end].isLetter()) end++
                    val word = text.substring(i, end)
                    put(word, if (word.length == 1) italic else upright)
                    if (text.getOrNull(end) == '(') x += (BEFORE_BRACKET[c].takeIf { word.length == 1 } ?: WORD_BEFORE_BRACKET) * em
                    i = end - 1
                }
                else -> {
                    var end = i + 1
                    while (end < text.length && text[end].let { !it.isLetter() && it != ' ' && it != '|' && it !in SIGNS }) end++
                    put(text.substring(i, end), upright)
                    i = end - 1
                }
            }
            i++
        }
        return Set(signs, bars.toFloatArray(), max(0f, x))
    }

    @OptIn(ExperimentalTextApi::class)
    private companion object {
        // With this size its digits are as high as those of all other pills.
        val SIZE = 18.sp
        val LINE = 22.sp
        val SETTINGS = FontVariation.Settings(FontVariation.weight(480), FontVariation.Setting("opsz", 18f))
        val STYLE = TextStyle(
            fontFamily = FontFamily(
                Font(R.font.newsreader, FontWeight(480), FontStyle.Normal, variationSettings = SETTINGS),
                Font(R.font.newsreader_italic, FontWeight(480), FontStyle.Italic, variationSettings = SETTINGS),
            ),
            fontWeight = FontWeight(480), fontSize = SIZE, fontFeatureSettings = "tnum",
        )

        // All in heights of the type.
        const val DIGITS = 0.688f

        /** As high as the brackets, whose top lies [BAR_TOP] above the baseline. */
        const val BAR_HEIGHT = 0.85f
        const val BAR_TOP = 0.712f
        const val BAR_WIDTH = 0.062f
        const val BAR_ROOM = 0.45f
        const val SPACE = 0.23f

        /** Signs in front of a number: to the middle of the digits, and near to them. */
        const val SIGNS = "−≈"
        const val SIGN_RAISE = 0.095f
        const val SIGN_CLOSE = 0.05f

        /** Room behind a slanted letter, so that its ink is clear of the bracket. */
        val BEFORE_BRACKET = mapOf('H' to 0.12f, 'T' to 0.20f, 'N' to 0.15f, 'W' to 0.20f, 'S' to 0.06f, 'f' to 0.19f, 'g' to 0.11f, 't' to 0.06f, 'x' to 0.05f)
        const val WORD_BEFORE_BRACKET = 0.08f
    }
}
