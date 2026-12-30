package de.finnbusse.betternotes.feature.news

import android.graphics.BlurMaskFilter
import android.graphics.Paint
import android.graphics.Path
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.news.stage.Mood
import de.finnbusse.betternotes.feature.news.stage.Painter
import de.finnbusse.betternotes.feature.news.stage.Pencil
import de.finnbusse.betternotes.feature.news.stage.Picture
import de.finnbusse.betternotes.feature.news.stage.Prop
import de.finnbusse.betternotes.feature.news.stage.Role
import de.finnbusse.betternotes.feature.news.stage.Sheet
import de.finnbusse.betternotes.feature.news.stage.Shot
import de.finnbusse.betternotes.feature.news.stage.Words
import de.finnbusse.betternotes.feature.news.stage.after
import de.finnbusse.betternotes.feature.news.stage.hand
import de.finnbusse.betternotes.feature.news.stage.mix
import de.finnbusse.betternotes.feature.news.stage.part
import de.finnbusse.betternotes.feature.news.stage.soft
import de.finnbusse.betternotes.feature.news.stage.spring
import java.text.DecimalFormatSymbols
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** The films of version 1.4, by the name of the feature. */
internal val films14: Map<String, () -> Scene> = mapOf(
    "kritzeln" to ::scribble,
    "einkreisen" to ::encircle,
    "auswahl" to ::toOtherPage,
    "ecken" to ::corners,
)

/** A word is wrong: the pen scribbles through it, it is gone, and the right one is written in its place. */
private fun scribble(): Scene {
    val title = hand(R.string.film_breathing, -160f, Sheet.line(1) + 3f, 42f)
    val first = hand("C₆H₁₂O₆ + 6 O₂", -160f, Sheet.line(3), 32f)
    val place = hand(R.string.film_place, -160f, Sheet.line(5), 32f)
    val wrong = after(place, R.string.film_nucleus)
    val right = after(place, R.string.film_mitochondria)
    val over = Prop { wrong.make(this).let { zigzag(it.x, it.end, Sheet.line(5) - 8f) } }
    val shots = arrayOf(
        Shot(0f, 0f, x = -36f, y = -150f, zoom = 1.08f, tilt = 48f, turn = -10f),
        Shot(.1f, 1.7f, x = -34f, y = -138f, zoom = 1.36f, tilt = 45f, turn = -6f),
        Shot(2.1f, 2.8f, x = -14f, y = -146f, zoom = 1.24f, tilt = 47f, turn = 4f),
    )
    return Scene(Mood.DAWN, 5.8f, 1.72f) { t ->
        camera(t, shots)
        val scribbled = part(t, .85f, 1.8f)
        val gone = part(t, 2.0f, 2.2f)
        val written = mix(part(t, 2.75f, 4.75f), soft(t, 2.75f, 4.75f), .5f)
        sheet {
            write(title)
            write(first)
            write(place)
            write(wrong, alpha = 1f - gone)
            trace(over(), scribbled, 2.4f, alpha = 1f - gone)
            write(right, written)
        }
        val line = over()
        val at = scribbled * (line.size / 2 - 1)
        val i = at.toInt().coerceAtMost(line.size / 2 - 2)
        val tip = tip(right, written)
        val moves = spring(t - 2.15f, .6f)
        val x = mix(mix(line[2 * i], line[2 * i + 2], at - i), tip[0], moves)
        val y = mix(mix(line[2 * i + 1], line[2 * i + 3], at - i), tip[1], moves)
        val lift = tip[2] * moves + 26f * sin(PI.toFloat() * moves.coerceIn(0f, 1f))
        pen(x, y, lift, here = spring(t - .2f, .7f) - soft(t, 4.95f, 5.6f), sway = t * 5f)
    }
}

/** What a hand draws that scribbles something out, from [x1] to [x2] round the height [y]: up and down, a little further each time. */
internal fun zigzag(x1: Float, x2: Float, y: Float, size: Float = 1f): FloatArray {
    val n = 160
    return FloatArray(2 * n) {
        val u = (it / 2) / (n - 1f)
        val w = u * 2f * PI.toFloat() * 6.5f
        val up = sin(w) * (1f - .12f * sin(w * .31f))
        if (it % 2 == 0) mix(x1 - 4f, x2 + 2f, u) + 5f * size * up else y - 12.5f * size * up + 1.5f * sin(w * .23f)
    }
}

