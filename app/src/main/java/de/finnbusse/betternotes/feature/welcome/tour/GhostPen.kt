package de.finnbusse.betternotes.feature.welcome.tour

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import androidx.compose.ui.geometry.Offset
import de.finnbusse.betternotes.feature.news.stage.Pictures
import de.finnbusse.betternotes.feature.news.stage.Props
import de.finnbusse.betternotes.feature.news.stage.StageColors
import de.finnbusse.betternotes.feature.news.stage.part
import kotlin.math.PI
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/**
 * What the ghost draws with, and what it draws. Pen and fingertip are those of the films; of the pen only the front is there and
 * fades away towards the hand, so that it is a hint and no thing that lies on the page. [size] is that of the pen against the one of
 * the films (dp for each of their lengths), [ink] its colour on the page, [paper] that of the page.
 */
internal class GhostPen(context: Context, colors: StageColors, private val density: Float, private val isFinger: Boolean, size: Float, val ink: Int, val paper: Int) {
    private val pictures = Pictures(context, colors, density * size)
    private val pen: Bitmap? = if (isFinger) null else fading(pictures[Props.pen].bitmap!!)
    private val streak: Bitmap? = if (isFinger) null else fading(pictures[Props.streak].bitmap!!)
    private val penScale = density * size / pictures[Props.pen].scale
    private val streakScale = density * size / pictures[Props.streak].scale
    private val fingertip = Pictures(context, colors, density).let { it to it[Props.fingertip] }
    private val image = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val place = Matrix()
    private val oval = RectF()

    fun dp(dp: Float) = dp * density

    /** The front of a picture whose left end is the tip. */
    private fun fading(whole: Bitmap): Bitmap {
        val width = (whole.width * SEEN).toInt()
        val front = Bitmap.createBitmap(width, whole.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(front)
        canvas.drawBitmap(whole, 0f, 0f, null)
        val gone = Paint().apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
            shader = LinearGradient(width * .34f, 0f, width.toFloat(), 0f, -0x1, 0x00FFFFFF, Shader.TileMode.CLAMP)
        }
        canvas.drawRect(0f, 0f, width.toFloat(), whole.height.toFloat(), gone)
        front.setHasMipMap(true)
        return front
    }

    /**
     * The hand at ([x], [y]), [z] dp above the page. [here] 0..1: how much of it has come, it comes from the side on which the hand is
     * and goes back there. [press] 0..1 how firmly a fingertip lies.
     */
    fun hand(canvas: Canvas, x: Float, y: Float, here: Float, z: Float = 0f, press: Float = 0f) {
        val away = 1f - here
        val seen = part(here, 0f, .45f)
        if (seen <= 0f) return
        val lift = dp(z + 46f * away)
        val px = x + dp(54f) * away
        val py = y + dp(30f) * away
        if (isFinger) return finger(canvas, px, py - lift * .35f, seen, press, z + 46f * away)
        val shade = streak!!
        place.setTranslate(-Pictures.EDGE.toFloat(), -shade.height / 2f)
        place.postScale(streakScale * .8f, streakScale * .55f)
        place.postRotate(SHADOW_TURN)
        place.postTranslate(px + lift * .5f, py + lift * .1f)
        image.alpha = (255 * seen * .42f / (1f + z * .03f + away * 1.6f)).toInt()
        canvas.drawBitmap(shade, place, image)
        val front = pen!!
        place.setTranslate(-Pictures.EDGE.toFloat(), -front.height / 2f)
        place.postScale(penScale * .86f, penScale)
        place.postRotate(TURN)
        place.postTranslate(px + lift * .24f, py - lift * .9f)
        image.alpha = (255 * seen * .94f).toInt()
        canvas.drawBitmap(front, place, image)
    }

    private fun finger(canvas: Canvas, x: Float, y: Float, seen: Float, press: Float, z: Float) {
        val (all, tip) = fingertip
        val blur = if (z > 6f) 2 else 1
        val shadow = all.shadow(Props.fingertip, tip, blur)
        val size = 1f - .13f * press
        fun put(bitmap: Bitmap, scale: Float, dx: Float, dy: Float) {
            place.setTranslate(-bitmap.width / 2f, -bitmap.height / 2f)
            place.postScale(scale, scale)
            place.postTranslate(x + dx, y + dy)
            canvas.drawBitmap(bitmap, place, image)
        }
        image.alpha = (255 * seen * .3f).toInt()
        put(shadow, density / tip.shadowScales[blur] * size, dp(1f + z * .12f), dp(3f + z * .4f))
        image.alpha = (255 * seen).toInt()
        put(tip.bitmap!!, density / tip.scale * size, 0f, 0f)
    }

    /** A line of ink [width] px wide. */
    fun stroke(canvas: Canvas, path: Path, width: Float, alpha: Float, color: Int = ink) {
        if (alpha <= 0f) return
        line.style = Paint.Style.STROKE
        line.strokeWidth = width
        line.color = color
        line.alpha = (255 * alpha.coerceAtMost(1f)).toInt()
        canvas.drawPath(path, line)
    }

