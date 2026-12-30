package de.finnbusse.betternotes.feature.news

import android.graphics.Paint
import android.graphics.Path
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.editor.render.PaperGeometry
import de.finnbusse.betternotes.feature.news.stage.Mood
import de.finnbusse.betternotes.feature.news.stage.Painter
import de.finnbusse.betternotes.feature.news.stage.Pencil
import de.finnbusse.betternotes.feature.news.stage.Picture
import de.finnbusse.betternotes.feature.news.stage.Props
import de.finnbusse.betternotes.feature.news.stage.Props.print
import de.finnbusse.betternotes.feature.news.stage.Role
import de.finnbusse.betternotes.feature.news.stage.Sheet
import de.finnbusse.betternotes.feature.news.stage.Shot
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

/** The films of version 1.5. */
internal val films15: Map<String, () -> Scene> = mapOf(
    "einrasten" to ::shapesSnap,
    "aendern" to ::touchedAndPulled,
    "anpassen" to ::adjustPaper,
    "pdfpapier" to ::pdfAsPaper,
    "menues" to ::tidyMenu,
)

/** A finger touches the line of a triangle, its corners can be pulled at once, and it says its measures meanwhile. */
private fun touchedAndPulled(): Scene {
    val s = Sheet.SQUARE
    val shape = floatArrayOf(-5f * s, 3f * s, 5f * s, 3f * s, 0f, 0f)
    // where the line is touched
    val onX = -3.75f * s
    val onY = .25f * s
    val shots = arrayOf(
        Shot(0f, 0f, x = -8f, y = 0f, zoom = 1.40f, tilt = 42f, turn = 9f),
        Shot(.9f, 2.6f, x = 14f, y = -14f, zoom = 1.30f, tilt = 37f, turn = -6f),
        Shot(3.9f, 1.8f, x = 8f, y = -8f, zoom = 1.26f, tilt = 40f, turn = -9f),
    )
    return Scene(Mood.SEA, 5.8f, 3.2f) { t ->
        camera(t, shots)
        val pulled = soft(t, 1.75f, 3f)
        val cx = s * mix(-2.5f, 3f, pulled)
        val cy = s * (mix(-2.5f, -5f, pulled) - .9f * sin(PI.toFloat() * pulled))
        shape[4] = cx
        shape[5] = cy
        val chosen = spring(t - .82f, .4f, .7f) * (1f - part(t, 4.9f, 5.2f))
        val shown = chosen.coerceIn(0f, 1f)
        val held = spring(t - 1.6f, .3f, .7f) - soft(t, 3.6f, 3.8f)
        val told = part(t, 1.65f, 1.85f) - part(t, 4.3f, 4.6f)
        sheet(PaperTemplate.GRID) {
            area(shape, mood.ink, .10f * shown)
            trace(shape, 1f, 3f, alpha = 1f - shown, closed = true)
            trace(shape, 1f, 3.2f, mood.ink, shown, closed = true)
            angleAtTop(shape, mood.ink, told)
            handle(shape[0], shape[1], chosen, mood.ink)
            handle(shape[2], shape[3], chosen, mood.ink)
            handle(cx, cy, chosen * (1f + .5f * held), mood.ink)
        }
        lengths(shape, told)
        val touch = part(t, .7f, .8f) - part(t, .92f, 1.05f)
        val over = soft(t, 1.05f, 1.55f)
        finger(
            mix(onX, cx, over) + 4f, mix(onY, cy, over) + 7f, 12f * sin(PI.toFloat() * over), here = spring(t - .1f, .6f) - soft(t, 3.75f, 4.35f),
            press = max(touch, held).coerceIn(0f, 1f), since = if (t < 1.4f) t - .76f else t - 1.62f,
        )
    }
}

