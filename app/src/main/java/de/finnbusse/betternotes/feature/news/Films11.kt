package de.finnbusse.betternotes.feature.news

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.TextFont
import de.finnbusse.betternotes.feature.editor.render.PaperGeometry
import de.finnbusse.betternotes.feature.editor.render.TextFonts
import de.finnbusse.betternotes.feature.news.stage.Mood
import de.finnbusse.betternotes.feature.news.stage.Painter
import de.finnbusse.betternotes.feature.news.stage.Pencil
import de.finnbusse.betternotes.feature.news.stage.Picture
import de.finnbusse.betternotes.feature.news.stage.Prop
import de.finnbusse.betternotes.feature.news.stage.Props
import de.finnbusse.betternotes.feature.news.stage.Props.print
import de.finnbusse.betternotes.feature.news.stage.Role
import de.finnbusse.betternotes.feature.news.stage.Sheet
import de.finnbusse.betternotes.feature.news.stage.Shot
import de.finnbusse.betternotes.feature.news.stage.StageScope
import de.finnbusse.betternotes.feature.news.stage.Words
import de.finnbusse.betternotes.feature.news.stage.hand
import de.finnbusse.betternotes.feature.news.stage.mix
import de.finnbusse.betternotes.feature.news.stage.part
import de.finnbusse.betternotes.feature.news.stage.soft
import de.finnbusse.betternotes.feature.news.stage.spring
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** The films of version 1.1, by the name of the feature. */
internal val films11: Map<String, () -> Scene> = mapOf(
    "bleistift" to ::shading,
    "seitentext" to ::overThePage,
    "inhalt" to ::toTheChapter,
    "lesen" to ::onlyReading,
    "sichern" to ::everyDay,
)

/** Print on a page. */
internal const val PRINTED = 0xFF22252F.toInt()

/** The last line of ruled paper with lines [apart] that is not below [y]. */
internal fun ruled(apart: Float, y: Float): Float {
    val top = PaperGeometry.ruledTop(apart) - Sheet.HEIGHT / 2f
    return top + ((y - top) / apart).toInt() * apart
}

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

/** A ball gets its shadow: a thin line with the tip, then the pencil lies flat and its strokes are wide, and darker where they lie over one another. */
private fun shading(): Scene {
    val title = hand(R.string.film_shading, -78f, -112f, 29f)
    val round = FloatArray(2 * 97) {
        val w = 2f * PI.toFloat() * 1.02f * (it / 2) / 96f - 2.2f
        val r = BALL * (1f + .012f * sin(2f * w + 1f))
        if (it % 2 == 0) r * cos(w) else r * sin(w)
    }
    val pale = hatching(.16f, 6, 23f)
    val darker = hatching(.46f, 5, 18f)
    val darkest = hatching(.74f, 3, 15f)
    // what the ball throws on the table: strokes from side to side, short at its ends
    val below = List(4) { row ->
        val v = (row - 1.5f) / 2f
        val half = 74f * sqrt(1f - v * v)
        FloatArray(2 * STROKE) {
            val u = (it / 2) / (STROKE - 1f)
            val x = (if (row % 2 == 0) 2f * u - 1f else 1f - 2f * u) * half
            if (it % 2 == 0) 46f + x else 82f + 13f * v - .10f * x
        }
    }
    val inside = FloatArray(2 * 60) { val w = 2f * PI.toFloat() * (it / 2) / 60f; if (it % 2 == 0) BALL * cos(w) else BALL * sin(w) }
    val tooth = Picture(330f, 230f, shadow = false, near = 2f) { tooth(330f, 230f) }
    val at = FloatArray(2)
    val shots = arrayOf(
        Shot(0f, 0f, x = 0f, y = -26f, zoom = 1.30f, tilt = 41f, turn = 8f),
        Shot(.3f, 2.4f, x = 16f, y = 0f, zoom = 1.50f, tilt = 38f, turn = -3f),
        Shot(4.5f, 1.8f, x = 14f, y = -14f, zoom = 1.30f, tilt = 40f, turn = -7f),
    )
    return Scene(Mood.NIGHT, 6.8f, 3.42f) { t ->
        camera(t, shots)
        val lined = soft(t, .55f, 1.3f)
        val first = part(t, 1.6f, 2.8f)
        val second = part(t, 2.94f, 3.86f)
        val third = part(t, 4f, 4.65f)
        val ground = part(t, 4.82f, 5.52f)
        sheet(PaperTemplate.BLANK) {
            strokes(below, ground, 14f, .36f)
            area(inside, PaperColors.WHITE)
            strokes(pale, first, 23f, .20f)
            strokes(darker, second, 18f, .28f)
            strokes(darkest, third, 15f, .42f)
            trace(round, lined, 2.2f, LEAD, .85f)
            picture(tooth, 36f, 4f)
            write(title)
        }
        // from one part of the shadow to the next in a small arc
        handAt(round, lined, at)
        var x = at[0]
        var y = at[1]
        var lift = 0f
        for (i in 0..3) {
            val go = when (i) { 0 -> soft(t, 1.3f, 1.6f); 1 -> soft(t, 2.8f, 2.94f); 2 -> soft(t, 3.86f, 4f); else -> soft(t, 4.65f, 4.82f) }
            if (go <= 0f) break
            when (i) { 0 -> handAt(pale, first, at); 1 -> handAt(darker, second, at); 2 -> handAt(darkest, third, at); else -> handAt(below, ground, at) }
            x = mix(x, at[0], go)
            y = mix(y, at[1], go)
            lift = if (go < 1f) 9f * sin(PI.toFloat() * go) else 0f
        }
        pen(x, y, lift, here = spring(t - .1f, .7f) - soft(t, 5.62f, 6.2f), sway = t * 4f, flat = soft(t, 1.3f, 1.6f))
    }
}

