package de.finnbusse.betternotes.feature.editor.render

import android.graphics.BlendMode
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.os.Build
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.PaperColors
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * One stroke of `NativeEngine.exportOutlines`: colour plus non-zero filled outline. A stroke that
 * lies across a border of the backdrop has other colours [beyond] the levels it crosses
 * (`NativeEngine.exportOutlinesOver`).
 */
class OutlineStroke(val argb: Int, val path: Path, val beyond: IntArray? = null) {
    val isSplit: Boolean get() = beyond?.any { it != argb } == true
}

object InkGeometry {
    /**
     * Parses the little-endian outline format of `NativeEngine.exportOutlines`, or of
     * `exportOutlinesOver` when [toned].
     */
    fun parseOutlines(bytes: ByteArray, toned: Boolean = false): List<OutlineStroke> {
        if (bytes.size < 4) return emptyList()
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val strokes = buf.int
        val out = ArrayList<OutlineStroke>(strokes.coerceIn(0, 100_000))
        repeat(strokes) {
            if (buf.remaining() < (if (toned) 8 + 4 * NativeEngine.LEVELS else 8)) return out
            val argb = buf.int
            val beyond = if (toned) IntArray(NativeEngine.LEVELS) { buf.int } else null
            val contours = buf.int
            val path = Path().apply { fillType = Path.FillType.WINDING }
            repeat(contours) {
                if (buf.remaining() < 4) return out
                val n = buf.int
                if (buf.remaining() < n * 8) return out
                for (i in 0 until n) {
                    val x = buf.float
                    val y = buf.float
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                if (n > 0) path.close()
            }
            out += OutlineStroke(argb, path, beyond)
        }
        return out
    }

    /**
     * Appends contours of a wet-ink array (`len, x0, y0, …` repeated) starting at [offset] for
     * [count] contours to [path]. Returns the offset after the last contour, or -1 when the
     * array is malformed.
     */
    fun appendContours(data: FloatArray, offset: Int, count: Int, path: Path): Int {
        var i = offset
        repeat(count) {
            if (i >= data.size) return -1
            val n = data[i].toInt()
            i++
            if (n < 0 || i + n * 2 > data.size) return -1
            for (k in 0 until n) {
                val x = data[i + 2 * k]
                val y = data[i + 2 * k + 1]
                if (k == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            if (n > 0) path.close()
            i += n * 2
        }
        return i
    }

    /** Opacity of the highlighter layer on dark paper (normal blending). */
    const val DARK_HIGHLIGHT_ALPHA = 0.48f

    /**
     * Configures [paint] to composite the highlighter layer, which is drawn above text and images.
     * Light paper: multiply (darken on API < 29, where PorterDuff multiply would erase transparent
     * areas), so dark text under the highlight stays fully legible. Dark paper: normal blending at
     * [DARK_HIGHLIGHT_ALPHA]; screen would turn dark text under an opaque highlight into the
     * highlight colour, while a translucent highlight keeps most of the text contrast.
     */
    fun highlighterBlend(paint: Paint, paperColor: Int) {
        val dark = PaperColors.isDark(paperColor)
        if (dark) {
            if (Build.VERSION.SDK_INT >= 29) paint.blendMode = null
            paint.xfermode = null
            paint.alpha = (DARK_HIGHLIGHT_ALPHA * 255f).toInt()
            return
        }
        paint.alpha = 255
        if (Build.VERSION.SDK_INT >= 29) {
            paint.blendMode = BlendMode.MULTIPLY
        } else {
            paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.DARKEN)
        }
    }
}