/** The four papers one mostly wants: the page changes under the finger. The last place leads to the rest, here to the margin. */
private fun adjustPaper(): Scene {
    val papers = arrayOf(PaperTemplate.DOTTED, PaperTemplate.GRID, PaperTemplate.RULED, PaperTemplate.BLANK)
    val row = Props.card(ROW, 74f, 32f) {
        papers.forEachIndexed { i, paper -> piece(paper, tileX(i), 0f, 48f, 46f, 13f) }
        icon(R.drawable.ms_tune, tileX(4), 0f, 26f, colors.text)
    }
    val ring = Pencil.frame(0f, 0f, 55f, 53f, 16f)
    val rest = Props.card(ROW, 122f, 28f) {
        text(string(R.string.film_adjust_paper), -ROW / 2f + 24f, -34f, 18f, weight = 650)
        round(0f, 21f, ROW - 18f, 60f, 20f, colors.card)
        text(string(R.string.film_margin), -ROW / 2f + 26f, 21f, 17f, weight = 600)
    }
    val from = -300f
    val to = 260f
    val marginX = -Sheet.WIDTH / 2f + PaperGeometry.marginX(PaperTemplate.RULED_MARGIN, Sheet.WIDTH)
    val shots = arrayOf(
        Shot(0f, 0f, x = -88f, y = -34f, zoom = 1.14f, tilt = 40f, turn = -8f),
        Shot(.6f, 2.4f, x = -98f, y = -22f, zoom = 1.18f, tilt = 41f, turn = 9f),
        Shot(3.5f, 2.2f, x = -104f, y = -30f, zoom = 1.14f, tilt = 38f, turn = 3f),
    )
    return Scene(Mood.DAWN, 6.6f, 2.72f) { t ->
        camera(t, shots)
        val squared = mix(from, to, soft(t, 1.05f, 2f))
        val ruled = mix(from, to, soft(t, 2.2f, 3.15f))
        sheet(PaperTemplate.BLANK) {
            ruling(PaperTemplate.RULED, bottom = if (ruled < to) ruled else Sheet.HEIGHT / 2f)
            if (ruled < to) ruling(PaperTemplate.GRID, top = ruled, bottom = if (squared < to) squared else Sheet.HEIGHT / 2f)
            if (squared < to) ruling(PaperTemplate.DOTTED, top = squared)
            val margin = soft(t, 5.05f, 5.75f)
            if (margin > 0f) line(marginX, from, marginX, mix(from, to, margin), 1.6f, mood.ink, .7f)
        }
        // from the paper that was to the one that is
        val second = soft(t, .95f, 1.15f)
        val third = soft(t, 2f, 2.3f)
        val opens = spring(t - 3.82f, .5f, .85f)
        if (opens < .999f) {
            layer(Role.BAR, row, x = ROW_X, y = 6f, z = 40f, scale = 1f - .06f * opens, alpha = 1f - part(opens, .1f, .6f)) {
                val tuned = part(t, 3.62f, 3.72f)
                moved(tileX(0) + (second + third) * (tileX(1) - tileX(0)), 0f) { trace(ring, 1f, 2.8f, colors.accent, closed = true) }
                if (tuned > 0f) rect(tileX(4), 0f, 48f, 46f, 13f, colors.accent, .22f * tuned)
            }
        }
        if (opens > .001f) {
            layer(Role.CARD, rest, x = ROW_X, y = mix(6f, 16f, opens), z = 40.5f, scale = mix(.86f, 1f, opens), alpha = part(opens, 0f, .5f)) {
                val on = spring(t - 4.96f, .3f, .8f)
                val x = ROW / 2f - 46f
                rect(x, 21f, 50f, 30f, 15f, colors.chosen)
                rect(x, 21f, 50f, 30f, 15f, colors.accent, on.coerceIn(0f, 1f))
                disc(x + mix(-10f, 10f, on), 21f, mix(7f, 11f, on), if (on < .5f) colors.quiet else colors.onAccent)
            }
        }
        val slides = soft(t, 1.95f, 2.3f)
        val on = soft(t, 3.05f, 3.5f)
        val down = soft(t, 4.2f, 4.75f)
        val pressed = part(t, .92f, 1.02f) - part(t, 2.5f, 2.65f) + part(t, 3.6f, 3.7f) - part(t, 3.84f, 3.96f) + part(t, 4.84f, 4.94f) - part(t, 5.08f, 5.2f)
        finger(
            ROW_X + mix(mix(mix(tileX(1), tileX(2), slides), tileX(4), on), ROW / 2f - 44f, down) + 3f, mix(12f, 46f, down), 41f + 8f * sin(PI.toFloat() * on) + 8f * sin(PI.toFloat() * down),
            here = spring(t - .15f, .7f) - soft(t, 5.2f, 5.8f), press = pressed, since = if (t < 3f) t - .98f else if (t < 4.5f) t - 3.66f else t - 4.9f,
        )
    }
}

