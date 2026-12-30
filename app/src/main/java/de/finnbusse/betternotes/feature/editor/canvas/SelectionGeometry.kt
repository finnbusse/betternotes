package de.finnbusse.betternotes.feature.editor.canvas

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Hit-testing of selection handles and the transform math of handle drags. All inputs are
 * axis-aligned bounds `[l, t, r, b]` in one coordinate space (screen px for hit-testing,
 * page pt for transforms).
 */
object SelectionGeometry {
    // Handle ids: corners clockwise from top-left, then edges clockwise from top.
    const val TOP_LEFT = 0
    const val TOP_RIGHT = 1
    const val BOTTOM_RIGHT = 2
    const val BOTTOM_LEFT = 3
    const val TOP = 4
    const val RIGHT = 5
    const val BOTTOM = 6
    const val LEFT = 7
    const val ROTATE = 8
    const val BODY = 9

    /** The first corner of a shape ([ShapeHandles]); its others follow. */
    const val SHAPE_CORNER = 10
    const val NONE = -1

    fun isCorner(h: Int) = h in TOP_LEFT..BOTTOM_LEFT

    /** Screen position of handle [h] for bounds `(l,t,r,b)`; [rotateOffset] = distance of the rotate handle above the top edge. */
    fun handleX(h: Int, l: Float, r: Float): Float = when (h) {
        TOP_LEFT, BOTTOM_LEFT, LEFT -> l
        TOP_RIGHT, BOTTOM_RIGHT, RIGHT -> r
        else -> (l + r) / 2f
    }

    fun handleY(h: Int, t: Float, b: Float, rotateOffset: Float): Float = when (h) {
        TOP_LEFT, TOP_RIGHT, TOP -> t
        BOTTOM_LEFT, BOTTOM_RIGHT, BOTTOM -> b
        ROTATE -> t - rotateOffset
        else -> (t + b) / 2f
    }

    /**
     * Returns the handle under ([x], [y]), [BODY] inside the bounds (plus [slop]) or [NONE].
     * Edge handles are only offered when the box is large enough ([showEdges]). The middle is never a
     * handle, or what is smaller than a fingertip could only be scaled and not moved.
     */
    fun hit(
        x: Float, y: Float, l: Float, t: Float, r: Float, b: Float,
        touchRadius: Float, rotateOffset: Float, showEdges: Boolean, showRotate: Boolean, slop: Float,
    ): Int {
        var best = NONE
        var bestDist = touchRadius
        val last = if (showEdges) LEFT else BOTTOM_LEFT
        for (h in TOP_LEFT..last) {
            val d = hypot(x - handleX(h, l, r), y - handleY(h, t, b, rotateOffset))
            if (d <= bestDist) { best = h; bestDist = d }
        }
        if (showRotate) {
            val d = hypot(x - handleX(ROTATE, l, r), y - handleY(ROTATE, t, b, rotateOffset))
            if (d <= bestDist) { best = ROTATE; bestDist = d }
        }
        val body = x >= l - slop && x <= r + slop && y >= t - slop && y <= b + slop
        if (best != NONE && !(body && hypot(x - (l + r) / 2f, y - (t + b) / 2f) <= max(bestDist, touchRadius / 2f))) return best
        return if (body) BODY else NONE
    }

