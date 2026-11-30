package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Matrix
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * 2D affine transforms in the engine layout `[a, b, c, d, tx, ty]` (`x' = a*x + c*y + tx`,
 * `y' = b*x + d*y + ty`). Pure functions on caller-owned arrays so hot paths do not allocate.
 */
object Affine {
    fun identity(out: FloatArray = FloatArray(6)): FloatArray = out.apply { set(1f, 0f, 0f, 1f, 0f, 0f) }

    fun FloatArray.set(a: Float, b: Float, c: Float, d: Float, tx: Float, ty: Float) {
        this[0] = a; this[1] = b; this[2] = c; this[3] = d; this[4] = tx; this[5] = ty
    }

    fun translate(dx: Float, dy: Float, out: FloatArray = FloatArray(6)): FloatArray =
        out.apply { set(1f, 0f, 0f, 1f, dx, dy) }

    /** Scale by ([sx], [sy]) keeping ([px], [py]) fixed. */
    fun scale(sx: Float, sy: Float, px: Float, py: Float, out: FloatArray = FloatArray(6)): FloatArray =
        out.apply { set(sx, 0f, 0f, sy, px - sx * px, py - sy * py) }

    /** Rotation by [radians] around ([px], [py]). */
    fun rotate(radians: Float, px: Float, py: Float, out: FloatArray = FloatArray(6)): FloatArray {
        val c = cos(radians)
        val s = sin(radians)
        out.set(c, s, -s, c, px - c * px + s * py, py - s * px - c * py)
        return out
    }

    /** out = [m1] ∘ [m2] (apply [m2] first, then [m1]). [out] may alias either input. */
    fun concat(m1: FloatArray, m2: FloatArray, out: FloatArray = FloatArray(6)): FloatArray {
        val a = m1[0] * m2[0] + m1[2] * m2[1]
        val b = m1[1] * m2[0] + m1[3] * m2[1]
        val c = m1[0] * m2[2] + m1[2] * m2[3]
        val d = m1[1] * m2[2] + m1[3] * m2[3]
        val tx = m1[0] * m2[4] + m1[2] * m2[5] + m1[4]
        val ty = m1[1] * m2[4] + m1[3] * m2[5] + m1[5]
        out.set(a, b, c, d, tx, ty)
        return out
    }

    /** Inverts [m] into [out]; returns false when singular. */
    fun invert(m: FloatArray, out: FloatArray = FloatArray(6)): Boolean {
        val det = m[0] * m[3] - m[1] * m[2]
        if (det == 0f || det.isNaN()) return false
        val a = m[3] / det
        val b = -m[1] / det
        val c = -m[2] / det
        val d = m[0] / det
        val tx = -(a * m[4] + c * m[5])
        val ty = -(b * m[4] + d * m[5])
        out.set(a, b, c, d, tx, ty)
        return true
    }

    fun mapX(m: FloatArray, x: Float, y: Float): Float = m[0] * x + m[2] * y + m[4]
    fun mapY(m: FloatArray, x: Float, y: Float): Float = m[1] * x + m[3] * y + m[5]

    /** Maps the four corners of `(l,t)-(r,b)` and writes `[x0,y0,…,x3,y3]` (tl, tr, br, bl). */
    fun mapCorners(m: FloatArray, l: Float, t: Float, r: Float, b: Float, out: FloatArray) {
        out[0] = mapX(m, l, t); out[1] = mapY(m, l, t)
        out[2] = mapX(m, r, t); out[3] = mapY(m, r, t)
        out[4] = mapX(m, r, b); out[5] = mapY(m, r, b)
        out[6] = mapX(m, l, b); out[7] = mapY(m, l, b)
    }

    /** Axis aligned bounds of the mapped rectangle into [out] `[l,t,r,b]`. */
    fun mapBounds(m: FloatArray, l: Float, t: Float, r: Float, b: Float, out: FloatArray) {
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        for (i in 0 until 4) {
            val x = if (i == 0 || i == 3) l else r
            val y = if (i < 2) t else b
            val mx = mapX(m, x, y)
            val my = mapY(m, x, y)
            if (mx < minX) minX = mx
            if (mx > maxX) maxX = mx
            if (my < minY) minY = my
            if (my > maxY) maxY = my
        }
        out[0] = minX; out[1] = minY; out[2] = maxX; out[3] = maxY
    }

    /** Mean scale factor of [m] (square root of the absolute determinant). */
    fun meanScale(m: FloatArray): Float = kotlin.math.sqrt(kotlin.math.abs(m[0] * m[3] - m[1] * m[2]))

    /** Rotation angle of [m] in radians. */
    fun rotation(m: FloatArray): Float = atan2(m[1], m[0])

    /** Length of the mapped x axis. */
    fun scaleX(m: FloatArray): Float = hypot(m[0], m[1])

    fun isIdentity(m: FloatArray, eps: Float = 1e-5f): Boolean =
        kotlin.math.abs(m[0] - 1f) < eps && kotlin.math.abs(m[1]) < eps && kotlin.math.abs(m[2]) < eps &&
            kotlin.math.abs(m[3] - 1f) < eps && kotlin.math.abs(m[4]) < eps && kotlin.math.abs(m[5]) < eps

    /** Writes [m] into an Android [Matrix] (using [scratch] of size 9). */
    fun toMatrix(m: FloatArray, matrix: Matrix, scratch: FloatArray) {
        scratch[0] = m[0]; scratch[1] = m[2]; scratch[2] = m[4]
        scratch[3] = m[1]; scratch[4] = m[3]; scratch[5] = m[5]
        scratch[6] = 0f; scratch[7] = 0f; scratch[8] = 1f
        matrix.setValues(scratch)
    }

    fun fromList(values: List<Float>, out: FloatArray = FloatArray(6)): FloatArray {
        if (values.size >= 6) for (i in 0 until 6) out[i] = values[i] else identity(out)
        return out
    }
}