/** The points of one stroke of a hatching. */
private const val STROKE = 14

/** Strokes one after the other: each lies over the edge of the one before, and there the lead is darker. */
private fun Pencil.strokes(rows: List<FloatArray>, upTo: Float, width: Float, alpha: Float) {
    val at = upTo * rows.size
    for (i in rows.indices) trace(rows[i], part(at, i.toFloat(), i + ROW), width, LEAD, alpha)
}

/** Where the hand is that has drawn these strokes as far as [upTo]. */
private fun handAt(rows: List<FloatArray>, upTo: Float, out: FloatArray): FloatArray {
    val at = upTo * rows.size
    val i = at.toInt().coerceAtMost(rows.size - 1)
    handAt(rows[i], (at - i) / ROW, out)
    val next = if (i < rows.size - 1) soft(at - i, ROW, 1f) else 0f
    if (next > 0f) {
        val x = out[0]
        val y = out[1]
        handAt(rows[i + 1], 0f, out)
        out[0] = mix(x, out[0], next)
        out[1] = mix(y, out[1], next)
    }
    return out
}

/** So much of the time for a stroke goes into the stroke, the rest into the way to the next. */
private const val ROW = .86f

/** The shaded side of the ball, from [from] (0: through its middle, 1: its edge) on: [count] strokes [width] wide from pole to pole and back. */
private fun hatching(from: Float, count: Int, width: Float): List<FloatArray> {
    val r = BALL - width / 2f + .5f
    return List(count) { row ->
        val far = mix(from, 1f, row / (count - 1f))
        FloatArray(2 * STROKE) {
            val k = (it / 2) / (STROKE - 1f)
            val v = (if (row % 2 == 0) 2f * k - 1f else 1f - 2f * k) * .95f
            val out = far * sqrt(1f - v * v)
            // the light comes from the upper left
            if (it % 2 == 0) r * (.8f * v + .6f * out) else r * (-.6f * v + .8f * out)
        }
    }
}

