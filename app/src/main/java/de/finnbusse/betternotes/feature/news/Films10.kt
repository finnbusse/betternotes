package de.finnbusse.betternotes.feature.news

import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import androidx.annotation.StringRes
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.TextFont
import de.finnbusse.betternotes.feature.news.stage.Mood
import de.finnbusse.betternotes.feature.news.stage.Painter
import de.finnbusse.betternotes.feature.news.stage.Pencil
import de.finnbusse.betternotes.feature.news.stage.Picture
import de.finnbusse.betternotes.feature.news.stage.Prop
import de.finnbusse.betternotes.feature.news.stage.Props
import de.finnbusse.betternotes.feature.news.stage.Role
import de.finnbusse.betternotes.feature.news.stage.Sheet
import de.finnbusse.betternotes.feature.news.stage.Shot
import de.finnbusse.betternotes.feature.news.stage.Typed
import de.finnbusse.betternotes.feature.news.stage.Words
import de.finnbusse.betternotes.feature.news.stage.Writing
import de.finnbusse.betternotes.feature.news.stage.hand
import de.finnbusse.betternotes.feature.news.stage.mix
import de.finnbusse.betternotes.feature.news.stage.part
import de.finnbusse.betternotes.feature.news.stage.soft
import de.finnbusse.betternotes.feature.news.stage.spring
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** The films of version 1.0, by the name of the feature. */
internal val films10: Map<String, () -> Scene> = mapOf(
    "schreiben" to ::fourPens,
    "halten" to ::heldStill,
    "pdf" to ::intoThePrint,
    "aufnahmen" to ::whatWasSaid,
    "whiteboard" to ::noEdge,
    "suche" to ::foundAgain,
)

// ---------------------------------------------------------------------- pens

/** The kinds of pen, by the line they leave. */
private enum class Nib { FOUNTAIN, BALLPOINT, FELT }

private const val WORD = 58f

/** A word as [nib] writes it. */
private fun inked(@StringRes text: Int, y: Float, nib: Nib): Prop<Writing> = Prop {
    Writing(string(text), -118f, y, WORD).apply {
        for (s in strokes) {
            val last = s.width.size - 1
            for (i in 0..last) {
                val a = max(0, i - 3)
                val b = min(last, i + 3)
                val dx = s.x[b] - s.x[a]
                val dy = s.y[b] - s.y[a]
                // the fountain pen presses where it goes down
                val down = max(0f, dy) / hypot(dx, dy).coerceAtLeast(1e-3f)
                s.width[i] = WORD * when (nib) {
                    Nib.FOUNTAIN -> .034f + .088f * down * down
                    Nib.BALLPOINT -> .042f
                    Nib.FELT -> .108f
                }
            }
        }
    }
}

/** Each pen writes its own name, and the highlighter marks one of them. */
private fun fourPens(): Scene {
    val rows = floatArrayOf(Sheet.line(6), Sheet.line(8), Sheet.line(10))
    val first = inked(R.string.editor_pen_fountain, rows[0], Nib.FOUNTAIN)
    val second = inked(R.string.editor_pen_ballpoint, rows[1], Nib.BALLPOINT)
    val third = inked(R.string.editor_pen_felt, rows[2], Nib.FELT)
    val end = Prop { first.make(this).end }
    val high = rows[0] - 15f
    val shots = arrayOf(
        Shot(0f, 0f, x = -36f, y = -76f, zoom = 1.62f, tilt = 41f, turn = 8f),
        Shot(1.0f, 3.2f, x = -30f, y = -18f, zoom = 1.62f, tilt = 39f, turn = -4f),
        Shot(4.0f, 1.8f, x = -8f, y = -38f, zoom = 1.44f, tilt = 41f, turn = -7f),
    )
    return Scene(Mood.NIGHT, 6.4f, 5.05f) { t ->
        camera(t, shots)
        val one = mix(part(t, .6f, 1.6f), soft(t, .6f, 1.6f), .4f)
        val two = mix(part(t, 1.95f, 2.7f), soft(t, 1.95f, 2.7f), .4f)
        val three = mix(part(t, 3.05f, 4.05f), soft(t, 3.05f, 4.05f), .4f)
        val marked = soft(t, 4.55f, 5.15f)
        val to = end() + 5f
        sheet {
            // the tip spreads when it is set down
            val set = part(t, 4.47f, 4.57f)
            if (set > 0f) line(-122f, high, mix(-122f, to, marked), high, 27f * set, YELLOW)
            write(first, one)
            write(second, two)
            write(third, three)
        }
        // from the end of one word to the beginning of the next in a small arc
        var tip = tip(first, one)
        var x = tip[0]
        var y = tip[1]
        var lift = tip[2]
        val a = soft(t, 1.6f, 1.95f)
        tip = tip(second, two)
        x = mix(x, tip[0], a)
        y = mix(y, tip[1], a)
        lift = mix(lift, tip[2], a) + arc(a)
        val b = soft(t, 2.7f, 3.05f)
        tip = tip(third, three)
        x = mix(x, tip[0], b)
        y = mix(y, tip[1], b)
        lift = mix(lift, tip[2], b) + arc(b)
        val c = soft(t, 4.1f, 4.55f)
        x = mix(x, mix(-122f, to, marked), c)
        y = mix(y, high, c)
        lift = lift * (1f - c) + arc(c)
        pen(x, y, lift, here = spring(t - .1f, .7f) - soft(t, 5.35f, 6f), sway = t * 5f)
    }
}

