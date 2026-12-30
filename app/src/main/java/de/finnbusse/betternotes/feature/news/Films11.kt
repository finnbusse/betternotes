package de.finnbusse.betternotes.feature.news

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.TextFont
import de.finnbusse.betternotes.feature.news.stage.Mood
import de.finnbusse.betternotes.feature.news.stage.Painter
import de.finnbusse.betternotes.feature.news.stage.Picture
import de.finnbusse.betternotes.feature.news.stage.Prop
import de.finnbusse.betternotes.feature.news.stage.Props
import de.finnbusse.betternotes.feature.news.stage.Props.print
import de.finnbusse.betternotes.feature.news.stage.Role
import de.finnbusse.betternotes.feature.news.stage.Sheet
import de.finnbusse.betternotes.feature.news.stage.Shot
import de.finnbusse.betternotes.feature.news.stage.Typed
import de.finnbusse.betternotes.feature.news.stage.Words
import de.finnbusse.betternotes.feature.news.stage.hand
import de.finnbusse.betternotes.feature.news.stage.mix
import de.finnbusse.betternotes.feature.news.stage.part
import de.finnbusse.betternotes.feature.news.stage.soft
import de.finnbusse.betternotes.feature.news.stage.spring
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** The films of version 1.1, by the name of the feature. */
internal val films11: Map<String, () -> Scene> = mapOf(
    "bleistift" to ::shading,
    "seitentext" to ::overThePage,
    "inhalt" to ::toTheChapter,
    "lesen" to ::onlyReading,
)

/** Print on a page. */
internal const val PRINTED = 0xFF22252F.toInt()

/** Where the hand is that has drawn [points] as far as [upTo], into [out]. */
internal fun handAt(points: FloatArray, upTo: Float, out: FloatArray): FloatArray {
    val last = points.size / 2 - 1
    val at = upTo.coerceIn(0f, 1f) * last
    val i = at.toInt().coerceAtMost(last - 1)
    out[0] = mix(points[2 * i], points[2 * i + 2], at - i)
    out[1] = mix(points[2 * i + 1], points[2 * i + 3], at - i)
    return out
}

// ---------------------------------------------------------------------- pencil

private const val BALL = 82f
private const val LEAD = 0xFF30323C.toInt()

/** A ball gets its shadow: a thin line with the tip, then the pencil lies flat and its strokes are wide, pale first and darker with each time. */
private fun shading(): Scene {
    val title = hand(R.string.film_light, -122f, -112f, 38f)
    val round = FloatArray(2 * 97) {
        val w = 2f * PI.toFloat() * 1.02f * (it / 2) / 96f - 2.2f
        val r = BALL * (1f + .012f * sin(2f * w + 1f))
        if (it % 2 == 0) r * cos(w) else r * sin(w)
    }
    val pale = hatching(.02f, 8, 24f)
    val darker = hatching(.44f, 6, 20f)
    val darkest = hatching(.74f, 4, 15f)
    val below = FloatArray(2 * 60) {
        val u = (it / 2) / 59f
        val row = u * 5f
        val wide = 1f - .13f * row
        val along = row % 1f
        val x = if (row.toInt() % 2 == 0) along else 1f - along
        if (it % 2 == 0) mix(-16f, 150f * wide, x) else BALL * .93f + 5.5f * row - 12f * x
    }
    val tooth = Picture(330f, 250f, shadow = false, near = 2f) { tooth(330f, 250f) }
    val at = FloatArray(2)
    val shots = arrayOf(
        Shot(0f, 0f, x = -10f, y = -28f, zoom = 1.28f, tilt = 42f, turn = 8f),
        Shot(.3f, 2.4f, x = 14f, y = 2f, zoom = 1.62f, tilt = 39f, turn = -3f),
        Shot(3.5f, 1.9f, x = 8f, y = -22f, zoom = 1.32f, tilt = 41f, turn = -8f),
    )
    return Scene(Mood.NIGHT, 5.6f, 3.15f) { t ->
        camera(t, shots)
        val lined = soft(t, .55f, 1.3f)
        val first = part(t, 1.6f, 2.5f)
        val second = part(t, 2.6f, 3.25f)
        val third = part(t, 3.35f, 3.8f)
        val ground = part(t, 3.95f, 4.4f)
        sheet(PaperTemplate.BLANK) {
            trace(below, ground, 15f, LEAD, .30f)
            trace(pale, first, 24f, LEAD, .24f)
            trace(darker, second, 20f, LEAD, .34f)
            trace(darkest, third, 15f, LEAD, .52f)
            trace(round, lined, 2.4f, LEAD, .85f)
            picture(tooth, 30f, 8f)
            write(title)
        }
        val line = if (t < 1.45f) handAt(round, lined, at) else if (t < 2.55f) handAt(pale, first, at) else if (t < 3.3f) handAt(darker, second, at) else if (t < 3.88f) handAt(darkest, third, at) else handAt(below, ground, at)
        pen(line[0], line[1], here = spring(t - .1f, .7f) - soft(t, 4.5f, 5.1f), sway = t * 4f)
    }
}

