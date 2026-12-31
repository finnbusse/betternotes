package de.finnbusse.betternotes.feature.welcome.lander

import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.feature.news.stage.Painter
import de.finnbusse.betternotes.feature.news.stage.StageScope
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
        fill(band, Color.BLACK, fall(35f, 0f, 39.6f, 0f, blue(48.0, 60.0), blue(54.0, 49.0), blue(50.0, 38.0)))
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
        val size = min(21f, 38f / wide(title, 1f))
        words(title, -.8f, 5.6f, size, thick = 1.15f, centred = true)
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
        val unit = 2 * square
        val x0 = -6f
        val y0 = 28f
        paper(shape, 2 * h, white, 2) {
            val lines = blue(26.0, 66.0).seen(.62f)
            for (i in -8..9) line(x0 + i * square, -h, x0 + i * square, h, .32f, lines)
            for (i in -14..5) line(-w, y0 + i * square, w, y0 + i * square, .32f, lines)
            // the axes along a ruler, the curve by hand
            line(x0 - 3.4f * unit, y0, x0 + 4f * unit, y0, .95f, GRAPHITE)
            line(x0, y0 + 2.45f * unit, x0, y0 - 4.2f * unit, .95f, GRAPHITE)
            arrow(x0 + 4f * unit, y0, 1f, 0f)
            arrow(x0, y0 - 4.2f * unit, 0f, -1f)
            for (i in -3..3) if (i != 0) line(x0 + i * unit, y0 - 1.5f, x0 + i * unit, y0 + 1.5f, .7f, GRAPHITE)
            for (i in -2..3) if (i != 0) line(x0 - 1.5f, y0 - i * unit, x0 + 1.5f, y0 - i * unit, .7f, GRAPHITE)
            words("x", x0 + 3.6f * unit, y0 + 9.4f, 12f, GRAPHITE)
            words("y", x0 + 4f, y0 - 3.8f * unit, 12f, GRAPHITE)
            words("2", x0 + 2f * unit - 2f, y0 + 9f, 9.5f, GRAPHITE)
            words("2", x0 - 7f, y0 - 2f * unit + 3f, 9.5f, GRAPHITE)
            draw(*FloatArray(2 * 25) { val u = -2.34f + 4.68f * (it / 2) / 24f; if (it % 2 == 0) x0 + u * unit else y0 - (u * u - 2f) * unit }, width = 2f, color = ink, run = .04f)
            words("f(x) = x² - 2", -w + 10f, -h + 25f, min(20f, 76f / wide("f(x) = x² - 2", 1f)), thick = 1.15f)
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
    val note = Thing("note", 90f, 90f, -11f) {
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
            fill(outline(-r, -r, r, -r, r, -r + 17f, -r, -r + 17f), Color.BLACK, fall(0f, -r, 0f, -r + 17f, 0x18804A00, 0x08804A00))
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
        val size = min(24f, 63f / lines.maxOf { wide(it, 1f) })
        val apart = size * .98f
        val top = -(lines.size - 1) * apart / 2f + size * .22f - 1f
        canvas.save()
        canvas.rotate(-4f)
        lines.forEachIndexed { i, line -> words(line, -34f + i * 1.5f, top + i * apart, size, thick = 1.2f) }
        val y = top + (lines.size - 1) * apart + size * .42f
        draw(-31f, y + .8f, -10f, y - .6f, 10f, y - .2f, 25f, y - 1.6f, width = 1.7f, color = ink, ends = .3f, run = .3f)
        canvas.restore()
    }

    /** An instant photograph of a lake, painted with thinned ink. */
    val photo = Thing("photo", 96f, 114f, 5f) {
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

    /** A lake with a sailing boat: a few washes of thinned ink, and over them a pen. 79 x 77 round the origin. */
    private fun Painter.lake() {
        val pen = blue(40.0, 20.0)
        fun wash(color: Int, vararg p: Float) {
            // a wash dries darker at its edge
            val shape = path {
                moveTo(p[0], p[1])
                for (i in 2 until p.size - 2 step 2) quadTo(p[i], p[i + 1], (p[i] + p[i + 2]) / 2f, (p[i + 1] + p[i + 3]) / 2f)
                lineTo(p[p.size - 2], p[p.size - 1]); lineTo(42f, 40f); lineTo(-42f, 40f); close()
            }
            fill(shape, color)
            stroke(shape, .55f, StageScope.between(color, pen, .25f).seen(.55f))
        }
        val shore = 4f
        fill(outline(-40f, -39f, 40f, -39f, 40f, 39f, -40f, 39f), Color.BLACK, fall(0f, -39f, 0f, shore, blue(30.0, 78.0), blue(18.0, 90.0), blue(6.0, 96.0)))
        // the sun is the paper that was left free
        round(17f, -19f, 13.6f, 13.6f, 6.8f, 0xFFFFFDF7.toInt())
        wash(blue(22.0, 80.0), -42f, -6f, -30f, -17f, -17f, -8f, -4f, -10f, 12f, -19f, 27f, -5f, 42f, -12f)
        wash(blue(36.0, 62.0), -42f, -9f, -29f, -7f, -18f, 1f, -3f, 1f, 9f, 3f, 24f, 0f, 42f, -4f)
        draw(-41f, -9.6f, -29f, -7.2f, -17f, -.8f, -3f, 1.2f, 6f, 2f, width = .8f, color = pen, ends = .3f, run = .3f)
        draw(14f, 1.4f, 26f, -1.2f, 41f, -4.6f, width = .8f, color = pen, ends = .3f, run = .3f)
        for (i in 0 until 7) line(-38f + i * 2.9f, -6.6f + i * .8f, -40.4f + i * 2.9f, -.6f + i * .5f, .42f, pen.seen(.7f))
        for (i in 0 until 5) line(39f - i * 3f, -1.8f + i * .5f, 37f - i * 3f, 1.8f + i * .2f, .42f, pen.seen(.7f))
        // the water, its light under the sun
        fill(outline(-41f, shore, 41f, shore, 41f, 39f, -41f, 39f), Color.BLACK, fall(0f, shore, 0f, 39f, blue(36.0, 72.0), blue(22.0, 86.0)))
        line(-41f, shore, 41f, shore, .6f, pen)
        val chance = Random(12)
        for (i in 0 until 12) {
            val y = shore + 1.8f + i * 1.7f + i * i * .1f
            val half = 1.6f + i * .42f + chance.nextFloat() * 1.6f
            val x = 17f + (chance.nextFloat() - .5f) * (2f + i * .5f)
            draw(x - half, y, x, y + .3f, x + half, y, width = 1.15f, color = 0xF2FFFDF7.toInt(), lively = 0f, ends = .3f, run = .4f)
        }
        for (i in 0 until 22) {
            val y = shore + 1.8f + chance.nextFloat() * 32f
            val x = -40f + chance.nextFloat() * 78f
            if (x in 4f..27f) continue
            val l = 4f + chance.nextFloat() * 7f
            draw(x, y, x + l * .5f, y + .5f, x + l, y, width = .6f, color = pen.seen(.75f), ends = .2f, run = .4f)
        }
        // the boat
        val sail = 0xFFFFFDF7.toInt()
        fill(path { moveTo(-15.6f, -15f); quadTo(-9f, -4f, -6f, 6.4f); lineTo(-15.2f, 7.2f); close() }, sail)
        fill(path { moveTo(-17f, -11f); quadTo(-20.6f, -1f, -24.6f, 6f); lineTo(-17f, 6.8f); close() }, blue(30.0, 80.0))
        draw(-15.6f, -15f, -9.6f, -4.6f, -6f, 6.4f, -15.2f, 7.2f, width = .8f, color = pen, ends = .8f)
        draw(-17f, -11f, -20.4f, -1.4f, -24.6f, 6f, -17f, 6.8f, width = .8f, color = pen, ends = .8f)
        line(-16f, -17f, -16f, 9f, .9f, pen)
        fill(path { moveTo(-27f, 9f); lineTo(-3f, 8.6f); quadTo(-5.6f, 14f, -9f, 14.2f); lineTo(-21f, 14.4f); quadTo(-25f, 13.4f, -27f, 9f); close() }, pen)
        for ((x, y, l) in listOf(Triple(-24f, 16.6f, 17f), Triple(-21f, 19.4f, 12f), Triple(-18.6f, 22.4f, 7f))) draw(x, y, x + l / 2f, y + .5f, x + l, y - .1f, width = 1f, color = pen, ends = .3f, run = .3f)
        // reeds in front
        for ((x, top, lean) in listOf(Triple(26f, 14f, -3f), Triple(29f, 6f, 1f), Triple(32f, 11f, 3.4f), Triple(35f, 17f, 5f), Triple(23f, 23f, -5f), Triple(38f, 8f, 1.4f))) {
            draw(x, 41f, x + lean * .3f, (41f + top) / 2f, x + lean, top, width = 1f, color = pen, ends = .5f)
        }
        for ((x, y) in listOf(30f to 5.6f, 35.2f to 10.8f, 39.3f to 7.6f)) draw(x, y, x + .2f, y + 3f, x + .1f, y + 6f, width = 2.4f, color = pen, ends = .7f)
    }

    /** A test that went well, held by a paper clip. */
    val test = Thing("test", 110f, 148f, -5f) {
        val w = 53f
        val h = 69f
        canvas.translate(0f, 3f)
        val shape = outline(-w, -h, w, -h, w, h, -w, h)
        paper(shape, 2 * h, white, 8) {
            var y = -h + 27f
            while (y < h) { line(-w, y, w, y, .32f, blue(26.0, 62.0).seen(.6f)); y += 10.4f }
            line(w - 17f, -h, w - 17f, h, .4f, 0x80D5352B.toInt())
        }
        val left = -w + 7f
        fun row(i: Int) = -h + 27f + 10.4f * i - .6f
        val title = string(R.string.subject_maths)
        words(title, left + 10f, row(0), min(17f, 36f / wide(title, 1f)), GRAPHITE, 1.1f)
        val small = 13f
        val under = left + wide("1)  ", small)
        words("1)", left, row(5), small)
        words(string(R.string.welcome_thing_formula), under, row(5), small, thick = 1.1f)
        words("3² + 4² = 25", under, row(6), small, thick = 1.1f)
        words("c = 5", under, row(7), small, thick = 1.1f)
        for (i in 0..1) draw(under, row(7) + 2.2f + i * 1.5f, under + 11f, row(7) + 1.7f + i * 1.5f, under + 22f, row(7) + 1.9f + i * 1.5f, width = .7f, color = ink)
        words("2)", left, row(9), small)
        words("x² = 9", under, row(9), small, thick = 1.1f)
        words("x₁ = 3, x₂ = -3", under, row(10), 12f, thick = 1.1f)
        // the red pen
        val grade = string(R.string.welcome_thing_grade)
        canvas.save()
        canvas.rotate(-8f, 23f, -28f)
        large(grade, 23f, -22f, min(46f, 46f / wide(grade, 1f)), RED, 1.15f)
        draw(1f, -14.6f, 18f, -17f, 34f, -17.4f, 47f, -19.4f, width = 2f, color = RED, ends = .3f, run = .3f)
        draw(12f, -10f, 25f, -12.2f, 40f, -13.2f, width = 1.8f, color = RED, ends = .3f, run = .3f)
        canvas.restore()
        check(w - 12.6f, row(7), 1f)
        check(w - 13.4f, row(9) + 1f, 1.06f)
        canvas.save()
        canvas.translate(-w + 13f, -h + 7f)
        canvas.rotate(3f)
        clip()
        canvas.restore()
    }

    private fun Painter.check(x: Float, y: Float, size: Float) =
        draw(x - 3f * size, y - 4f * size, x - .4f * size, y + .2f * size, x + 3.6f * size, y - 7f * size, x + 9f * size, y - 13f * size, width = 2.2f * size, color = RED, ends = .5f, run = .2f)

    /** A paper clip of steel wire: what lies behind the sheet is not seen. */
    private fun Painter.clip() {
        val wire = path {
            moveTo(-3.2f, -7f); lineTo(-3.2f, 9f)
            arcTo(RectF(-3.2f, 5.8f, 3.2f, 12.2f), 180f, -180f)
            lineTo(3.2f, -8.4f)
            arcTo(RectF(-5f, -12.5f, 3.2f, -4.3f), 0f, -90f)
        }
        for ((dx, width, color) in listOf(Triple(.5f, 1.5f, 0x380B1026), Triple(0f, 1.45f, 0xFF71767F.toInt()), Triple(-.12f, .95f, 0xFFB4BAC3.toInt()), Triple(-.26f, .35f, 0xFFF7FAFF.toInt()))) {
            canvas.save()
            canvas.translate(dx, if (dx > .4f) .7f else dx)
            stroke(wire, width, color)
            canvas.restore()
        }
    }

    /** A paper aeroplane folded from a page of a writing pad; one still reads what was on it. */
    val plane = Thing("plane", 136f, 74f, 11f) {
        // the way it is looked at: from behind, from above and a little from its side
        val turn = .42f
        val lift = .82f
        fun p(x: Float, y: Float, z: Float) = floatArrayOf(
            x * cos(turn) - y * sin(turn) + 5f,
            -((x * sin(turn) + y * cos(turn)) * sin(lift) + z * cos(lift)) - 10f,
        )
        val length = 122f
        val back = -58f
        val span = 45f
        val nose = p(back + length, 0f, 0f)
        val root = p(back + 4f, 0f, 2f)
        val keel = p(back + 5f, 0f, -19f)

        /** One wing: [side] 1 is the far one, -1 the near one. Its height goes up a little to its tip. */
        fun wing(side: Int, dark: Float, on: Painter.() -> Unit) {
            fun at(x: Float, y: Float) = p(x, side * y, 2f * (back + length - x) / length + y * .17f)
            fun front(y: Float) = back + length * (1f - y / span)
            val tip = at(back, span)
            val shape = outline(nose[0], nose[1], root[0], root[1], tip[0], tip[1])
            fill(shape, StageScope.between(white, 0xFF27304F.toInt(), dark))
            inside(shape) {
                // the outer half is the edge that was folded over
                val fold = at(back, span * .52f)
                val over = outline(nose[0], nose[1], fold[0], fold[1], tip[0], tip[1])
                var y = 5f
                while (y < span) {
                    val a = at(back - 2f, y)
                    val b = at(front(y), y)
                    line(a[0], a[1], b[0], b[1], .34f, blue(28.0, 60.0).seen(.6f))
                    y += 6.4f
                }
                on()
                shade(over, 1.6f, .22f, 0f, if (side > 0) 1.4f else -1.2f)
                fill(over, StageScope.between(white, 0xFF27304F.toInt(), dark + if (side > 0) -.0f else .05f))
                // seen from behind, its lines run across
                for (i in 1..17) {
                    val u = i / 17.6f
                    val far = at(front(span * u), span * u)
                    val near = at(back + length * (1f - u) + 9f * u, span * .52f * u)
                    line(near[0], near[1], far[0], far[1], .3f, blue(28.0, 60.0).seen(.42f))
                }
                line(nose[0], nose[1], fold[0], fold[1], .5f, 0xD9FFFFFF.toInt())
                stroke(shape, 1f, 0xA6FFFFFF.toInt())
            }
            stroke(shape, .3f, if (colors.dark) 0x30FFFFFF else 0x4D2A3050)
        }
        val body = outline(nose[0], nose[1], root[0], root[1], keel[0], keel[1])
        wing(1, .02f) {
            canvas.save()
            canvas.concat(Matrix().apply {
                val o = p(back + 5f, 5f, 3f)
                val x = p(back + 65f, 5f, 2f)
                val y = p(back + 5f, 45f, 9f)
                setPolyToPoly(floatArrayOf(0f, 0f, 60f, 0f, 0f, -40f), 0, floatArrayOf(*o, *x, *y), 0, 3)
            })
            words(string(R.string.welcome_thing_hello), 0f, 0f, 21f, thick = 1.15f)
            canvas.restore()
        }
        fill(body, StageScope.between(white, 0xFF27304F.toInt(), .34f))
        stroke(body, .3f, if (colors.dark) 0x30FFFFFF else 0x4D2A3050)
        wing(-1, .09f) {}
        line(nose[0], nose[1], root[0], root[1], .5f, 0xE6FFFFFF.toInt())
    }
}
