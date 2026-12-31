package de.finnbusse.betternotes.feature.news.tryout

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import androidx.compose.ui.graphics.toArgb
import com.materialkolor.hct.Hct
import com.materialkolor.ktx.toColor
import de.finnbusse.betternotes.core.model.TextFont
import de.finnbusse.betternotes.feature.editor.render.TextFonts
import de.finnbusse.betternotes.feature.news.stage.Pencil
import de.finnbusse.betternotes.feature.news.stage.Pictures
import de.finnbusse.betternotes.feature.news.stage.Pose
import de.finnbusse.betternotes.feature.news.stage.Props
import de.finnbusse.betternotes.feature.news.stage.Show
import de.finnbusse.betternotes.feature.news.stage.Space
import de.finnbusse.betternotes.feature.news.stage.StageColors
import de.finnbusse.betternotes.feature.news.stage.View
import de.finnbusse.betternotes.feature.news.stage.Words
import de.finnbusse.betternotes.feature.news.stage.comma
import de.finnbusse.betternotes.feature.news.stage.mix
import de.finnbusse.betternotes.feature.news.stage.soft
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin

/**
 * What a try-out is drawn with: lines of light over a mist in the colour of the app, seen straight from above. Lengths are those of
 * the films (about 420 points across a phone), the origin is the middle of the room, y goes down. What is no light (bars, numbers,
 * handwriting, the finger of glass) comes from the films themselves, by the [pencil].
 */
internal class Glow(val pictures: Pictures, private val width: Float, private val height: Float, density: Float) {
    /** How many px a length of 1 is. */
    val unit = unitOf(width, height, density)
    val wide = width / unit
    val high = height / unit
    val pencil = Pencil(pictures, Space().apply { look(View().set(0f, 0f, 0f, 1f, 0f, 0f), width / 2f, height / 2f, unit) })
    val comma: Char = pictures[de.finnbusse.betternotes.feature.news.stage.comma]

    // the one colour of the films, as light
    private val hue = Hct.fromInt(pictures.colors.light.ink).hue
    private val halo = tone(hue, 82.0, 44.0)
    val shine = tone(hue, 58.0, 66.0)