private const val YELLOW = 0xFFFFE45C.toInt()

/** How high the pen is on its way from one place to another. */
private fun arc(u: Float): Float = if (u <= 0f || u >= 1f) 0f else 24f * sin(PI.toFloat() * u)

// ---------------------------------------------------------------------- hold for a shape

/** A circle by hand is a little crooked. The pen rests at its end, and it is round. */
private fun heldStill(): Scene {
    val s = Sheet.SQUARE
    val r = 6f * s
    val n = 120
    val byHand = FloatArray(2 * n) {
        val u = (it / 2) / (n - 1f)
        val w = 2f * PI.toFloat() * 1.025f * u - 1.15f
        val off = 1f + .062f * sin(2f * w + .4f) + .034f * sin(3f * w + 2f) + .010f * sin(9f * w) + .05f * u
        if (it % 2 == 0) r * off * cos(w) else r * off * sin(w)
    }
    val round = FloatArray(2 * n) {
        val w = 2f * PI.toFloat() * (it / 2) / (n - 1f) - 1.15f
        if (it % 2 == 0) r * cos(w) else r * sin(w)
    }
    val now = FloatArray(2 * n)
    val at = FloatArray(2)
    val name = hand(R.string.film_orbit, -6f * s, 8.7f * s, 33f)
    val shots = arrayOf(
        Shot(0f, 0f, x = -10f, y = 14f, zoom = 1.26f, tilt = 42f, turn = 9f),
        Shot(.3f, 2.2f, x = 2f, y = 15f, zoom = 1.38f, tilt = 38f, turn = -2f),
        Shot(2.9f, 1.8f, x = 0f, y = 17f, zoom = 1.30f, tilt = 41f, turn = -8f),
    )
    return Scene(Mood.NIGHT, 5f, 2.95f) { t ->
        camera(t, shots)
        val drawn = mix(part(t, .6f, 1.9f), soft(t, .6f, 1.9f), .6f)
        val held = part(t, 2f, 2.55f)
        val clean = spring(t - 2.55f, .5f, .62f)
        sheet(PaperTemplate.GRID) {
            sun(mood.ink)
            write(name)
            if (clean > 0f) trace(byHand, 1f, 2.6f, alpha = .22f * (1f - part(t, 3.7f, 4.2f)))
            trace(mix(byHand, round, clean, now), drawn, mix(2.6f, 3.2f, clean.coerceIn(0f, 1f)), if (clean > 0f) mood.ink else 0)
            handAt(byHand, 1f, at)
            if (held > 0f && held < 1f) {
                ring(at[0], at[1], 5f + 5f * held, 1.2f, mood.ink, .3f)
                arc(at[0], at[1], 10f, held, 2.2f, mood.ink)
            }
            val sent = part(t, 2.55f, 3.05f)
            if (sent > 0f && sent < 1f) ring(at[0], at[1], 10f + 22f * sent, 2.4f * (1f - sent) + .3f, mood.ink, 1f - sent)
        }
        handAt(byHand, drawn, at)
        pen(at[0], at[1], here = spring(t - .1f, .7f) - soft(t, 3.35f, 4f), sway = 6f * drawn)
    }
}

