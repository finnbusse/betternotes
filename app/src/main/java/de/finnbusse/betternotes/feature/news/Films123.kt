package de.finnbusse.betternotes.feature.news

import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.TextFont
import de.finnbusse.betternotes.feature.editor.canvas.PrintSteps
import de.finnbusse.betternotes.feature.editor.canvas.SetSquareLook
import de.finnbusse.betternotes.feature.editor.canvas.SetSquarePainter
import de.finnbusse.betternotes.feature.editor.canvas.SetSquareShape
import de.finnbusse.betternotes.feature.news.stage.Curve
import de.finnbusse.betternotes.feature.news.stage.Mood
import de.finnbusse.betternotes.feature.news.stage.Painter
import de.finnbusse.betternotes.feature.news.stage.Picture
import de.finnbusse.betternotes.feature.news.stage.Prop
import de.finnbusse.betternotes.feature.news.stage.Pencil
import de.finnbusse.betternotes.feature.news.stage.StageScope
import de.finnbusse.betternotes.feature.news.stage.Props
import de.finnbusse.betternotes.feature.news.stage.Props.print
import de.finnbusse.betternotes.feature.news.stage.Role
import de.finnbusse.betternotes.feature.news.stage.Sheet
import de.finnbusse.betternotes.feature.news.stage.Shot
import de.finnbusse.betternotes.feature.news.stage.Typed
import de.finnbusse.betternotes.feature.news.stage.UNIT
import de.finnbusse.betternotes.feature.news.stage.Words
import de.finnbusse.betternotes.feature.news.stage.axes
import de.finnbusse.betternotes.feature.news.stage.comma
import de.finnbusse.betternotes.feature.news.stage.hand
import de.finnbusse.betternotes.feature.news.stage.mix
import de.finnbusse.betternotes.feature.news.stage.part
import de.finnbusse.betternotes.feature.news.stage.soft
import de.finnbusse.betternotes.feature.news.stage.spring
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/** The films of version 1.2.3, by the name of the feature. */
internal val films123: Map<String, () -> Scene> = mapOf(
    "tabs" to ::tabAside,
    "geodreieck" to ::setSquare,
    "koordinaten" to ::coordinates,
    "platz" to ::makeRoom,
    "teilen" to ::shareInto,
    "marker" to ::alongTheLine,
)

/** A tab is taken out of the bar and put on the right half, and its notebook comes up there. */
private fun tabAside(): Scene {
    val names = listOf(R.string.film_biology, R.string.film_maths)
    val wide = 336f
    val one = Props.tabs(names, setOf(0), wide)
    val taken = Props.tabs(names, setOf(0), wide, without = 1)
    val both = Props.tabs(names, setOf(0, 1), wide)
    val places = Props.tabPlaces(names, wide)
    val tab = Props.tab(R.string.film_maths, 124f)
    val half = Picture(196f, 372f, shadow = false, near = .8f) {
        round(0f, 0f, 190f, 366f, 26f, colors.light.ink, .20f)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 3f
        paint.color = colors.light.ink
        canvas.drawRoundRect(-95f, -183f, 95f, 183f, 26f, 26f, paint)
    }
    val title = hand(R.string.film_breathing, -160f + Sheet.ASIDE, Sheet.line(3), 46f)
    val text = hand("C₆H₁₂O₆ + 6 O₂", -160f + Sheet.ASIDE, Sheet.line(5), 38f)
    val graphs = hand(R.string.film_parabolas, -11f * Sheet.SQUARE - Sheet.ASIDE, -11f * Sheet.SQUARE, 46f)
    val curve = Curve()
    val shots = arrayOf(
        Shot(0f, 0f, x = -14f, y = -52f, z = 20f, zoom = 1.06f, tilt = 39f, turn = -9f),
        Shot(1.2f, 3f, x = -12f, y = -34f, z = 20f, zoom = .97f, tilt = 34f, turn = 5f),
    )
    return Scene(Mood.NIGHT, 5.2f, 2.55f) { t ->
        camera(t, shots)
        val lifted = part(t, 1f, 1.12f)
        val out = spring(t - 1.05f, .4f, .75f)
        val pulled = soft(t, 1.4f, 2.45f)
        val beside = spring(t - 2.8f, .85f, .86f)
        val put = part(t, 2.8f, 3f)
        sheet(PaperTemplate.RULED, x = mix(-30f, -180f, beside), y = 12f, scale = mix(.80f, .62f, beside)) {
            write(title)
            write(text)
        }
        if (beside > 0f) {
            sheet(PaperTemplate.GRID, x = 180f, y = mix(480f, 12f, beside), scale = .62f, role = Role.PAGE_2) {
                write(graphs)
                axes(-Sheet.ASIDE, 2f * UNIT, 5f, 5f, 3f, 5f)
                trace(curve.set(-2.5f, 2.5f, -Sheet.ASIDE, 2f * UNIT) { it * it - 2f }, 1f, 4f, mood.ink)
            }
        }
        val aimed = part(t, 1.9f, 2.2f) - put
        if (aimed > 0f) layer(Role.CHIP_2, half, x = 98f, y = 56f, z = 12f, alpha = aimed)
        layer(Role.BAR, taken, y = -190f, z = 40f) {
            picture(one, alpha = 1f - lifted)
            picture(both, alpha = part(t, 2.9f, 3.2f))
        }
        val from = places()[2]
        val x = mix(from, 104f, pulled)
        val y = mix(-190f, -6f, pulled) - 16f * sin(PI.toFloat() * pulled)
        val z = 40f + 30f * out
        if (lifted > 0f && put < 1f) layer(Role.CHIP, tab, x, y, z, scale = 1f + .12f * out - .3f * put, alpha = lifted - put)
        val press = part(t, .55f, .68f) - part(t, 2.75f, 2.9f)
        finger(x + 26f, y + 16f, z + 1f, here = spring(t - .1f, .7f) - soft(t, 3f, 3.6f), press = press, since = t - .62f)
    }
}

