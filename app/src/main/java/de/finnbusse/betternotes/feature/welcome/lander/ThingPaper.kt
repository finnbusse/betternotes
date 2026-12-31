package de.finnbusse.betternotes.feature.welcome.lander

import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.feature.news.stage.Painter
import de.finnbusse.betternotes.feature.news.stage.StageScope
import de.finnbusse.betternotes.feature.news.stage.mix
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/** What is made of paper. */
internal object ThingPaper {
    /** A notebook bound in blue cloth, with a label, an elastic band and a ribbon between its pages. */
    val notebook = Thing("notebook", 106f, 148f, -9f) {
        val w = 49f
        val h = 66f
        canvas.translate(-1.2f, -4.2f)
        fun cover(dx: Float, dy: Float) = path {
            addRoundRect(-w + dx, -h + dy, w + dx, h + dy, floatArrayOf(3f, 3f, 8f, 8f, 8f, 8f, 3f, 3f), Path.Direction.CW)
        }
        // the ribbon hangs out below
        val ribbon = outline(-21f, h - 6f, -17f, h - 6f, -15.6f, h + 11f, -17.8f, h + 8.6f, -20.2f, h + 10.6f)
        fill(ribbon, blue(52.0, 58.0))
        // the back, the pages, the front
        fill(cover(2.4f, 3.4f), blue(34.0, 15.0))
        fill(path { addRoundRect(-w + 1f, -h + 3f, w + 1.2f, h + 2f, 7f, 7f, Path.Direction.CW) }, 0xFFE9E4D8.toInt())
        for (i in 0 until 3) stroke(
            path { moveTo(-w + 4f, h + .1f + i * .62f); lineTo(w - 7f + i * .2f, h + .1f + i * .62f); quadTo(w + .3f + i * .3f, h + .1f + i * .6f, w + .3f + i * .3f, h - 7f); lineTo(w + .3f + i * .3f, -h + 9f) },
            .22f, 0x70635B48,
        )
        val front = cover(0f, 0f)
        val cloth = blue(46.0, 31.0)
        fill(front, cloth)
        inside(front) {
            fill(front, Color.BLACK, fall(-w, -h, w, h, 0x1FFFFFFF, 0x00FFFFFF, 0x2E000010))
            weave(w, h)
            // the back of the book in darker cloth, and the groove where the cover turns
            fill(outline(-w, -h, -w + 13f, -h, -w + 13f, h, -w, h), blue(34.0, 20.0).seen(.72f))
            fill(outline(-w, -h, -w + 5f, -h, -w + 5f, h, -w, h), Color.BLACK, fall(-w, 0f, -w + 5f, 0f, 0x38FFFFFF, 0x00FFFFFF))
            line(-w + 13.2f, -h, -w + 13.2f, h, .7f, 0x66000014)
            line(-w + 14f, -h, -w + 14f, h, .5f, 0x3DFFFFFF)
            stroke(front, 1.6f, Color.BLACK, fall(0f, -h, 0f, h, 0x80C9D6FF.toInt(), 0x24C9D6FF, 0x55000014))
        }
        canvas.save()
        canvas.translate(2f, -24f)
        canvas.rotate(-1.1f)
        label(string(R.string.subject_ideas), 54f, 34f)
        canvas.restore()
        // the band goes round both covers
        val band = path { addRect(35f, -h - .7f, 39.6f, h + 3.9f, Path.Direction.CW) }
        inside(cover(0f, 0f)) { shade(band, 1.6f, .5f, 1.2f, 0f) }
        fill(band, blue(60.0, 50.0), fall(35f, 0f, 39.6f, 0f, blue(58.0, 60.0), blue(62.0, 50.0), blue(58.0, 40.0)))
        for (i in 1..4) line(35f + i * .92f, -h, 35f + i * .92f, h + 3f, .16f, 0x40000030)
    }

