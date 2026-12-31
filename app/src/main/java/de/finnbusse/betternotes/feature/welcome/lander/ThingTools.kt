package de.finnbusse.betternotes.feature.welcome.lander

import android.graphics.BlurMaskFilter
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import androidx.compose.ui.graphics.toArgb
import com.materialkolor.hct.Hct
import de.finnbusse.betternotes.feature.news.stage.Painter
import de.finnbusse.betternotes.feature.news.stage.StageScope
import de.finnbusse.betternotes.feature.news.stage.Writing
import de.finnbusse.betternotes.feature.news.stage.write
import de.finnbusse.betternotes.feature.welcome.ink.inkOf
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/** The ink of the opening on white paper, … */
internal val Painter.ink: Int get() = inkOf(null, false).second.toArgb()

/** … and where there is no paper under it: on a dark page the same light blue the line of the opening is corrected with. */
internal val Painter.freeInk: Int
    get() = if (colors.dark) StageScope.between(inkOf(null, true).second.toArgb(), Color.WHITE, .42f) else ink

/** White paper as the light of the page falls on it: in the evening it does not glare. */
internal val Painter.white: Int get() = if (colors.dark) 0xFFF0EDE7.toInt() else 0xFFFFFEFC.toInt()

/** The red of a teacher. */
internal const val RED = 0xFFD5352B.toInt()

/** The lead of a pencil. */
internal const val GRAPHITE = 0xFF3B3D44.toInt()

/** A tone of the blue of the ink, for what is made of cloth, resin or plastic. */
internal fun blue(chroma: Double, tone: Double): Int = Hct.from(272.0, chroma, tone).toInt()

/** [color] with [alpha] in 0..1. */
internal fun Int.seen(alpha: Float): Int = this and 0xFFFFFF or ((alpha * 255f + .5f).toInt() shl 24)

internal inline fun path(build: Path.() -> Unit): Path = Path().apply(build)

/** A path along [points] (x, y, x, y …). */
internal fun outline(vararg points: Float, closed: Boolean = true): Path = path {
    moveTo(points[0], points[1])
    for (i in 2 until points.size step 2) lineTo(points[i], points[i + 1])
    if (closed) close()
}

internal fun Painter.fill(shape: Path, color: Int, shader: Shader? = null) {
    paint.style = Paint.Style.FILL
    paint.color = color
    paint.shader = shader
    canvas.drawPath(shape, paint)
    paint.shader = null
}

internal fun Painter.stroke(shape: Path, width: Float, color: Int, shader: Shader? = null) {
    pencil(width, color)
    paint.shader = shader
    canvas.drawPath(shape, paint)
    paint.shader = null
}

internal fun Painter.line(x1: Float, y1: Float, x2: Float, y2: Float, width: Float, color: Int) {
    pencil(width, color)
    canvas.drawLine(x1, y1, x2, y2, paint)
}

internal fun Painter.ring(x: Float, y: Float, radius: Float, width: Float, color: Int) {
    pencil(width, color)
    canvas.drawCircle(x, y, radius, paint)
}

private fun Painter.pencil(width: Float, color: Int) {
    paint.shader = null
    paint.style = Paint.Style.STROKE
    paint.strokeCap = Paint.Cap.ROUND
    paint.strokeJoin = Paint.Join.ROUND
    paint.strokeWidth = width
    paint.color = color
}

/** From [from] to [to], evenly spread. */
internal fun fall(x1: Float, y1: Float, x2: Float, y2: Float, vararg colors: Int): Shader =
    LinearGradient(x1, y1, x2, y2, colors, null, Shader.TileMode.CLAMP)

/** What [content] paints is seen only inside of [shape], and its edge stays smooth. */
internal inline fun Painter.inside(shape: Path, content: Painter.() -> Unit) {
    canvas.saveLayer(null, null)
    content()
    cutAway(shape)
    canvas.restore()
}

/** Takes away everything outside of [shape]. */
internal fun Painter.cutAway(shape: Path) {
    paint.shader = null
    paint.style = Paint.Style.FILL
    paint.color = Color.BLACK
    paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
    canvas.drawPath(Path(shape).apply { fillType = Path.FillType.INVERSE_WINDING }, paint)
    paint.xfermode = null
}

/** The soft shadow of [shape] on what lies right below it. */
internal fun Painter.shade(shape: Path, soft: Float, alpha: Float, dx: Float = 0f, dy: Float = soft * .6f) {
    paint.shader = null
    paint.style = Paint.Style.FILL
    paint.color = 0xFF0B1026.toInt().seen(alpha)
    paint.maskFilter = BlurMaskFilter(soft, BlurMaskFilter.Blur.NORMAL)
    canvas.save()
    canvas.translate(dx, dy)
    canvas.drawPath(shape, paint)
    canvas.restore()
    paint.maskFilter = null
}