/** The set square of the app, true to the page. */
private val setSquareGlass = Picture(
    2 * SetSquareShape.HALF_MM * SetSquareShape.PT_PER_MM + 4f, SetSquareShape.HALF_MM * SetSquareShape.PT_PER_MM + 4f, near = 1.8f,
    outline = (SetSquareShape.HALF_MM * SetSquareShape.PT_PER_MM).let { h ->
        Path().apply { moveTo(-h + 8f, h / 2f); lineTo(0f, -h / 2f + 4f); lineTo(h - 8f, h / 2f); close() }
    },
) {
    val scale = SetSquareShape.PT_PER_MM
    val look = SetSquareLook()
    look.k = scale
    look.printK = scale
    val steps = PrintSteps { false }.apply { settle(scale * 1.4f) }
    for (i in look.steps.indices) look.steps[i] = steps[i]
    canvas.translate(0f, SetSquareShape.HALF_MM * scale / 2f)
    SetSquarePainter(1f).draw(canvas, look, sharp = true)
}

/** Two fingers turn the set square, and the pen goes along its edge. Angle and length are said beside it. */
private fun setSquare(): Scene {
    val pill = Picture(106f, 48f, 22f) { surface(102f, 44f, 22f) }
    val said = Prop { Words(16) }
    val up = SetSquareShape.MIDDLE_MM * SetSquareShape.PT_PER_MM
    val high = SetSquareShape.HALF_MM * SetSquareShape.PT_PER_MM / 2f
    val shots = arrayOf(
        Shot(0f, 0f, x = -6f, y = -46f, zoom = 1.04f, tilt = 41f, turn = 8f),
        Shot(.8f, 1.8f, x = 0f, y = -34f, zoom = 1.04f, tilt = 41f, turn = 2f),
        Shot(2.9f, 2.2f, x = 40f, y = -18f, zoom = 1.18f, tilt = 40f, turn = -5f),
    )
    return Scene(Mood.PINE, 6f, 4.75f) { t ->
        camera(t, shots)
        val degrees = 30f * soft(t, 1.1f, 2.3f)
        val a = -degrees / 180f * PI.toFloat()
        val c = cos(a)
        val s = sin(a)
        // it turns about its middle; from there down to the zero mark
        val zeroX = -28f - s * up
        val zeroY = -44f + c * up
        val length = 6f * Sheet.CM * mix(part(t, 3.45f, 4.9f), soft(t, 3.45f, 4.9f), .6f)
        sheet(PaperTemplate.GRID) {
            if (length > 0f) line(zeroX + 1.2f * -s, zeroY + 1.2f * c, zeroX + length * c + 1.2f * -s, zeroY + length * s + 1.2f * c, 2.6f)
        }
        layer(Role.CARD, setSquareGlass, zeroX + s * high, zeroY - c * high, z = 4f, turn = -degrees)
        val angle = part(t, 1.05f, 1.3f) - part(t, 2.7f, 2.9f)
        val measured = part(t, 3.45f, 3.65f) - part(t, 5.3f, 5.5f)
        val told = max(angle, measured)
        if (told > 0f) {
            layer(Role.CHIP, pill, zeroX - 62f * s - 26f * c, zeroY + 62f * c - 26f * s, z = 24f + 8f * told, scale = .9f + .1f * told, alpha = told) {
                val words = said().clear()
                if (measured > 0f) words.add(length / Sheet.CM, 1, comma()).add(" cm") else words.add(degrees, 0, comma()).add('°')
                label(words, 0f, 0f, 17f, colors.text)
            }
        }
        val here = spring(t - .25f, .7f) - soft(t, 2.45f, 3f)
        val press = part(t, .8f, .92f) - part(t, 2.4f, 2.5f)
        for (side in -1..1 step 2) {
            finger(-28f + 92f * side * c, -44f + 92f * side * s, 5f, here, press, t - .86f, if (side < 0) Role.FINGER_2 else Role.FINGER)
        }
        pen(zeroX + length * c - 1.5f * s, zeroY + length * s + 1.5f * c, here = spring(t - 2.75f, .7f) - soft(t, 5.05f, 5.7f), sway = 3f * part(t, 3.4f, 4.9f))
    }
}