/** The tooth of the paper: where it lies deep the lead leaves nothing. */
private fun Painter.tooth(width: Float, height: Float) {
    val w = (width * 2.6f).toInt()
    val h = (height * 2.6f).toInt()
    val random = Random(7)
    val deep = FloatArray(w * h + w) { random.nextFloat() }
    val px = IntArray(w * h) { i -> (165 * part((2f * deep[i] + deep[i + 1] + deep[i + w]) / 4f, .44f, .76f)).toInt() shl 24 or 0xFFFFFF }
    paint.alpha = 255
    canvas.drawBitmap(Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888), null, RectF(-width / 2f, -height / 2f, width / 2f, height / 2f), paint)
}

// ---------------------------------------------------------------------- page text

/** Text is typed over the whole page. Where the page is full it goes on at the top of the next one. */
private fun overThePage(): Scene {
    val small = .72f
    val apart = 34f
    val size = 18f
    val lines = Prop { string(R.string.film_print_water).split('\n').map { Line(it, size) } }
    val before = Prop { string(R.string.film_print_water).split('\n').map(::Words) }
    val left = -Sheet.WIDTH / 2f + 56.7f
    val first = -Sheet.HEIGHT / 2f + PaperGeometry.ruledTop(apart)
    // the last ruled line that leaves the lower margin free
    val last = first + ((Sheet.HEIGHT - 42.5f - PaperGeometry.ruledTop(apart)) / apart).toInt() * apart
    val next = Sheet.HEIGHT + 16f
    val full = 5
    val shots = arrayOf(
        Shot(0f, 0f, x = -9f, y = (last - 50f) * small, zoom = 1.21f, tilt = 37f, turn = -5f),
        Shot(1.1f, 2.3f, x = -14f, y = (last + next + first) / 2f * small + 22f, zoom = 1.17f, tilt = 37f, turn = 3f),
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
            with(words[full - 1]) { type(a, left, last - 12f, if (b <= 0f) caret else 0) }
        }
        sheet(y = next * small, scale = small, spacing = apart, role = Role.PAGE_2) {
            if (b > 0f) with(words[full]) { type(b, left, first - 12f, if (c <= 0f) caret else 0) }
            if (c > 0f) with(words[full + 1]) { type(c, left, first + apart - 12f, caret) }
        }
    }
}

/** A long line that is typed on a page: letter after letter, and the caret behind the last one. */
private class Line(val text: String, private val size: Float) {
    private val before = List(text.length + 1) { Words(text.take(it)) }
    private val letters = List(text.length) { Words(text.substring(it, it + 1)) }

    // measured with a brush like that of the pencil: one for pictures rounds the letters to whole points
    private val ends = Prop {
        val brush = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
        brush.typeface = TextFonts.typeface(TextFont.SANS)
        brush.fontVariationSettings = "'wght' 550"
        brush.textSize = size
        FloatArray(text.length + 1) { brush.measureText(text, 0, it) }
    }