/** The pen goes round a formula and rests: the line closes to a frame, and without being lifted the pen pulls the formula away. */
private fun encircle(): Scene {
    val s = Sheet.SQUARE
    val title = hand(R.string.film_forces, -11f * s, -14f * s, 42f)
    val mass = hand("m = 4 kg", -11f * s, -3f * s, 32f)
    val faster = hand("a = 3 m/s²", -11f * s, 0f, 32f)
    val formula = hand("F = m · a", -11f * s, -8f * s, 44f, Mood.NIGHT.ink)
    val loop = Prop { formula.make(this).let { round((it.x + it.end) / 2f, it.y - 13f, (it.end - it.x) / 2f + 26f, 33f) } }
    val frame = Prop { formula.make(this).let { Pencil.frame((it.x + it.end) / 2f, it.y - 13f, it.end - it.x + 26f, 56f, 3f) } }
    val closing = FloatArray(2 * 97)
    val shots = arrayOf(
        Shot(0f, 0f, x = -50f, y = -122f, zoom = 1.1f, tilt = 46f, turn = 9f),
        Shot(.1f, 1.9f, x = -58f, y = -112f, zoom = 1.32f, tilt = 43f, turn = 4f),
        Shot(2.6f, 2.2f, x = 2f, y = -84f, zoom = 1.06f, tilt = 45f, turn = -6f),
    )
    return Scene(Mood.NIGHT, 5.2f, 3.3f) { t ->
        camera(t, shots)
        val drawn = soft(t, .65f, 1.75f)
        val closed = 1f - (1f - part(t, 2.25f, 2.65f)).let { it * it * it }
        val pulled = soft(t, 2.85f, 3.9f)
        val dx = 11f * s * pulled
        val dy = 5f * s * pulled
        val framed = 1f - part(t, 4.5f, 4.8f)
        sheet(PaperTemplate.GRID) {
            write(title)
            write(mass)
            write(faster)
            write(formula, dx = dx, dy = dy)
            trace(loop(), drawn, 2.2f, alpha = 1f - part(closed, 0f, .5f))
            if (closed > 0f && framed > 0f) {
                mix(loop(), frame(), closed, closing)
                moved(dx, dy) {
                    dashes(closing, 1f - closed, 1.8f, mood.ink, framed)
                    val dots = part(t, 2.55f, 2.8f)
                    val f = formula()
                    handles((f.x + f.end) / 2f, f.y - 13f, f.end - f.x + 26f, 56f, .8f * dots, mood.ink, framed)
                }
            }
            // the pen rests
            val rest = part(t, 1.8f, 2.3f)
            if (rest > 0f && rest < 1f) ring(loop()[2 * 96], loop()[2 * 96 + 1], 4f + 16f * rest, 1.6f, mood.ink, 1f - rest)
        }
        val line = loop()
        val at = drawn * 96f
        val i = at.toInt().coerceAtMost(95)
        pen(
            mix(line[2 * i], line[2 * i + 2], at - i) + dx, mix(line[2 * i + 1], line[2 * i + 3], at - i) + dy,
            here = spring(t - .1f, .7f) - soft(t, 4.05f, 4.7f), sway = 6f * drawn,
        )
    }
}

/** A loop as a hand draws it: not quite round, and a little too far at the end. */
private fun round(x: Float, y: Float, rx: Float, ry: Float): FloatArray = FloatArray(2 * 97) {
    val u = (it / 2) / 96f
    val w = 2f * PI.toFloat() * 1.03f * u - PI.toFloat() / 2f
    val off = 1f + .05f * sin(2f * w + .6f) + .05f * u
    if (it % 2 == 0) x + rx * off * cos(w) else y + ry * off * sin(w)
}

