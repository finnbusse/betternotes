package de.finnbusse.betternotes.feature.news

import android.graphics.Paint
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.news.stage.Mood
import de.finnbusse.betternotes.feature.news.stage.Painter
import de.finnbusse.betternotes.feature.news.stage.Pencil
import de.finnbusse.betternotes.feature.news.stage.Picture
import de.finnbusse.betternotes.feature.news.stage.Props
import de.finnbusse.betternotes.feature.news.stage.Role
import de.finnbusse.betternotes.feature.news.stage.Shot
import de.finnbusse.betternotes.feature.news.stage.mix
import de.finnbusse.betternotes.feature.news.stage.part
import de.finnbusse.betternotes.feature.news.stage.soft
import de.finnbusse.betternotes.feature.news.stage.spring
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/** The films of version 1.5.1. */
internal val films151: Map<String, () -> Scene> = mapOf(
    "einstellungen" to ::settingsInSeven,
)

/** A point of the settings with what it [says] in small, and the [rows] of the long list that are behind it now. */
private class Point(@param:DrawableRes val icon: Int, @param:StringRes val name: Int, val says: Painter.() -> String, @param:StringRes vararg val rows: Int) {
    /** How high it was in the long list: its title and its rows. */
    val open = HEAD + rows.size * ROW
}

/**
 * The long list of settings runs past, then its parts fold together into seven points. A finger taps one, its page comes out beside the
 * menu, and what it chooses there stands in the menu at once.
 */