/** The shaded side of the ball, from line number [from] (0: through its middle, 1: its edge) on: [rows] strokes [width] wide from pole to pole. */
private fun hatching(from: Float, rows: Int, width: Float): FloatArray {
    val n = 14
    val r = BALL - width / 2f - 1f
    return FloatArray(2 * n * rows) {
        val row = it / 2 / n
        val k = it / 2 % n / (n - 1f)
        // from pole to pole and back again
        val v = (if (row % 2 == 0) 2f * k - 1f else 1f - 2f * k) * .93f
        val out = mix(from, 1f, row / (rows - 1f)) * sqrt(1f - v * v)
        // the light comes from the upper left
        if (it % 2 == 0) r * (.8f * v + .6f * out) else r * (-.6f * v + .8f * out)
    }
}

/** The tooth of the paper: where it lies deep the lead leaves nothing. */
private fun Painter.tooth(width: Float, height: Float) {
    val w = (width * 1.7f).toInt()
    val h = (height * 1.7f).toInt()
    val random = Random(7)
    val deep = FloatArray(w * h + w) { random.nextFloat() }
    val px = IntArray(w * h) { i -> (225 * part((2f * deep[i] + deep[i + 1] + deep[i + w]) / 4f, .46f, .72f)).toInt() shl 24 or 0xFFFFFF }
    paint.alpha = 255
    canvas.drawBitmap(Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888), null, RectF(-width / 2f, -height / 2f, width / 2f, height / 2f), paint)
}

// ---------------------------------------------------------------------- page text

/** Text is typed over the whole page. Where the page is full it goes on at the top of the next one. */
private fun overThePage(): Scene {
    val small = .72f
    val apart = 34f
    val size = 18f
    val lines = Prop { string(R.string.film_print_water).split('\n').map { Typed(it, size) } }
    val before = Prop { string(R.string.film_print_water).split('\n').map(::Words) }
    val left = -Sheet.WIDTH / 2f + 56.7f
    val first = -Sheet.HEIGHT / 2f + 3 * apart
    // the last ruled line that leaves the lower margin free
    val last = first + ((Sheet.HEIGHT - 42.5f - 3 * apart) / apart).toInt() * apart
    val next = Sheet.HEIGHT + 16f
    val full = 5
    val shots = arrayOf(
        Shot(0f, 0f, x = -34f, y = (last - 40f) * small, zoom = 1.42f, tilt = 38f, turn = -7f),
        Shot(1.1f, 2.3f, x = -22f, y = (last + next + first) / 2f * small + 8f, zoom = 1.36f, tilt = 40f, turn = 4f),
    )
    return Scene(Mood.NIGHT, 5f, 3.35f) { t ->
        camera(t, shots)
        // so many letters have been typed since, from the line before the last one of the page on
        val typed = 24f + (t - .4f).coerceAtLeast(0f) * 27f
        val words = lines()
        val a = typed.coerceAtMost(words[full - 1].text.length.toFloat())
        val b = (typed - words[full - 1].text.length).coerceAtLeast(0f)
        val c = b - words[full].text.length
        val caret = mood.ink
        sheet(scale = small, spacing = apart) {
            for (i in 0 until full - 1) label(before()[i], left, last - (full - 1 - i) * apart - 12f, size, PRINTED, align = Paint.Align.LEFT)
            with(words[full - 1]) { type(a, left, last - 12f, PRINTED, caret.takeIf { b <= 0f } ?: NOTHING) }
        }
        sheet(y = next * small, scale = small, spacing = apart, role = Role.PAGE_2) {
            if (b > 0f) with(words[full]) { type(b, left, first - 12f, PRINTED, caret.takeIf { c <= 0f } ?: NOTHING) }
            if (c > 0f) with(words[full + 1]) { type(c, left, first + apart - 12f, PRINTED, caret) }
        }
    }
}

/** A colour nobody sees. */
private const val NOTHING = 0x01FFFFFF

// ---------------------------------------------------------------------- contents of a PDF