    /** Threads across and along, each a little lighter or darker than the one before. */
    private fun Painter.weave(w: Float, h: Float) {
        val chance = Random(4)
        var y = -h
        while (y < h) {
            line(-w, y, w, y, .34f, if (chance.nextInt(5) == 0) 0x1EFFFFFF else 0x10FFFFFF)
            y += .95f
        }
        var x = -w
        while (x < w) {
            line(x, -h, x, h, .3f, if (chance.nextInt(5) == 0) 0x2A000018 else 0x18000018)
            x += .95f
        }
    }

    /** A label for a notebook with [title] on its line, its middle at the origin. */
    private fun Painter.label(title: String, width: Float, height: Float) {
        val shape = path { addRoundRect(-width / 2f, -height / 2f, width / 2f, height / 2f, 3f, 3f, Path.Direction.CW) }
        shade(shape, 1.1f, .42f)
        paper(shape, height, if (colors.dark) 0xFFF3F0E8.toInt() else 0xFFFBF9F3.toInt(), 11) {
            stroke(path { addRoundRect(-width / 2f + 2.2f, -height / 2f + 2.2f, width / 2f - 2.2f, height / 2f - 2.2f, 1.8f, 1.8f, Path.Direction.CW) }, .75f, blue(50.0, 42.0))
            stroke(path { addRoundRect(-width / 2f + 3.6f, -height / 2f + 3.6f, width / 2f - 3.6f, height / 2f - 3.6f, 1f, 1f, Path.Direction.CW) }, .25f, blue(50.0, 42.0))
            line(-width / 2f + 7f, 7.6f, width / 2f - 7f, 7.6f, .3f, blue(24.0, 60.0))
        }
        val size = min(23f, 42f / wide(title, 1f))
        words(title, 0f, 5.6f, size, thick = 1.15f, centred = true)
    }

    /** A squared sheet, torn off its spiral, with a parabola. */
    val sheet = Thing("sheet", 118f, 130f, 7f) {
        val w = 57.5f
        val h = 63.5f
        val chance = Random(21)
        fun rough(size: Float) = (chance.nextFloat() - .5f) * size
        val shape = path {
            moveTo(-w, -h + 3f)
            val holes = 13
            val step = 2f * w / holes
            for (i in 0 until holes) {
                val x = -w + step * (i + .5f)
                lineTo(x - 2.9f + rough(.5f), -h + .8f + rough(1.3f))
                lineTo(x - 1.5f + rough(.7f), -h + 1.7f + rough(1.2f))
                // a hole of the spiral, torn open to the top
                quadTo(x - 2.3f, -h + 5.8f, x, -h + 6f)
                quadTo(x + 2.3f, -h + 5.8f, x + 1.4f + rough(.6f), -h + 1.9f + rough(1.2f))
                lineTo(x + 2.8f + rough(.5f), -h + .9f + rough(1.5f))
                lineTo(x + 3.7f, -h + 1.8f + rough(1.3f))
            }
            lineTo(w, -h + 2.4f)
            lineTo(w, h - 11f)
            lineTo(w - 11f, h)
            lineTo(-w, h)
            close()
        }
        val square = 6.6f
        val x0 = -13f
        val y0 = 25f
        paper(shape, 2 * h, white, 2) {
            var at = x0 - 20 * square
            while (at < w) { line(at, -h, at, h, .32f, blue(26.0, 66.0).seen(.62f)); at += square }
            at = y0 - 20 * square
            while (at < h) { line(-w, at, w, at, .32f, blue(26.0, 66.0).seen(.62f)); at += square }
            // the axes along a ruler, the curve by hand
            val unit = 2 * square
            line(x0 - 40f, y0, x0 + 52f, y0, .95f, GRAPHITE)
            line(x0, y0 + 34f, x0, y0 - 56f, .95f, GRAPHITE)
            arrow(x0 + 52f, y0, 1f, 0f)
            arrow(x0, y0 - 56f, 0f, -1f)
            for (i in -2..3) if (i != 0) line(x0 + i * unit, y0 - 1.5f, x0 + i * unit, y0 + 1.5f, .7f, GRAPHITE)
            for (i in -2..3) if (i != 0) line(x0 - 1.5f, y0 - i * unit, x0 + 1.5f, y0 - i * unit, .7f, GRAPHITE)
            words("x", x0 + 47f, y0 + 9.5f, 12f, GRAPHITE)
            words("y", x0 + 4f, y0 - 50f, 12f, GRAPHITE)
            words("1", x0 + unit - 2.2f, y0 + 9.5f, 9.5f, GRAPHITE)
            words("1", x0 - 6.4f, y0 - unit + 3.2f, 9.5f, GRAPHITE)
            draw(
                *FloatArray(2 * 25) { val u = -2.42f + 4.84f * (it / 2) / 24f; if (it % 2 == 0) x0 + u * unit else y0 - (u * u - 2f) * unit },
                width = 1.9f, color = ink, lively = .16f,
            )
            words("f(x) = x² - 2", x0 + 14f, y0 - 40f, 14.5f, thick = 1.1f)
            draw(x0 + 14.5f, y0 - 35.6f, x0 + 36f, y0 - 36.6f, x0 + 60f, y0 - 36f, width = .8f, color = ink)
        }
        ear(w, h, 11f)
    }