/** A sun by hand: a disc and its rays. */
private fun Pencil.sun(color: Int) {
    disc(0f, 0f, 13f, color, .16f)
    ring(0f, 0f, 13f, 2.4f, color)
    for (i in 0 until 8) {
        val w = i * PI.toFloat() / 4f + .2f
        line(19f * cos(w), 19f * sin(w), 27f * cos(w), 27f * sin(w), 2.4f, color)
    }
}

// ---------------------------------------------------------------------- writing on a PDF

/** A printed page with empty lines: the pen fills them in. */
private fun intoThePrint(): Scene {
    val ash = hand(R.string.film_ash, 74f, -101f, 32f, Pencil.COLOURED)
    val crater = hand(R.string.film_crater, 74f, -40f, 32f, Pencil.COLOURED)
    val magma = hand(R.string.film_magma, 74f, 115f, 32f, Pencil.COLOURED)
    val shots = arrayOf(
        Shot(0f, 0f, x = 14f, y = -30f, zoom = 1.22f, tilt = 41f, turn = 7f),
        Shot(.3f, 2f, x = 40f, y = -42f, zoom = 1.42f, tilt = 38f, turn = -2f),
        Shot(2.1f, 2.4f, x = 14f, y = 2f, zoom = 1.20f, tilt = 38f, turn = -4f),
    )
    return Scene(Mood.NIGHT, 5.4f, 3.84f) { t ->
        camera(t, shots)
        val one = mix(part(t, .75f, 1.85f), soft(t, .75f, 1.85f), .4f)
        val two = mix(part(t, 2.65f, 3.95f), soft(t, 2.65f, 3.95f), .4f)
        sheet(PaperTemplate.BLANK) {
            picture(volcano)
            write(ash)
            write(crater, one)
            write(magma, two)
        }
        var tip = tip(crater, one)
        val x = tip[0]
        val y = tip[1]
        val lift = tip[2]
        val go = soft(t, 1.95f, 2.6f)
        tip = tip(magma, two)
        pen(mix(x, tip[0], go), mix(y, tip[1], go), mix(lift, tip[2], go) + 1.4f * arc(go), here = spring(t - .15f, .7f) - soft(t, 4.1f, 4.75f), sway = t * 5f)
    }
}