private const val LIST = 196f
private val CHAPTERS = intArrayOf(4, 11, 24, 37)

private fun chapterY(i: Int) = -46f + i * 50f

/** The contents of a book beside its page: a tap on a chapter, and its page is there. */
private fun toTheChapter(): Scene {
    fun Painter.chapter(i: Int, chosen: Boolean) {
        round(0f, chapterY(i), LIST - 24f, 48f, if (i == 0 || i == 3) 14f else 6f, if (chosen) colors.chosen else colors.card)
        text(string(R.string.film_print_chapters).split('\n')[i], -LIST / 2f + 26f, chapterY(i), 16f, weight = if (chosen) 600 else 500)
        text(CHAPTERS[i].toString(), LIST / 2f - 26f, chapterY(i), 14f, if (chosen) colors.text else colors.quiet, align = Paint.Align.RIGHT)
    }
    val list = Props.card(LIST, 256f, 28f) {
        icon(R.drawable.ms_arrow_back, -LIST / 2f + 28f, -98f, 22f)
        text(string(R.string.editor_contents), -LIST / 2f + 52f, -98f, 21f, weight = 650)
        for (i in 0..3) chapter(i, false)
    }
    val marks = List(4) { i -> Picture(LIST + 4f, 260f, shadow = false) { chapter(i, true) } }
    fun page(chapter: Int, figure: Painter.() -> Unit) = Picture(300f, 420f, shadow = false, near = 1.6f) {
        text((chapter + 1).toString(), 0f, -190f, 20f, PRINTED, 500, Paint.Align.CENTER, TextFont.SERIF)
        text(string(R.string.film_print_chapters).split('\n')[chapter], 0f, -158f, 29f, PRINTED, 700, Paint.Align.CENTER, TextFont.SERIF)
        canvas.save()
        canvas.translate(0f, -66f)
        figure()
        canvas.restore()
        print(-105f, 22f, 210f, 4, 17f)
    }
    val earth = page(0) { globe() }
    val planets = page(2) { saturn() }
    val away = Sheet.HEIGHT + 16f
    val shots = arrayOf(
        Shot(0f, 0f, x = 0f, y = -16f, z = 24f, zoom = 1.26f, tilt = 38f, turn = -7f),
        Shot(1.7f, 2.2f, x = 40f, y = -30f, z = 12f, zoom = 1.36f, tilt = 40f, turn = 5f),
    )
    return Scene(Mood.NIGHT, 4.8f, 2.6f) { t ->
        camera(t, shots)
        val tapped = part(t, 1.2f, 1.32f)
        val gone = 1f - (1f - part(t, 1.4f, 2.3f)).let { it * it * it * it }
        val dy = away * gone
        sheet(PaperTemplate.BLANK, x = 86f, y = 110f - dy) { picture(earth) }
        if (gone > 0f) sheet(PaperTemplate.BLANK, x = 86f, y = 110f + away - dy, role = Role.PAGE_2) { picture(planets) }
        layer(Role.CARD, list, x = -76f, y = 8f, z = 44f) {
            picture(marks[0], alpha = 1f - tapped)
            picture(marks[2], alpha = tapped)
        }
        finger(-52f, 8f + chapterY(2) + 12f, 45f, here = spring(t - .25f, .75f) - soft(t, 2.7f, 3.3f), press = tapped - part(t, 1.6f, 1.8f), since = t - 1.26f)
    }
}

/** An engraving of the earth: a ball of circles of longitude and latitude. */
private fun Painter.globe() {
    val r = 60f
    paint.style = Paint.Style.STROKE
    paint.color = PRINTED
    paint.strokeWidth = 1.8f
    canvas.drawCircle(0f, 0f, r, paint)
    paint.strokeWidth = 1f
    for (i in 1..3) {
        val x = r * sin(i * PI.toFloat() / 8f)
        canvas.drawOval(-x, -r, x, r, paint)
        val y = r * sin(i * PI.toFloat() / 8f)
        val w = r * cos(i * PI.toFloat() / 8f)
        canvas.drawLine(-w, y, w, y, paint)
        canvas.drawLine(-w, -y, w, -y, paint)
    }
    canvas.drawLine(-r, 0f, r, 0f, paint)
    canvas.drawLine(0f, -r, 0f, r, paint)
}

