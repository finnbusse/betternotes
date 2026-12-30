package de.finnbusse.betternotes.feature.news

import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.news.stage.Book
import de.finnbusse.betternotes.feature.news.stage.Books
import de.finnbusse.betternotes.feature.news.stage.Mood
import de.finnbusse.betternotes.feature.news.stage.Painter
import de.finnbusse.betternotes.feature.news.stage.Pencil
import de.finnbusse.betternotes.feature.news.stage.Picture
import de.finnbusse.betternotes.feature.news.stage.Prop
import de.finnbusse.betternotes.feature.news.stage.Props
import de.finnbusse.betternotes.feature.news.stage.Role
import de.finnbusse.betternotes.feature.news.stage.Sheet
import de.finnbusse.betternotes.feature.news.stage.Shelf
import de.finnbusse.betternotes.feature.news.stage.Shot
import de.finnbusse.betternotes.feature.news.stage.Words
import de.finnbusse.betternotes.feature.news.stage.hand
import de.finnbusse.betternotes.feature.news.stage.mix
import de.finnbusse.betternotes.feature.news.stage.part
import de.finnbusse.betternotes.feature.news.stage.soft
import de.finnbusse.betternotes.feature.news.stage.spring
import de.finnbusse.betternotes.feature.news.stage.write
import kotlin.math.cos
import kotlin.math.sin

/** The films of version 1.2.2, by the name of the feature. */
internal val films122: Map<String, () -> Scene> = mapOf(
    "widget" to ::widget,
    "schnell" to ::quickAccess,
    "karte" to ::outOfCard,
)

/** A pane of glass with a time and a few apps: the start screen. */
private val startScreen = Picture(364f, 604f, 48f, shadow = false, near = 1.1f) {
    round(0f, 0f, 360f, 600f, 46f, Color.WHITE, .13f)
    paint.style = Paint.Style.STROKE
    paint.strokeWidth = 1.4f
    paint.color = 0x66FFFFFF
    canvas.drawRoundRect(-180f, -300f, 180f, 300f, 46f, 46f, paint)
    text("7:45", 0f, -222f, 58f, Color.WHITE, 350, Paint.Align.CENTER)
}

/** Apps of the start screen without a name: only their shapes. */
private fun Painter.apps(y: Float, without: Int = -1) {
    for (i in 0..3) if (i != without) round(-126f + 84f * i, y, 56f, 56f, 18f, Color.WHITE, .26f)
}

/** The first page of a notebook lies on the start screen. Its plus brings a new page out of it, and the pen begins. */
private fun widget(): Scene {
    val wide = 312f
    val high = 236f
    val book = Books.maths
    val board = Picture(364f, 604f, 48f, shadow = false, near = 1.1f) { apps(150f); apps(236f) }
    val card = Picture(wide + 4f, high + 4f, 32f) {
        canvas.save()
        canvas.clipPath(Path().apply { addRoundRect(-wide / 2f, -high / 2f, wide / 2f, high / 2f, 32f, 32f, Path.Direction.CW) })
        page(book, wide, high)
        round(-wide / 2f + 6f, 0f, 12f, high, 0f, book.mood.ink)
        canvas.restore()
        canvas.translate(0f, high / 2f - 40f)
        round(6f, 0f, wide - 28f, 60f, 24f, colors.floating)
        text(string(book.title), -wide / 2f + 40f, -11f, 18f, weight = 650)
        round(wide / 2f - 42f, 0f, 46f, 46f, 23f, colors.accent)
        icon(R.drawable.ms_add, wide / 2f - 42f, 0f, 25f, colors.onAccent)
    }
    val numbers = Prop { Array(2) { Words(context.getString(R.string.widget_page, 4 + it)) } }
    val homework = hand(R.string.film_homework, -165f, Sheet.line(3), 46f)
    val y = -60f
    val plusX = wide / 2f - 42f
    val plusY = y + high / 2f - 40f
    val shots = arrayOf(
        Shot(0f, 0f, x = 10f, y = 0f, zoom = .92f, tilt = 38f, turn = -11f),
        Shot(.4f, 3f, x = -6f, y = -46f, z = 60f, zoom = 1.06f, tilt = 41f, turn = 5f),
    )
    return Scene(Mood.DAWN, 5.4f, 1.35f) { t ->
        camera(t, shots)
        val press = part(t, .92f, 1.04f) - part(t, 1.16f, 1.32f)
        val open = spring(t - 1.2f, .8f, .86f)
        layer(Role.TOOLS, startScreen, z = 0f) { picture(board) }
        layer(Role.CARD, card, y = y, z = 22f - 5f * press) {
            label(numbers()[if (t < 1.25f) 0 else 1], -wide / 2f + 40f, high / 2f - 28f, 13.5f, colors.quiet, align = Paint.Align.LEFT)
            disc(plusX, high / 2f - 40f, 23f, colors.onAccent, .25f * press)
        }
        if (open > 0f) {
            sheet(
                PaperTemplate.GRID, x = mix(plusX - 20f, 0f, open), y = mix(plusY - 20f, 20f, open), z = 24f + 60f * open, scale = mix(.14f, .92f, open),
                alpha = part(open, 0f, .18f), under = 0,
            ) { write(homework, mix(part(t, 2.75f, 4.2f), soft(t, 2.75f, 4.2f), .5f)) }
        }
        finger(plusX + 5f, plusY + 8f, 24f + 62f * open, here = spring(t - .2f, .75f) - soft(t, 1.3f, 1.85f), press = press, since = t - 1f)
        val tip = tip(homework, mix(part(t, 2.75f, 4.2f), soft(t, 2.75f, 4.2f), .5f))
        pen(tip[0] * .92f, 20f + tip[1] * .92f, tip[2], here = spring(t - 2f, .75f) - soft(t, 4.35f, 5f), sway = 4f * t, on = 84f)
    }
}