/** A function is typed and its graph is there. A tangent goes along it, and what it says becomes the graph of the derivative. */
private fun coordinates(): Scene {
    val unit = 2.5f * Sheet.SQUARE
    val panel = Picture(294f, 64f, 26f) { surface(290f, 60f, 26f) }
    val typed = Typed("f(x) = 2·sin(x)")
    val f = Curve()
    val slope = Curve()
    val black = StageScope.INK
    val first = hand("f", 1.95f * unit, -2.25f * unit, 34f, Pencil.COLOURED)
    val second = hand("f’", -1.35f * unit, -2.1f * unit, 34f, black)
    val shots = arrayOf(
        Shot(0f, 0f, x = 8f, y = 10f, zoom = 1.04f, tilt = 42f, turn = 9f),
        Shot(1.9f, 3f, x = 6f, y = -10f, zoom = 1.10f, tilt = 41f, turn = -7f),
    )
    return Scene(Mood.SEA, 6.4f, 4f) { t ->
        camera(t, shots)
        val grown = spring(t - .1f, .8f)
        val drawn = soft(t, 1.75f, 2.6f)
        val along = soft(t, 3.0f, 5.0f)
        val x = mix(-FROM, FROM, along)
        val touches = part(t, 2.75f, 3f) - part(t, 5.2f, 5.5f)
        sheet(PaperTemplate.GRID) {
            axes(0f, 0f, 5.2f * grown, 5.2f * grown, 2.8f * grown, 3.2f * grown, unit, alpha = part(grown, 0f, .5f))
            trace(f.set(-4.75f, 4.75f, 0f, 0f, unit) { 2f * sin(it) }, drawn, 3.4f, mood.ink)
            if (along > 0f) trace(slope.set(-FROM, x, 0f, 0f, unit) { 2f * cos(it) }, 1f, 3f, black)
            if (touches > 0f) {
                val y = 2f * sin(x)
                val m = 2f * cos(x)
                val dx = 1.6f / sqrt(1f + m * m)
                line((x - dx) * unit, -(y - dx * m) * unit, (x + dx) * unit, -(y + dx * m) * unit, 2.2f, black, touches)
                line(x * unit, -y * unit, x * unit, -m * unit, 1.3f, black, .45f * touches)
                handle(x * unit, -y * unit, touches, mood.ink)
                disc(x * unit, -m * unit, 4f, black, touches)
            }
            write(first, alpha = part(t, 2.5f, 2.7f))
            write(second, alpha = part(t, 5.0f, 5.2f))
        }
        val there = spring(t - .1f, .6f) - soft(t, 1.7f, 2.2f)
        if (there > 0f) {
            layer(Role.CARD, panel, y = 176f + 60f * (1f - there), z = 20f + 26f * there, alpha = part(there, 0f, .4f)) {
                with(typed) { type(7f + ((t - .45f) * 7.5f).coerceAtLeast(0f), -118f, 0f, colors.text, if (colors.dark) mood.pale else mood.ink) }
            }
        }
    }
}

/** From here the tangent sets off, and it goes as far on the other side. */
private const val FROM = 4.4f