private fun settingsInSeven(): Scene {
    val ruled: Painter.() -> String = { paperSays(string(R.string.paper_lined) + " " + string(R.string.paper_with_margin), "9") }
    val squared: Painter.() -> String = { paperSays(string(R.string.paper_squared), "5") }
    val points = listOf(
        Point(
            R.drawable.ms_stylus, R.string.settings_input, { string(R.string.settings_pen_only) },
            R.string.settings_finger, R.string.settings_palm, R.string.settings_stylus_button, R.string.settings_pressure,
            R.string.settings_adapt_ink, R.string.settings_prediction, R.string.settings_haptics, R.string.settings_keep_on,
        ),
        Point(R.drawable.ms_description, R.string.settings_paper, { "" }, R.string.settings_paper_default, R.string.settings_scroll),
        Point(R.drawable.ms_signature, R.string.settings_handwriting_short, { language() }, R.string.settings_hwr_language, R.string.settings_hwr_model, R.string.settings_hwr_index),
        Point(
            R.drawable.ms_palette, R.string.settings_appearance, { context.getString(R.string.settings_look_summary, string(if (colors.dark) R.string.settings_theme_dark else R.string.settings_theme_light), string(R.string.settings_accent_ocean)) },
            R.string.settings_dynamic, R.string.settings_accent, R.string.settings_name,
        ),
        Point(R.drawable.ms_widgets, R.string.settings_widgets, { string(R.string.settings_widgets_text) }, R.string.settings_widgets),
        Point(
            R.drawable.ms_backup, R.string.settings_data, { context.getString(R.string.settings_backup_last, string(R.string.film_print_today)) },
            R.string.settings_backup_export, R.string.settings_backup_import, R.string.settings_folder_backup, R.string.settings_server_backup, R.string.settings_storage,
        ),
        Point(R.drawable.ms_redeem, R.string.news_title, { context.getString(R.string.settings_version, "1.5.1") }, R.string.settings_version, R.string.settings_licenses),
    )
    val menu = Props.card(MENU, HIGH, 30f) { text(string(R.string.library_nav_settings), -MENU / 2f + 22f, -HIGH / 2f + 29f, 19f, weight = 650) }
    val heads = points.map { point -> Picture(MENU, HEAD, shadow = false) { text(string(point.name), -MENU / 2f + 22f, 5f, 12.5f, colors.quiet, 650) } }
    val rows = points.map { point ->
        Picture(MENU, point.rows.size * ROW, shadow = false) {
            round(0f, 0f, MENU - 16f, height(point) - 2f, 18f, colors.card)
            point.rows.forEachIndexed { i, name -> fitting(string(name).substringBefore(" %"), 22f, (i + .5f) * ROW - height(point) / 2f, 13.5f, colors.text, 400) }
        }
    }
    val closed = points.map { point -> Picture(MENU, POINT, shadow = false, near = 1.6f) { point(point.icon, point.name, point.says(this)) } }
    val says = listOf(ruled, squared).map { Picture(MENU, POINT, shadow = false, near = 1.6f) { small(it()) } }
    val page = Props.card(PAGE, PAGE_HIGH, 30f) {
        text(string(R.string.settings_paper_default), -PAGE / 2f + 20f, -PAGE_HIGH / 2f + 29f, 16.5f, weight = 650)
        PAPERS.forEachIndexed { i, (name, paper) ->
            piece(paper, tileX(i), TILES, 42f, 50f, 13f)
            text(string(name), tileX(i), TILES + 38f, 11f, weight = 400, align = Paint.Align.CENTER)
        }
        for (y in listOf(SPACING, SCROLL)) round(0f, y, PAGE - 16f, 40f, 16f, colors.card)
        text(string(R.string.settings_scroll), -PAGE / 2f + 22f, SCROLL, 13.5f, weight = 600)
        text(string(R.string.settings_scroll_vertical), PAGE / 2f - 22f, SCROLL, 13.5f, colors.quiet, align = Paint.Align.RIGHT)
    }
    val distances = listOf(R.string.paper_line_spacing to "9", R.string.paper_square_size to "5").map { (name, mm) ->
        Picture(PAGE, 40f, shadow = false) {
            text(string(name), -PAGE / 2f + 22f, 0f, 13.5f, weight = 600)
            text(context.getString(R.string.paper_mm, mm), PAGE / 2f - 22f, 0f, 13.5f, colors.quiet, align = Paint.Align.RIGHT)
        }
    }
    val ring = Pencil.frame(0f, 0f, 48f, 56f, 16f)
    val shots = arrayOf(
        Shot(0f, 0f, x = MENU_X - 4f, y = -34f, z = 40f, zoom = 1.16f, tilt = 38f, turn = -8f),
        Shot(.5f, 2f, x = MENU_X, y = -10f, z = 40f, zoom = 1.06f, tilt = 34f, turn = 4f),
        Shot(2.9f, 1.5f, x = -3f, y = -3f, z = 40f, zoom = .9f, tilt = 30f, turn = -2f),
    )
    return Scene(Mood.SEA, 6.6f, 4.35f) { t ->
        camera(t, shots)
        sheet(PaperTemplate.RULED)
        val run = part(t, .5f, 1.75f)
        val gone = RUN * (1f - (1f - run) * (1f - run) * (1f - run))
        val folds = soft(t, 1.75f, 2.6f)
        val chosen = part(t, 3.12f, 3.24f)
        val opens = spring(t - 3.2f, .55f, .88f)
        val other = soft(t, 4.75f, 5f)
        if (opens > .001f) {
            layer(Role.CARD_2, page, x = mix(PAGE_X - 120f, PAGE_X, opens), y = PAGE_Y, z = mix(26f, 44f, opens), scale = mix(.86f, 1f, opens), alpha = part(opens, .05f, .4f)) {
                moved(tileX(2) + (tileX(1) - tileX(2)) * spring(t - 4.7f, .35f, .85f), TILES) { trace(ring, 1f, 2.6f, colors.accent, closed = true) }
                if (other < 1f) picture(distances[0], 0f, SPACING, alpha = 1f - other)
                if (other > 0f) picture(distances[1], 0f, SPACING, alpha = other)
            }
        }
        layer(Role.CARD, menu, x = MENU_X, y = MENU_Y, z = 40f) {
            within(0f, (TOP - BELOW) / 2f, MENU, HIGH - TOP - BELOW) {
                var was = -HIGH / 2f + TOP - gone
                var now = -HIGH / 2f + TOP
                points.forEachIndexed { i, point ->
                    val top = mix(was, now, folds)
                    val high = mix(point.open, POINT, folds)
                    if (top < HIGH / 2f && top + high > -HIGH / 2f + TOP) {
                        if (folds < 1f) {
                            val left = 1f - part(folds, .2f, .58f)
                            val head = mix(HEAD, 0f, folds)
                            picture(heads[i], 0f, top + HEAD / 2f, alpha = 1f - part(folds, .45f, .68f))
                            // the rows go up behind their title
                            within(0f, top + head + (high - head) / 2f, MENU, high - head) { picture(rows[i], 0f, top + high - point.rows.size * ROW / 2f, alpha = left) }
                        }
                        val there = part(folds, .5f, .88f)
                        if (there > 0f) {
                            picture(closed[i], 0f, top + POINT / 2f, alpha = there)
                            if (i == PAPER) {
                                if (chosen > 0f) rect(0f, top + POINT / 2f, MENU - 16f, POINT - 3f, 16f, colors.accent, .16f * chosen)
                                if (other < 1f) picture(says[0], 0f, top + POINT / 2f, alpha = there * (1f - other))
                                if (other > 0f) picture(says[1], 0f, top + POINT / 2f, alpha = other)
                            }
                        }
                    }
                    was += point.open
                    now += POINT + if (i in LAST_OF_GROUP) GROUP else 0f
                }
            }
        }
        // it pushes the list, taps the point and then the squared paper
        val pushed = min(gone, 150f)
        val to = soft(t, 1.5f, 3f)
        val on = soft(t, 3.6f, 4.5f)
        val point = MENU_Y - HIGH / 2f + TOP + (PAPER + .5f) * POINT
        val press = part(t, .4f, .5f) - part(t, .62f, .8f) + part(t, 3f, 3.1f) - part(t, 3.24f, 3.36f) + part(t, 4.58f, 4.68f) - part(t, 4.84f, 4.96f)
        finger(
            mix(mix(MENU_X + 46f, MENU_X + 92f, to), PAGE_X + tileX(1) + 4f, on), mix(mix(MENU_Y + 96f - pushed, point + 4f, to), PAGE_Y + TILES + 8f, on),
            42f + 16f * (sin(PI.toFloat() * to) + sin(PI.toFloat() * on)),
            here = spring(t - .05f, .5f) - soft(t, 5.1f, 5.7f), press = press, since = if (t < 2f) t - .46f else if (t < 4f) t - 3.06f else t - 4.64f,
        )
    }
}