/** The first page of [book], as wide as what it lies in, cut off below. */
private fun Painter.page(book: Book, width: Float, height: Float) {
    val s = width / Sheet.WIDTH
    canvas.save()
    canvas.translate(0f, -height / 2f + Sheet.HEIGHT * s / 2f - 2 * Sheet.SQUARE * s)
    canvas.scale(s, s)
    round(0f, 0f, Sheet.WIDTH, Sheet.HEIGHT, 0f, Color.WHITE)
    paint.color = 0x24000000
    paint.style = Paint.Style.STROKE
    paint.strokeWidth = .8f
    for (i in -20..20) canvas.drawLine(-Sheet.WIDTH / 2f, i * Sheet.SQUARE, Sheet.WIDTH / 2f, i * Sheet.SQUARE, paint)
    for (i in -14..14) canvas.drawLine(i * Sheet.SQUARE, -Sheet.HEIGHT / 2f, i * Sheet.SQUARE, Sheet.HEIGHT / 2f, paint)
    for (line in book.lines) write(line.make(this))
    canvas.restore()
}

/** The icon of the app is held and says what one can begin with. The finger goes there without being lifted, and it is open. */
private fun quickAccess(): Scene {
    val board = Picture(364f, 604f, 48f, shadow = false, near = 1.1f) { apps(-70f); apps(150f, without = 1); apps(236f) }
    val rows = listOf(
        R.drawable.ms_book to R.string.shortcut_new_notebook, R.drawable.ms_draw_abstract to R.string.shortcut_new_whiteboard,
        R.drawable.ms_upload_file to R.string.shortcut_import, R.drawable.ms_search to R.string.shortcut_search,
    )
    val wide = 262f
    val menu = Props.card(wide, 230f, 30f)
    val entries = rows.map { (icon, words) ->
        Picture(wide - 12f, 52f, shadow = false) {
            icon(icon, -wide / 2f + 36f, 0f, 23f)
            text(string(words), -wide / 2f + 64f, 0f, 16.5f, weight = 550)
        }
    }
    val dotted = hand(R.string.film_ideas, -92f, -80f, 56f, Pencil.COLOURED)
    val round = FloatArray(2 * 61) { val w = 6.6f * (it / 2) / 60f - 2.4f; if (it % 2 == 0) -26f + 96f * cos(w) else -96f + 48f * sin(w) }
    val iconX = -42f
    val iconY = 150f
    val shots = arrayOf(
        Shot(0f, 0f, x = -6f, y = 40f, zoom = 1.0f, tilt = 38f, turn = 11f),
        Shot(.7f, 2.2f, x = 0f, y = 6f, z = 20f, zoom = 1.12f, tilt = 38f, turn = 2f),
        Shot(2.5f, 2.4f, x = -4f, y = -60f, z = 60f, zoom = .98f, tilt = 45f, turn = -7f),
    )
    return Scene(Mood.NIGHT, 5.6f, 2.15f) { t ->
        camera(t, shots)
        val held = part(t, .62f, .74f) - part(t, 2.35f, 2.45f)
        val open = spring(t - 1.12f, .5f, .8f) - soft(t, 2.45f, 2.7f)
        val chosen = part(t, 1.85f, 1.98f)
        val board2 = spring(t - 2.5f, .9f, .9f)
        layer(Role.TOOLS, startScreen, z = 0f) { picture(board) }
        layer(Role.CHIP, Props.app, iconX, iconY, z = 6f + 10f * held, scale = 1f - .06f * held)
        if (open > .01f) {
            layer(Role.CARD, menu, x = 22f - 30f * (1f - open), y = -10f + 90f * (1f - open), z = 18f + 26f * open, scale = .5f + .5f * open, alpha = part(open, 0f, .4f)) {
                rect(0f, rowY(1), wide - 14f, 48f, 17f, colors.chosen, chosen)
                entries.forEachIndexed { i, entry ->
                    val there = soft(t, 1.2f + .05f * (3 - i), 1.42f + .05f * (3 - i))
                    picture(entry, 0f, rowY(i) + 14f * (1f - there), alpha = there)
                }
            }
        }
        if (board2 > 0f) {
            sheet(PaperTemplate.DOTTED, x = mix(22f, 0f, board2), y = mix(-32f, -10f, board2), z = 46f + 30f * board2, scale = mix(.3f, 1.5f, board2), alpha = part(board2, 0f, .2f), under = 0) {
                write(dotted, soft(t, 3.55f, 4.4f))
                trace(round, soft(t, 4.5f, 5f), 2.6f, mood.ink)
            }
        }
        val up = soft(t, 1.45f, 1.92f)
        finger(mix(iconX + 6f, 60f, up), mix(iconY + 10f, -26f, up), mix(16f, 46f, up) + 30f * board2, here = spring(t - .05f, .7f) - soft(t, 2.45f, 3f), press = held, since = t - .68f)
        val written = soft(t, 3.55f, 4.4f)
        val tip = tip(dotted, written)
        val circled = soft(t, 4.5f, 5f)
        val to = part(t, 4.4f, 4.5f)
        val at = circled * 60f
        val i = at.toInt().coerceAtMost(59)
        val x = mix(tip[0], mix(round[2 * i], round[2 * i + 2], at - i), to)
        val y = mix(tip[1], mix(round[2 * i + 1], round[2 * i + 3], at - i), to)
        pen(1.5f * x, -10f + 1.5f * y, tip[2] * (1f - to), here = spring(t - 2.95f, .7f) - soft(t, 5.05f, 5.55f), sway = 4f * t, on = 76f)
    }
}