/** A year is missing. The finger pulls apart what stands below, line by line, and there is room for it. */
private fun makeRoom(): Scene {
    val step = Sheet.line(2) - Sheet.line(1)
    val title = hand(R.string.film_weimar, -170f, Sheet.line(1) + 3f, 42f)
    val before = listOf(R.string.film_weimar_1919, R.string.film_weimar_1923).mapIndexed { i, year -> hand(year, -160f, Sheet.line(3 + 2 * i), 34f) }
    val below = hand(R.string.film_weimar_1933, -160f, Sheet.line(7), 34f)
    val missing = hand(R.string.film_weimar_1929, -160f, Sheet.line(7), 34f, Pencil.COLOURED)
    val offer = Props.chip(176f, 44f, R.drawable.ms_height) { string(R.string.room_make) }
    val pill = Prop { Array(2) { n -> Words(context.resources.getQuantityString(R.plurals.room_lines, n + 1, (n + 1).toString())) } }
    val count = Picture(106f, 44f, 20f) { surface(102f, 40f, 20f) }
    val gap = Sheet.line(5) + 13f
    val shots = arrayOf(
        Shot(0f, 0f, x = -34f, y = -128f, zoom = 1.18f, tilt = 43f, turn = 9f),
        Shot(.6f, 2.6f, x = -20f, y = -110f, zoom = 1.24f, tilt = 42f, turn = 3f),
        Shot(3.8f, 2.4f, x = -26f, y = -114f, zoom = 1.30f, tilt = 43f, turn = -6f),
    )
    return Scene(Mood.DAWN, 6.8f, 3.45f) { t ->
        camera(t, shots)
        val down = step * (spring(t - 2.65f, .35f) + spring(t - 3.05f, .35f))
        val line = part(t, 2.05f, 2.3f) - part(t, 3.75f, 4f)
        val written = mix(part(t, 4.65f, 6f), soft(t, 4.65f, 6f), .5f)
        sheet {
            write(title)
            for (year in before) write(year)
            write(below, dy = down)
            write(missing, written)
            if (line > 0f) {
                rect(0f, gap + down / 2f, Sheet.WIDTH, down, 0f, mood.ink, .07f * line)
                line(-Sheet.WIDTH / 2f, gap + down, Sheet.WIDTH / 2f, gap + down, 2f, mood.ink, line)
                rect(92f, gap + down, 46f, 22f, 11f, mood.ink, line)
                for (i in -1..1 step 2) line(84f, gap + down + 3f * i, 100f, gap + down + 3f * i, 1.8f, Color.WHITE, line)
            }
        }
        val offered = spring(t - 1.2f, .45f, .8f) - part(t, 1.95f, 2.15f)
        if (offered > 0f) layer(Role.CARD, offer, 34f, gap - 46f, z = 14f + 14f * offered, scale = .86f + .14f * offered, alpha = part(offered, 0f, .5f))
        val said = part(t, 2.65f, 2.85f) - part(t, 3.7f, 3.9f)
        if (said > 0f) {
            layer(Role.CHIP, count, 24f, gap + down - 40f, z = 22f, scale = .9f + .1f * said, alpha = said) { label(pill()[if (t < 3.05f) 0 else 1], 0f, 0f, 16f, colors.text) }
        }
        // the finger holds the place, taps the offer and pulls the line
        val toOffer = soft(t, 1.35f, 1.7f)
        val toLine = soft(t, 2.05f, 2.45f)
        val held = part(t, .6f, .72f) - part(t, 1.25f, 1.35f)
        val tap = part(t, 1.76f, 1.84f) - part(t, 1.92f, 2.02f)
        val pull = part(t, 2.45f, 2.55f) - part(t, 3.6f, 3.7f)
        finger(
            mix(mix(-30f, 112f, toOffer), 94f, toLine), mix(mix(gap, gap - 40f, toOffer), gap + 6f + 2f * step * soft(t, 2.55f, 3.2f), toLine),
            28f * (toOffer - toLine) + 14f * sin(PI.toFloat() * toLine), here = spring(t - .1f, .7f) - soft(t, 3.7f, 4.3f), press = max(held, max(tap, pull)),
            since = if (t < 1.5f) t - .66f else if (t < 2.3f) t - 1.8f else t - 2.5f,
        )
        val tip = tip(missing, written)
        pen(tip[0], tip[1], tip[2], here = spring(t - 3.95f, .7f) - soft(t, 6.1f, 6.7f), sway = t * 5f)
    }
}

