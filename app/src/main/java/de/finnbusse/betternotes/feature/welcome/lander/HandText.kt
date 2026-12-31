package de.finnbusse.betternotes.feature.welcome.lander

import android.graphics.Path
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.LastBaseline
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.TextUnit
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.feature.news.stage.Writing
import kotlin.math.ceil

/**
 * [text] written by hand with a pen, letters of [size]. [upTo] says while drawing how much of it is there (0..1), and [color] with
 * which ink. It stands on the line of the text beside it. What the hand cannot write is set in the font it learnt from.
 */
@Composable
internal fun HandText(text: String, size: TextUnit, modifier: Modifier = Modifier, thick: Float = 1f, color: () -> Color, upTo: () -> Float) {
    val own = remember(text) { OwnHand.of(text) }
    if (own == null && !Writing.knows(text)) {
        val style = remember(size) { TextStyle(fontFamily = FontFamily(Font(R.font.caveat)), fontSize = size) }
        BasicText(text, modifier.layout { measurable, constraints ->
            val it = measurable.measure(constraints)
            layout(it.width, it.height) { it.placeWithLayer(0, 0) { alpha = upTo().coerceIn(0f, 1f) } }
        }, style = style, color = { color() })
        return
    }
    val px = with(LocalDensity.current) { size.toPx() }
    val written = remember(text, px, thick) { if (own != null) Written(own, px, thick) else Written(text, px, thick) }
    val path = remember(written) { Path() }
    val paint = remember { android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG) }
    Canvas(
        modifier.layout { measurable, _ ->
            val it = measurable.measure(Constraints.fixed(written.width, written.height))
            layout(it.width, it.height, mapOf(FirstBaseline to written.base, LastBaseline to written.base)) { it.place(0, 0) }
        },
    ) {
        val u = upTo()
        if (u <= 0f) return@Canvas
        paint.color = color().toArgb()
        drawIntoCanvas { canvas ->
            for (stroke in written.strokes) {
                if (u < stroke.from) break
                if (u >= stroke.to) {
                    canvas.nativeCanvas.drawPath(stroke.whole, paint)
                } else {
                    path.rewind()
                    stroke.into(path, u)
                    canvas.nativeCanvas.drawPath(path, paint)
                }
            }
        }
    }
}

/** The strokes of a text and the room they take, in px, with the base line at [base]. */
private class Written(val strokes: List<Writing.Stroke>, val width: Int, val height: Int, val base: Int) {
    companion object {
        operator fun invoke(text: String, px: Float, thick: Float): Written {
            val base = (px * .78f).toInt()
            val writing = Writing(text, px * .06f, base.toFloat(), px, thick = thick)
            return Written(writing.strokes, ceil(writing.end + px * .06f).toInt(), ceil(px * 1.12f).toInt(), base)
        }

        /** As high as the letters beside it. */
        operator fun invoke(own: OwnHand, px: Float, thick: Float): Written {
            val scale = px * .60f / own.ascent
            val line = px * .062f * thick
            val base = ceil(own.ascent * scale + line).toInt()
            return Written(
                own.strokes(line, base.toFloat(), scale, line),
                width = ceil(own.width * scale + 2f * line).toInt(),
                height = base + ceil(own.descent * scale * 1.02f).toInt(),
                base = base,
            )
        }
    }
}
