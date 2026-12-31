package de.finnbusse.betternotes.feature.welcome.lander

import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.feature.news.stage.Painter
import de.finnbusse.betternotes.feature.news.stage.StageScope
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/** What one writes and draws with. */
internal object ThingGear {
    /** Light on something long that lies across: [at] says where from its upper to its lower edge each of [colors] is. */
    private fun across(r: Float, colors: IntArray, at: FloatArray): Shader = LinearGradient(0f, -r, 0f, r, colors, at, Shader.TileMode.CLAMP)

    /** A pencil with six sides and clear lacquer over its wood; its tip is at the left. */
    val pencil = Thing("pencil", 178f, 14f, -33f) {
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
        fill(path { moveTo(-79.6f, -1.95f); lineTo(-87.4f, -.45f); quadTo(-88.4f, 0f, -87.4f, .45f); lineTo(-79.6f, 1.95f); quadTo(-81f, 0f, -79.6f, -1.95f); close() }, Color.BLACK, across(2f, intArrayOf(0xFF8E929C.toInt(), 0xFF4A4C55.toInt(), 0xFF25262C.toInt()), floatArrayOf(.1f, .45f, 1f)))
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
        text(string(R.string.app_name), 18f, .1f, 4.4f, foil, 600)
        text("HB", 56f, .1f, 4.4f, foil, 700)
        for (x in floatArrayOf(62.6f, 64.2f)) line(x, -2.6f, x, 2.6f, .5f, foil)
        // the metal round the eraser
        fun cap(a: Float, b: Float, colors: IntArray, at: FloatArray, round: Float = 0f) = fill(path { addRoundRect(a, -r - .1f, b, r + .1f, floatArrayOf(0f, 0f, round, round, round, round, 0f, 0f), Path.Direction.CW) }, Color.BLACK, across(r, colors, at))
        cap(77f, 87.6f, intArrayOf(0xFFF4F1EC.toInt(), 0xFFE2DDD5.toInt(), 0xFFB3ABA0.toInt()), floatArrayOf(.12f, .5f, 1f), 3.4f)
        cap(to - .4f, 78f, intArrayOf(0xFF9AA0A9.toInt(), 0xFFFBFCFF.toInt(), 0xFFB9BFC8.toInt(), 0xFF7C828C.toInt(), 0xFF9FA5AF.toInt()), floatArrayOf(0f, .2f, .46f, .86f, 1f))
        for (x in floatArrayOf(69.6f, 71f, 75f, 76.4f)) { line(x, -r, x, r, .4f, 0x66404652); line(x + .45f, -r, x + .45f, r, .3f, 0x8CFFFFFF.toInt()) }
    }

    /** A fountain pen of blue resin with its cap put on behind; its nib is at the left. */
    val pen = Thing("pen", 180f, 22f, 52f) {
        val steel = intArrayOf(0xFF8E95A0.toInt(), 0xFFFDFEFF.toInt(), 0xFFC3C9D2.toInt(), 0xFF6E7580.toInt(), 0xFFA9B0BA.toInt())
        val steelAt = floatArrayOf(0f, .22f, .48f, .86f, 1f)
        val resin = intArrayOf(blue(40.0, 46.0), blue(30.0, 78.0), blue(54.0, 36.0), blue(48.0, 23.0), blue(36.0, 13.0), blue(46.0, 34.0))
        val resinAt = floatArrayOf(0f, .17f, .30f, .58f, .88f, 1f)
        // the nib
        val nib = path {
            moveTo(-88f, 0f)
            cubicTo(-82f, -1.2f, -77f, -4.4f, -70f, -4.7f)
            lineTo(-62f, -4.3f); lineTo(-62f, 4.3f); lineTo(-70f, 4.7f)
            cubicTo(-77f, 4.4f, -82f, 1.2f, -88f, 0f)
            close()
        }
        fill(nib, Color.BLACK, across(4.7f, steel, steelAt))
        line(-87f, 0f, -73.4f, 0f, .45f, 0xFF2B303A.toInt())
        round(-72.6f, 0f, 1.9f, 1.9f, .95f, 0xFF2B303A.toInt())
        stroke(path { moveTo(-68f, -3f); cubicTo(-73f, -3f, -76f, -2.2f, -79.4f, -1.1f) }, .3f, 0x735A616C)
        stroke(path { moveTo(-68f, 3f); cubicTo(-73f, 3f, -76f, 2.2f, -79.4f, 1.1f) }, .3f, 0x735A616C)
        fill(outline(-88.4f, -.35f, -85.4f, -.8f, -85.4f, .8f, -88.4f, .35f), ink)
        // where the fingers are
        fill(path { moveTo(-65f, -4.9f); quadTo(-54f, -5.2f, -44f, -6.8f); lineTo(-44f, 6.8f); quadTo(-54f, 5.2f, -65f, 4.9f); quadTo(-66.2f, 0f, -65f, -4.9f); close() }, Color.BLACK, across(6.6f, intArrayOf(0xFF3A3F4C.toInt(), 0xFF9BA3B4.toInt(), 0xFF23262F.toInt(), 0xFF0E1015.toInt(), 0xFF2B2F39.toInt()), floatArrayOf(.04f, .22f, .4f, .8f, 1f)))
        fun tube(a: Float, b: Float, r1: Float, r2: Float, colors: IntArray, at: FloatArray) =
            fill(outline(a, -r1, b, -r2, b, r2, a, r1), Color.BLACK, across(maxOf(r1, r2), colors, at))
        tube(-44f, -42.2f, 7.1f, 7.3f, steel, steelAt)
        tube(-42.2f, 24f, 7.3f, 7.9f, resin, resinAt)
        // the cap
        fill(path { moveTo(24f, -9.2f); lineTo(74f, -8.8f); cubicTo(83f, -8.4f, 87.5f, -5f, 87.8f, 0f); cubicTo(87.5f, 5f, 83f, 8.4f, 74f, 8.8f); lineTo(24f, 9.2f); close() }, Color.BLACK, across(9.2f, resin, resinAt))
        tube(24f, 25.6f, 9.4f, 9.4f, steel, steelAt)
        tube(27f, 32f, 9.4f, 9.4f, steel, steelAt)
        tube(77.4f, 78.8f, 8.9f, 8.7f, steel, steelAt)
        val holder = path { moveTo(78f, -4.6f); lineTo(44f, -3.4f); cubicTo(39.6f, -3.6f, 38.6f, -1f, 41f, -.2f); cubicTo(43f, .3f, 45f, -.4f, 47f, -.6f); lineTo(78f, -.4f); close() }
        shade(holder, 1f, .55f, 0f, 1.2f)
        fill(holder, Color.BLACK, LinearGradient(0f, -4.6f, 0f, .2f, steel, steelAt, Shader.TileMode.CLAMP))
    }

