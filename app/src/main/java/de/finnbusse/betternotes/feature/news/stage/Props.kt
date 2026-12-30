package de.finnbusse.betternotes.feature.news.stage

import android.graphics.BlurMaskFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import de.finnbusse.betternotes.R

/** The things of the app that films are made of. What two films share is the same picture, so it stays when one follows the other. */
internal object Props {
    /** How long the pen is; it leans out of the picture. */
    const val PEN = 330f
    private const val THICK = 15.5f

    /** The pen as it lies: its tip at the left end. */
    val pen = Picture(PEN, THICK + 4f, near = 1.7f) {
        canvas.translate(-PEN / 2f, 0f)
        val r = THICK / 2f
        fun across(colors: IntArray, at: FloatArray) = LinearGradient(0f, -r, 0f, r, colors, at, Shader.TileMode.CLAMP)
        val tones = colors.light.barrel
        paint.style = Paint.Style.FILL
        // the barrel
        paint.shader = across(tones, floatArrayOf(0f, .12f, .3f, .62f, .9f, 1f))
        canvas.drawPath(Path().apply {
            moveTo(36f, -r); lineTo(PEN, -r); lineTo(PEN, r); lineTo(36f, r); close()
        }, paint)
        // the cone
        paint.shader = across(intArrayOf(-0x1, colors.light.pale, tones[1], tones[2]), floatArrayOf(0f, .34f, .78f, 1f))
        canvas.drawPath(Path().apply {
            moveTo(6f, -1.7f); quadTo(20f, -4.7f, 36f, -r); lineTo(36f, r); quadTo(20f, 4.7f, 6f, 1.7f); close()
        }, paint)
        // the tip
        paint.shader = null
        paint.color = tones[3]
        canvas.drawPath(Path().apply {
            moveTo(0f, -.7f); lineTo(7f, -1.9f); lineTo(7f, 1.9f); lineTo(0f, .7f); close()
        }, paint)
        // the ring
        paint.shader = across(intArrayOf(-0x1, colors.light.pale, tones[1]), floatArrayOf(0f, .4f, 1f))
        canvas.drawRect(36f, -r, 39.4f, r, paint)
        paint.shader = null
        // the button
        round(94f, -1.2f, 34f, 5.4f, 2.7f, tones[4])
        round(94f, -2.2f, 30f, 1f, .5f, tones[1], .45f)
    }

    /** The shadow of the pen: thin and dark at the tip, wide and pale further on. */
    val streak = Picture(PEN, 90f, near = .8f) {
        canvas.translate(-PEN / 2f, 0f)
        paint.style = Paint.Style.FILL
        val wedge = Path().apply {
            moveTo(-1f, -.9f); lineTo(PEN * .92f, -13f); lineTo(PEN * .92f, 13f); lineTo(-1f, .9f); close()
        }
        // the same wedge sharp, soft and softer, each where the pen has that height, one fading into the next
        val at = floatArrayOf(0f, .14f, .36f, .7f, 1f)
        val alphas = intArrayOf(225, 165, 100, 45)
        for (i in 0 until 4) {
            fun c(alpha: Int) = alpha shl 24 or 0x0A0A14
            val stops = if (i == 0) floatArrayOf(0f, at[1]) else floatArrayOf(at[i - 1], at[i], at[i + 1])
            val tones = if (i == 0) intArrayOf(c(alphas[0]), c(0)) else intArrayOf(c(0), c(alphas[i]), c(0))
            paint.color = -0x1
            paint.shader = LinearGradient(0f, 0f, PEN, 0f, tones, stops, Shader.TileMode.CLAMP)
            paint.maskFilter = BlurMaskFilter(floatArrayOf(1.6f, 4.5f, 10f, 18f)[i], BlurMaskFilter.Blur.NORMAL)
            canvas.drawPath(wedge, paint)
        }
        paint.shader = null
        paint.maskFilter = null
    }