/** A worksheet from another app: one says where it goes, and it lies in the notebook as its next page. */
private fun shareInto(): Scene {
    val wide = 296f
    val page = 4
    fun Painter.row(y: Float) {
        round(-wide / 2f + 40f, y, 30f, 40f, 6f, Mood.PINE.ink)
        round(-wide / 2f + 28f, y, 4f, 40f, 2f, Color.WHITE, .35f)
        text(string(R.string.film_biology), -wide / 2f + 70f, y - 10f, 17f, weight = 600)
        text(context.getString(R.string.share_after_page, page), -wide / 2f + 70f, y + 11f, 13.5f, colors.quiet)
    }
    fun Painter.other(icon: Int, words: Int, y: Float) {
        icon(icon, -wide / 2f + 40f, y, 22f, colors.quiet)
        text(string(words), -wide / 2f + 70f, y, 16f)
    }
    val card = Props.card(wide, 268f, 32f) {
        text(string(R.string.share_title), -wide / 2f + 24f, -98f, 24f, weight = 650)
        row(-46f)
        other(R.drawable.ms_add, R.string.library_new_notebook, 20f)
        other(R.drawable.ms_docs, R.string.share_other, 76f)
    }
    val touched = Picture(wide, 64f, near = 1.5f) {
        round(0f, 0f, wide - 16f, 60f, 18f, colors.chosen)
        row(0f)
    }
    val title = hand(R.string.film_photosynthesis, -12f * Sheet.SQUARE + Sheet.ASIDE, Sheet.line(1), 38f)
    val text = hand("6 CO₂ + 6 H₂O", -12f * Sheet.SQUARE + Sheet.ASIDE, Sheet.line(3), 32f)
    val side = Sheet.WIDTH + 8f - Sheet.ASIDE
    val shots = arrayOf(
        Shot(0f, 0f, x = 2f, y = -56f, z = 40f, zoom = .96f, tilt = 34f, turn = -10f),
        Shot(1.45f, 2.6f, x = side * .69f, y = -52f, zoom = .86f, tilt = 41f, turn = 6f),
    )
    return Scene(Mood.PLUM, 5.4f, 1.25f) { t ->
        camera(t, shots)
        val press = part(t, 1.02f, 1.14f) - part(t, 1.4f, 1.6f)
        val gone = soft(t, 1.4f, 1.85f)
        val put = soft(t, 1.5f, 2.9f)
        sheet(PaperTemplate.RULED, x = -Sheet.ASIDE) {
            write(title)
            write(text)
        }
        if (gone < 1f) layer(Role.CARD, card, x = -10f, y = 62f + 70f * gone, z = 52f - 20f * gone, scale = 1f - .08f * gone, alpha = 1f - gone) { picture(touched, 0f, -46f, alpha = press) }
        val high = 1f - put
        sheet(
            PaperTemplate.BLANK, x = mix(116f, side, put), y = mix(-140f, 0f, put) - 40f * sin(PI.toFloat() * put), z = 88f * high + 30f * sin(PI.toFloat() * put),
            scale = mix(.24f, 1f, put), turn = 8f * high, under = 0, role = if (put < .5f) Role.CARD_2 else Role.PAGE_2,
        ) {
            picture(worksheet, -Sheet.ASIDE * put, -60f * (1f - put), scale = mix(1.3f, 1f, put))
        }
        finger(58f, 34f, 54f, here = spring(t - .25f, .75f) - soft(t, 1.35f, 1.9f), press = press, since = t - 1.1f)
    }
}

/** A printed page as teachers hand it out: a heading, a leaf with names to fill in and a few lines. */
internal val worksheet = Picture(PRINT_WIDE, PRINT_HIGH, shadow = false, near = 1.2f) {
    val ink = 0xFF2A2D3A.toInt()
    text(string(R.string.film_print_leaf), -160f, -226f, 27f, ink, 650)
    print(-160f, -190f, 320f, 2)
    leaf(-40f, -40f, 1.25f, ink)
    paint.style = Paint.Style.STROKE
    paint.strokeWidth = 1.2f
    paint.color = ink
    for (i in 0..2) {
        val y = -110f + i * 62f
        canvas.drawLine(-10f + 22f * i, y + 12f, 70f, y, paint)
        canvas.drawLine(70f, y, 168f, y, paint)
    }
    print(-160f, 110f, 320f, 4)
    print(-160f, 190f, 320f, 3)
}