    /** A set square of clear plastic, one dp to the millimetre: its long side with a scale, its short ones with the degrees. */
    val square = Thing("square", 166f, 88f, 11f) {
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
        fill(shape, if (dark) 0xFF9DB4EE.toInt().seen(.20f) else 0xFF7F9BD6.toInt().seen(.22f))
        inside(shape) {
            // light that goes through it and light that comes back from it
            fill(outline(-34f, base, -8f, base, 34f, top, 8f, top), if (dark) 0x14FFFFFF else 0x38FFFFFF)
            fill(outline(-1f, base, 5f, base, 47f, top, 41f, top), if (dark) 0x14FFFFFF else 0x38FFFFFF)
            stroke(shape, 4.4f, if (dark) 0x1FFFFFFF else 0x4DFFFFFF)
            stroke(shape, 1.5f, if (dark) 0x8CDDE7FF.toInt() else 0x66405FA8)
        }
        stroke(path { moveTo(-half + 3f, base - 2.2f); lineTo(half - 3f, base - 2.2f) }, .01f, print.seen(0f))
        // the scale
        for (mm in -70..70) {
            val long = if (mm % 10 == 0) 5.4f else if (mm % 5 == 0) 4.2f else 2.8f
            line(mm.toFloat(), base - .8f, mm.toFloat(), base - .8f - long, if (mm % 10 == 0) .4f else .26f, print.seen(if (mm % 5 == 0) .95f else .8f))
        }
        for (cm in -6..6) text(abs(cm).toString(), cm * 10f, base - 9f, 4.6f, print, 600, Paint.Align.CENTER)
        // lines along the long side
        for (i in 1..4) line(-34f + i * 0f, base - 12f - i * 5f, 34f, base - 12f - i * 5f, .24f, print.seen(.55f))
        line(0f, base - 12f, 0f, top + 9f, .35f, print.seen(.9f))
        // the degrees, seen from the middle of the long side
        for (degree in 4..176 step 2) {
            val a = degree * PI.toFloat() / 180f
            val c = cos(a)
            val s = sin(a)
            // so far it is to the short side in this direction
            val far = half / (abs(c) + s)
            val ten = degree % 10 == 0
            val outer = far - 1.8f / (abs(c) + s) * 1.41f
            line(c * outer, base - s * outer, c * (outer - if (ten) 5f else 2.8f), base - s * (outer - if (ten) 5f else 2.8f), if (ten) .4f else .26f, print.seen(if (ten) .95f else .75f))
            if (ten && degree in 20..160 && degree != 90) {
                canvas.save()
                val at = outer - 8.4f
                canvas.translate(c * at, base - s * at)
                canvas.rotate(90f - degree)
                text(degree.toString(), 0f, 0f, 3.6f, print, 600, Paint.Align.CENTER)
                canvas.restore()
            }
        }
        pencilArc(0f, base, 24f, print.seen(.6f))
        // the hole it hangs on
        val y = base - 47f
        ring(0f, y, 2.6f, .01f, 0)
        stroke(shape, .3f, if (dark) 0x99E6EDFF.toInt() else 0x80395488.toInt())
        // its upper sides catch the light
        stroke(outline(-half + 3f, base - 3f, 0f, top + 1f, closed = false), .5f, if (dark) 0xB3FFFFFF.toInt() else 0xCCFFFFFF.toInt())
    }

    private fun Painter.pencilArc(x: Float, y: Float, radius: Float, color: Int) {
        val box = RectF(x - radius, y - radius, x + radius, y + radius)
        stroke(path { addArc(box, 180f, 180f) }, .3f, color)
    }
}
