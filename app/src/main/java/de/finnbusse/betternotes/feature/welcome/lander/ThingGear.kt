package de.finnbusse.betternotes.feature.welcome.lander

import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.feature.news.stage.Painter
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/** What one writes and draws with. */
internal object ThingGear {
    /** Polished steel, from its upper to its lower edge. */
    private val steel = intArrayOf(0xFF8E95A0.toInt(), 0xFFFDFEFF.toInt(), 0xFFC3C9D2.toInt(), 0xFF6E7580.toInt(), 0xFFA9B0BA.toInt())
    private val steelAt = floatArrayOf(0f, .22f, .48f, .86f, 1f)

    /** Light on something long that lies across: [at] says where from its upper to its lower edge each of [colors] is. */
    private fun across(r: Float, colors: IntArray, at: FloatArray): Shader = LinearGradient(0f, -r, 0f, r, colors, at, Shader.TileMode.CLAMP)

    /** A pencil with six sides and clear lacquer over its wood; its tip is at the left. */
    val pencil = Thing("pencil", 178f, 14f, 41f) {
        val r = 6f
        val from = -61f
        val to = 68f
        val chance = Random(9)
        // three of its sides are seen
        val sides = listOf(floatArrayOf(-r, -3f), floatArrayOf(-3f, 3f), floatArrayOf(3f, r))
        val tones = intArrayOf(0xFFE9BE82.toInt(), 0xFFD29C5A.toInt(), 0xFFA5713A.toInt())
        // the cut wood
        val cone = path { moveTo(from + 3f, -r); lineTo(-80.6f, -1.75f); lineTo(-80.6f, 1.75f); lineTo(from + 3f, r); close() }
        fill(cone, Color.BLACK, across(r, intArrayOf(0xFFFBE9C9.toInt(), 0xFFF3D6A6.toInt(), 0xFFCFA36C.toInt()), floatArrayOf(.1f, .5f, .95f)))
        inside(cone) {
            for (i in -5..5) line(-84f, i * .3f, from + 4f, i * 1.15f + (chance.nextFloat() - .5f) * .6f, .22f, 0x3D8A5A2A)
        }
        // the lead
        val lead = path {
            moveTo(-79.6f, -1.95f); lineTo(-87.4f, -.45f); quadTo(-88.4f, 0f, -87.4f, .45f)
            lineTo(-79.6f, 1.95f); quadTo(-81f, 0f, -79.6f, -1.95f); close()
        }
        fill(lead, Color.BLACK, across(2f, intArrayOf(0xFF8E929C.toInt(), 0xFF4A4C55.toInt(), 0xFF25262C.toInt()), floatArrayOf(.1f, .45f, 1f)))
        // the sides, each cut in a bow where it was sharpened
        sides.forEachIndexed { i, side ->
            val shape = path {
                moveTo(to, side[0]); lineTo(from + if (i == 0) 2.2f else 0f, side[0])
                val deep = if (i == 1) 9f else 6.6f
                quadTo(from - deep, (side[0] + side[1]) / 2f, from + if (i == 2) 2.2f else 0f, side[1])
                lineTo(to, side[1]); close()
            }
            fill(shape, tones[i])
            inside(shape) {
                // its grain
                repeat(if (i == 1) 26 else 12) {
                    val x = from - 4f + chance.nextFloat() * (to - from)
                    val y = side[0] + chance.nextFloat() * (side[1] - side[0])
                    line(x, y, x + 7f + chance.nextFloat() * 24f, y + (chance.nextFloat() - .5f) * .5f, .28f, if (it % 3 == 0) 0x40FFF0D0 else 0x3D6B3F14)
                }
            }
        }
        line(from + 1f, -3f, to, -3f, .3f, 0x73FFF3DC)
        line(from + 1f, 3f, to, 3f, .3f, 0x3D5A3412)
        line(from + 5f, -5.1f, to - 1f, -5.1f, .6f, 0x8CFFFFFF.toInt())
        line(from + 5f, -1.9f, to - 1f, -1.9f, .5f, 0x38FFFFFF)
        // what is stamped on it
        val foil = blue(50.0, 26.0)
        printed(string(R.string.app_name), 27f, 0f, 4.2f, foil)
        printed("HB", 56f, 0f, 4.2f, foil, 700)
        for (x in floatArrayOf(63f, 64.8f)) line(x, -2.6f, x, 2.6f, .5f, foil)
        // the metal round the eraser
        fun cap(a: Float, b: Float, round: Float, colors: IntArray, at: FloatArray) {
            val shape = path { addRoundRect(a, -r - .1f, b, r + .1f, floatArrayOf(0f, 0f, round, round, round, round, 0f, 0f), Path.Direction.CW) }
            fill(shape, Color.BLACK, across(r, colors, at))
        }
        cap(77f, 87.6f, 3.4f, intArrayOf(0xFFF4F1EC.toInt(), 0xFFE2DDD5.toInt(), 0xFFB3ABA0.toInt()), floatArrayOf(.12f, .5f, 1f))
        cap(to - .4f, 78f, 0f, steel, steelAt)
        for (x in floatArrayOf(69.6f, 71f, 75f, 76.4f)) { line(x, -r, x, r, .4f, 0x66404652); line(x + .45f, -r, x + .45f, r, .3f, 0x8CFFFFFF.toInt()) }
    }