    private fun Painter.arrow(x: Float, y: Float, dx: Float, dy: Float) {
        for (s in intArrayOf(-1, 1)) line(x, y, x - dx * 4f - dy * 2f * s, y - dy * 4f + dx * 2f * s, .95f, GRAPHITE)
    }

    /** The lower right corner of a sheet is turned over by [size]. */
    private fun Painter.ear(w: Float, h: Float, size: Float) {
        val fold = path { moveTo(w, h - size); quadTo(w - size * .55f, h - size * .86f, w - size * .96f, h - size * .94f); quadTo(w - size * .88f, h - size * .5f, w - size, h); close() }
        shade(fold, 1.4f, .28f, -.7f, -.2f)
        fill(fold, Color.BLACK, fall(w - size, h - size, w - size * .4f, h - size * .4f, StageScope.between(white, Color.BLACK, .02f), StageScope.between(white, Color.BLACK, .13f)))
        stroke(fold, .3f, 0x3D2A2C3C)
    }

    /** A yellow note that has stuck somewhere: its lower corner has come loose. */
    val note = Thing("note", 90f, 90f, 5f) {
        val r = 43f
        val shape = path {
            moveTo(-r, -r); lineTo(r, -r)
            cubicTo(r + .3f, -10f, r + .5f, 12f, r - .2f, 24f)
            quadTo(r - 1.2f, 33f, r - 5.4f, 37.2f)
            quadTo(28f, r - .6f, 12f, r)
            lineTo(-r + .4f, r)
            close()
        }
        val yellow = if (colors.dark) 0xFFF3D25B.toInt() else 0xFFFADC64.toInt()
        // the loose corner throws its shadow a little away from itself
        shade(outline(6f, 40f, 40f, 12f, 41.5f, 40.5f), 2.2f, .30f, .6f, 1.4f)
        fill(shape, yellow)
        inside(shape) {
            // where it sticks
            fill(outline(-r, -r, r, -r, r, -r + 17f, -r, -r + 17f), Color.BLACK, fall(0f, -r, 0f, -r + 17f, 0x20804A00, 0x0C804A00))
            fill(shape, Color.BLACK, fall(0f, -r, 0f, r, 0x00A86A00, 0x00A86A00, 0x16A86A00))
            // the corner bends up into the light and then away from it
            val loose = outline(-14f, 46f, 46f, -14f, 48f, 48f)
            paint.shader = android.graphics.LinearGradient(
                15f, 15f, 38f, 38f, intArrayOf(0x00FFFFFF, 0x1F9A5A00, 0x5CFFFFFF, 0x26FFFFFF, 0x339A5A00), floatArrayOf(0f, .26f, .6f, .78f, 1f), android.graphics.Shader.TileMode.CLAMP,
            )
            paint.style = Paint.Style.FILL
            paint.color = Color.BLACK
            canvas.drawPath(loose, paint)
            paint.shader = null
            stroke(shape, 1.1f, Color.BLACK, fall(0f, -r, 0f, r, 0x8CFFFFFF.toInt(), 0x33FFFFFF, 0x3D7A4A00))
        }
        val lines = string(R.string.welcome_thing_note).split(' ')
        val size = min(25f, 70f / lines.maxOf { wide(it, 1f) })
        val apart = size * .98f
        val top = -(lines.size - 1) * apart / 2f + size * .22f - 1f
        canvas.save()
        canvas.rotate(-4f)
        lines.forEachIndexed { i, line -> words(line, -34f + i * 1.5f, top + i * apart, size, thick = 1.2f) }
        val y = top + (lines.size - 1) * apart + size * .42f
        draw(-31f, y + .8f, -10f, y - .6f, 14f, y - .2f, 30f, y - 1.8f, width = 1.5f, color = ink)
        canvas.restore()
    }

