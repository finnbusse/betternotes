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
    if (!Writing.knows(text)) {
        val style = remember(size) { TextStyle(fontFamily = FontFamily(Font(R.font.caveat)), fontSize = size) }
        BasicText(text, modifier.layout { measurable, constraints ->
            val it = measurable.measure(constraints)
            layout(it.width, it.height) { it.placeWithLayer(0, 0) { alpha = upTo().coerceIn(0f, 1f) } }
        }, style = style, color = { color() })
        return
    }
    val px = with(LocalDensity.current) { size.toPx() }
    val writing = remember(text, px, thick) { Writing(text, px * .06f, px * .78f, px, thick = thick) }
    val path = remember(writing) { Path() }
    val paint = remember { android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG) }
    Canvas(
        modifier.layout { measurable, _ ->
            val w = ceil(writing.end + px * .06f).toInt()
            val h = ceil(px * 1.12f).toInt()
            val it = measurable.measure(androidx.compose.ui.unit.Constraints.fixed(w, h))
            val base = (px * .78f).toInt()
            layout(w, h, mapOf(FirstBaseline to base, LastBaseline to base)) { it.place(0, 0) }
        },
    ) {
        val u = upTo()
        if (u <= 0f) return@Canvas
        paint.color = color().toArgb()
        drawIntoCanvas { canvas ->
            for (stroke in writing.strokes) {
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