/** A printed cut through a volcano, with lines to write on. */
private val volcano = Picture(400f, 440f, shadow = false, near = 1.7f) {
    text(string(R.string.film_print_volcano), -98f, -158f, 25f, PRINTED, 700, font = TextFont.SERIF)
    // smoke
    paint.style = Paint.Style.FILL
    paint.color = 0xFFC9CBD3.toInt()
    val puffs = floatArrayOf(-58f, -78f, 13f, -66f, -96f, 17f, -46f, -104f, 20f, -26f, -116f, 19f, -34f, -88f, 15f, -52f, -62f, 9f)
    for (i in puffs.indices step 3) canvas.drawCircle(puffs[i], puffs[i + 1], puffs[i + 2], paint)
    // the mountain in its layers, cut open
    fun side(wide: Float, up: Float) = Path().apply {
        moveTo(-50f - wide, 74f)
        cubicTo(-50f - wide * .42f, 44f, -72f, up + 40f, -64f, up)
        lineTo(-36f, up)
        cubicTo(-28f, up + 40f, -50f + wide * .42f, 44f, -50f + wide, 74f)
        close()
    }
    val tones = intArrayOf(0xFFB9BDC9.toInt(), 0xFFD5D8E0.toInt(), 0xFFB9BDC9.toInt(), 0xFFE3E5EB.toInt())
    for (i in tones.indices) {
        paint.color = tones[i]
        canvas.drawPath(side(136f - 27f * i, -50f + 5f * i), paint)
    }
    paint.style = Paint.Style.STROKE
    paint.strokeJoin = Paint.Join.ROUND
    paint.color = PRINTED
    paint.strokeWidth = 2f
    canvas.drawPath(side(136f, -50f), paint)
    // the ground, the chamber below it and the way up
    canvas.drawLine(-190f, 74f, 190f, 74f, paint)
    paint.style = Paint.Style.FILL
    val fire = Path().apply {
        moveTo(-56f, -50f); lineTo(-44f, -50f)
        cubicTo(-43f, 0f, -42f, 60f, -34f, 92f)
        cubicTo(8f, 88f, 26f, 104f, 22f, 124f)
        cubicTo(16f, 152f, -110f, 154f, -124f, 126f)
        cubicTo(-130f, 104f, -104f, 88f, -66f, 92f)
        cubicTo(-58f, 60f, -57f, 0f, -56f, -50f)
        close()
    }
    paint.shader = LinearGradient(0f, -50f, 0f, 145f, 0xFF7B8093.toInt(), 0xFF3C4052.toInt(), Shader.TileMode.CLAMP)
    canvas.drawPath(fire, paint)
    paint.shader = null
    paint.style = Paint.Style.STROKE
    paint.strokeWidth = 1.8f
    paint.color = PRINTED
    canvas.drawPath(fire, paint)
    // what is asked for
    paint.strokeWidth = 1.1f
    for (p in arrayOf(floatArrayOf(-16f, -106f, 66f, -94f), floatArrayOf(-42f, -47f, 66f, -33f), floatArrayOf(4f, 120f, 66f, 122f))) {
        canvas.drawLine(p[0], p[1], p[2], p[3], paint)
        canvas.drawLine(p[2], p[3], 178f, p[3], paint)
    }
    paint.style = Paint.Style.FILL
    for (p in arrayOf(floatArrayOf(-16f, -106f), floatArrayOf(-42f, -47f), floatArrayOf(4f, 120f))) canvas.drawCircle(p[0], p[1], 2.6f, paint)
}

// ---------------------------------------------------------------------- recordings

private const val PLAYER = 316f
private const val TRACK_FROM = -98f
private const val TRACK = 196f

/** How long the recording is and where it is first, in seconds. */
private const val LONG = 190f
private const val AT_FIRST = 31f

/** When the word that is tapped was written. */
private const val WORD_AT = 124f

/** What has not been said yet is pale. A tap on a word, and the recording is at the moment it was written. */
private fun whatWasSaid(): Scene {
    val lines = listOf(R.string.film_storm_1, R.string.film_storm_2, R.string.film_storm_3, R.string.film_storm_4)
        .mapIndexed { i, words -> hand(words, -128f, ruled(NOTES, -12f) + i * NOTES, 34f) }
    val player = Props.card(PLAYER, 104f, 28f) {
        round(0f, 24f, 44f, 44f, 22f, colors.accent)
        icon(R.drawable.ms_pause_fill, 0f, 24f, 24f, colors.onAccent)
        icon(R.drawable.ms_replay_10, -52f, 24f, 24f)
        icon(R.drawable.ms_forward_10, 52f, 24f, 24f)
        icon(R.drawable.ms_close, PLAYER / 2f - 32f, 24f, 22f)
        round(-PLAYER / 2f + 40f, 24f, 50f, 32f, 12f, colors.card)
        text("1×", -PLAYER / 2f + 40f, 24f, 15f, weight = 600, align = Paint.Align.CENTER)
        text("3:10", PLAYER / 2f - 20f, -24f, 13.5f, colors.quiet, align = Paint.Align.RIGHT)
    }
    val clock = Prop { Words(8) }
    val shots = arrayOf(
        Shot(0f, 0f, x = 0f, y = -46f, z = 20f, zoom = 1.20f, tilt = 40f, turn = -6f),
        Shot(.5f, 3f, x = -2f, y = -46f, z = 16f, zoom = 1.25f, tilt = 37f, turn = 3f),
    )
    return Scene(Mood.NIGHT, 5.6f, 2.35f) { t ->
        camera(t, shots)
        val jumped = 1f - (1f - part(t, 1.42f, 1.8f)).let { it * it * it }
        val now = mix(AT_FIRST + t, WORD_AT + (t - 1.42f), jumped)
        // the ink follows the voice
        val said = if (t < 1.42f) .42f + .16f * t else 0f
        val goesOn = part(t, 1.7f, 4.9f)
        sheet(spacing = NOTES) {
            for (i in lines.indices) write(lines[i], alpha = PALE)
            write(lines[0], max(said, jumped))
            write(lines[1], alpha = jumped)
            write(lines[2], goesOn)
        }
        layer(Role.BAR, player, y = -112f, z = 38f) {
            val knob = TRACK_FROM + TRACK * now / LONG
            val dark = colors.accent
            rect((TRACK_FROM + knob - 6f) / 2f, -24f, knob - 6f - TRACK_FROM, 13f, 6.5f, dark)
            rect((knob + 6f + TRACK_FROM + TRACK) / 2f, -24f, TRACK_FROM + TRACK - knob - 6f, 13f, 6.5f, colors.chosen)
            rect(knob, -24f, 4f, 32f, 2f, dark)
            val seconds = now.toInt()
            label(clock().clear().add((seconds / 60).toFloat(), 0, '.').add(':').add('0' + seconds % 60 / 10).add('0' + seconds % 10), -PLAYER / 2f + 20f, -24f, 13.5f, colors.quiet, align = Paint.Align.LEFT)
        }
        val word = lines[2]()
        finger(word.x + 26f, word.y - 4f, 0f, here = spring(t - .35f, .75f) - soft(t, 1.75f, 2.4f), press = part(t, 1.24f, 1.34f) - part(t, 1.5f, 1.65f), since = t - 1.36f)
    }
}