    /** A fingertip: a drop of glass with a ring in the colour of the app, so that one sees what lies under it. */
    val fingertip = Picture(46f, 46f, corner = 20f, near = 2.4f) {
        val r = 20f
        val glass = colors.light.glass
        fun a(color: Int, alpha: Int) = color and 0xFFFFFF or (alpha shl 24)
        paint.style = Paint.Style.FILL
        paint.shader = RadialGradient(-6f, -8f, r * 1.45f, intArrayOf(a(glass[0], 236), a(glass[1], 190), a(glass[2], 214)), floatArrayOf(0f, .52f, 1f), Shader.TileMode.CLAMP)
        canvas.drawCircle(0f, 0f, r, paint)
        paint.shader = RadialGradient(3f, 4f, r * .62f, intArrayOf(a(glass[1], 40), a(glass[2], 150)), floatArrayOf(.2f, 1f), Shader.TileMode.CLAMP)
        canvas.drawCircle(0f, 0f, r * .56f, paint)
        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.5f
        paint.color = a(colors.light.ink, 120)
        canvas.drawCircle(0f, 0f, r * .56f, paint)
        paint.strokeWidth = 1.9f
        paint.color = -0x1
        canvas.drawCircle(0f, 0f, r - .9f, paint)
        paint.strokeWidth = .9f
        paint.color = a(colors.light.night, 130)
        canvas.drawCircle(0f, 0f, r + .5f, paint)
    }

    /** The tools of the app in their order. */
    enum class Tool(@param:DrawableRes val icon: Int, @param:DrawableRes val chosen: Int) {
        PEN(R.drawable.ms_stylus_fountain_pen, R.drawable.ms_stylus_fountain_pen_fill),
        HIGHLIGHTER(R.drawable.ms_ink_highlighter, R.drawable.ms_ink_highlighter_fill),
        ERASER(R.drawable.ms_ink_eraser, R.drawable.ms_ink_eraser_fill),
        LASSO(R.drawable.ms_lasso_select, R.drawable.ms_lasso_select_fill),
        SHAPE(R.drawable.ms_shapes, R.drawable.ms_shapes_fill),
        TEXT(R.drawable.ms_title, R.drawable.ms_title_fill),
        ;

        /** Where its button is in [toolbar], counted from the middle of the bar. */
        val x: Float get() = -BAR / 2f + 30f + ordinal * 45f
    }

    private const val BAR = 6 * 45f + 15f + 3 * 34f

    /** The toolbar with one tool in the hand: one picture for each. */
    fun toolbar(tool: Tool): Picture = toolbars[tool.ordinal]

    private val toolbars = Tool.entries.map { tool ->
        Picture(BAR + 4f, 56f, 28f) {
            surface(BAR, 54f, 27f)
            for (t in Tool.entries) {
                if (t == tool) round(t.x, 0f, 44f, 44f, 22f, colors.accent)
                icon(if (t == tool) t.chosen else t.icon, t.x, 0f, 23f, if (t == tool) colors.onAccent else colors.quiet)
            }
            val from = BAR / 2f - 3 * 34f + 6f
            round(from - 8f, 0f, 1f, 24f, .5f, colors.quiet, .35f)
            for ((i, c) in intArrayOf(0xFF1C1B19.toInt(), 0xFF1D4ED8.toInt(), 0xFFDC4637.toInt()).withIndex()) {
                val x = from + 12f + i * 32f
                round(x, 0f, 21f, 21f, 10.5f, c)
                if (i == 0) {
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = 2f
                    paint.color = colors.quiet
                    canvas.drawCircle(x, 0f, 13.5f, paint)
                }
            }
        }
    }

    /** The icon of the app as it lies on the start screen. */
    val app = Picture(68f, 68f, 19f, near = 2f) {
        canvas.save()
        canvas.clipPath(Path().apply { addRoundRect(-32f, -32f, 32f, 32f, 19f, 19f, Path.Direction.CW) })
        // an adaptive icon is larger than its shape: 108 for 72
        for (part in intArrayOf(R.drawable.ic_launcher_background, R.drawable.ic_launcher_foreground)) {
            canvas.save()
            canvas.scale(.05f, .05f)
            context.getDrawable(part)?.apply { setBounds(-960, -960, 960, 960) }?.draw(canvas)
            canvas.restore()
        }
        canvas.restore()
    }

