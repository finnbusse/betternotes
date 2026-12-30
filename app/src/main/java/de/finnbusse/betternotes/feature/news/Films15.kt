package de.finnbusse.betternotes.feature.news

import android.graphics.Paint
import android.graphics.Path
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.news.stage.Mood
import de.finnbusse.betternotes.feature.news.stage.Painter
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
import kotlin.math.sin

/** The films of version 1.5. */
internal val films15: Map<String, () -> Scene> = mapOf(
    "pdfpapier" to ::pdfAsPaper,
    "menues" to ::tidyMenu,
)

/** A letterhead out of a PDF lies down on the page, and the next page of the notebook has it as well. */
private fun pdfAsPaper(): Scene {
    val edge = Sheet.HEIGHT / 2f
    val letterhead = Picture(HEAD_WIDE, 150f, shadow = false, near = 1.6f) { letterhead() }
    val feet = Picture(HEAD_WIDE, 60f, shadow = false, near = 1.2f) {
        paint.style = Paint.Style.FILL
        round(0f, -22f, HEAD_WIDE - 60f, 2f, 1f, colors.light.ink)
        print(-HEAD_WIDE / 2f + 30f, -2f, 130f, 2, 11f)
        print(-20f, -2f, 130f, 2, 11f)
    }
    val papers = listOf(R.string.template_dotted to PaperTemplate.DOTTED, R.string.template_grid to PaperTemplate.GRID, R.string.template_ruled to PaperTemplate.RULED, R.string.template_blank to PaperTemplate.BLANK)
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
    val dear = hand(R.string.film_dear, -HEAD_WIDE / 2f + 34f, -edge + 240f, 40f)
    val shots = arrayOf(
        Shot(0f, 0f, x = 18f, y = -148f, zoom = 1.08f, tilt = 40f, turn = -8f),
        Shot(.9f, 2f, x = -14f, y = -196f, zoom = 1.12f, tilt = 37f, turn = 4f),
        Shot(3f, 2f, x = -34f, y = -190f, zoom = 1.22f, tilt = 41f, turn = -6f),
    )
    return Scene(Mood.CLAY, 6f, 2.35f) { t ->
        camera(t, shots)
        val lands = soft(t, 1.35f, 2.35f)
        val next = spring(t - 3f, .9f, .92f)
        if (next < .999f) {
            sheet(if (lands < 1f) PaperTemplate.RULED else PaperTemplate.BLANK, y = -(Sheet.HEIGHT + 14f) * next, under = 0) {
                if (lands >= 1f) {
                    picture(letterhead, 0f, HEAD_Y)
                    picture(feet, 0f, edge - 50f)
                }
            }
        }
        if (next > .001f) {
            sheet(PaperTemplate.BLANK, y = (Sheet.HEIGHT + 14f) * (1f - next), under = 0, role = Role.PAGE_2) {
                picture(letterhead, 0f, HEAD_Y)
                picture(feet, 0f, edge - 50f)
                write(dear, written(t, 4.2f, 5.2f))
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
                picture(letterhead, 0f, HEAD_Y)
                picture(feet, 0f, edge - 50f)
            }
        }
        finger(28f, CHOICE_Y + OFFER + 7f, 41f, here = spring(t - .15f, .7f) - soft(t, 1.2f, 1.8f), press = press, since = t - .86f)
        val tip = tip(dear, written(t, 4.2f, 5.2f))
        pen(tip[0], tip[1], tip[2], here = spring(t - 3.7f, .7f) - soft(t, 5.25f, 5.85f), sway = 4f * t)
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
    round(x, y, width, height, corner, -0x1)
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
        row(LAST, 66f, R.drawable.ms_tune, R.string.film_adjust_pages, string(R.string.template_ruled) + " · " + string(R.string.editor_scroll_vertical))
        icon(R.drawable.ms_chevron_right, MENU / 2f - 30f, LAST, 21f, colors.quiet)
    }
    val touched = Picture(MENU, 70f, shadow = false, near = 1.2f) { round(0f, 0f, MENU - 16f, 66f, 18f, colors.chosen, .7f) }
    val behind = Picture(MENU, MENU_HIGH, shadow = false, near = 1.6f) {
        icon(R.drawable.ms_arrow_back, -MENU / 2f + 34f, -MENU_HIGH / 2f + 32f, 23f, colors.text)
        text(string(R.string.film_adjust_pages), -MENU / 2f + 60f, -MENU_HIGH / 2f + 32f, 18f, weight = 650)
        val top = -MENU_HIGH / 2f + 86f
        row(top, 50f, R.drawable.ms_description, R.string.editor_paper_title, string(R.string.template_ruled))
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
