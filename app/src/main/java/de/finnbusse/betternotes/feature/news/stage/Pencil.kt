package de.finnbusse.betternotes.feature.news.stage

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.Rect
import android.graphics.RectF
import de.finnbusse.betternotes.core.model.TextFont
import de.finnbusse.betternotes.feature.editor.render.TextFonts
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/**
 * Draws on a layer what changes from frame to frame: ink that is being written, marks, a knob. Lengths are those of the layer, its
 * middle is the origin. Nothing here makes anything new while a film runs.
 */
internal class Pencil(private val pictures: Pictures, private val space: Space) {
    private lateinit var canvas: Canvas
    private val pose = Pose()
    private val matrix = Matrix()
    private val path = Path()
    private val box = RectF()
    private val cut = Rect()
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val image = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val type = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val point = FloatArray(3)

    /** How much of all it draws is to be seen. */
    var fade = 1f

    /** The ink of the pen where a film names no other one. */
    var ink = 0

    internal fun begin(canvas: Canvas, at: Pose, ink: Int, fade: Float) {
        this.canvas = canvas
        this.ink = ink
        this.fade = fade
        pose.set(at)
        if (type.typeface == null) {
            type.typeface = TextFonts.typeface(TextFont.SANS)
            type.fontVariationSettings = "'wght' 550"
        }
        canvas.save()
        space.lying(pose, 0f, matrix)
        canvas.concat(matrix)
    }

    internal fun end() = canvas.restore()

    /** What [block] draws floats [z] above the layer. */
    inline fun above(z: Float, block: Pencil.() -> Unit) {
        lift(z)
        block()
        drop()
    }

    /** What [block] draws is moved by ([dx], [dy]). */
    inline fun moved(dx: Float, dy: Float, block: Pencil.() -> Unit) {
        shift(dx, dy)
        block()
        shift(-dx, -dy)
    }

    internal fun shift(dx: Float, dy: Float) = canvas.translate(dx, dy)

    /** What [block] draws is seen only in the field [width] x [height] round ([x], [y]). */
    inline fun within(x: Float, y: Float, width: Float, height: Float, block: Pencil.() -> Unit) {
        clip(x, y, width, height)
        block()
        unclip()
    }

    internal fun clip(x: Float, y: Float, width: Float, height: Float) {
        canvas.save()
        canvas.clipRect(x - width / 2f, y - height / 2f, x + width / 2f, y + height / 2f)
    }

    internal fun unclip() = canvas.restore()

    internal fun lift(z: Float) {
        canvas.restore()
        canvas.save()
        space.lying(pose, z, matrix)
        canvas.concat(matrix)
    }

    internal fun drop() = lift(0f)

    private fun Paint.set(color: Int, alpha: Float): Paint {
        this.color = if (color == 0) ink else if (color == COLOURED) pictures.colors.light.ink else color
        this.alpha = (this.alpha * (alpha * fade).coerceIn(0f, 1f) + .5f).toInt()
        return this
    }

    fun line(x1: Float, y1: Float, x2: Float, y2: Float, width: Float = 2f, color: Int = 0, alpha: Float = 1f) {
        stroke.strokeWidth = width
        canvas.drawLine(x1, y1, x2, y2, stroke.set(color, alpha))
    }

    fun disc(x: Float, y: Float, radius: Float, color: Int = 0, alpha: Float = 1f) = canvas.drawCircle(x, y, radius, fill.set(color, alpha))

    fun ring(x: Float, y: Float, radius: Float, width: Float = 1.6f, color: Int = 0, alpha: Float = 1f) {
        stroke.strokeWidth = width
        canvas.drawCircle(x, y, radius, stroke.set(color, alpha))
    }

    /** A place to pull a thing at, as the app draws it: white, with a ring. */
    fun handle(x: Float, y: Float, size: Float = 1f, color: Int = 0, alpha: Float = 1f) {
        if (size <= 0f) return
        disc(x, y, 5.2f * size, -0x1, alpha)
        ring(x, y, 5.2f * size, 2f * size, color, alpha)
    }

    fun rect(x: Float, y: Float, width: Float, height: Float, corner: Float = 0f, color: Int = 0, alpha: Float = 1f) {
        box.set(x - width / 2f, y - height / 2f, x + width / 2f, y + height / 2f)
        canvas.drawRoundRect(box, corner, corner, fill.set(color, alpha))
    }

    /** A line through [points] (x, y, x, y …), drawn as far as [upTo] of them. */
    fun trace(points: FloatArray, upTo: Float = 1f, width: Float = 2f, color: Int = 0, alpha: Float = 1f, closed: Boolean = false) {
        if (upTo <= 0f) return
        along(points, upTo)
        if (closed && upTo >= 1f) path.close()
        stroke.strokeWidth = width
        canvas.drawPath(path, stroke.set(color, alpha))
    }

    /** What [points] go round, filled. */
    fun area(points: FloatArray, color: Int = 0, alpha: Float = 1f) {
        along(points, 1f)
        path.close()
        canvas.drawPath(path, fill.set(color, alpha))
    }