    /**
     * Matrix (engine layout) scaling [bounds] by dragging handle [h] from its start position to
     * ([x], [y]). Corners scale uniformly around the opposite corner, edges scale one axis.
     * The result never collapses below [minSize].
     */
    fun scaleMatrix(h: Int, bounds: FloatArray, x: Float, y: Float, minSize: Float, out: FloatArray): FloatArray {
        val l = bounds[0]; val t = bounds[1]; val r = bounds[2]; val b = bounds[3]
        val w = max(r - l, 1e-3f)
        val hgt = max(b - t, 1e-3f)
        val ax = when (h) { TOP_LEFT, BOTTOM_LEFT, LEFT -> r; TOP_RIGHT, BOTTOM_RIGHT, RIGHT -> l; else -> (l + r) / 2f }
        val ay = when (h) { TOP_LEFT, TOP_RIGHT, TOP -> b; BOTTOM_LEFT, BOTTOM_RIGHT, BOTTOM -> t; else -> (t + b) / 2f }
        val signX = when (h) { TOP_LEFT, BOTTOM_LEFT, LEFT -> -1f; TOP_RIGHT, BOTTOM_RIGHT, RIGHT -> 1f; else -> 0f }
        val signY = when (h) { TOP_LEFT, TOP_RIGHT, TOP -> -1f; BOTTOM_LEFT, BOTTOM_RIGHT, BOTTOM -> 1f; else -> 0f }
        val minSx = minSize / w
        val minSy = minSize / hgt
        var sx = if (signX != 0f) max((x - ax) * signX / w, minSx) else 1f
        var sy = if (signY != 0f) max((y - ay) * signY / hgt, minSy) else 1f
        if (isCorner(h)) {
            val s = max(max(sx, sy), max(minSx, minSy))
            sx = s; sy = s
        }
        return Affine.scale(sx, sy, ax, ay, out)
    }

    /**
     * Rotation angle (radians) for a rotate-handle drag around ([cx], [cy]) from the start
     * angle [startAngle] to the pointer. Snaps to multiples of 45° within [snapDeg]; [snapped]
     * receives whether it snapped.
     */
    fun rotationAngle(cx: Float, cy: Float, startAngle: Float, x: Float, y: Float, snapDeg: Float, snapped: BooleanArray): Float {
        var angle = atan2(y - cy, x - cx) - startAngle
        val deg = Math.toDegrees(angle.toDouble())
        val nearest = (deg / 45.0).roundToInt() * 45.0
        if (abs(deg - nearest) <= snapDeg) {
            angle = Math.toRadians(nearest).toFloat()
            snapped[0] = true
        } else {
            snapped[0] = false
        }
        // normalise into (-PI, PI]
        while (angle > PI) angle -= (2 * PI).toFloat()
        while (angle <= -PI) angle += (2 * PI).toFloat()
        return angle
    }

    /** Angle of the vector from ([cx], [cy]) to ([x], [y]). */
    fun angleOf(cx: Float, cy: Float, x: Float, y: Float): Float = atan2(y - cy, x - cx)

    /**
     * Crop math for an image element whose local box `w x h` currently shows the source region
     * [crop] (`[l, t, r, b]` fractions). [rect] is the new visible rect in the element's local
     * coordinates (may extend into the uncropped image). Writes the new crop fractions into
     * [outCrop] and returns false when the rect is degenerate.
     */
    fun cropFractions(crop: FloatArray, w: Float, h: Float, rect: FloatArray, outCrop: FloatArray): Boolean {
        if (rect[2] - rect[0] < 1e-3f || rect[3] - rect[1] < 1e-3f || w <= 0f || h <= 0f) return false
        val fw = crop[2] - crop[0]
        val fh = crop[3] - crop[1]
        outCrop[0] = (crop[0] + rect[0] / w * fw).coerceIn(0f, 1f)
        outCrop[1] = (crop[1] + rect[1] / h * fh).coerceIn(0f, 1f)
        outCrop[2] = (crop[0] + rect[2] / w * fw).coerceIn(0f, 1f)
        outCrop[3] = (crop[1] + rect[3] / h * fh).coerceIn(0f, 1f)
        return outCrop[2] > outCrop[0] && outCrop[3] > outCrop[1]
    }

    /** Local rect of the full (uncropped) source image for an element showing [crop] in `w x h`. */
    fun fullImageRect(crop: FloatArray, w: Float, h: Float, out: FloatArray) {
        val fw = max(crop[2] - crop[0], 1e-4f)
        val fh = max(crop[3] - crop[1], 1e-4f)
        out[0] = -crop[0] / fw * w
        out[1] = -crop[1] / fh * h
        out[2] = (1f - crop[0]) / fw * w
        out[3] = (1f - crop[1]) / fh * h
    }
}
