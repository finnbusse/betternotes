package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.view.MotionEvent
import androidx.input.motionprediction.MotionEventPredictor
import kotlin.math.abs

/** A transparent picture as large as the canvas view. */
internal fun CanvasHarness.blank(): Bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)

/** Number of pixels that differ by more than [limit] of 255 in their alpha or in a colour (premultiplied: as much as one sees of it). */
internal fun differentPixels(a: Bitmap, b: Bitmap, limit: Int): Int {
    val (pa, pb) = listOf(a, b).map { bmp -> IntArray(bmp.width * bmp.height).also { bmp.getPixels(it, 0, bmp.width, 0, 0, bmp.width, bmp.height) } }
    return pa.indices.count { i ->
        if (pa[i] == pb[i]) return@count false
        val p = pa[i] ushr 24
        val q = pb[i] ushr 24
        abs(p - q) > limit || intArrayOf(0, 8, 16).any { abs((pa[i] ushr it and 0xFF) * p - (pb[i] ushr it and 0xFF) * q) > limit * 255 }
    }
}

/** Adds up the pixels of every layer that is opened and of every fill of the whole clip. */
internal class CountingCanvas(bitmap: Bitmap) : Canvas(bitmap) {
    var layers = 0
        private set
    var layerPixels = 0L
        private set
    var filledPixels = 0L
        private set
    private val clip = Rect()
    private val area = RectF()
    private var inside = false

    /** Device pixels of the clip, cut to [bounds] (local units) when there are any. */
    private fun pixels(bounds: RectF?): Long {
        if (!getClipBounds(clip)) return 0
        area.set(clip)
        if (bounds != null && !area.intersect(bounds)) return 0
        @Suppress("DEPRECATION") matrix.mapRect(area)
        area.intersect(0f, 0f, width.toFloat(), height.toFloat())
        return area.width().toLong() * area.height().toLong()
    }

    private inline fun <T> count(bounds: RectF?, block: () -> T): T {
        if (inside) return block() // the framework calls one overload from another
        layers++
        layerPixels += pixels(bounds)
        inside = true
        try {
            return block()
        } finally {
            inside = false
        }
    }

    override fun saveLayer(bounds: RectF?, paint: Paint?): Int = count(bounds) { super.saveLayer(bounds, paint) }
    override fun saveLayer(left: Float, top: Float, right: Float, bottom: Float, paint: Paint?): Int =
        count(RectF(left, top, right, bottom)) { super.saveLayer(left, top, right, bottom, paint) }

    override fun drawPaint(paint: Paint) {
        filledPixels += pixels(null)
        super.drawPaint(paint)
    }
}

/**
 * Draws layers as large as the page, as if nobody had thought about where the ink is: the limits
 * of a layer (given as a [RectF]; the edges of the page come as four numbers) are ignored.
 */
internal class WholePageLayers(bitmap: Bitmap) : Canvas(bitmap) {
    override fun saveLayer(bounds: RectF?, paint: Paint?): Int = super.saveLayer(null, paint)
    override fun clipRect(rect: RectF): Boolean = true
}

/** Predicts that the pen goes on by [dx], [dy] px, in two steps, and counts how often it is asked. */
internal class StraightAhead(private val h: CanvasHarness, var dx: Float, var dy: Float) : MotionEventPredictor {
    var asked = 0
        private set
    private var x = 0f
    private var y = 0f
    private var time = 0L

    /** From now on the canvas asks this predictor. */
    fun install() {
        h.controller.input.predictor = this
    }

    override fun record(event: MotionEvent) {
        x = event.x
        y = event.y
        time = event.eventTime
    }

    override fun predict(): MotionEvent {
        asked++
        val e = MotionEvent.obtain(time, time + 4, MotionEvent.ACTION_MOVE, x + dx / 2, y + dy / 2, 0)
        e.addBatch(time + 8, x + dx, y + dy, 0.5f, 0.05f, 0)
        return e
    }
}