    /** An instant photograph of a lake, painted with thinned ink. */
    val photo = Thing("photo", 96f, 114f, 8f) {
        val w = 46f
        val h = 55f
        paper(path { addRoundRect(-w, -h, w, h, 1.6f, 1.6f, Path.Direction.CW) }, 2 * h, white, 5)
        val field = path { addRect(-39.5f, -48f, 39.5f, 29f, Path.Direction.CW) }
        canvas.save()
        canvas.translate(0f, -9.5f)
        val view = path { addRect(-39.5f, -38.5f, 39.5f, 38.5f, Path.Direction.CW) }
        inside(view) { lake() }
        canvas.restore()
        inside(field) {
            // the picture lies a little deeper than its frame, and shines
            stroke(field, 1.3f, Color.BLACK, fall(0f, -48f, 0f, 29f, 0x5C0A1030, 0x1F0A1030, 0x4DFFFFFF))
            fill(outline(-2f, -48f, 21f, -48f, -21f, 29f, -44f, 29f), 0x12FFFFFF)
            fill(outline(25f, -48f, 31f, -48f, -11f, 29f, -17f, 29f), 0x12FFFFFF)
        }
        canvas.save()
        canvas.rotate(-3f)
        words(string(R.string.welcome_thing_wow), 0f, 47f, 21f, thick = 1.15f, centred = true)
        canvas.restore()
    }

    /** Mountains behind a lake in five washes of the same ink, 79 x 77 round the origin. */
    private fun Painter.lake() {
        fun wash(chroma: Double, tone: Double) = blue(chroma, tone)
        val shore = 11f
        fill(outline(-40f, -39f, 40f, -39f, 40f, 39f, -40f, 39f), Color.BLACK, fall(0f, -39f, 0f, shore, wash(26.0, 82.0), wash(10.0, 95.0)))
        round(15f, -19f, 13f, 13f, 6.5f, 0xFFFFFDF6.toInt())
        ring(15f, -19f, 8.6f, .5f, 0x55FFFFFF)
        fun range(color: Int, vararg p: Float) = fill(outline(-41f, shore, *p, 41f, shore), color)
        range(wash(24.0, 78.0), -41f, -8f, -30f, -14f, -22f, -10f, -9f, -21f, 1f, -12f, 9f, -15f, 20f, -5f, 31f, -10f, 41f, -5f)
        range(wash(40.0, 60.0), -41f, -1f, -33f, -5f, -26f, -2f, -14f, -12f, -5f, -3f, 3f, 0f, 14f, -7f, 24f, 1f, 33f, -2f, 41f, 3f)
        // snow on the middle one
        fill(outline(-14f, -12f, -9.4f, -7.4f, -11.6f, -7.8f, -13f, -5.6f, -15f, -8f, -17.6f, -6.4f, -18.4f, -8.3f), 0xDDFFFFFF.toInt())
        range(wash(52.0, 40.0), -41f, 4f, -31f, 2f, -20f, 6f, -8f, 5f, 2f, 8f, 13f, 6.5f, 25f, 4f, 34f, 6f, 41f, 5f)
        // the water: the same tones upside down, paler, with a few strokes of light
        fill(outline(-41f, shore, 41f, shore, 41f, 39f, -41f, 39f), Color.BLACK, fall(0f, shore, 0f, 39f, wash(38.0, 66.0), wash(30.0, 80.0)))
        fill(outline(-41f, shore, 41f, shore, 41f, 14f, 25f, 15.6f, 13f, 13.8f, -8f, 15f, -20f, 14f, -31f, 16.6f, -41f, 15.4f), wash(50.0, 44.0).seen(.6f))
        for ((x, y, l) in listOf(Triple(15f, 15.5f, 8f), Triple(14f, 18.4f, 12f), Triple(16f, 21.4f, 7f), Triple(13.6f, 24.6f, 10f), Triple(15.6f, 28f, 5f), Triple(-22f, 22f, 7f), Triple(-15f, 26.5f, 11f), Triple(-27f, 31f, 8f)))
            line(x - l / 2f, y, x + l / 2f, y + .1f, .8f, 0xCCFFFFFF.toInt())
        // firs on the near shore, with the pure ink
        val near = wash(34.0, 16.0)
        fill(path { moveTo(-41f, 39f); lineTo(-41f, 25f); quadTo(-30f, 25f, -19f, 32f); quadTo(-9f, 36.5f, 3f, 39f); close() }, near)
        fir(-32f, 28f, 27f, near)
        fir(-23.6f, 31.5f, 20f, near)
        fir(-38.5f, 28f, 19f, near)
    }