private const val ROW = 306f

/** The row of papers stands over the left half of the page, where its margin is. */
private const val ROW_X = -98f

private fun tileX(i: Int) = (i - 2) * 58f

/** A letterhead out of a PDF lies down on the page, and the next page of the notebook has it as well. */
private fun pdfAsPaper(): Scene {
    val edge = Sheet.HEIGHT / 2f
    val letterhead = Picture(HEAD_WIDE, 150f, shadow = false, near = 1.6f) { letterhead() }
    // five lines for the notes, again and again
    val staves = Picture(HEAD_WIDE, STAVES * STAVE + 40f, shadow = false, near = 1.4f) {
        for (i in 0 until STAVES) for (line in 0..4) round(0f, (i - (STAVES - 1) / 2f) * STAVE + (line - 2) * NOTE, HEAD_WIDE - 68f, 1.5f, 0f, colors.light.ink, .5f)
    }
    fun Pencil.own() {
        picture(letterhead, 0f, HEAD_Y)
        picture(staves, 0f, FIRST_STAVE + (STAVES - 1) / 2f * STAVE)
    }
    val papers = listOf(R.string.paper_dotted to PaperTemplate.DOTTED, R.string.paper_squared to PaperTemplate.GRID, R.string.paper_lined to PaperTemplate.RULED, R.string.paper_blank to PaperTemplate.BLANK)
    // the patterns to choose from, and below them the way to a paper of one's own
    val choice = Props.card(CHOICE, 156f, 28f) {
        papers.forEachIndexed { i, (name, paper) ->
            val x = (i - 1.5f) * 69f
            val chosen = paper == PaperTemplate.RULED
            round(x, -26f, 64f, 80f, 17f, if (chosen) colors.chosen else colors.card)
            piece(paper, x, -36f, 52f, 48f, 9f)
            text(string(name), x, 1f, 11.5f, weight = if (chosen) 700 else 550, align = Paint.Align.CENTER)
        }
        icon(R.drawable.ms_upload_file, -CHOICE / 2f + 30f, OFFER, 22f, colors.accent)
        text(string(R.string.film_pdf_paper), -CHOICE / 2f + 50f, OFFER, 16f, colors.accent, 650)
    }
    val touched = Picture(168f, 42f, 20f, shadow = false, near = 1.2f) { round(0f, 0f, 164f, 38f, 19f, colors.accent, .16f) }
    val tune = intArrayOf(-4, -2, 0, 2, 1, 0).mapIndexed { i, step -> note(-HEAD_WIDE / 2f + 72f + 46f * i, FIRST_STAVE - step * NOTE / 2f, down = step > 0) }
    val spot = FloatArray(2)
    val shots = arrayOf(
        Shot(0f, 0f, x = 18f, y = -148f, zoom = 1.08f, tilt = 40f, turn = -8f),
        Shot(.9f, 2f, x = -14f, y = -196f, zoom = 1.12f, tilt = 37f, turn = 4f),
        Shot(3f, 2f, x = -34f, y = -190f, zoom = 1.22f, tilt = 41f, turn = -6f),
    )
    return Scene(Mood.CLAY, 6f, 4.8f) { t ->
        camera(t, shots)
        val lands = soft(t, 1.35f, 2.35f)
        val next = spring(t - 3f, .9f, .92f)
        val tuned = tune.size * part(t, 4.1f, 5.3f)
        sheet(if (lands < 1f) PaperTemplate.RULED else PaperTemplate.BLANK, y = -(Sheet.HEIGHT + 14f) * next, under = 0) { if (lands >= 1f) own() }
        if (next > .001f) {
            sheet(PaperTemplate.BLANK, y = (Sheet.HEIGHT + 14f) * (1f - next), under = 0, role = Role.PAGE_2) {
                own()
                for (i in tune.indices) trace(tune[i], part(tuned, i.toFloat(), i + .7f), 2.7f)
            }
        }
        val press = part(t, .78f, .9f) - part(t, 1.05f, 1.18f)
        val gone = part(t, 1.3f, 1.65f)
        if (gone < 1f) {
            layer(Role.BAR, choice, y = CHOICE_Y + 30f * gone, z = 40f, alpha = 1f - gone) { if (press > 0f) picture(touched, -CHOICE / 2f + 94f, OFFER, alpha = press) }
        }
        // the PDF comes out of the row it was chosen in and becomes the page
        if (lands > 0f && lands < 1f) {
            val high = sin(PI.toFloat() * lands)
            sheet(
                PaperTemplate.BLANK, x = mix(-40f, 0f, lands), y = mix(CHOICE_Y + OFFER, 0f, lands) - 50f * high, z = mix(44f, 0f, lands) + 34f * high, scale = mix(.12f, 1f, lands), turn = -9f * high,
                under = 0, alpha = part(lands, 0f, .08f), role = Role.PAGE_3,
            ) {
                own()
            }
        }
        finger(28f, CHOICE_Y + OFFER + 7f, 41f, here = spring(t - .15f, .7f) - soft(t, 1.2f, 1.8f), press = press, since = t - .86f)
        // from the end of one note to the beginning of the next in the last part of the way
        val at = tuned.toInt().coerceAtMost(tune.size - 1)
        val go = if (at < tune.size - 1) soft(tuned - at, .7f, 1f) else 0f
        handAt(tune[at], (tuned - at) / .7f, spot)
        val on = tune[(at + 1).coerceAtMost(tune.size - 1)]
        pen(mix(spot[0], on[0], go), mix(spot[1], on[1], go), 8f * sin(PI.toFloat() * go), here = spring(t - 3.6f, .7f) - soft(t, 5.35f, 5.9f), sway = 4f * t)
    }
}