    /** Quiet marks and numbers that are written on the ground. */
    val pale: Int = tone(hue, 14.0, 93.0)
    private val mist: Bitmap
    private val shade: Bitmap
    private val gleam: Bitmap
    private val place = Matrix()
    private val image = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val adding = PorterDuffXfermode(PorterDuff.Mode.ADD)
    private val ray = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val fine = Paint(Paint.ANTI_ALIAS_FLAG)
    private val spark = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG).apply { xfermode = adding }

    /** Painted once: the screen draws no gradient of so many colours (see `StageScope.evening`). */
    private val flash = Bitmap.createBitmap(FLASH, FLASH, Bitmap.Config.ARGB_8888).also { px ->
        val r = FLASH / 2f
        val light = RadialGradient(r, r, r, intArrayOf(-0x1, of(shine, .55f), of(halo, .2f), of(halo, 0f)), floatArrayOf(0f, .12f, .42f, 1f), Shader.TileMode.CLAMP)
        Canvas(px).drawCircle(r, r, r, Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply { shader = light })
    }
    private val whole = RectF(-1f, -1f, 1f, 1f)
    private val type = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val pose = Pose()
    lateinit var canvas: Canvas
        private set
    private var life = 0f

    init {
        // how bright the mist is, and how much of the evening is in it
        val smoke = FloatArray(WIDE * HIGH)
        val late = FloatArray(WIDE * HIGH)
        for (i in smoke.indices) smoke(i % WIDE / HIGH.toFloat() * 2.6f, i / WIDE / HIGH.toFloat() * 2.6f) { u, w ->
            smoke[i] = u
            late[i] = w
        }
        // two ramps from the dark into light: the colour of the app, and the evening beside it
        val near = IntArray(STEPS) { (it / (STEPS - 1.0)).let { u -> tone(hue, 30.0 + 52.0 * u, 3.0 + 33.0 * u) } }
        val evening = IntArray(STEPS) { (it / (STEPS - 1.0)).let { u -> tone(hue + 20.0, 34.0 + 22.0 * u, 5.0 + 48.0 * u) } }
        mist = painted { i -> (smoke[i] * (STEPS - 1)).toInt().let { blend(near[it], evening[it], late[i]) } }
        // on paper it is quieter: one light from the right, and the smoke only lies in it
        fun far(i: Int) = hypot(i % WIDE / HIGH.toFloat() - .92f, i / WIDE / HIGH.toFloat() - .42f)
        shade = painted { i -> (255 * (.05f + .66f * soft(far(i), .05f, 1.15f) + .22f * (.45f - smoke[i])).coerceIn(0f, .8f)).toInt() shl 24 }
        gleam = painted { i -> (255 * (.75f * (1f - soft(far(i), 0f, .5f)) + .50f * soft(smoke[i], .25f, .95f)).coerceIn(0f, .9f)).toInt() shl 24 or 0xFFFFFF }
    }

    private inline fun painted(color: (Int) -> Int): Bitmap = Bitmap.createBitmap(IntArray(WIDE * HIGH) { color(it) }, WIDE, HIGH, Bitmap.Config.ARGB_8888)

    /** Draws what [block] draws on [canvas]. */
    inline fun on(canvas: Canvas, block: Glow.() -> Unit) {
        begin(canvas)
        block()
        end()
    }

    fun begin(canvas: Canvas) {
        this.canvas = canvas
        pencil.begin(canvas, pose, -0x1, 1f)
    }

    fun end() = pencil.end()

    /** Only so much of what [block] draws is seen. */
    inline fun faded(alpha: Float, block: () -> Unit) {
        if (alpha <= 0f) return
        if (alpha < 1f) canvas.saveLayerAlpha(-wide / 2f, -high / 2f, wide / 2f, high / 2f, (255 * alpha).toInt()) else canvas.save()
        block()
        canvas.restore()
    }

    // ------------------------------------------------------------------ ground

    /** The mist, as it lies after [life] seconds of moving. */
    fun mist(life: Float) {
        this.life = life
        layer(mist, life * .06f, 1.22f, 1f, null)
        // the same once more, larger and the other way round: so it never only slides
        layer(mist, 2.1f - life * .043f, -1.6f, .30f, adding)
    }

    /** The same mist as light on something bright: folds of [color], [deep] ones, and between them white, [bright]. */
    fun veil(color: Int, deep: Float, bright: Float) {
        image.colorFilter = PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN)
        layer(shade, life * .06f, 1.22f, deep, null)
        image.colorFilter = null
        layer(gleam, life * .06f, 1.22f, bright, null)
    }

    private fun layer(mist: Bitmap, way: Float, size: Float, alpha: Float, mode: PorterDuffXfermode?) {
        val s = maxOf(wide / WIDE, high / HIGH) * abs(size)
        val spareX = (WIDE * s - wide) / 2f
        val spareY = (HIGH * s - high) / 2f
        place.setScale(if (size < 0f) -s else s, s)
        place.postTranslate((if (size < 0f) 1f else -1f) * WIDE * s / 2f + spareX * sin(way * 2.3f), -HIGH * s / 2f + spareY * cos(way * 1.7f))
        image.alpha = (255 * alpha).toInt()
        image.xfermode = mode
        canvas.drawBitmap(mist, place, image)
        image.xfermode = null
    }

    /** Smoke at ([x], [y]): a cloud pushed aside by a cloud that was pushed aside itself. */
    private inline fun smoke(x: Float, y: Float, put: (bright: Float, late: Float) -> Unit) {
        val a = cloud(x, y)
        val b = cloud(x + 5.2f, y + 1.3f)
        val c = cloud(x + 2.4f * a + 1.7f, y + 2.4f * b + 9.2f)
        val d = cloud(x + 2.4f * a + 8.3f, y + 2.4f * b + 2.8f)
        val smoke = cloud(x + 2.2f * c, y + 2.2f * d)
        val u = (.05f + 1.15f * ((smoke - .28f) * 1.7f).coerceAtLeast(0f).pow(1.6f) + .22f * (c - .45f)).coerceIn(0f, 1f)
        put(u, soft(d * .8f + y / 2.6f * .5f, .62f, .96f))
    }

    private fun cloud(x: Float, y: Float) = .5f * noise(x, y) + .28f * noise(2f * x + 3.1f, 2f * y + 7.7f) + .15f * noise(4f * x, 4f * y) + .07f * noise(8f * x, 8f * y)

    /** The fine lines of squared paper, [apart], going through ([x], [y]). */
    fun grid(apart: Float, x: Float = 0f, y: Float = 0f, alpha: Float = .15f, color: Int = pale, width: Float = .9f) {
        fine.style = Paint.Style.STROKE
        fine.strokeWidth = width
        fine.color = of(color, alpha)
        var at = x - floor((x + wide / 2f) / apart) * apart
        while (at < wide / 2f) {
            canvas.drawLine(at, -high / 2f, at, high / 2f, fine)
            at += apart
        }
        at = y - floor((y + high / 2f) / apart) * apart
        while (at < high / 2f) {
            canvas.drawLine(-wide / 2f, at, wide / 2f, at, fine)
            at += apart
        }
    }

    // ------------------------------------------------------------------ light

    /** A line of light through the first [count] of [points] (x, y, x, y …). [power] 0..1 is how brightly it shines. */
    fun light(points: FloatArray, count: Int = points.size / 2, closed: Boolean = false, width: Float = 2.6f, power: Float = 1f) {
        if (count < 1 || power <= 0f) return
        path.rewind()
        path.moveTo(points[0], points[1])
        if (count == 1) path.lineTo(points[0] + .01f, points[1])
        for (i in 1 until count) path.lineTo(points[2 * i], points[2 * i + 1])
        if (closed) path.close()
        light(path, width, power)
    }

    fun light(x1: Float, y1: Float, x2: Float, y2: Float, width: Float = 2f, power: Float = 1f) {
        path.rewind()
        path.moveTo(x1, y1)
        path.lineTo(x2, y2)
        light(path, width, power)
    }

    fun light(line: Path, width: Float, power: Float) {
        ray.xfermode = adding
        stroke(line, width * 8f, halo, .05f * power)
        stroke(line, width * 5.6f, halo, .08f * power)
        stroke(line, width * 3.8f, halo, .13f * power)
        stroke(line, width * 2.5f, shine, .15f * power)
        stroke(line, width * 1.6f, shine, .30f * power)
        ray.xfermode = null
        stroke(line, width, -0x1, (.25f + .75f * power).coerceAtMost(1f) * part(power))
    }

    private fun part(power: Float) = (power * 4f).coerceAtMost(1f)

    private fun stroke(line: Path, width: Float, color: Int, alpha: Float) {
        ray.strokeWidth = width
        ray.color = of(color, alpha)
        canvas.drawPath(line, ray)
    }

    /** What the first [count] of [points] go round, filled with a little light. */
    fun area(points: FloatArray, count: Int = points.size / 2, alpha: Float = .2f) {
        if (count < 3 || alpha <= 0f) return
        path.rewind()
        path.moveTo(points[0], points[1])
        for (i in 1 until count) path.lineTo(points[2 * i], points[2 * i + 1])
        path.close()
        fine.style = Paint.Style.FILL
        fine.xfermode = adding
        fine.color = of(halo, alpha)
        canvas.drawPath(path, fine)
        fine.xfermode = null
    }

    /** Light round one place, [size] far. */
    fun spark(x: Float, y: Float, size: Float, power: Float = 1f) {
        if (power <= 0f || size <= 0f) return
        canvas.save()
        canvas.translate(x, y)
        canvas.scale(size, size)
        spark.alpha = (255 * power.coerceAtMost(1f)).toInt()
        canvas.drawBitmap(flash, null, whole, spark)
        canvas.restore()
    }

    /** A quiet round point where something catches. [size] goes a little over 1 when it springs up. */
    fun catch(x: Float, y: Float, size: Float = 1f, alpha: Float = 1f) {
        if (size <= 0f || alpha <= 0f) return
        spark(x, y, 20f * size, .35f * alpha)
        pencil.ring(x, y, 6f * size, 1.7f, -0x1, alpha)
    }

    // ------------------------------------------------------------------ things

    /** A small dark label of the app with [words], its middle at ([x], [y]). */
    fun label(words: Words, x: Float, y: Float, alpha: Float = 1f, size: Float = 15f) {
        if (alpha <= 0f) return
        if (type.typeface == null) {
            type.typeface = TextFonts.typeface(TextFont.SANS)
            type.fontVariationSettings = "'wght' 550"
        }
        type.textSize = size
        val w = type.measureText(words.signs, 0, words.length) + size * 1.7f
        val h = size * 2.05f
        val colors = pictures.colors
        for (i in 1..4) pencil.rect(x, y + 1f + i, w + 2.4f * i, h + 2.4f * i, h / 2f + 1.2f * i, 0xFF060816.toInt(), .055f * alpha)
        pencil.rect(x, y, w + 1.2f, h + 1.2f, h / 2f, if (colors.dark) -0x1 else colors.quiet, .18f * alpha)
        pencil.rect(x, y, w, h, h / 2f, colors.floating, alpha)
        pencil.label(words, x, y, size, colors.text, alpha)
    }

    /** The finger of the films: [here] 0..1 how far it has come, [press] how firmly it lies, [since] the seconds since it touched. */
    fun finger(x: Float, y: Float, here: Float, press: Float, since: Float) {
        if (here <= 0f) return
        val away = 1f - here
        val fx = x + 60f * away
        val fy = y + 70f * away
        val high = 1f + .5f * away - .13f * press
        pencil.disc(fx + 5f * (2f - press), fy + 8f * (2f - press), 19f * high, 0xFF05060F.toInt(), .13f * here)
        pencil.disc(fx + 3f * (2f - press), fy + 5f * (2f - press), 17f * high, 0xFF05060F.toInt(), .16f * here)
        pencil.picture(Props.fingertip, fx, fy, high, 0f, here)
        if (since in 0f..RIPPLE) {
            val u = since / RIPPLE
            pencil.ring(x, y, 20f + 34f * u, 3f * (1f - u) + .5f, pictures.colors.light.pale, 1f - u)
        }
    }

    private fun of(color: Int, alpha: Float): Int = color and 0xFFFFFF or ((255 * alpha.coerceIn(0f, 1f)).toInt() shl 24)

    companion object {
        private const val FLASH = 192

        /** The ground before the mist has been painted. */
        fun ground(colors: StageColors): Int = tone(Hct.fromInt(colors.light.ink).hue, 44.0, 9.0)

        /** How many px a length of 1 is in a room of [width] x [height] px. */
        fun unitOf(width: Float, height: Float, density: Float): Float = Show.unitOf(width / density, height / density) * density

        private const val WIDE = 216
        private const val HIGH = 180
        private const val STEPS = 96
        private const val RIPPLE = .55f

        private fun tone(hue: Double, chroma: Double, tone: Double): Int = Hct.from((hue + 360.0) % 360.0, chroma, tone).toColor().toArgb()

        fun blend(a: Int, b: Int, u: Float): Int {
            fun part(shift: Int) = mix((a shr shift and 0xFF).toFloat(), (b shr shift and 0xFF).toFloat(), u).toInt() shl shift
            return 0xFF shl 24 or part(16) or part(8) or part(0)
        }

        private fun noise(x: Float, y: Float): Float {
            val i = floor(x).toInt()
            val j = floor(y).toInt()
            val u = soft(x - i, 0f, 1f)
            val v = soft(y - j, 0f, 1f)
            return mix(mix(grain(i, j), grain(i + 1, j), u), mix(grain(i, j + 1), grain(i + 1, j + 1), u), v)
        }

        private fun grain(i: Int, j: Int): Float {
            var n = i * 374761393 + j * 668265263 + 97
            n = (n xor (n ushr 13)) * 1274126177
            return ((n xor (n ushr 16)) and 0xFFFF) / 65535f
        }
    }
}