    private fun Painter.fir(x: Float, y: Float, height: Float, color: Int) {
        line(x, y, x, y - height, .8f, color)
        val rows = 7
        for (i in 0 until rows) {
            val at = y - height * .12f - height * .82f * i / rows
            val half = height * .24f * (1f - i / (rows + .6f))
            fill(path { moveTo(x, at - height * .17f); quadTo(x + half * .4f, at - height * .03f, x + half, at); quadTo(x, at - height * .035f, x - half, at); quadTo(x - half * .4f, at - height * .03f, x, at - height * .17f); close() }, color)
        }
    }

    /** A test that went well, held by a paper clip. */
    val test = Thing("test", 110f, 148f, -6f) {
        val w = 53f
        val h = 69f
        canvas.translate(0f, 3f)
        val shape = outline(-w, -h, w, -h, w, h, -w, h)
        paper(shape, 2 * h, white, 8) {
            var y = -h + 27f
            while (y < h) { line(-w, y, w, y, .32f, blue(26.0, 62.0).seen(.6f)); y += 10.4f }
            line(w - 17f, -h, w - 17f, h, .4f, 0x80D5352B.toInt())
        }
        val left = -w + 8f
        fun row(i: Int) = -h + 27f + 10.4f * i - .6f
        words(string(R.string.subject_maths), left + 11f, row(0), 17f, GRAPHITE, 1.1f)
        val rows = listOf(string(R.string.welcome_thing_formula), "3² + 4² = c²", "c = 5", string(R.string.welcome_thing_energy))
        rows.forEachIndexed { i, line -> words("${i + 1})  $line".takeIf { i == 0 || i == 3 }?.replace("4)", "2)") ?: line, if (i == 0 || i == 3) left else left + 12.6f, row(5 + i + if (i == 3) 1 else 0), 12.6f) }
        // the red pen
        val grade = string(R.string.welcome_thing_grade)
        val size = min(44f, 44f / wide(grade, 1f))
        canvas.save()
        canvas.rotate(-7f, 22f, -36f)
        words(grade, 22f, -28f, size, RED, 1.3f, centred = true)
        draw(-1f, -21f, 14f, -23f, 30f, -22.5f, 46f, -25f, 30f, -20.5f, 8f, -17.6f, width = 1.7f, color = RED)
        canvas.restore()
        check(w - 13f, row(5) - 1f, 1f)
        check(w - 12f, row(7) - 1f, .92f)
        check(w - 13.4f, row(9) - 1f, 1.06f)
        canvas.save()
        canvas.translate(-w + 13f, -h + 7f)
        canvas.rotate(3f)
        clip()
        canvas.restore()
    }

