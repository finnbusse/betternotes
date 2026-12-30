package de.finnbusse.betternotes.feature.news.stage

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import androidx.compose.ui.graphics.toArgb
import com.materialkolor.hct.Hct
import com.materialkolor.ktx.toColor
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sin

/**
 * The one colour of the films: that of the [accent] of the app. The ground below the pages, the evening that falls over the paper away
 * from the lamp, the ink of a second colour, pen and finger all have its hue. An accent without a colour of its own gives a blue one.
 */
internal class Light(accent: Int) {
    private val hue = Hct.fromInt(accent).let { if (it.chroma < NO_COLOUR) BLUE else it.hue }

    /** A coloured ink that is read on white paper, … */
    val ink: Int = evening(74.0, 38.0)

    /** … and its paler sister, for a caret on a dark bar and the ring of the finger. */
    val pale: Int = tone(26.0, 86.0)

    /** What lies over the paper away from the lamp: near it a blue hour, further on the evening. */
    val dusk: Int = evening(30.0, 34.0)
    val night: Int = evening(33.0, 19.0)

    /** The colour of shadows. */
    val shadow: Int = evening(26.0, 6.0)

    /** The lines that are printed on paper. */
    val ruling: Int = evening(46.0, 34.0)

    /** The ground from its folds in the dark to where light falls on them. */
    val ground: IntArray = IntArray(GROUND) { val u = it / (GROUND - 1.0); evening(20.0 + 62.0 * u, 3.0 + 30.0 * u) }

    /** The barrel of the pen, from its bright edge to its dark one. */
    val barrel: IntArray = intArrayOf(tone(28.0, 80.0), tone(34.0, 62.0), tone(38.0, 32.0), tone(40.0, 16.0), tone(32.0, 11.0), tone(36.0, 28.0))

    /** A drop of glass, from where the light comes in to its rim. */
    val glass: IntArray = intArrayOf(tone(6.0, 96.0), tone(20.0, 87.0), tone(38.0, 71.0))

    private fun tone(chroma: Double, tone: Double): Int = Hct.from(hue, chroma, tone).toColor().toArgb()

    /** The darker, the more a blue has to lean towards violet to look the same, and evening light does so anyway. */
    private fun evening(chroma: Double, tone: Double): Int = Hct.from((hue + LATER) % 360.0, chroma, tone).toColor().toArgb()

    private companion object {
        const val NO_COLOUR = 9.0
        const val BLUE = 272.0
        const val LATER = 8.0
        const val GROUND = 64
    }
}

/**
 * What lies far below the pages: a dark cloth in soft folds, on which a little light falls. It is painted once and then only moved, a
 * little with the camera, as what is far away does.
 */
internal class Cloth(light: Light) {
    private val folds: Bitmap = Bitmap.createBitmap(paint(light.ground), WIDE, HIGH, Bitmap.Config.ARGB_8888)
    private val place = Matrix()
    private val brush = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)

    /** Fills [width] x [height]; [x] and [y] say how far the camera has gone, [life] is the time (s). */
    fun draw(canvas: Canvas, width: Float, height: Float, x: Float, y: Float, life: Float) {
        val s = maxOf(width / WIDE, height / HIGH) * ROOM
        val spareX = (WIDE * s - width) / 2f
        val spareY = (HIGH * s - height) / 2f
        val dx = (.6f * sin(x) + .3f * sin(life * .11f)).coerceIn(-1f, 1f) * spareX
        val dy = (.6f * sin(y) + .3f * cos(life * .09f)).coerceIn(-1f, 1f) * spareY
        place.setScale(s, s)
        place.postTranslate(dx - spareX, dy - spareY)
        canvas.drawBitmap(folds, place, brush)
    }

    private fun paint(tones: IntArray): IntArray {
        // the height of the cloth: broad waves that push one another aside
        val height = FloatArray((WIDE + 1) * (HIGH + 1)) {
            val x = (it % (WIDE + 1)) / WIDE.toFloat() * 3.1f
            val y = (it / (WIDE + 1)) / HIGH.toFloat() * 2.7f
            val a = noise(x + 1.7f, y + 9.2f)
            val b = noise(x * .8f + 5.3f, y * .8f + 2.8f)
            noise(x + 2.4f * a, y * .7f + 2.1f * b) + .35f * noise(2f * x + 3f * b, 1.6f * y + 2f * a)
        }
        return IntArray(WIDE * HIGH) {
            val x = it % WIDE
            val y = it / WIDE
            val i = y * (WIDE + 1) + x
            val right = (height[i + 1] - height[i]) * 24f
            val down = (height[i + WIDE + 1] - height[i]) * 24f
            val lies = 1f / kotlin.math.sqrt(1f + right * right + down * down)
            val lit = ((right * .5f + down * .6f + .46f) * lies).coerceIn(0f, 1f)
            val shine = ((right * .42f + down * .5f + .86f) * lies).coerceIn(0f, 1f).pow(22)
            val u = (.10f + .85f * lit.pow(1.7f) + .50f * (height[i] - .55f) + .30f * shine).coerceIn(0f, 1f)
            tones[(u * (tones.size - 1)).toInt()]
        }
    }

    private fun noise(x: Float, y: Float): Float {
        val i = floor(x).toInt()
        val j = floor(y).toInt()
        val u = ease(x - i)
        val v = ease(y - j)
        return mix(mix(grain(i, j), grain(i + 1, j), u), mix(grain(i, j + 1), grain(i + 1, j + 1), u), v)
    }

    private fun ease(u: Float) = .5f - .5f * cos(PI.toFloat() * u)

    private fun grain(i: Int, j: Int): Float {
        var n = i * 374761393 + j * 668265263
        n = (n xor (n ushr 13)) * 1274126177
        return ((n xor (n ushr 16)) and 0xFFFF) / 65535f
    }

    private companion object {
        const val WIDE = 144
        const val HIGH = 128

        /** So much larger than the stage it is. */
        const val ROOM = 1.25f
    }
}