/** The head of a letter with a mark, a name and a line below it. */
private fun Painter.letterhead() {
    val ink = colors.light.ink
    val left = -HEAD_WIDE / 2f + 34f
    round(left + 30f, 0f, 60f, 60f, 30f, ink)
    icon(R.drawable.ms_music_note, left + 30f, 0f, 36f, colors.light.pale)
    text(string(R.string.film_orchestra), left + 78f, -10f, 27f, ink, 700)
    print(left + 78f, 16f, 170f, 1)
    round(0f, 54f, HEAD_WIDE - 68f, 2.4f, 1.2f, ink)
}

/** A piece of a [paper] as large as it is written on, as the app shows it where one chooses. */
private fun Painter.piece(paper: PaperTemplate, x: Float, y: Float, width: Float, height: Float, corner: Float) {
    paper(x, y, width, height, corner)
    canvas.save()
    canvas.clipPath(Path().apply { addRoundRect(x - width / 2f, y - height / 2f, x + width / 2f, y + height / 2f, corner, corner, Path.Direction.CW) })
    canvas.translate(x - width / 2f, y - height / 2f)
    val across = paper == PaperTemplate.GRID || paper == PaperTemplate.RULED
    for (i in 1..(height / PIECE).toInt()) if (across) round(width / 2f, i * PIECE, width, .8f, 0f, colors.light.ruling, .55f)
    for (i in 1..(width / PIECE).toInt()) {
        if (paper == PaperTemplate.GRID) round(i * PIECE, height / 2f, .8f, height, 0f, colors.light.ruling, .55f)
        if (paper == PaperTemplate.DOTTED) for (j in 1..(height / PIECE).toInt()) round(i * PIECE, j * PIECE, 1.7f, 1.7f, .85f, colors.light.ruling, .75f)
    }
    canvas.restore()
}