private fun height(point: Point) = point.rows.size * ROW

private fun Painter.paperSays(pattern: String, mm: String) = pattern + ", " + context.getString(R.string.paper_mm, mm) + ", " + string(R.string.editor_paper_size_a4)

/** The language the films speak, by its own name: "Deutsch". */
private fun Painter.language(): String = context.resources.configuration.locales[0].run { getDisplayLanguage(this).replaceFirstChar { it.titlecase(this) } }

/** A point of the menu, as large as its picture. */
private fun Painter.point(@DrawableRes icon: Int, @StringRes name: Int, says: String) {
    round(0f, 0f, MENU - 16f, POINT - 3f, 16f, colors.card)
    icon(icon, -MENU / 2f + 31f, 0f, 21f, colors.quiet)
    text(string(name), -MENU / 2f + 52f, -8f, 14f, weight = 600)
    small(says)
}

/** What a point says below its name. */
private fun Painter.small(says: String) {
    if (says.isNotEmpty()) fitting(says, 52f, 9.5f, 11.5f, colors.quiet, 500)
}

/** [words] that begin [left] from the edge of the menu, smaller where there is no room for them. */
private fun Painter.fitting(words: String, left: Float, y: Float, size: Float, color: Int, weight: Int) {
    text(words, left - MENU / 2f, y, min(size, size * (MENU - left - 20f) / width(words, size, weight)), color, weight)
}

private val PAPERS = listOf(R.string.paper_dotted to PaperTemplate.DOTTED, R.string.paper_squared to PaperTemplate.GRID, R.string.paper_lined to PaperTemplate.RULED, R.string.paper_blank to PaperTemplate.BLANK)

private fun tileX(i: Int) = (i - 1.5f) * 52f

private const val MENU = 230f
private const val HIGH = 372f
private const val MENU_X = -118f
private const val MENU_Y = 0f

/** Where the list begins, below the title of the menu. */
private const val TOP = 50f
private const val BELOW = 10f
private const val HEAD = 30f
private const val ROW = 36f
private const val POINT = 42f

/** The room between the groups of the menu. */
private const val GROUP = 8f
private val LAST_OF_GROUP = setOf(2, 5)
private const val PAPER = 1

/** So far the long list runs. */
private const val RUN = 640f

private const val PAGE = 220f
private const val PAGE_HIGH = 226f
private const val PAGE_X = 117f
private const val PAGE_Y = -(HIGH - PAGE_HIGH) / 2f
private const val TILES = -28f
private const val SPACING = 42f
private const val SCROLL = 84f