/** A drawing is pulled from one page onto the page beside it. */
private fun toOtherPage(): Scene {
    val left = hand(R.string.film_cell, -10f * Sheet.SQUARE, Sheet.line(3), 42f)
    val leftText = hand(R.string.film_cell_wall, -10f * Sheet.SQUARE, Sheet.line(12), 32f)
    val right = hand(R.string.film_exam, -10f * Sheet.SQUARE, Sheet.line(3), 42f)
    val rightText = hand(R.string.film_exam_draw, -10f * Sheet.SQUARE, Sheet.line(5), 32f)
    val cell = Picture(190f, 134f, shadow = false, near = 1.6f) { plantCell(Mood.PINE.ink, 255) }
    val under = Picture(210f, 154f, shadow = false, near = .7f) {
        paint.maskFilter = BlurMaskFilter(4f, BlurMaskFilter.Blur.NORMAL)
        plantCell(Mood.PINE.shadow(true), 90)
    }
    val frame = Pencil.frame(0f, 0f, 178f, 126f, 3f)
    val edge = Pencil.frame(0f, 0f, Sheet.WIDTH - 3f, Sheet.HEIGHT - 3f, 1f)
    val side = Sheet.WIDTH / 2f + 5f
    val shots = arrayOf(
        Shot(0f, 0f, x = -150f, y = -60f, zoom = .92f, tilt = 45f, turn = -9f),
        Shot(.9f, 2.6f, x = 140f, y = -66f, zoom = .92f, tilt = 43f, turn = 7f),
    )
    return Scene(Mood.PINE, 5f, 2.15f) { t ->
        camera(t, shots)
        val lifted = soft(t, .95f, 1.2f) - soft(t, 2.95f, 3.2f)
        val pulled = soft(t, 1.25f, 2.85f)
        val x = mix(-side - 24f, side - 16f, pulled)
        val y = mix(-62f, -20f, pulled) - 26f * sin(PI.toFloat() * pulled)
        val framed = part(t, .35f, .6f) - part(t, 3.7f, 4f)
        val over = part(x, -30f, 50f) - part(t, 2.95f, 3.3f)
        sheet(PaperTemplate.RULED, x = -side) {
            write(left)
            write(leftText)
        }
        sheet(PaperTemplate.RULED, x = side, role = Role.PAGE_2) {
            write(right)
            write(rightText)
            if (over > 0f) trace(edge, 1f, 2.6f, mood.ink, over, closed = true)
        }
        layer(Role.CARD_2, under, x + 11f * lifted, y + 15f * lifted, z = .1f, alpha = lifted)
        layer(Role.CARD, cell, x, y, z = .2f + 30f * lifted, scale = 1f + .03f * lifted) {
            if (framed > 0f) {
                trace(frame, 1f, 1.7f, mood.ink, framed, closed = true)
                handles(0f, 0f, 178f, 126f, .8f * framed, mood.ink)
            }
        }
        finger(x + 26f, y + 22f, .2f + 31f * lifted, here = spring(t - .3f, .7f) - soft(t, 3.2f, 3.8f), press = lifted, since = t - .95f)
    }
}

/** A plant cell as one draws it in biology: wall, vacuole, nucleus and a few grains. */
private fun Painter.plantCell(color: Int, alpha: Int) {
    val wall = Path().apply {
        moveTo(-72f, -40f)
        cubicTo(-40f, -56f, 44f, -54f, 70f, -42f)
        cubicTo(84f, -20f, 82f, 26f, 68f, 42f)
        cubicTo(30f, 54f, -44f, 54f, -70f, 42f)
        cubicTo(-84f, 20f, -84f, -22f, -72f, -40f)
        close()
    }
    val vacuole = Path().apply {
        moveTo(-14f, -30f)
        cubicTo(20f, -40f, 58f, -30f, 58f, -4f)
        cubicTo(58f, 24f, 20f, 34f, -8f, 26f)
        cubicTo(-28f, 18f, -30f, -22f, -14f, -30f)
        close()
    }
    fun ink(share: Float, width: Float) {
        paint.color = color
        paint.alpha = (alpha * share).toInt()
        paint.style = if (width > 0f) Paint.Style.STROKE else Paint.Style.FILL
        paint.strokeWidth = width
    }
    paint.strokeJoin = Paint.Join.ROUND
    ink(.10f, 0f)
    canvas.drawPath(wall, paint)
    ink(1f, 3.2f)
    canvas.drawPath(wall, paint)
    ink(.14f, 0f)
    canvas.drawPath(vacuole, paint)
    ink(.8f, 1.7f)
    canvas.drawPath(vacuole, paint)
    ink(.35f, 0f)
    canvas.drawCircle(-50f, -8f, 14f, paint)
    ink(1f, 2f)
    canvas.drawCircle(-50f, -8f, 14f, paint)
    ink(1f, 0f)
    canvas.drawCircle(-47f, -10f, 4.4f, paint)
    ink(.75f, 0f)
    for (i in GRAINS.indices step 3) {
        canvas.save()
        canvas.translate(GRAINS[i], GRAINS[i + 1])
        canvas.rotate(GRAINS[i + 2])
        canvas.drawOval(-7f, -3.8f, 7f, 3.8f, paint)
        canvas.restore()
    }
    paint.style = Paint.Style.FILL
}