/** The lines of these notes are so far apart. */
private const val NOTES = 38f

/** How much is seen of what has not been said yet, as the app has it. */
private const val PALE = .25f

// ---------------------------------------------------------------------- whiteboard

/** The board is so much larger than a sheet that no edge of it is ever seen. */
private const val BOARD = 2.4f

/** A square of its dots, as large as they are on every page. */
private val TILE = 20 * PaperTemplate.DOTTED.defaultSpacing
private val dots = Picture(TILE, TILE, shadow = false, near = 1.3f) {
    val apart = PaperTemplate.DOTTED.defaultSpacing
    for (i in 0 until 400) round((i % 20 - 9.5f) * apart, (i / 20 - 9.5f) * apart, 2.2f, 2.2f, 1.1f, colors.light.ruling, .47f)
}

private fun at(x: Float) = x / BOARD

/** One thought leads to the next, always further out, and the board goes on. */
private fun noEdge(): Scene {
    // each word in the middle of its place, however long it is
    fun name(@StringRes text: Int, x: Float, y: Float, size: Float = 52f) = Prop {
        val word = string(text)
        Writing(word, at(x) - Writing(word, 0f, 0f, at(size)).end / 2f, at(y + size * .3f), at(size))
    }
    val climate = name(R.string.film_climate, 0f, 0f, 56f)
    val air = name(R.string.film_air, -186f, -106f)
    val forest = name(R.string.film_forest, -196f, 126f)
    val sea = name(R.string.film_sea, 222f, -64f)
    val ice = name(R.string.film_ice, 398f, 74f)
    fun loop(x: Float, y: Float, rx: Float, ry: Float) = FloatArray(2 * 73) {
        val w = 2f * PI.toFloat() * 1.02f * (it / 2) / 72f - 2.6f
        val off = 1f + .03f * sin(2f * w + 1f)
        if (it % 2 == 0) at(x + rx * off * cos(w)) else at(y + ry * off * sin(w))
    }
    fun way(x1: Float, y1: Float, x2: Float, y2: Float, bend: Float) = FloatArray(2 * 25) {
        val u = (it / 2) / 24f
        if (it % 2 == 0) at(mix(x1, x2, u)) else at(mix(y1, y2, u) + bend * sin(PI.toFloat() * u))
    }
    val middle = loop(0f, 0f, 88f, 46f)
    val toAir = way(-68f, -30f, -134f, -92f, 10f)
    val toForest = way(-62f, 33f, -140f, 104f, -10f)
    val toSea = way(87f, -10f, 157f, -58f, -14f)
    val roundSea = loop(222f, -64f, 68f, 39f)
    val toIce = way(268f, -34f, 338f, 54f, 16f)
    val roundIce = loop(398f, 74f, 60f, 39f)
    val steps = arrayOf(toSea, roundSea, toIce, roundIce)
    // when each of them begins and ends, and the word in it
    val times = floatArrayOf(.7f, 1.05f, 1.15f, 1.65f, 2.55f, 2.95f, 3.05f, 3.5f)
    val spot = FloatArray(2)
    val shots = arrayOf(
        Shot(0f, 0f, x = 14f, y = 4f, zoom = 1.34f, tilt = 41f, turn = -7f),
        Shot(.8f, 1.7f, x = 176f, y = -36f, zoom = 1.40f, tilt = 39f, turn = -1f),
        Shot(2.2f, 1.3f, x = 340f, y = 28f, zoom = 1.40f, tilt = 39f, turn = 5f),
        Shot(4.1f, 1.8f, x = 102f, y = 14f, zoom = .54f, tilt = 38f, turn = -4f),
    )
    return Scene(Mood.NIGHT, 6.4f, 4.0f) { t ->
        camera(t, shots)
        val ink = 2.6f / BOARD
        val one = part(t, 1.75f, 2.4f)
        val two = part(t, 3.6f, 4.1f)
        sheet(PaperTemplate.BLANK, scale = BOARD) {
            for (i in 0 until 25) picture(dots, at((i % 5 - 2) * TILE), at((i / 5 - 2) * TILE), 1f / BOARD)
            area(middle, mood.ink, .10f)
            trace(middle, 1f, 1.2f * ink, mood.ink)
            write(climate)
            trace(toAir, 1f, ink)
            write(air)
            trace(toForest, 1f, ink)
            write(forest)
            for (i in 0..3) trace(steps[i], part(t, times[2 * i], times[2 * i + 1]), ink, if (i % 2 == 0) 0 else mood.ink)
            write(sea, one)
            write(ice, two)
        }
        var i = 0
        while (i < 3 && t >= times[2 * i + 2]) i++
        handAt(steps[i], part(t, times[2 * i], times[2 * i + 1]), spot)
        var x = spot[0]
        var y = spot[1]
        var lift = 0f
        if (i < 3) {
            val go = soft(t, times[2 * i + 1], times[2 * i + 2])
            handAt(steps[i + 1], 0f, spot)
            x = mix(x, spot[0], go)
            y = mix(y, spot[1], go)
            lift = arc(go) / BOARD
        }
        // the word comes when the loop is closed, and the next way begins at the loop
        val inSea = soft(t, 1.65f, 1.75f) - soft(t, 2.4f, 2.55f)
        val tip = tip(sea, one)
        x = mix(x, tip[0], inSea)
        y = mix(y, tip[1], inSea)
        lift = max(lift, tip[2] * inSea + arc(inSea) / BOARD)
        val inIce = soft(t, 3.5f, 3.6f)
        val end = tip(ice, two)
        x = mix(x, end[0], inIce)
        y = mix(y, end[1], inIce)
        lift = max(lift, end[2] * inIce + arc(inIce) / BOARD)
        pen(x * BOARD, y * BOARD, lift * BOARD, here = spring(t - .1f, .7f) - soft(t, 4.2f, 4.9f), sway = t * 4f)
    }
}