/**
 * A piece of paper of the form [shape], [height] dp high: its [color], a breath of shade towards the bottom, its fibres, what is [on] it,
 * and its edge, bright where light comes from and with its thickness below.
 */
internal fun Painter.paper(shape: Path, height: Float, color: Int, seed: Int, on: Painter.() -> Unit = {}) {
    fill(shape, color)
    inside(shape) {
        fill(shape, Color.BLACK, fall(0f, -height / 2f, 0f, height / 2f, 0x00141830, 0x05141830, 0x12141830))
        fibres(height, seed)
        on()
        // half of each line is cut away with the rest
        stroke(shape, 1.5f, Color.BLACK, fall(0f, -height / 2f, 0f, height / 2f, 0xB3FFFFFF.toInt(), 0x33FFFFFF, 0x2E1A1C2C))
    }
    stroke(shape, .35f, if (colors.dark) 0x26FFFFFF else 0x2E2A2C3C)
}

/** Short fine threads, as one sees them in paper from near. */
private fun Painter.fibres(size: Float, seed: Int) {
    val chance = Random(seed)
    val r = size * .75f
    repeat((size * size / 95f).toInt()) {
        val x = (chance.nextFloat() * 2f - 1f) * r
        val y = (chance.nextFloat() * 2f - 1f) * r
        val a = chance.nextFloat() * 6.28f
        val l = 1.2f + chance.nextFloat() * 2.6f
        val bend = (chance.nextFloat() - .5f) * 1.6f
        val dx = sin(a + 1.57f) * l
        val dy = sin(a) * l
        stroke(path { moveTo(x - dx, y - dy); quadTo(x - dy * bend * .5f, y + dx * bend * .5f, x + dx, y + dy) }, .26f, if (it % 3 == 0) 0x40FFFFFF else 0x17504A3A)
    }
}

/**
 * A line of a pen through [points] (x, y, x, y …): round where they turn, thin where it is set down and lifted, and never quite as
 * wide as before. [lively] 0 is a line along a ruler.
 */
internal fun Painter.draw(vararg points: Float, width: Float, color: Int, closed: Boolean = false, lively: Float = .22f, ends: Float = .55f) {
    val n = points.size / 2
    fun x(i: Int) = points[2 * (if (closed) (i + n) % n else i.coerceIn(0, n - 1))]
    fun y(i: Int) = points[2 * (if (closed) (i + n) % n else i.coerceIn(0, n - 1)) + 1]
    val xs = ArrayList<Float>()
    val ys = ArrayList<Float>()
    val last = if (closed) n else n - 1
    for (i in 0 until last) {
        val steps = ceil(hypot(x(i + 1) - x(i), y(i + 1) - y(i)) / .9f).toInt().coerceIn(1, 60)
        for (k in 0 until steps) {
            val u = k / steps.toFloat()
            xs += curve(x(i - 1), x(i), x(i + 1), x(i + 2), u)
            ys += curve(y(i - 1), y(i), y(i + 1), y(i + 2), u)
        }
    }
    xs += x(last)
    ys += y(last)
    val m = xs.size
    val at = FloatArray(m) { it / max(1f, m - 1f) }
    val phase = points[0] * .7f + points[1]
    val wide = FloatArray(m) {
        val begins = min(1f, ends + it / 7f)
        val stops = min(1f, ends * .7f + (m - 1 - it) / 11f)
        width * (1f + lively * sin(phase + it * .11f) * sin(phase * 1.7f + it * .047f)) * if (closed) 1f else min(begins, stops)
    }
    fill(Writing.Stroke(xs.toFloatArray(), ys.toFloatArray(), wide, at).whole, color)
}

private fun curve(a: Float, b: Float, c: Float, d: Float, u: Float): Float =
    .5f * (2f * b + (c - a) * u + (2f * a - 5f * b + 4f * c - d) * u * u + (3f * b - a - 3f * c + d) * u * u * u)

/** How wide [words] are when they are written with letters of [size]. */
internal fun wide(words: String, size: Float): Float = Writing(words, 0f, 0f, size).end

/** Words by hand, on a line that begins at ([x], [y]), or has its middle there. */
internal fun Painter.words(words: String, x: Float, y: Float, size: Float, color: Int = ink, thick: Float = 1f, centred: Boolean = false) =
    write(Writing(words, if (centred) x - wide(words, size) / 2f else x, y, size, color, thick))