/** The grains of the cell: x, y and turn of each. */
private val GRAINS = floatArrayOf(-40f, 30f, 20f, 4f, 41f, -4f, 50f, 33f, -30f, 70f, 2f, 80f, 40f, -41f, 8f, -26f, -41f, -10f)

/** A corner of a triangle is pulled: its two sides and the angle between them are said beside it, in true centimetres. */
private fun corners(): Scene {
    val s = Sheet.SQUARE
    val pill = Picture(204f, 48f, 22f) { surface(200f, 44f, 22f) }
    val said = Prop { Words(32) }
    val comma = Prop { DecimalFormatSymbols.getInstance(context.resources.configuration.locales[0]).decimalSeparator }
    val shape = FloatArray(6)
    val shots = arrayOf(
        Shot(0f, 0f, x = -14f, y = -10f, zoom = 1.02f, tilt = 44f, turn = 11f),
        Shot(.5f, 3.2f, x = 6f, y = -26f, zoom = 1.12f, tilt = 41f, turn = -7f),
    )
    return Scene(Mood.CLAY, 5.2f, 2.75f) { t ->
        camera(t, shots)
        val first = soft(t, 1.05f, 2.15f)
        val second = soft(t, 2.45f, 3.4f)
        val cx = s * (-5f + 8f * first + 2f * second)
        val cy = s * (-3f - 6f * first + 3f * second)
        shape[0] = -8f * s
        shape[1] = 6f * s
        shape[2] = 7f * s
        shape[3] = 6f * s
        shape[4] = cx
        shape[5] = cy
        val held = spring(t - .95f, .35f, .7f) - soft(t, 3.6f, 3.8f)
        val chosen = part(t, .1f, .35f) - part(t, 4.3f, 4.6f)
        sheet(PaperTemplate.GRID) {
            area(shape, mood.ink, .10f)
            line(shape[0], shape[1], shape[2], shape[3], 3.2f, mood.ink)
            line(shape[2], shape[3], cx, cy, 3.2f, mood.ink)
            line(cx, cy, shape[0], shape[1], 3.2f, mood.ink)
            handle(shape[0], shape[1], chosen, mood.ink)
            handle(shape[2], shape[3], chosen, mood.ink)
            handle(cx, cy, chosen * (1f + .5f * held), mood.ink)
        }
        val told = part(t, 1f, 1.2f) - part(t, 3.7f, 3.95f)
        if (told > 0f) {
            layer(Role.CHIP, pill, cx + 6f, cy - 58f, z = 26f + 8f * told, scale = .9f + .1f * told, alpha = told) {
                val a = hypot(cx - shape[0], cy - shape[1])
                val b = hypot(cx - shape[2], cy - shape[3])
                val angle = Math.toDegrees(acos(((shape[0] - cx) * (shape[2] - cx) + (shape[1] - cy) * (shape[3] - cy)) / (a * b).toDouble())).toFloat()
                val words = said().clear().add(a / Sheet.CM, 1, comma()).add(" cm · ").add(b / Sheet.CM, 1, comma()).add(" cm · ").add(angle, 0, comma()).add('°')
                label(words, 0f, 0f, 16f, colors.text)
            }
        }
        finger(cx + 5f, cy + 9f, 0f, here = spring(t - .35f, .7f) - soft(t, 3.75f, 4.35f), press = held.coerceIn(0f, 1f), since = t - .97f)
    }
}