// ---------------------------------------------------------------------- search

private const val FIELD = 300f

/** A word is typed, the place in the PDF is there, and a tap opens the page where it stands. */
private fun foundAgain(): Scene {
    val field = Picture(FIELD + 4f, 56f, 26f) {
        surface(FIELD, 52f, 26f)
        icon(R.drawable.ms_search, -FIELD / 2f + 30f, 0f, 24f)
        icon(R.drawable.ms_close, FIELD / 2f - 28f, 0f, 22f, colors.quiet)
    }
    val word = Prop { Typed(string(R.string.film_print_query), 21f) }
    val card = Props.card(FIELD, 140f, 26f) {
        round(0f, -32f, FIELD - 14f, 58f, 19f, colors.card)
        round(-FIELD / 2f + 44f, -32f, 54f, 40f, 8f, -0x1)
        for (i in 0..3) round(-FIELD / 2f + 42f - (if (i == 3) 7f else 0f), -43f + 7.5f * i, if (i == 3) 26f else 40f, 2.6f, 1.3f, 0xFF9A9CA8.toInt())
        text(string(R.string.film_print_tide_book), -FIELD / 2f + 84f, -41f, 17f, weight = 600)
        text(string(R.string.search_kind_pdf), -FIELD / 2f + 84f, -21f, 13f, colors.quiet)
        hit()
    }
    val touched = Picture(FIELD, 140f, shadow = false) {
        round(0f, 33f, FIELD - 14f, 60f, 19f, colors.chosen)
        words()
    }
    val page = Picture(420f, 330f, shadow = false, near = 1.5f) {
        text(string(R.string.film_print_tide), -160f, -106f, 32f, PRINTED, 700, font = TextFont.SERIF)
        string(R.string.film_print_tide_text).split('\n').forEachIndexed { i, line -> text(line.replace("|", ""), -160f, -50f + 34f * i, 19f, PRINTED, 400, font = TextFont.SERIF) }
    }
    // where the word stands on the page: from, to and its height
    val place = Prop {
        val lines = string(R.string.film_print_tide_text).split('\n')
        val i = lines.indexOfFirst { '|' in it }
        val parts = lines[i].split('|')
        val from = -160f + width(parts[0], 19f, 400, TextFont.SERIF)
        floatArrayOf(from, from + width(parts[1], 19f, 400, TextFont.SERIF), -50f + 34f * i)
    }
    val shots = arrayOf(
        Shot(0f, 0f, x = -10f, y = -34f, z = 40f, zoom = 1.20f, tilt = 38f, turn = 7f),
        Shot(.3f, 2f, x = -2f, y = -18f, z = 40f, zoom = 1.30f, tilt = 36f, turn = 1f),
        Shot(2.7f, 1.9f, x = 4f, y = -24f, zoom = 1.19f, tilt = 37f, turn = -4f),
    )
    return Scene(Mood.NIGHT, 5.4f, 2.55f) { t ->
        camera(t, shots)
        val there = spring(t - 1.35f, .55f, .86f)
        val press = part(t, 2.44f, 2.54f) - part(t, 2.74f, 2.9f)
        val open = spring(t - 2.72f, .8f)
        val gone = part(t, 2.75f, 3.05f)
        sheet()
        val lit = part(t, 3.35f, 3.6f)
        if (gone < 1f) {
            layer(Role.BAR, field, y = -98f, z = 44f, alpha = 1f - gone) { with(word()) { type(((t - .45f) * 6f).coerceAtLeast(0f), -FIELD / 2f + 54f, 0f, colors.text, if (colors.dark) mood.pale else mood.ink) } }
            if (there > 0f) layer(Role.CARD, card, y = 14f + 30f * (1f - there), z = 40f, alpha = part(there, 0f, .5f) * (1f - gone)) { picture(touched, alpha = press) }
        }
        if (open > 0f) {
            sheet(PaperTemplate.BLANK, y = mix(47f, 0f, open), z = mix(48f, 6f, open), scale = mix(.34f, 1f, open), alpha = part(open, 0f, .3f), role = Role.PAGE_2) {
                val p = place()
                rect((p[0] + p[1]) / 2f, p[2], p[1] - p[0] + 7f, 27f, 5f, mood.ink, .26f * lit)
                picture(page)
            }
        }
        finger(64f, 60f, 45f, here = spring(t - 1.6f, .7f) - soft(t, 2.75f, 3.3f), press = press, since = t - 2.48f)
    }
}

private fun Painter.hit() {
    round(0f, 33f, FIELD - 14f, 60f, 19f, colors.card)
    words()
}

/** The passage with the word in it, and where it stands. */
private fun Painter.words() {
    var x = -FIELD / 2f + 26f
    string(R.string.film_print_tide_hit).split('|').forEachIndexed { i, part -> x += text(part, x, 24f, 15.5f, if (i == 1) colors.text else colors.quiet, if (i == 1) 750 else 450) }
    text(context.getString(R.string.search_hit_label, string(R.string.search_kind_pdf), 12), -FIELD / 2f + 26f, 45f, 12.5f, colors.quiet)
}