    /** The first [count] letters from [x] on. The caret is in [mark], 0 for none. */
    fun Pencil.type(count: Float, x: Float, y: Float, mark: Int) {
        val n = count.toInt().coerceAtMost(text.length)
        val coming = part(count - n, 0f, .5f)
        val ends = ends()
        label(before[n], x, y, size, PRINTED, align = Paint.Align.LEFT)
        if (n < text.length) label(letters[n], x + ends[n], y, size, PRINTED, coming, Paint.Align.LEFT)
        if (mark != 0) rect(x + mix(ends[n], ends[min(n + 1, text.length)], coming) + 2.5f, y, 2f, size * 1.3f, 1f, mark)
    }
}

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
        Shot(0f, 0f, x = 2f, y = -6f, z = 24f, zoom = 1.17f, tilt = 38f, turn = -6f),
        Shot(1.7f, 2.2f, x = 0f, y = -8f, z = 20f, zoom = 1.18f, tilt = 38f, turn = 3f),
    )
    return Scene(Mood.NIGHT, 4.8f, 2.6f) { t ->
        camera(t, shots)
        val tapped = part(t, 1.2f, 1.32f)
        val gone = soft(t, 1.4f, 2.5f)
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
    // the ball hides the part of the rings that is behind it, …
    round(0f, 0f, 2 * r, 2 * r, r, -0x1)
    canvas.save()
    canvas.clipPath(Path().apply { addCircle(0f, 0f, r, Path.Direction.CW) })
    paint.style = Paint.Style.STROKE
    paint.color = PRINTED
    for (i in -7..7) {
        val y = i * r / 7.5f
        paint.strokeWidth = .7f + .09f * (i + 7)
        canvas.drawArc(RectF(-r * 1.1f, y - 9f, r * 1.1f, y + 9f), 0f, 180f, false, paint)
    }
    canvas.restore()
    paint.strokeWidth = 1.9f
    canvas.drawCircle(0f, 0f, r, paint)
    // … and the part before it hides the ball
    canvas.save()
    canvas.clipRect(-110f, 0f, 110f, 40f)
    canvas.clipPath(Path().apply {
        fillType = Path.FillType.EVEN_ODD
        addOval(-98f, -98f * .26f, 98f, 98f * .26f, Path.Direction.CW)
        addOval(-62f, -62f * .26f, 62f, 62f * .26f, Path.Direction.CW)
    })
    round(0f, 0f, 200f, 60f, 0f, -0x1)
    paint.style = Paint.Style.STROKE
    paint.color = PRINTED
    rings()
    canvas.restore()
    canvas.restore()
}

// ---------------------------------------------------------------------- read mode

/** The pages are a little smaller here, so that the next one is near. */
private const val LEAF = .68f
private const val VERSE = 48f

/** The pages lie so much higher that the upper edge is out of sight. */
private const val HIGHER = -44f

/** Where line number [i] of the poem stands. */
private fun verse(i: Int): Float = ruled(VERSE, (-96f - HIGHER) / LEAF) + i * VERSE

/** The tools step back for one quiet bar. The finger goes over what is written, and the page only turns. */
private fun onlyReading(): Scene {
    val first = listOf(R.string.film_poem_1, R.string.film_poem_2, R.string.film_poem_3, R.string.film_poem_4, R.string.film_poem_5)
        .mapIndexed { i, words -> hand(words, -126f / LEAF, verse(i), 34f / LEAF) }
    val second = listOf(R.string.film_poem_6, R.string.film_poem_7, R.string.film_poem_8, R.string.film_poem_9)
        .mapIndexed { i, words -> hand(words, -126f / LEAF, verse(i), 34f / LEAF) }
    val tools = Props.toolbar(Props.Tool.PEN)
    val pill = Picture(284f, 60f, 28f) {
        surface(280f, 56f, 28f)
        icon(R.drawable.ms_auto_stories, -109f, 0f, 23f, colors.quiet)
        text(string(R.string.editor_read_mode), -85f, 0f, 17f)
        text(string(R.string.editor_read_mode_end), 118f, 0f, 16f, colors.accent, 650, Paint.Align.RIGHT)
    }
    val away = (Sheet.WIDTH + 22f) * LEAF
    val shots = arrayOf(
        Shot(0f, 0f, x = 6f, y = -10f, z = 20f, zoom = 1.20f, tilt = 40f, turn = 6f),
        Shot(.5f, 3.4f, x = -2f, y = -12f, z = 20f, zoom = 1.26f, tilt = 38f, turn = -4f),
    )
    return Scene(Mood.NIGHT, 5.2f, 2.14f) { t ->
        camera(t, shots)
        // the hand pulls it on its way, then it goes by itself
        val pulled = 170f * soft(t, 1.75f, 2.65f)
        val dx = pulled + (away - 170f) * soft(t, 2.2f, 3.25f)
        sheet(x = -dx, y = HIGHER, scale = LEAF, spacing = VERSE) { for (i in first.indices) write(first[i]) }
        if (dx > 0f) sheet(x = away - dx, y = HIGHER, scale = LEAF, spacing = VERSE, role = Role.PAGE_2) { for (i in second.indices) write(second[i]) }
        val sunk = soft(t, .45f, .95f)
        val here = spring(t - .8f, .55f, .82f)
        if (sunk < 1f) layer(Role.TOOLS, tools, y = 107f + 60f * sunk, z = 40f - 24f * sunk, alpha = 1f - sunk)
        if (here > 0f) layer(Role.BAR, pill, y = 107f + 50f * (1f - here), z = 40f, scale = .92f + .08f * here, alpha = part(here, 0f, .5f))
        finger(82f - pulled, -42f, 1f, here = spring(t - 1.1f, .7f) - soft(t, 2.6f, 3.2f), press = part(t, 1.6f, 1.72f) - part(t, 2.55f, 2.7f), since = t - 1.66f)
    }
}