/** The leaf of a tree with its veins, its middle at ([x], [y]). */
private fun Painter.leaf(x: Float, y: Float, scale: Float, color: Int) {
    canvas.save()
    canvas.translate(x, y)
    canvas.rotate(-24f)
    canvas.scale(scale, scale)
    val edge = Path().apply {
        moveTo(0f, 72f)
        cubicTo(-52f, 44f, -54f, -20f, 0f, -78f)
        cubicTo(54f, -20f, 52f, 44f, 0f, 72f)
        close()
    }
    paint.strokeCap = Paint.Cap.ROUND
    paint.style = Paint.Style.FILL
    paint.color = StageScope.between(-0x1, colors.light.pale, .55f)
    canvas.drawPath(edge, paint)
    paint.style = Paint.Style.STROKE
    paint.color = color
    paint.strokeWidth = 1.8f
    canvas.drawPath(edge, paint)
    canvas.drawLine(0f, -66f, 0f, 100f, paint)
    paint.strokeWidth = 1.1f
    for (i in 0..4) for (side in -1..1 step 2) {
        val from = 54f - 24f * i
        val reach = floatArrayOf(28f, 36f, 36f, 29f, 17f)[i]
        canvas.drawPath(Path().apply { moveTo(0f, from); quadTo(side * reach * .55f, from - 8f, side * reach, from - 24f) }, paint)
    }
    paint.style = Paint.Style.FILL
    canvas.restore()
}

private const val PRINT = 21f
private const val PRINT_X = -158f
private const val PRINT_WIDE = 400f
private const val PRINT_HIGH = 570f

private fun rowY(i: Int) = -148f + 34f * i

/** A page of a textbook about leaves. */
internal val printed = Picture(PRINT_WIDE, PRINT_HIGH, shadow = false, near = 1.3f) {
    val ink = 0xFF22252F.toInt()
    text(string(R.string.film_photosynthesis), PRINT_X, -206f, 31f, ink, 700, font = TextFont.SERIF)
    string(R.string.film_print_plants).split('\n').forEachIndexed { i, line -> text(line, PRINT_X, rowY(i), PRINT, ink, 400, font = TextFont.SERIF) }
    leaf(6f, 104f, 1.2f, ink)
}

/** The highlighter goes along a printed line by hand, and its mark lies straight on it, as high as the print. */
private fun alongTheLine(): Scene {
    val row = 3
    val n = 80
    val end = Prop { PRINT_X + width(string(R.string.film_print_plants).split('\n')[row], PRINT, 400, TextFont.SERIF) }
    val byHand = Prop { end.make(this).let { to -> FloatArray(2 * n) { val u = (it / 2) / (n - 1f); if (it % 2 == 0) mix(PRINT_X - 1f, to + 1f, u) else rowY(row) + 6f * sin(9f * u) - 5f * u + 2f } } }
    val straight = Prop { end.make(this).let { to -> FloatArray(2 * n) { if (it % 2 == 0) mix(PRINT_X - 1f, to + 1f, (it / 2) / (n - 1f)) else rowY(row) } } }
    val now = FloatArray(2 * n)
    val shots = arrayOf(
        Shot(0f, 0f, x = -14f, y = -84f, zoom = 1.12f, tilt = 43f, turn = 10f),
        Shot(.2f, 2.4f, x = -8f, y = -76f, zoom = 1.24f, tilt = 42f, turn = 2f),
        Shot(2.9f, 2f, x = 0f, y = -72f, zoom = 1.18f, tilt = 42f, turn = -6f),
    )
    return Scene(Mood.CLAY, 4.8f, 2.2f) { t ->
        camera(t, shots)
        val drawn = mix(part(t, .95f, 2.6f), soft(t, .95f, 2.6f), .6f)
        val caught = spring(t - 1.75f, .35f, .8f)
        sheet(PaperTemplate.BLANK) {
            trace(mix(byHand(), straight(), caught, now), drawn, mix(16f, PRINT * 1.12f, caught), MARK)
            picture(printed)
        }
        val line = byHand()
        val at = drawn * (n - 1)
        val i = at.toInt().coerceAtMost(n - 2)
        pen(mix(line[2 * i], line[2 * i + 2], at - i), mix(line[2 * i + 1], line[2 * i + 3], at - i), here = spring(t - .2f, .7f) - soft(t, 2.75f, 3.4f), sway = 5f * drawn)
    }
}

/** The yellow of the highlighter on white paper. */
private const val MARK = 0xFFFFE45C.toInt()
