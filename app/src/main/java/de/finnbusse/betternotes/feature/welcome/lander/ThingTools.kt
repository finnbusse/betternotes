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
import de.finnbusse.betternotes.feature.news.stage.mix
import de.finnbusse.betternotes.feature.news.stage.write
import de.finnbusse.betternotes.feature.welcome.ink.inkOf
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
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

/** A rectangle round the origin with round corners, [inset] smaller on every side. */
internal fun card(width: Float, height: Float, corner: Float, inset: Float = 0f): Path = path {
    addRoundRect(-width / 2f + inset, -height / 2f + inset, width / 2f - inset, height / 2f - inset, corner, corner, Path.Direction.CW)
}

/** [n] points one after the other, each where [at] says for its place in 0..1. */
internal inline fun points(n: Int, at: (Float) -> Pair<Float, Float>): FloatArray {
    val out = FloatArray(2 * n)
    for (i in 0 until n) at(i / (n - 1f)).let { (x, y) -> out[2 * i] = x; out[2 * i + 1] = y }
    return out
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

/** Takes away everything outside of [shape]. An inverse path would do it as well, but Android 12 and older fill the inside of a plain rectangle then. */
internal fun Painter.cutAway(shape: Path) {
    paint.shader = null
    paint.style = Paint.Style.FILL
    paint.color = Color.BLACK
    paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    canvas.saveLayer(null, paint)
    paint.xfermode = null
    canvas.drawPath(shape, paint)
    canvas.restore()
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
    repeat((size * size / 34f).toInt()) {
        val x = (chance.nextFloat() * 2f - 1f) * r
        val y = (chance.nextFloat() * 2f - 1f) * r
        val a = chance.nextFloat() * 6.28f
        val l = .35f + chance.nextFloat() * .75f
        line(x, y, x + cos(a) * l, y + sin(a) * l, .3f, if (it % 3 == 0) 0x38FFFFFF else 0x12504A3A)
    }
}

/**
 * A line of a pen through [points] (x, y, x, y …): round where they turn, and with the character of a nib, that is broad across its
 * slit and fine along it. [lively] 0 is a line along a ruler. It is as thin as [ends] where it is set down and lifted; the way from
 * there to its full width is [run] of the whole line.
 */
internal fun Painter.draw(vararg points: Float, width: Float, color: Int, lively: Float = 1f, ends: Float = .6f, run: Float = .1f) {
    val n = points.size / 2
    fun x(i: Int) = points[2 * i.coerceIn(0, n - 1)]
    fun y(i: Int) = points[2 * i.coerceIn(0, n - 1) + 1]
    val line = ArrayList<FloatArray>()
    for (i in 0 until n - 1) {
        val steps = ceil(hypot(x(i + 1) - x(i), y(i + 1) - y(i)) / .7f).toInt().coerceIn(1, 90)
        for (k in 0 until steps) {
            val u = k / steps.toFloat()
            line += floatArrayOf(curve(x(i - 1), x(i), x(i + 1), x(i + 2), u), curve(y(i - 1), y(i), y(i + 1), y(i + 2), u))
        }
    }
    line += floatArrayOf(x(n - 1), y(n - 1))
    nib(FloatArray(line.size) { line[it][0] }, FloatArray(line.size) { line[it][1] }, color, lively, .7f) { i ->
        val u = i / (line.size - 1f)
        width * mix(ends, 1f, min(1f, min(u, 1f - u) / run))
    }
}

/** A line through ([x], [y]) with the [wide] of a pen at every point, broader and finer as it turns. */
private fun Painter.nib(x: FloatArray, y: FloatArray, color: Int, lively: Float, step: Float, wide: (Int) -> Float) {
    val n = x.size
    val reach = max(1, (2.6f / step).toInt())
    // which way it goes, looked at over a little distance: so its width changes softly
    val widths = FloatArray(n) { i ->
        val a = max(0, i - reach)
        val b = min(n - 1, i + reach)
        val dx = x[b] - x[a]
        val dy = y[b] - y[a]
        val across = abs(dx * NIB_Y - dy * NIB_X) / hypot(dx, dy).coerceAtLeast(1e-3f)
        wide(i) * mix(1f, .70f + .46f * across, lively)
    }
    val even = FloatArray(n) { i ->
        var sum = 0f
        for (k in -reach..reach) sum += widths[(i + k).coerceIn(0, n - 1)]
        sum / (2 * reach + 1)
    }
    fill(Writing.Stroke(x, y, even, FloatArray(n) { it / max(1f, n - 1f) }).whole, color)
    for (i in intArrayOf(0, n - 1)) canvas.drawCircle(x[i], y[i], even[i] / 2f, paint)
}

private fun curve(a: Float, b: Float, c: Float, d: Float, u: Float): Float =
    .5f * (2f * b + (c - a) * u + (2f * a - 5f * b + 4f * c - d) * u * u + (3f * b - a - 3f * c + d) * u * u * u)

/** How wide [words] are when they are written with letters of [size]. */
internal fun wide(words: String, size: Float): Float = Writing(words, 0f, 0f, size).end

/** Words by hand, on a line that begins at ([x], [y]), or has its middle there. */
internal fun Painter.words(words: String, x: Float, y: Float, size: Float, color: Int = ink, thick: Float = 1f, centred: Boolean = false) =
    write(Writing(words, if (centred) x - wide(words, size) / 2f else x, y, size, color, thick))

/**
 * A few large words with a broad nib: the letters of the hand, but even along their line, where one would see from near that they were
 * made for small writing. [y] is their baseline and [x] their middle.
 */
internal fun Painter.large(words: String, x: Float, y: Float, size: Float, color: Int, thick: Float) {
    // broad letters need more room between them
    val apart = size * .035f
    var at = x - (wide(words, size) + apart * (words.length - 1)) / 2f
    for (letter in words) {
        val writing = Writing(letter.toString(), at, y, size)
        at = writing.end + apart
        for (stroke in writing.strokes) {
            if (stroke.x.size < 6) {
                fill(path { addCircle(stroke.x[0], stroke.y[0], size * .052f * thick, Path.Direction.CW) }, color)
            } else {
                nib(even(stroke.x), even(stroke.y), color, 1f, size * .012f) { size * .082f * thick }
            }
        }
    }
}

/** The same line without its small tremble; it begins and ends where it did. */
private fun even(line: FloatArray): FloatArray {
    var from = line
    repeat(6) {
        val to = from.copyOf()
        for (i in 1 until from.size - 1) to[i] = (from[i - 1] + 2f * from[i] + from[i + 1]) / 4f
        from = to
    }
    return from
}

/** Printed letters, sharp and evenly spaced however small they are: their middle is ([x], [y]). */
internal fun Painter.printed(words: String, x: Float, y: Float, size: Float, color: Int, weight: Int = 600) {
    canvas.save()
    canvas.translate(x, y)
    canvas.scale(.05f, .05f)
    text(words, 0f, 0f, size * 20f, color, weight, Paint.Align.CENTER)
    canvas.restore()
}

/** The way the slit of the nib points: up to the right. */
private const val NIB_X = .77f
private const val NIB_Y = -.64f