/** Where row number [i] of the menu is. */
private fun rowY(i: Int) = -81f + 54f * i

/** A notebook grows out of its card. From the edge the finger pulls it back, and it is in its place again. */
private fun outOfCard(): Scene {
    val i = 1
    val book = Books.maths
    val shelf = Shelf.shelf(R.string.library_nav_notes, Books.all.map { if (it == book) null else it })
    val card = Shelf.card(book)
    val homeX = Shelf.x(i)
    val homeY = Shelf.y(i)
    val shots = arrayOf(
        Shot(0f, 0f, x = -46f, y = -92f, zoom = 1.06f, tilt = 37f, turn = 9f),
        Shot(.9f, 2f, x = 0f, y = -52f, z = 60f, zoom = 1.04f, tilt = 40f, turn = -4f),
        Shot(3.2f, 2f, x = -42f, y = -92f, z = 10f, zoom = 1.08f, tilt = 37f, turn = -8f),
    )
    return Scene(Mood.PINE, 5.4f, 3.3f) { t ->
        camera(t, shots)
        val press = part(t, .72f, .84f) - part(t, .98f, 1.1f)
        val open = spring(t - 1f, .75f, .86f)
        val pulled = soft(t, 2.75f, 3.55f)
        val back = spring(t - 3.7f, .7f, .85f)
        val scale = mix(mix(Shelf.SMALL, .82f, open) * (1f - .34f * pulled), Shelf.SMALL, back)
        val x = mix(mix(homeX, 32f, open) + 74f * pulled, homeX, back)
        val y = mix(mix(homeY, 102f, open) - 60f * pulled, homeY, back)
        val out = open * (1f - back)
        layer(Role.TOOLS, shelf, z = 0f)
        val away = part(t, 1f, 1.12f) * (1f - part(t, 4.12f, 4.3f))
        if (away > 0f) {
            sheet(book.paper, x, y, z = 3f + 70f * out, scale = scale, under = 0, alpha = part(away, 0f, .3f)) {
                for (line in book.lines) write(line)
                rect(-Sheet.WIDTH / 2f + 10.6f, 0f, 21.2f, Sheet.HEIGHT, 0f, book.mood.ink, 1f - part(out, 0f, .35f))
            }
        }
        if (away < 1f) layer(Role.CARD, card, homeX, homeY, z = 3f - 1.5f * press, scale = 1f - .03f * press, alpha = 1f - away)
        val taps = spring(t - .05f, .7f) - soft(t, 1.1f, 1.6f)
        val pulls = spring(t - 2.1f, .7f) - soft(t, 3.75f, 4.3f)
        if (t < 1.9f) {
            finger(homeX + 8f, homeY + 16f, 3f + 60f * open, here = taps, press = press, since = t - .8f)
        } else {
            finger(-196f + 210f * pulled, 34f + 8f * pulled, 76f, here = pulls, press = part(t, 2.6f, 2.72f) - part(t, 3.62f, 3.74f), since = t - 2.66f)
        }
    }
}