/** How far the lines of such a piece are apart. */
private const val PIECE = 8.6f

private const val CHOICE = 292f
private const val CHOICE_Y = -146f
private const val OFFER = 47f
private const val HEAD_WIDE = 420f
private const val HEAD_Y = -Sheet.HEIGHT / 2f + 100f
private const val STAVES = 6
private const val STAVE = 98f
private const val NOTE = 13f
private const val FIRST_STAVE = -196f

/** A note with its head at ([x], [y]) as one writes it: round and round until the head is black, then the stem. */
private fun note(x: Float, y: Float, down: Boolean): FloatArray {
    val head = 40
    val stem = 12
    val side = if (down) -1f else 1f
    return FloatArray(2 * (head + stem)) {
        val i = it / 2
        val u = min(i / (head - 1f), 1f)
        val w = 2f * PI.toFloat() * 2f * u + if (down) PI.toFloat() else 0f
        val r = mix(.2f, 1f, u)
        val along = if (i < head) 0f else side * 42f * (i - head + 1) / stem
        if (it % 2 == 0) x + 7.2f * r * cos(w) else y - 2f * r * cos(w) + 4.6f * r * sin(w) - along
    }
}

/** Writes as a hand does: neither at one speed nor from a standstill. */
private fun written(t: Float, from: Float, to: Float) = mix(part(t, from, to), soft(t, from, to), .5f)

