package de.finnbusse.betternotes.core.ui.components

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Paint
import androidx.collection.LruCache
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.CacheDrawScope
import androidx.compose.ui.draw.DrawResult
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToInt

/** How far the shadow of a floating surface is seen around it. */
val FloatingShadowReach: Dp = 40.dp

/** One blurred copy of the surface below it: [drop] lower, [blur] soft (twice the deviation), [alpha] dark. */
internal class ShadowPart(val drop: Float, val blur: Float, val alpha: Float)

/** The shadow of a floating surface: a near part that holds its edge, and a far one that lifts it. */
internal fun floatingShadowParts(dark: Boolean): List<ShadowPart> =
    if (dark) listOf(ShadowPart(1f, 3f, 0.10f), ShadowPart(8f, 20f, 0.12f)) else listOf(ShadowPart(1f, 2f, 0.05f), ShadowPart(6f, 18f, 0.075f))

/**
 * The shadow of a floating surface, as soft on every side and wherever in the window it lies. It is
 * blurred once for each radius and stretched after that: a surface that grows or moves costs nothing,
 * and it needs no layer of its own. Shapes have one radius for all corners.
 */
internal fun Modifier.floatingShadow(shape: Shape, dark: Boolean): Modifier = drawWithCache { shadowOf(shape, dark) }

private fun CacheDrawScope.shadowOf(shape: Shape, dark: Boolean): DrawResult {
    val radius = when (val outline = shape.createOutline(size, layoutDirection, this)) {
        is Outline.Rounded -> outline.roundRect.topLeftCornerRadius.x
        else -> 0f
    }
    val step = SizeStep.dp.toPx()
    // From here on the two ends of a side do not reach each other: one picture is enough for all that are longer.
    val long = maxOf(LongFrom.dp.toPx(), 2 * radius)
    fun length(of: Float) = if (of >= long) ceil(long).toInt() else maxOf(1, ((of / step).toInt() * step).roundToInt())
    val key = ShadowKey(length(size.width), length(size.height), radius.roundToInt(), density, dark)
    val picture = shadowPictures[key]!!
    val reach = FloatingShadowReach.roundToPx()
    return onDrawBehind { drawStretched(picture, reach) }
}

/** The four corners of [picture] stand still, what is between them is stretched to the size of the surface. */
private fun DrawScope.drawStretched(picture: ImageBitmap, reach: Int) {
    val whole = IntSize(size.width.roundToInt() + 2 * reach, size.height.roundToInt() + 2 * reach)
    val left = min(picture.width, whole.width) / 2
    val top = min(picture.height, whole.height) / 2
    val from = intArrayOf(0, left, picture.width - left, picture.width)
    val to = intArrayOf(-reach, left - reach, whole.width - left - reach, whole.width - reach)
    val fromY = intArrayOf(0, top, picture.height - top, picture.height)
    val toY = intArrayOf(-reach, top - reach, whole.height - top - reach, whole.height - reach)
    for (row in 0 until 3) for (column in 0 until 3) {
        val room = IntSize(to[column + 1] - to[column], toY[row + 1] - toY[row])
        if (room.width <= 0 || room.height <= 0) continue
        // Between two halves of an even picture there is no line: the last one of the first half is stretched.
        val middleX = column == 1 && from[2] <= from[1]
        val middleY = row == 1 && fromY[2] <= fromY[1]
        drawImage(
            picture,
            srcOffset = IntOffset(if (middleX) from[1] - 1 else from[column], if (middleY) fromY[1] - 1 else fromY[row]),
            srcSize = IntSize(if (middleX) 1 else from[column + 1] - from[column], if (middleY) 1 else fromY[row + 1] - fromY[row]),
            dstOffset = IntOffset(to[column], toY[row]),
            dstSize = room,
        )
    }
}

private data class ShadowKey(val width: Int, val height: Int, val radius: Int, val density: Float, val dark: Boolean)

/** One byte for each pixel; a handful of radii and heights is all an editor has. */
private val shadowPictures = object : LruCache<ShadowKey, ImageBitmap>(24) {
    override fun create(key: ShadowKey): ImageBitmap = blurred(key)
}

private fun blurred(key: ShadowKey): ImageBitmap {
    val reach = (FloatingShadowReach.value * key.density).roundToInt()
    val picture = Bitmap.createBitmap(key.width + 2 * reach, key.height + 2 * reach, Bitmap.Config.ALPHA_8)
    val canvas = Canvas(picture)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    for (part in floatingShadowParts(key.dark)) {
        val deviation = part.blur / 2 * key.density
        paint.alpha = (part.alpha * 255).roundToInt()
        // the radius the filter wants for this deviation
        paint.maskFilter = BlurMaskFilter(maxOf(0.1f, (deviation - 0.5f) / 0.57735f), BlurMaskFilter.Blur.NORMAL)
        val y = reach + part.drop * key.density
        canvas.drawRoundRect(reach.toFloat(), y, (reach + key.width).toFloat(), y + key.height, key.radius.toFloat(), key.radius.toFloat(), paint)
    }
    return picture.asImageBitmap()
}

private const val SizeStep = 4
private const val LongFrom = 72