    private fun along(points: FloatArray, upTo: Float) {
        val last = points.size / 2 - 1
        val at = (upTo.coerceIn(0f, 1f) * last)
        val whole = floor(at).toInt().coerceAtMost(last)
        path.rewind()
        path.moveTo(points[0], points[1])
        for (i in 1..whole) path.lineTo(points[2 * i], points[2 * i + 1])
        if (whole < last) {
            val u = at - whole
            path.lineTo(mix(points[2 * whole], points[2 * whole + 2], u), mix(points[2 * whole + 1], points[2 * whole + 3], u))
        }
    }

    /** A closed line along [points] in dashes. [gap] 1 has gaps as long as the dashes, 0 none any more: so a loop becomes a frame. */
    fun dashes(points: FloatArray, gap: Float = 1f, width: Float = 1.8f, color: Int = 0, alpha: Float = 1f) {
        if (gap <= 0f) return trace(points, 1f, width, color, alpha, closed = true)
        val last = points.size / 2 - 1
        stroke.strokeWidth = width
        stroke.set(color, alpha)
        path.rewind()
        var i = 0
        while (i < last) {
            val to = i + DASH * (1f - gap / 2f)
            val whole = to.toInt().coerceAtMost(last)
            path.moveTo(points[2 * i], points[2 * i + 1])
            for (k in i + 1..whole) path.lineTo(points[2 * k], points[2 * k + 1])
            if (whole < last) {
                val u = to - whole
                path.lineTo(mix(points[2 * whole], points[2 * whole + 2], u), mix(points[2 * whole + 1], points[2 * whole + 3], u))
            }
            i += DASH
        }
        canvas.drawPath(path, stroke)
    }

    /** Handwriting, as far as it is written at [upTo]; moved by ([dx], [dy]). */
    fun write(line: Prop<Writing>, upTo: Float = 1f, alpha: Float = 1f, dx: Float = 0f, dy: Float = 0f, color: Int = 0) {
        if (upTo <= 0f || alpha <= 0f) return
        val writing = pictures[line]
        fill.set(if (color != 0) color else writing.color, alpha)
        val moved = dx != 0f || dy != 0f
        if (moved) {
            canvas.save()
            canvas.translate(dx, dy)
        }
        for (s in writing.strokes) {
            if (s.from > upTo) break
            if (s.to <= upTo) {
                canvas.drawPath(s.whole, fill)
            } else {
                path.rewind()
                s.into(path, upTo)
                canvas.drawPath(path, fill)
            }
        }
        if (moved) canvas.restore()
    }

    /** A picture on the layer, its middle at ([x], [y]). */
    fun picture(picture: Picture, x: Float = 0f, y: Float = 0f, scale: Float = 1f, turn: Float = 0f, alpha: Float = 1f) {
        if (alpha <= 0f) return
        val painted = pictures[picture]
        val bitmap = painted.bitmap ?: return
        canvas.save()
        canvas.translate(x, y)
        if (turn != 0f) canvas.rotate(turn)
        val s = scale / painted.scale
        canvas.scale(s, s)
        image.alpha = ((alpha * fade).coerceIn(0f, 1f) * 255f + .5f).toInt()
        // only what is on the stage: what goes away beside it may come so near the camera that it would be endless
        if (canvas.getClipBounds(cut)) {
            val left = -bitmap.width / 2f
            val top = -bitmap.height / 2f
            cut.offset(bitmap.width / 2, bitmap.height / 2)
            cut.inset(-1, -1)
            if (cut.intersect(0, 0, bitmap.width, bitmap.height)) {
                box.set(cut.left + left, cut.top + top, cut.right + left, cut.bottom + top)
                canvas.drawBitmap(bitmap, cut, box, image)
            }
        }
        canvas.restore()
    }

    /** Printed words or a number that changes; [halo] lays paper round them, so that they are read over lines. */
    fun label(words: Words, x: Float, y: Float, size: Float, color: Int = 0, alpha: Float = 1f, align: Paint.Align = Paint.Align.CENTER, halo: Int = 0) {
        if (alpha <= 0f) return
        type.textSize = size
        type.textAlign = align
        if (halo != 0) {
            type.style = Paint.Style.STROKE
            type.strokeJoin = Paint.Join.ROUND
            type.strokeWidth = size * .4f
            canvas.drawText(words.signs, 0, words.length, x, y + size * .35f, type.set(halo, alpha))
        }
        type.style = Paint.Style.FILL
        canvas.drawText(words.signs, 0, words.length, x, y + size * .35f, type.set(color, alpha))
    }

    /** Something of the film that depends on the language or the theme. */
    operator fun <T> Prop<T>.invoke(): T = pictures[this]

    /** Where the pen is in [line] at [upTo]: x, y and its height above the paper. */
    fun tip(line: Prop<Writing>, upTo: Float): FloatArray {
        pictures[line].tip(upTo, point)
        return point
    }