/** The menu of a notebook shows what one needs often. Its last row leads to what one sets once, in the same window. */
private fun tidyMenu(): Scene {
    val menu = Props.card(MENU, MENU_HIGH, 30f)
    val front = Picture(MENU, MENU_HIGH, shadow = false, near = 1.6f) {
        tile(0, 0, R.drawable.ms_grid_view, R.string.editor_pages)
        tile(1, 0, R.drawable.ms_mic, R.string.audio_recordings)
        tile(2, 0, R.drawable.ms_search, R.string.editor_menu_find_short)
        tile(0, 1, R.drawable.ms_ios_share, R.string.action_share)
        tile(1, 1, R.drawable.ms_bookmark, R.string.editor_menu_bookmark)
        tile(2, 1, R.drawable.ms_auto_stories, R.string.editor_read_mode)
        row(LAST, 66f, R.drawable.ms_tune, R.string.film_adjust_pages, string(R.string.paper_lined) + " · " + string(R.string.editor_scroll_vertical))
        icon(R.drawable.ms_chevron_right, MENU / 2f - 30f, LAST, 21f, colors.quiet)
    }
    val touched = Picture(MENU, 70f, shadow = false, near = 1.2f) { round(0f, 0f, MENU - 16f, 66f, 18f, colors.chosen, .7f) }
    val behind = Picture(MENU, MENU_HIGH, shadow = false, near = 1.6f) {
        icon(R.drawable.ms_arrow_back, -MENU / 2f + 34f, -MENU_HIGH / 2f + 32f, 23f, colors.text)
        text(string(R.string.film_adjust_pages), -MENU / 2f + 60f, -MENU_HIGH / 2f + 32f, 18f, weight = 650)
        val top = -MENU_HIGH / 2f + 86f
        row(top, 50f, R.drawable.ms_description, R.string.editor_paper_title, string(R.string.paper_lined))
        row(top + 52f, 50f, R.drawable.ms_swap_vert, R.string.settings_scroll, string(R.string.editor_scroll_vertical))
        row(top + 110f, 50f, R.drawable.ms_fit_width, R.string.film_fit_width)
        row(top + 162f, 50f, R.drawable.ms_gesture, R.string.settings_finger)
        val x = MENU / 2f - 38f
        round(x, top + 162f, 35f, 21f, 10.5f, colors.accent)
        round(x + 7f, top + 162f, 15f, 15f, 7.5f, colors.onAccent)
    }
    val title = hand(R.string.film_weimar, -158f, Sheet.line(2), 40f)
    val years = listOf(R.string.film_weimar_1919, R.string.film_weimar_1923, R.string.film_weimar_1929).mapIndexed { i, year -> hand(year, -158f, Sheet.line(4 + 2 * i), 35f) }
    val more = Picture(54f, 54f, 25f) {
        surface(50f, 50f, 25f)
        icon(R.drawable.ms_more_vert, 0f, 0f, 26f, colors.text)
    }
    val shots = arrayOf(
        Shot(0f, 0f, x = -20f, y = -96f, zoom = 1.12f, tilt = 41f, turn = -8f),
        Shot(.7f, 1.6f, x = 22f, y = -74f, z = 30f, zoom = 1.18f, tilt = 34f, turn = 4f),
        Shot(2.7f, 2f, x = 14f, y = -70f, z = 30f, zoom = 1.18f, tilt = 32f, turn = -4f),
    )
    val x = 24f
    val y = -72f
    return Scene(Mood.SEA, 5.6f, 4.2f) { t ->
        camera(t, shots)
        val open = spring(t - 1f, .55f, .82f) * (1f - soft(t, 5f, 5.4f))
        val on = spring(t - 2.75f, .55f, .95f)
        sheet(PaperTemplate.RULED) {
            write(title)
            for (year in years) write(year)
        }
        layer(Role.CHIP, more, x = MORE_X, y = MORE_Y, z = 20f, alpha = 1f - part(open, .1f, .5f))
        if (open > .001f) {
            // out of the button it was called with
            layer(Role.CARD, menu, x = mix(MORE_X, x, open), y = mix(MORE_Y, y, open), z = mix(20f, 44f, open), scale = mix(.2f, 1f, open), alpha = part(open, .05f, .3f)) {
                within(0f, 0f, MENU, MENU_HIGH) {
                    if (on < 1f) {
                        val held = part(t, 2.5f, 2.62f) - part(t, 2.85f, 3f)
                        if (held > 0f) picture(touched, 0f, LAST, alpha = held)
                        picture(front, -60f * on, alpha = 1f - part(on, 0f, .5f))
                    }
                    if (on > 0f) picture(behind, 60f * (1f - on), alpha = part(on, .3f, .85f))
                }
            }
        }
        val first = part(t, .86f, .96f) - part(t, 1.08f, 1.2f)
        val second = part(t, 2.52f, 2.64f) - part(t, 2.78f, 2.9f)
        val to = soft(t, 1.3f, 2.4f)
        finger(
            mix(MORE_X + 4f, x + 40f, to), mix(MORE_Y + 6f, y + LAST + 9f, to), mix(21f, 45f, to) + 14f * sin(PI.toFloat() * to), here = spring(t - .2f, .7f) - soft(t, 3f, 3.6f),
            press = first + second, since = if (t < 1.8f) t - .92f else t - 2.6f,
        )
    }
}

private const val MENU = 292f
private const val MENU_HIGH = 282f

/** The middle of the row that leads on. */
private const val LAST = MENU_HIGH / 2f - 41f
private const val MORE_X = 142f
private const val MORE_Y = -168f

/** One of the tiles in three columns: an icon over its name. */
private fun Painter.tile(column: Int, line: Int, @DrawableRes icon: Int, @StringRes name: Int) {
    val x = (column - 1) * 92.5f
    val y = -MENU_HIGH / 2f + 51f + line * 91f
    round(x, y, 87f, 86f, 22f, colors.card)
    icon(icon, x, y - 12f, 24f, colors.text)
    text(string(name), x, y + 20f, 12.5f, weight = 600, align = Paint.Align.CENTER)
}

/** A row with its middle at [y], and a [small] line below its name if there is one. */
private fun Painter.row(y: Float, high: Float, @DrawableRes icon: Int, @StringRes name: Int, small: String = "") {
    round(0f, y, MENU - 16f, high, 18f, colors.card)
    icon(icon, -MENU / 2f + 34f, y, 22f, colors.quiet)
    text(string(name), -MENU / 2f + 58f, if (small.isEmpty()) y else y - 8f, 14.5f, weight = 600)
    if (small.isNotEmpty()) text(small, -MENU / 2f + 58f, y + 11f, 12f, colors.quiet)
}