    /** A fountain pen of blue resin with its cap put on behind; its nib is at the left. */
    val pen = Thing("pen", 184f, 20f, -38f) {
        val resin = intArrayOf(blue(40.0, 42.0), blue(28.0, 80.0), blue(52.0, 35.0), blue(48.0, 22.0), blue(36.0, 12.0), blue(46.0, 36.0))
        val resinAt = floatArrayOf(0f, .18f, .31f, .58f, .88f, 1f)
        val slit = 0xFF2B303A.toInt()
        // the nib: narrow at its point, with shoulders, and round where it goes into the pen
        val nib = path {
            moveTo(-90f, 0f)
            cubicTo(-86f, -.7f, -81f, -1.7f, -76.5f, -4.2f)
            cubicTo(-73.5f, -5.6f, -69f, -5.2f, -62f, -4.4f)
            lineTo(-62f, 4.4f)
            cubicTo(-69f, 5.2f, -73.5f, 5.6f, -76.5f, 4.2f)
            cubicTo(-81f, 1.7f, -86f, .7f, -90f, 0f)
            close()
        }
        fill(nib, Color.BLACK, across(5.2f, steel, steelAt))
        inside(nib) {
            stroke(path { moveTo(-60f, -3.2f); cubicTo(-70f, -3.9f, -74f, -3.6f, -79f, -1.2f) }, .32f, 0x80596070.toInt())
            stroke(path { moveTo(-60f, 3.2f); cubicTo(-70f, 3.9f, -74f, 3.6f, -79f, 1.2f) }, .32f, 0x80596070.toInt())
            // it is still wet
            fill(path { moveTo(-91f, -3f); lineTo(-82.6f, -3f); quadTo(-80.6f, 0f, -82.6f, 3f); lineTo(-91f, 3f); close() }, ink.seen(.9f))
            line(-86f, -.45f, -83f, -.75f, .3f, 0x80FFFFFF.toInt())
        }
        line(-88f, 0f, -73f, 0f, .38f, slit)
        round(-72.6f, 0f, 2f, 2f, 1f, slit)
        // where the fingers are
        val grip = path {
            moveTo(-65f, -4.7f); quadTo(-54f, -4.5f, -43f, -5.7f); lineTo(-43f, 5.7f)
            quadTo(-54f, 4.5f, -65f, 4.7f); quadTo(-66.4f, 0f, -65f, -4.7f); close()
        }
        val black = intArrayOf(0xFF454B59.toInt(), 0xFFA6AEBF.toInt(), 0xFF262932.toInt(), 0xFF101218.toInt(), 0xFF3A3F4B.toInt())
        fill(grip, Color.BLACK, across(5.7f, black, floatArrayOf(.04f, .24f, .4f, .8f, 1f)))
        fun tube(a: Float, b: Float, r1: Float, r2: Float, colors: IntArray, at: FloatArray) =
            fill(outline(a, -r1, b, -r2, b, r2, a, r1), Color.BLACK, across(maxOf(r1, r2), colors, at))
        tube(-43f, -41.4f, 6f, 6.1f, steel, steelAt)
        tube(-41.4f, 22f, 6.1f, 6.7f, resin, resinAt)
        // the cap
        val cap = path {
            moveTo(22f, -7.9f); lineTo(78f, -7.4f); cubicTo(85.5f, -7f, 89.6f, -4.2f, 89.8f, 0f)
            cubicTo(89.6f, 4.2f, 85.5f, 7f, 78f, 7.4f); lineTo(22f, 7.9f); close()
        }
        fill(cap, Color.BLACK, across(7.9f, resin, resinAt))
        tube(22f, 23.2f, 8.1f, 8.1f, steel, steelAt)
        tube(24.8f, 28.6f, 8f, 8f, steel, steelAt)
        tube(80f, 81.2f, 7.45f, 7.3f, steel, steelAt)
        val holder = path {
            moveTo(80.4f, -3.4f); lineTo(46f, -2.5f); cubicTo(41.6f, -2.7f, 40.8f, -.7f, 42.8f, .2f)
            cubicTo(44.4f, .8f, 46f, .3f, 48f, .1f); lineTo(80.4f, .3f); close()
        }
        shade(holder, .9f, .6f, 0f, 1f)
        fill(holder, Color.BLACK, LinearGradient(0f, -3.4f, 0f, .6f, steel, steelAt, Shader.TileMode.CLAMP))
    }