    /** A turn round ([x], [y]) that fills like the circle for a new page: [of] of a whole ring. */
    fun arc(x: Float, y: Float, radius: Float, of: Float, width: Float = 2.4f, color: Int = 0, alpha: Float = 1f) {
        if (of <= 0f) return
        box.set(x - radius, y - radius, x + radius, y + radius)
        stroke.strokeWidth = width
        canvas.drawArc(box, -90f, 360f * of.coerceAtMost(1f), false, stroke.set(color, alpha))
    }

    /** The bow that marks an angle at ([x], [y]): from the direction [from] on by [by], in radians. */
    fun angle(x: Float, y: Float, radius: Float, from: Float, by: Float, width: Float = 2.4f, color: Int = 0, alpha: Float = 1f) {
        box.set(x - radius, y - radius, x + radius, y + radius)
        stroke.strokeWidth = width
        canvas.drawArc(box, Math.toDegrees(from.toDouble()).toFloat(), Math.toDegrees(by.toDouble()).toFloat(), false, stroke.set(color, alpha))
    }

    /** Draws [content] smaller, its middle at ([x], [y]): a page within a page. */
    inline fun at(x: Float, y: Float, scale: Float, content: Pencil.() -> Unit) {
        place(x, y, scale)
        content()
        unclip()
    }

    /** What [content] draws is so much wider and higher: a drop that falls or lands. */
    inline fun stretched(wide: Float, high: Float, content: Pencil.() -> Unit) {
        place(0f, 0f, wide, high)
        content()
        unclip()
    }

    fun place(x: Float, y: Float, scale: Float) = place(x, y, scale, scale)

    fun place(x: Float, y: Float, wide: Float, high: Float) {
        canvas.save()
        canvas.translate(x, y)
        canvas.scale(wide, high)
    }

    /** The four places to pull at of what is selected. */
    fun handles(x: Float, y: Float, width: Float, height: Float, size: Float = 1f, color: Int = 0, alpha: Float = 1f) {
        for (i in 0 until 4) handle(x + (if (i % 2 == 0) -width else width) / 2f, y + (if (i < 2) -height else height) / 2f, size, color, alpha)
    }

    /** A small pen drawn on the layer, with its tip at ([x], [y]): for a film within a film. */
    fun smallPen(x: Float, y: Float, scale: Float, alpha: Float = 1f) {
        val half = Props.PEN / 2f * scale
        picture(Props.pen, x + half * .60f, y - half * .80f, scale, -53.13f, alpha)
    }

    companion object {
        /** Instead of a colour: the coloured ink of the films, which depends on the theme. */
        const val COLOURED = 1

        /** So many points of a line make a dash and its gap. */
        private const val DASH = 4

        /** Points of a frame with round corners, as many as an [oval] has, from the middle of its upper side round to there. */
        fun frame(x: Float, y: Float, width: Float, height: Float, corner: Float = 8f, n: Int = 96): FloatArray {
            val path = Path()
            val w = width / 2f
            val h = height / 2f
            path.moveTo(x, y - h)
            path.lineTo(x + w - corner, y - h)
            path.quadTo(x + w, y - h, x + w, y - h + corner)
            path.lineTo(x + w, y + h - corner)
            path.quadTo(x + w, y + h, x + w - corner, y + h)
            path.lineTo(x - w + corner, y + h)
            path.quadTo(x - w, y + h, x - w, y + h - corner)
            path.lineTo(x - w, y - h + corner)
            path.quadTo(x - w, y - h, x - w + corner, y - h)
            path.lineTo(x, y - h)
            val measure = PathMeasure(path, false)
            val at = FloatArray(2)
            val points = FloatArray(2 * n + 2)
            for (i in 0..n) {
                measure.getPosTan(measure.length * i / n, at, null)
                points[2 * i] = at[0]
                points[2 * i + 1] = at[1]
            }
            return points
        }

        /** Points of an ellipse, from the top round to where it began. */
        fun oval(x: Float, y: Float, rx: Float, ry: Float = rx, n: Int = 96): FloatArray = FloatArray(2 * n + 2) {
            val w = 2f * PI.toFloat() * (it / 2) / n - PI.toFloat() / 2f
            if (it % 2 == 0) x + rx * cos(w) else y + ry * sin(w)
        }
    }
}

/** A short text that can change in every frame without making anything new. */
internal class Words(size: Int = 24) {
    val signs = CharArray(size)
    var length = 0
        private set

    constructor(text: String) : this(text.length) {
        add(text)
    }

    fun clear() = apply { length = 0 }

    fun add(text: String) = apply { for (c in text) signs[length++] = c }

    fun add(c: Char) = apply { signs[length++] = c }

    /** [value] with [decimals] places, with [comma] before them. */
    fun add(value: Float, decimals: Int, comma: Char): Words = apply {
        var scale = 1
        repeat(decimals) { scale *= 10 }
        var n = Math.round(value * scale)
        if (n < 0) {
            add('−')
            n = -n
        }
        whole(n / scale)
        if (decimals > 0) {
            add(comma)
            while (scale > 1) {
                scale /= 10
                add('0' + n / scale % 10)
            }
        }
    }

    private fun whole(n: Int) {
        if (n >= 10) whole(n / 10)
        add('0' + n % 10)
    }
}