/** An engraving of Saturn: the ball in lines, the rings before and behind it. */
private fun Painter.saturn() {
    val r = 46f
    canvas.save()
    canvas.rotate(-16f)
    paint.style = Paint.Style.STROKE
    paint.color = PRINTED
    paint.strokeCap = Paint.Cap.BUTT
    fun rings() {
        val at = floatArrayOf(62f, 72f, 82f, 98f)
        for (i in 0..2) {
            // the rings themselves, wide and pale, …
            paint.strokeWidth = if (i == 1) 7f else 6f
            paint.alpha = if (i == 1) 70 else 40
            val m = (at[i] + at[i + 1]) / 2f
            canvas.drawOval(-m, -m * .26f, m, m * .26f, paint)
        }
        paint.alpha = 255
        // … and their edges
        for ((i, a) in at.withIndex()) {
            paint.strokeWidth = if (i == 0 || i == 3) 1.7f else 1f
            canvas.drawOval(-a, -a * .26f, a, a * .26f, paint)
        }
    }
    rings()
    // the ball hides what is behind it
    canvas.save()
    canvas.clipPath(Path().apply { addCircle(0f, 0f, r, Path.Direction.CW) })
    canvas.clipPath(Path().apply { addOval(-62f, -62f * .26f, 62f, 62f * .26f, Path.Direction.CW); addRect(-r, -r, r, 0f, Path.Direction.CW) })
    round(0f, 0f, 2 * r, 2 * r, r, -0x1)
    paint.style = Paint.Style.STROKE
    paint.color = PRINTED
    for (i in -7..7) {
        val y = i * r / 7.5f
        paint.strokeWidth = .7f + .16f * (i + 7) * .6f
        canvas.drawArc(RectF(-r * 1.1f, y - 9f, r * 1.1f, y + 9f), 0f, 180f, false, paint)
    }
    canvas.restore()
    paint.strokeWidth = 1.9f
    canvas.drawArc(RectF(-r, -r, r, r), 164f, 212f, false, paint)
    canvas.drawArc(RectF(-r, -r, r, r), 40f, 100f, false, paint)
    canvas.restore()
}

// ---------------------------------------------------------------------- read mode

/** The tools step back for one quiet bar. The finger goes over what is written, and the page only turns. */
private fun onlyReading(): Scene {
    val first = listOf(R.string.film_poem_1, R.string.film_poem_2, R.string.film_poem_3, R.string.film_poem_4, R.string.film_poem_5)
        .mapIndexed { i, words -> hand(words, -126f, Sheet.line(5 + i), 33f) }
    val second = listOf(R.string.film_poem_6, R.string.film_poem_7, R.string.film_poem_8, R.string.film_poem_9)
        .mapIndexed { i, words -> hand(words, -126f, Sheet.line(5 + i), 33f) }
    val tools = Props.toolbar(Props.Tool.PEN)
    val pill = Picture(284f, 60f, 28f) {
        surface(280f, 56f, 28f)
        icon(R.drawable.ms_auto_stories, -109f, 0f, 23f, colors.quiet)
        text(string(R.string.editor_read_mode), -85f, 0f, 17f)
        text(string(R.string.editor_read_mode_end), 118f, 0f, 16f, colors.accent, 650, Paint.Align.RIGHT)
    }
    val away = Sheet.WIDTH + 16f
    val shots = arrayOf(
        Shot(0f, 0f, x = 10f, y = -14f, z = 20f, zoom = 1.24f, tilt = 41f, turn = 7f),
        Shot(.5f, 3.4f, x = 0f, y = -16f, z = 20f, zoom = 1.30f, tilt = 39f, turn = -5f),
    )
    return Scene(Mood.NIGHT, 5.2f, 2.42f) { t ->
        camera(t, shots)
        // the hand pulls it on its way, then it goes by itself
        val pulled = 170f * soft(t, 1.75f, 2.65f)
        val dx = pulled + (away - 170f) * soft(t, 2.2f, 3.25f)
        sheet(x = -dx) { for (line in first) write(line) }
        if (dx > 0f) sheet(x = away - dx, role = Role.PAGE_2) { for (line in second) write(line) }
        val sunk = soft(t, .45f, .95f)
        val here = spring(t - .8f, .55f, .82f)
        if (sunk < 1f) layer(Role.TOOLS, tools, y = 104f + 60f * sunk, z = 40f - 24f * sunk, alpha = 1f - sunk)
        if (here > 0f) layer(Role.BAR, pill, y = 104f + 50f * (1f - here), z = 40f, scale = .92f + .08f * here, alpha = part(here, 0f, .5f))
        finger(82f - pulled, -42f, 1f, here = spring(t - 1.1f, .7f) - soft(t, 2.6f, 3.2f), press = part(t, 1.6f, 1.72f) - part(t, 2.55f, 2.7f), since = t - 1.66f)
    }
}
