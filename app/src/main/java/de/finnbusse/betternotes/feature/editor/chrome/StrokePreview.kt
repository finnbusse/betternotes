package de.finnbusse.betternotes.feature.editor.chrome

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PenStyle
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** What kind of mark a [StrokePreview] imitates. */
internal enum class PreviewBrush { FOUNTAIN, BALLPOINT, FELT, PENCIL, HIGHLIGHTER }

internal fun PenStyle.previewBrush(): PreviewBrush = when (this) {
    PenStyle.FOUNTAIN -> PreviewBrush.FOUNTAIN
    PenStyle.BALLPOINT -> PreviewBrush.BALLPOINT
    PenStyle.FELT -> PreviewBrush.FELT
    PenStyle.PENCIL -> PreviewBrush.PENCIL
}

/** Screen pixels per point of stroke width in previews and width dots (roughly "page at 100 %"). */
internal const val PreviewScale = 1.6f

/**
 * A handwritten squiggle drawn with the given brush, colour and width on a piece of "paper", so
 * the user sees the effect of the tool settings before writing. Pure Compose drawing.
 */
@Composable
internal fun StrokePreview(
    brush: PreviewBrush,
    color: Int,
    widthPt: Float,
    modifier: Modifier = Modifier,
    paperColor: Int = PaperColors.WHITE,
) {
    PreviewSheet(paperColor, modifier) {
        val path = squigglePath(size)
        val widthPx = (widthPt * PreviewScale * density).coerceAtLeast(1f)
        when (brush) {
            PreviewBrush.FOUNTAIN -> drawNibStroke(path, Color(color), widthPx)
            PreviewBrush.BALLPOINT -> drawPath(
                path,
                Color(color),
                style = Stroke(widthPx, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
            PreviewBrush.FELT -> drawPath(
                path,
                Color(color).copy(alpha = 0.94f),
                style = Stroke(widthPx * 1.1f, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
            PreviewBrush.PENCIL -> drawPencilStroke(path, color, widthPx, PreviewScale * density)
            PreviewBrush.HIGHLIGHTER -> drawPath(
                path,
                Color(color).copy(alpha = if (PaperColors.isDark(paperColor)) 0.55f else 0.6f),
                style = Stroke(widthPx, cap = StrokeCap.Butt, join = StrokeJoin.Round),
            )
        }
    }
}

/**
 * The same squiggle written with a fountain pen that is pressed hard, let go and pressed again, as thick as the
 * engine makes it at this [sensitivity] (0 … 1): at 0 the line is even. Read while drawing.
 */
@Composable
internal fun PressurePreview(sensitivity: () -> Float, color: Int, modifier: Modifier = Modifier, paperColor: Int = PaperColors.WHITE) =
    PreviewSheet(paperColor, modifier) { drawPressedStroke(squigglePath(size), Color(color), PressedWidth.toPx(), sensitivity()) }

/** The width of the stroke at even pressure. */
private val PressedWidth = 5.dp

@Composable
private fun PreviewSheet(paperColor: Int, modifier: Modifier, draw: DrawScope.() -> Unit) {
    Box(
        modifier
            .shadow(1.dp, ChromeDefaults.CardShape, ambientColor = Color.Black.copy(alpha = 0.08f), spotColor = Color.Black.copy(alpha = 0.08f))
            .clip(ChromeDefaults.CardShape)
            .background(Color(paperColor)),
    ) { Canvas(Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 12.dp), draw) }
}

/** A looping, cursive-like line that fills [size]: rises, loops once and tapers out to the right. */
private fun squigglePath(size: Size): Path {
    val w = size.width
    val h = size.height
    val mid = h * 0.5f
    return Path().apply {
        moveTo(0f, mid + h * 0.18f)
        cubicTo(w * 0.08f, mid - h * 0.75f, w * 0.16f, mid - h * 0.55f, w * 0.20f, mid)
        cubicTo(w * 0.24f, mid + h * 0.60f, w * 0.30f, mid + h * 0.55f, w * 0.36f, mid - h * 0.05f)
        cubicTo(w * 0.41f, mid - h * 0.62f, w * 0.50f, mid - h * 0.70f, w * 0.50f, mid - h * 0.10f)
        cubicTo(w * 0.50f, mid + h * 0.50f, w * 0.40f, mid + h * 0.30f, w * 0.47f, mid - h * 0.05f)
        cubicTo(w * 0.56f, mid - h * 0.55f, w * 0.66f, mid + h * 0.70f, w * 0.76f, mid + h * 0.10f)
        cubicTo(w * 0.83f, mid - h * 0.32f, w * 0.90f, mid - h * 0.30f, w, mid - h * 0.12f)
    }
}

/**
 * Fountain pen: the line is broad on down strokes and fine on side strokes, like a slanted nib,
 * and tapers at both ends.
 */
private fun DrawScope.drawNibStroke(path: Path, color: Color, widthPx: Float) {
    val measure = PathMeasure().apply { setPath(path, false) }
    val length = measure.length
    if (length <= 0f) return
    val steps = (length / 2f).toInt().coerceIn(24, 600)
    var previous = measure.getPosition(0f)
    for (i in 1..steps) {
        val distance = length * i / steps
        val point = measure.getPosition(distance)
        val tangent = measure.getTangent(distance)
        val angle = atan2(tangent.y, tangent.x)
        // Nib held at 45°: thickest when moving perpendicular to it.
        val nib = 0.42f + 0.88f * abs(sin(angle - NibAngle))
        val fraction = i / steps.toFloat()
        val taper = (fraction / 0.08f).coerceAtMost(1f) * ((1f - fraction) / 0.10f).coerceAtMost(1f)
        drawLine(
            color = color,
            start = previous,
            end = point,
            strokeWidth = (widthPx * nib * (0.35f + 0.65f * taper)).coerceAtLeast(0.6f),
            cap = StrokeCap.Round,
        )
        previous = point
    }
}

/** Pressure as `fountain_pressure` of the engine turns it into width, along a stroke with two swells. */
private fun DrawScope.drawPressedStroke(path: Path, color: Color, widthPx: Float, sensitivity: Float) {
    val measure = PathMeasure().apply { setPath(path, false) }
    val length = measure.length
    if (length <= 0f) return
    val steps = (length / 2f).toInt().coerceIn(24, 900)
    var previous = measure.getPosition(0f)
    for (i in 1..steps) {
        val fraction = i / steps.toFloat()
        val point = measure.getPosition(length * fraction)
        val pressed = 0.5f - 0.46f * cos(fraction * 4 * Math.PI.toFloat())
        val counts = 0.5f + (pressed - 0.5f) * sensitivity
        drawLine(color, previous, point, widthPx * (0.35f + 1.35f * counts - 0.1f * counts * counts), StrokeCap.Round)
        previous = point
    }
}

private const val NibAngle = (-Math.PI / 4).toFloat()

/**
 * Pencil: the line filled opaque in a layer, masked by the engine's paper grain and shown at the
 * tone of a stroke with neutral pressure, so the preview has the texture of real pencil strokes.
 * Falls back to a flat translucent line if the engine is unavailable.
 */
private fun DrawScope.drawPencilStroke(path: Path, color: Int, widthPx: Float, pxPerPt: Float) {
    val grain = PencilPreviewGrain.paint(pxPerPt)
    val rgb = Color(color or (0xFF shl 24))
    val stroke = Stroke(widthPx, cap = StrokeCap.Round, join = StrokeJoin.Round)
    if (grain == null) {
        drawPath(path, rgb.copy(alpha = PencilPreviewGrain.TONE), style = stroke)
        return
    }
    drawIntoCanvas { canvas ->
        val native = canvas.nativeCanvas
        native.saveLayer(null, PencilPreviewGrain.layer)
        drawPath(path, rgb, style = stroke)
        native.drawPaint(grain)
        native.restore()
    }
}

/** The grain mask of [drawPencilStroke], built once per pixel density. */
private object PencilPreviewGrain {
    /** Average opacity of a pencil stroke drawn with neutral pressure (see `NativeEngine.BRUSH_PENCIL`). */
    const val TONE = 0.62f

    val layer = android.graphics.Paint().apply { alpha = 255 }
    private var size = 0
    private var cached: android.graphics.Paint? = null

    fun paint(pxPerPt: Float): android.graphics.Paint? {
        val want = (NativeEngine.PENCIL_GRAIN_PERIOD * pxPerPt).roundToInt().coerceIn(16, 512)
        if (want == size) return cached
        cached = runCatching {
            val bytes = NativeEngine.pencilGrain(want)
            val bitmap = android.graphics.Bitmap.createBitmap(want, want, android.graphics.Bitmap.Config.ALPHA_8)
            bitmap.copyPixelsFromBuffer(java.nio.ByteBuffer.wrap(bytes))
            val shader = android.graphics.BitmapShader(bitmap, android.graphics.Shader.TileMode.REPEAT, android.graphics.Shader.TileMode.REPEAT)
            val scale = NativeEngine.PENCIL_GRAIN_PERIOD * pxPerPt / want
            shader.setLocalMatrix(android.graphics.Matrix().apply { setScale(scale, scale) })
            android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG).apply {
                this.shader = shader
                xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN)
            }
        }.getOrNull()
        size = want
        return cached
    }
}

/** A filled dot whose diameter stands for a stroke width in pt (used for width presets). */
internal fun DrawScope.drawWidthDot(widthPt: Float, color: Color, centre: Offset = this.center) {
    // Exaggerated on purpose: real hairlines would be indistinguishable as dots.
    val diameter = (4f + widthPt * 3f).coerceIn(5f, 18f).dp.toPx()
    drawCircle(color, diameter / 2f, centre)
}