    fun fill(canvas: Canvas, path: Path, alpha: Float, color: Int = ink) {
        if (alpha <= 0f) return
        line.style = Paint.Style.FILL
        line.color = color
        line.alpha = (255 * alpha.coerceAtMost(1f)).toInt()
        canvas.drawPath(path, line)
    }

    /** It rests: a ring closes round the tip while [u] goes from 0 to 1, and is [gone] then. */
    fun rests(canvas: Canvas, x: Float, y: Float, u: Float, gone: Float) {
        val alpha = part(u, 0f, .12f) * (1f - gone)
        if (alpha <= 0f) return
        val r = dp(if (isFinger) 32f else 17f) + dp(7f) * gone
        oval.set(x - r, y - r, x + r, y + r)
        line.style = Paint.Style.STROKE
        line.strokeWidth = dp(2.5f)
        line.color = ink
        line.alpha = (255 * alpha * .16f).toInt()
        canvas.drawOval(oval, line)
        line.alpha = (255 * alpha * .85f).toInt()
        canvas.drawArc(oval, -90f, 360f * u.coerceIn(0f, 1f), false, line)
    }

    /** The wave that goes out once from where a finger has tapped; [u] 0..1. */
    fun tapped(canvas: Canvas, x: Float, y: Float, u: Float) {
        if (u <= 0f || u >= 1f) return
        line.style = Paint.Style.STROKE
        line.strokeWidth = dp(3f * (1f - u) + .5f)
        line.color = ink
        line.alpha = (255 * (1f - u) * .8f).toInt()
        canvas.drawCircle(x, y, dp(18f + 26f * u), line)
    }

    private companion object {
        /** So much of its length is there. */
        const val SEEN = .72f

        /** How the pen of a right hand lies, and its shadow. */
        const val TURN = -51f
        const val SHADOW_TURN = -14f
    }
}

/** A line that a hand draws, from one point to the next; a part of it can be drawn. `x, y` for each point. */
internal class GhostLine(val points: FloatArray) {
    private val at = FloatArray(points.size / 2)
    val length: Float

    init {
        var way = 0f
        for (i in 1 until at.size) {
            way += hypot(points[2 * i] - points[2 * i - 2], points[2 * i + 1] - points[2 * i - 1])
            at[i] = way
        }
        length = way
    }

    /** The first [u] (0..1) of it into [path]; the end of that into [tip]. */
    fun into(path: Path, u: Float, tip: FloatArray? = null) {
        path.rewind()
        val until = length * u.coerceIn(0f, 1f)
        path.moveTo(points[0], points[1])
        var x = points[0]
        var y = points[1]
        for (i in 1 until at.size) {
            val step = at[i] - at[i - 1]
            val here = if (at[i] <= until) 1f else ((until - at[i - 1]) / step.coerceAtLeast(1e-4f))
            if (here <= 0f) break
            val nx = points[2 * i - 2] + (points[2 * i] - points[2 * i - 2]) * here
            val ny = points[2 * i - 1] + (points[2 * i + 1] - points[2 * i - 1]) * here
            path.lineTo(nx, ny)
            x = nx
            y = ny
        }
        tip?.set(0, x)
        tip?.set(1, y)
    }

    companion object {
        /** [n] pieces of the way that [x] and [y] say for 0..1. */
        inline fun of(n: Int, x: (Float) -> Float, y: (Float) -> Float): GhostLine {
            val points = FloatArray(2 * n + 2)
            for (i in 0..n) {
                val u = i / n.toFloat()
                points[2 * i] = x(u)
                points[2 * i + 1] = y(u)
            }
            return GhostLine(points)
        }

        /**
         * From the first of [corners] over the others back to it as a hand does it: sides that are not quite straight, corners not quite
         * sharp, and an end that does not quite meet the beginning. [clean] 0..1 makes a true shape of it.
         */
        fun corners(corners: List<Offset>, clean: Float): GhostLine {
            val n = corners.size
            val rough = 1f - clean
            val size = (0 until n).maxOf { (corners[(it + 1) % n] - corners[it]).getDistance() }
            fun at(u: Float): Offset {
                val side = min((u * n).toInt(), n - 1)
                val v = u * n - side
                val a = corners[side]
                val b = corners[(side + 1) % n]
                val along = b - a
                val across = Offset(-along.y, along.x) / along.getDistance().coerceAtLeast(1f)
                val bow = size * rough * (.022f * sin(PI.toFloat() * v) * (if (side % 2 == 0) 1f else -1.3f) + .006f * sin(3f * PI.toFloat() * v))
                val slip = Offset(.035f * size * u, -.028f * size * u * u) * rough
                return a + along * v + across * bow + slip
            }
            return of(24 * n, { at(it).x }, { at(it).y })
        }
    }
}