// ---------------------------------------------------------------------- automatic backup

private val DAYS = arrayOf("2026-12-26", "2026-12-27", "2026-12-28", "2026-12-29", "2026-12-30")
private const val FOLDER = 292f

/** Every day a new archive slides into the folder by itself, and the oldest of the three goes. */
private fun everyDay(): Scene {
    val lines = listOf(R.string.film_storm_1, R.string.film_storm_2).mapIndexed { i, words -> hand(words, -118f, Sheet.line(3 + i), 27f) }
    val archives = DAYS.map { day ->
        Props.card(FOLDER - 24f, 118f, 18f) {
            icon(R.drawable.ms_folder_zip, -FOLDER / 2f + 36f, -40f, 20f, colors.quiet)
            text("BetterNotes-Auto-$day.zip", -FOLDER / 2f + 54f, -40f, 13.5f, weight = 550)
        }
    }
    val back = Picture(FOLDER + 4f, 104f, 20f) { round(0f, 0f, FOLDER, 100f, 20f, StageScope.between(colors.light.ink, Color.BLACK, .38f)) }
    val front = Picture(FOLDER + 4f, 90f, 22f) {
        round(0f, 0f, FOLDER, 86f, 22f, colors.light.ink)
        round(0f, -42.2f, FOLDER - 40f, .9f, .4f, -0x1, .5f)
        icon(R.drawable.ms_backup, -FOLDER / 2f + 34f, 2f, 25f, -0x1)
        text(string(R.string.settings_auto_backup_folder), -FOLDER / 2f + 60f, 2f, 18f, -0x1, 600)
    }
    // a role each; the first has gone when the last one comes
    val roles = arrayOf(Role.CARD, Role.CARD_2, Role.CARD_3, Role.CHIP, Role.CARD)
    val shots = arrayOf(
        Shot(0f, 0f, x = 0f, y = 0f, z = 30f, zoom = 1.20f, tilt = 40f, turn = -8f),
        Shot(.2f, 4.4f, x = 0f, y = -8f, z = 30f, zoom = 1.30f, tilt = 37f, turn = 5f),
    )
    return Scene(Mood.NIGHT, 5.2f, 2.0f) { t ->
        camera(t, shots)
        val fourth = spring(t - .7f, .95f, .88f)
        val fifth = spring(t - 2.6f, .95f, .88f)
        sheet { for (i in lines.indices) write(lines[i]) }
        layer(Role.TOOLS, back, y = 58f, z = 20f)
        for (i in DAYS.indices) {
            // how many newer ones lie before it
            val here = if (i < 3) 1f else if (i == 3) fourth else fifth
            if (here <= 0f) continue
            val behind = max(0f, 2f - i) + fourth * (if (i < 3) 1f else 0f) + fifth * (if (i < 4) 1f else 0f)
            val leaves = part(behind, 2.05f, 2.75f)
            if (leaves >= 1f) continue
            val falls = 1f - here
            layer(
                roles[i], archives[i],
                y = 66f - 31f * behind.coerceAtMost(2f) - 150f * falls,
                z = 40f - 5f * behind + 34f * falls,
                scale = 1f - .035f * behind,
                alpha = part(here, 0f, .35f) * (1f - leaves),
            )
        }
        layer(Role.BAR, front, y = 92f, z = 46f)
    }
}