    private fun Painter.check(x: Float, y: Float, size: Float) =
        draw(x - 3f * size, y - 3f * size, x - .6f * size, y + .4f * size, x + 3.4f * size, y - 6.4f * size, x + 8f * size, y - 11.4f * size, width = 1.6f * size, color = RED, lively = .1f)

    /** A paper clip of steel wire: what lies behind the sheet is not seen. */
    private fun Painter.clip() {
        val wire = path {
            moveTo(-3.2f, -7f); lineTo(-3.2f, 9f)
            arcTo(RectF(-3.2f, 5.8f, 3.2f, 12.2f), 180f, -180f)
            lineTo(3.2f, -8.4f)
            arcTo(RectF(-5f, -12.5f, 3.2f, -4.3f), 0f, -90f)
        }
        shade(path { addPath(wire); }, .1f, 0f)
        for ((dx, width, color) in listOf(Triple(.5f, 1.5f, 0x380B1026), Triple(0f, 1.45f, 0xFF71767F.toInt()), Triple(-.12f, .95f, 0xFFB4BAC3.toInt()), Triple(-.26f, .35f, 0xFFF7FAFF.toInt()))) {
            canvas.save()
            canvas.translate(dx, if (dx > .4f) .7f else dx)
            stroke(wire, width, color)
            canvas.restore()
        }
    }

    /** A paper aeroplane folded from a page of a writing pad; one still reads what was on it. */
    val plane = Thing("plane", 128f, 84f, -10f) {
        val turn = .34f
        val lift = .5f
        fun p(x: Float, y: Float, z: Float): FloatArray {
            val a = x * cos(turn) - y * sin(turn)
            val b = x * sin(turn) + y * cos(turn)
            return floatArrayOf(a - 2f, -(b * sin(lift) + z * cos(lift)) + 6f)
        }
        val nose = p(64f, 0f, 0f)
        val keel = p(-50f, 0f, -21f)
        val farRoot = p(-52f, 2f, 2f)
        val nearRoot = p(-52f, -2f, 2f)
        val farTip = p(-56f, 46f, 9f)
        val nearTip = p(-56f, -46f, 9f)
        fun three(a: FloatArray, b: FloatArray, c: FloatArray) = outline(a[0], a[1], b[0], b[1], c[0], c[1])
        fun between(a: FloatArray, b: FloatArray, u: Float) = floatArrayOf(mix(a[0], b[0], u), mix(a[1], b[1], u))
        fun facet(a: FloatArray, b: FloatArray, c: FloatArray, dark: Float, skew: Float = 1f, on: Painter.() -> Unit = {}) {
            val shape = three(a, b, c)
            fill(shape, StageScope.between(white, 0xFF27304F.toInt(), dark))
            inside(shape) {
                for (i in 1..15) {
                    val u = i / 14.2f
                    val from = between(a, b, u)
                    val to = between(a, c, u * skew)
                    line(from[0], from[1], to[0], to[1], .34f, blue(30.0, 58.0).seen(.55f))
                }
                on()
                stroke(shape, 1f, 0x8CFFFFFF.toInt())
            }
            stroke(shape, .3f, if (colors.dark) 0x30FFFFFF else 0x4D2A3050)
        }
        facet(nose, farRoot, farTip, .02f) {
            // the hand that wrote on it, lying in the plane of the wing
            canvas.save()
            canvas.concat(Matrix().apply { setPolyToPoly(floatArrayOf(0f, 0f, 60f, 0f, 0f, 40f), 0, floatArrayOf(*between(farTip, farRoot, .16f), *between(nose, farRoot, .30f), *between(farTip, farRoot, .98f)), 0, 3) })
            words(string(R.string.welcome_thing_hello), 8f, 27f, 21f, thick = 1.1f)
            canvas.restore()
        }
        facet(nose, nearRoot, keel, .30f)
        facet(nose, nearRoot, nearTip, .10f)
    }
}