    /** A pill with a few words, as the app shows a number or a hint. */
    fun chip(width: Float, height: Float = 40f, @DrawableRes icon: Int = 0, words: Painter.() -> String) = Picture(width + 4f, height + 4f, height / 2f) {
        surface(width, height, height / 2f)
        if (icon == 0) {
            text(words(), 0f, 0f, 15f, weight = 600, align = Paint.Align.CENTER)
        } else {
            val said = words()
            val left = -(width(said, 15f, 600) + 27f) / 2f
            icon(icon, left + 10f, 0f, 20f)
            text(said, left + 27f, 0f, 15f, weight = 600)
        }
    }

    /** An empty window or card of the app, with [on] drawn on it. */
    fun card(width: Float, height: Float, corner: Float = 28f, on: Painter.() -> Unit = {}) = Picture(width + 4f, height + 4f, corner) {
        surface(width, height, corner)
        on()
    }

    /** The tabs of the open notebooks in a bar [width] wide. [open] are those that lie there, [without] the one that was just taken out. */
    fun tabs(names: List<Int>, open: Set<Int>, width: Float, without: Int = -1) = Picture(width + 4f, 52f, 25f) {
        surface(width, 50f, 25f)
        icon(R.drawable.ms_arrow_back, -width / 2f + 26f, 0f, 22f)
        val places = tabPlaces(names, width).make(this)
        for (i in names.indices) if (i != without) tab(string(names[i]), places[2 * i], places[2 * i + 1], i in open)
        icon(R.drawable.ms_add, width / 2f - 26f, 0f, 22f)
    }

    /** Where each tab lies in such a bar: its middle and its width, one after the other. */
    fun tabPlaces(names: List<Int>, width: Float) = Prop {
        var x = -width / 2f + 48f
        FloatArray(2 * names.size).also {
            names.forEachIndexed { i, name ->
                val wide = tabWidth(string(name))
                it[2 * i] = x + wide / 2f
                it[2 * i + 1] = wide
                x += wide + 4f
            }
        }
    }

    /** One tab in the hand. */
    fun tab(@StringRes name: Int, width: Float) = Picture(width + 4f, 42f, 19f) {
        surface(width, 38f, 19f)
        tab(string(name), 0f, tabWidth(string(name)), true)
    }

    private fun Painter.tabWidth(name: String) = width(name, 15f, 600) + 48f

    private fun Painter.tab(name: String, x: Float, width: Float, isOpen: Boolean) {
        if (isOpen) round(x, 0f, width, 38f, 19f, colors.chosen)
        text(name, x - width / 2f + 14f, 0f, 15f, if (isOpen) colors.text else colors.quiet, if (isOpen) 600 else 500)
        if (isOpen) icon(R.drawable.ms_close, x + width / 2f - 17f, 0f, 15f, colors.quiet)
    }

    /** Something printed instead of written: [lines] grey lines [apart], as wide as [width] and the last one shorter. */
    fun Painter.print(x: Float, y: Float, width: Float, lines: Int, apart: Float = 15f, color: Int = 0xFF9A9CA8.toInt()) {
        for (i in 0 until lines) {
            val wide = if (i == lines - 1) width * .62f else width * (1f - .05f * ((i * 7) % 3))
            round(x + wide / 2f, y + i * apart, wide, 5.4f, 2.7f, color)
        }
    }
}

/** Handwriting out of the texts of the app: its baseline from ([x], [y]), letters of [size]. */
internal fun hand(@StringRes text: Int, x: Float, y: Float, size: Float, color: Int = 0): Prop<Writing> = Prop { Writing(string(text), x, y, size, color) }

/** Handwriting that is the same in every language: a formula, a number. */
internal fun hand(text: String, x: Float, y: Float, size: Float, color: Int = 0): Prop<Writing> = Prop { Writing(text, x, y, size, color) }

/** Handwriting that goes on where [before] ends, on the same line and as large. */
internal fun after(before: Prop<Writing>, @StringRes text: Int, color: Int = 0): Prop<Writing> =
    Prop { before.make(this).let { Writing(string(text), it.end + it.size * .3f, it.y, it.size, color) } }