    /** A set square of clear plastic, one dp to the millimetre: its long side with a scale, its short ones with the degrees. */
    val square = Thing("square", 166f, 88f, -13f) {
        val half = 80f
        val base = 40f
        val top = base - half
        val shape = path {
            moveTo(-half + 2.4f, base); lineTo(half - 2.4f, base); quadTo(half, base, half - 1.8f, base - 1.8f)
            lineTo(1.6f, top + 1.6f); quadTo(0f, top, -1.6f, top + 1.6f)
            lineTo(-half + 1.8f, base - 1.8f); quadTo(-half, base, -half + 2.4f, base); close()
        }
        val dark = colors.dark
        val print = if (dark) 0xFFD6E0FF.toInt() else blue(40.0, 26.0)
        fill(shape, if (dark) 0xFF9DB4EE.toInt().seen(.18f) else 0xFF9DBBFF.toInt().seen(.30f))
        inside(shape) {
            // light that goes through it and light that comes back from it
            fill(outline(-34f, base, -8f, base, 34f, top, 8f, top), if (dark) 0x14FFFFFF else 0x38FFFFFF)
            fill(outline(-1f, base, 5f, base, 47f, top, 41f, top), if (dark) 0x14FFFFFF else 0x38FFFFFF)
            stroke(shape, 4.4f, if (dark) 0x1FFFFFFF else 0x4DFFFFFF)
            stroke(shape, 1.5f, if (dark) 0x8CDDE7FF.toInt() else 0x66405FA8)
            // its left side catches the light
            line(-half, base - 1f, 0f, top - 1f, 1.8f, if (dark) 0xCCFFFFFF.toInt() else 0xE6FFFFFF.toInt())
        }
        // the scale
        for (mm in -70..70) {
            val long = if (mm % 10 == 0) 5.4f else if (mm % 5 == 0) 4.2f else 2.8f
            line(mm.toFloat(), base - .8f, mm.toFloat(), base - .8f - long, if (mm % 10 == 0) .4f else .26f, print.seen(if (mm % 5 == 0) .95f else .8f))
        }
        for (cm in -6..6) printed(abs(cm).toString(), cm * 10f, base - 9f, 4.6f, print)
        // lines along the long side
        for (i in 1..4) (33f - 2.6f * i).let { line(-it, base - 12f - i * 5f, it, base - 12f - i * 5f, .24f, print.seen(.55f)) }
        line(0f, base - 12f, 0f, top + 9f, .35f, print.seen(.9f))
        // the degrees, seen from the middle of the long side
        for (degree in 8..172 step 2) {
            val a = degree * PI.toFloat() / 180f
            val c = cos(a)
            val s = sin(a)
            // so far it is to the short side in this direction
            val far = half / (abs(c) + s)
            val ten = degree % 10 == 0 && degree in 20..160
            val outer = far - 1.8f / (abs(c) + s) * 1.41f
            val inner = outer - if (ten) 5f else 2.8f
            line(c * outer, base - s * outer, c * inner, base - s * inner, if (ten) .4f else .26f, print.seen(if (ten) .95f else .75f))
            if (ten && degree != 90) {
                canvas.save()
                val at = outer - 8.4f
                canvas.translate(c * at, base - s * at)
                canvas.rotate(90f - degree)
                printed(degree.toString(), 0f, 0f, 3.6f, print)
                canvas.restore()
            }
        }
        pencilArc(0f, base, 24f, print.seen(.6f))
        stroke(shape, .3f, if (dark) 0x99E6EDFF.toInt() else 0x80395488.toInt())
    }

    private fun Painter.pencilArc(x: Float, y: Float, radius: Float, color: Int) {
        val box = RectF(x - radius, y - radius, x + radius, y + radius)
        stroke(path { addArc(box, 180f, 180f) }, .3f, color)
    }
}
