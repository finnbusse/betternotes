package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.feature.editor.render.InkTone
import java.nio.ByteBuffer
import kotlin.math.roundToInt

/**
 * Draws a wet pencil stroke the way the engine renders committed pencil tiles
 * (`render::fill_pencil_contours`): the contours are filled opaque in a layer, masked by the
 * page-space paper grain (DST_IN) and composited with the stroke's gain, so nothing changes when
 * the tiles take over on pen-up.
 *
 * The canvas must already be in page coordinates (origin at the page's top-left, 1 unit = 1 pt);
 * the grain shader is mapped through that transform and therefore stays anchored to the page.
 */
internal class WetPencil {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val layer = Paint()
    private val grain = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    }
    private val matrix = Matrix()
    private val colorMatrix = ColorMatrix()
    private var grainSize = 0
    private var grainBitmap: Bitmap? = null
    private var lastGain = Float.NaN

    /** [tone] holds the colour (or the two) that [w] is shown in; [canvas] is clipped to [limits], the surroundings of the stroke. */
    fun draw(canvas: Canvas, w: WetStroke, scale: Float, tone: InkTone, limits: RectF) {
        val gain = NativeEngine.pencilGain(w.argb)
        updateLayer(gain)
        ensureGrain(grainSizeFor(scale))
        canvas.saveLayer(limits, layer)
        fill.color = tone.argb or (0xFF shl 24)
        for (p in w.chunks) canvas.drawPath(p, fill)
        canvas.drawPath(w.current, fill)
        canvas.drawPath(w.tail, fill)
        tone.recolor(canvas)
        canvas.drawPaint(grain)
        canvas.restore()
    }

    private fun updateLayer(gain: Float) {
        if (gain == lastGain) return
        lastGain = gain
        if (gain <= 1f) {
            layer.colorFilter = null
            layer.alpha = (gain.coerceIn(0f, 1f) * 255f).roundToInt()
        } else {
            layer.alpha = 255
            colorMatrix.setScale(1f, 1f, 1f, gain)
            layer.colorFilter = ColorMatrixColorFilter(colorMatrix)
        }
    }

    private fun ensureGrain(size: Int) {
        if (size == grainSize && grainBitmap != null) return
        val bytes = NativeEngine.pencilGrain(size)
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ALPHA_8)
        bmp.copyPixelsFromBuffer(ByteBuffer.wrap(bytes))
        grainBitmap?.recycle()
        grainBitmap = bmp
        grainSize = size
        val shader = BitmapShader(bmp, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        matrix.setScale(NativeEngine.PENCIL_GRAIN_PERIOD / size, NativeEngine.PENCIL_GRAIN_PERIOD / size)
        shader.setLocalMatrix(matrix)
        grain.shader = shader
    }

    companion object {
        /** Grain tile edge in pixels for a zoom of [scale] px/pt, as the tile renderer samples it. */
        fun grainSizeFor(scale: Float): Int =
            (NativeEngine.PENCIL_GRAIN_PERIOD * scale).roundToInt().coerceIn(MIN_GRAIN, MAX_GRAIN)

        private const val MIN_GRAIN = 16
        private const val MAX_GRAIN = 512
    }
}
