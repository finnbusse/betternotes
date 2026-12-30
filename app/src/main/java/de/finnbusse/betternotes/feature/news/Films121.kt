package de.finnbusse.betternotes.feature.news

import android.graphics.Color
import android.graphics.Paint
import android.text.format.DateFormat
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.news.stage.Books
import de.finnbusse.betternotes.feature.news.stage.Mood
import de.finnbusse.betternotes.feature.news.stage.Painter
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
import java.util.Calendar
import java.util.GregorianCalendar
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.sin
import kotlin.random.Random

/** The films of version 1.2.1, by the name of the feature. */
internal val films121: Map<String, () -> Scene> = mapOf(
    "zwei" to ::twoNotebooks,
    "staende" to ::earlierStates,
    "korb" to ::pageTrash,
    "kopie" to ::deviceCopy,
    "lesbar" to ::readableInk,
    "pin" to ::pinned,
)

private const val LEFT = -10f * Sheet.SQUARE

/** Writes as a hand does: neither at one speed nor from a standstill. */
private fun written(t: Float, from: Float, to: Float) = mix(part(t, from, to), soft(t, from, to), .5f)

/** One reads on the left and writes on the right, both at the same time. */
private fun twoNotebooks(): Scene {
    val side = Sheet.WIDTH + 16f
    val first = hand(R.string.film_light, LEFT - Sheet.ASIDE, Sheet.line(3), 38f)
    val second = hand(R.string.film_sugar, LEFT - Sheet.ASIDE, Sheet.line(5), 38f)
    val between = Picture(9f, 74f, 3.5f, shadow = false) { round(0f, 0f, 7f, 70f, 3.5f, Color.WHITE, .85f) }
    val shots = arrayOf(
        Shot(0f, 0f, x = -14f, y = -80f, zoom = 1.12f, tilt = 41f, turn = 9f),
        Shot(.35f, 2f, x = 14f, y = -72f, zoom = .80f, tilt = 41f, turn = -4f),
        Shot(2.4f, 3f, x = 62f, y = -92f, zoom = .92f, tilt = 41f, turn = 4f),
    )
    return Scene(Mood.CLAY, 6.4f, 4.3f) { t ->
        camera(t, shots)
        val beside = spring(t - .5f, .9f, .92f)
        val up = 96f * soft(t, 2.35f, 3.15f) + 78f * soft(t, 4.05f, 4.75f)
        sheet(PaperTemplate.BLANK, x = -side / 2f * beside, y = -up, under = 0) { picture(printed, Sheet.ASIDE * beside) }
        if (beside > .001f) {
            sheet(PaperTemplate.RULED, x = mix(1.7f * side, side / 2f, beside), under = 0, role = Role.PAGE_2) {
                write(first, written(t, 2.2f, 3.6f))
                write(second, written(t, 3.95f, 5.35f))
            }
            layer(Role.BAR, between, x = mix(1.2f * side, 0f, beside), y = -84f, z = 2f, alpha = part(beside, .5f, 1f))
        }
        val pull = max(part(t, 2.2f, 2.32f) - part(t, 3.15f, 3.3f), part(t, 3.92f, 4.02f) - part(t, 4.75f, 4.9f))
        finger(
            -side / 2f + 44f + Sheet.ASIDE, 86f - 96f * soft(t, 2.35f, 3.15f) + 84f * soft(t, 3.3f, 3.85f) - 78f * soft(t, 4.05f, 4.75f), 12f * sin(PI.toFloat() * part(t, 3.3f, 3.85f)),
            here = spring(t - 1.7f, .7f) - soft(t, 4.9f, 5.5f), press = pull, since = if (t < 3.5f) t - 2.24f else t - 3.96f,
        )
        // from the end of one line to the beginning of the next
        val next = soft(t, 3.6f, 3.95f)
        val one = tip(first, written(t, 2.2f, 3.6f))
        val x = one[0]
        val y = one[1]
        val z = one[2]
        val two = tip(second, written(t, 3.95f, 5.35f))
        pen(side / 2f + mix(x, two[0], next), mix(y, two[1], next), mix(z, two[2], next) + 9f * sin(PI.toFloat() * next), here = spring(t - 1.45f, .7f) - soft(t, 5.45f, 6.1f), sway = 4f * t)
    }
}

/** What was deleted is there again: behind the page stand its earlier states, and one of them comes to the front. */
private fun earlierStates(): Scene {
    val title = hand(R.string.film_weimar, LEFT, Sheet.line(-3), 42f)
    val years = listOf(R.string.film_weimar_1919, R.string.film_weimar_1923, R.string.film_weimar_1929, R.string.film_weimar_1933)
        .mapIndexed { i, year -> hand(year, LEFT, Sheet.line(-1 + 2 * i), 36f) }
    fun chip(day: Int, hour: Int, minute: Int) = Props.chip(158f, 38f) { context.getString(day, time(hour, minute)) }
    val states = listOf(chip(R.string.undo_state_today, 9, 50), chip(R.string.undo_state_yesterday, 16, 20))
    val apart = 122f
    val shots = arrayOf(
        Shot(0f, 0f, x = -26f, y = -226f, zoom = 1.24f, tilt = 41f, turn = -9f),
        Shot(1.15f, 1.7f, x = 6f, y = -372f, zoom = .96f, tilt = 38f, turn = 7f),
        Shot(3f, 2.2f, x = -20f, y = -208f, zoom = 1.18f, tilt = 41f, turn = -3f),
    )
    return Scene(Mood.SEA, 5.8f, 2.9f) { t ->
        camera(t, shots)
        val chosen = soft(t, 3.05f, 4.1f)
        for (i in 2 downTo 1) {
            val out = spring(t - 1.3f - .1f * i, .7f, .82f)
            if (out <= 0f) continue
            // the one in front of the chosen one goes by the camera, and that comes to where the page was
            val by = if (i == 1) soft(t, 3.05f, 3.75f) else 0f
            val there = i * out * (if (i == 2) 1f - chosen else 1f)
            sheet(
                PaperTemplate.RULED, x = 90f * by, y = -apart * there + 470f * by, z = -26f * there - 1f + 90f * by, turn = 9f * by, alpha = 1f - part(by, .6f, 1f),
                under = 0, role = if (i == 2) Role.PAGE_3 else Role.PAGE_2,
            ) {
                write(title)
                for (k in years.indices) if (i == 2 || k < 2) write(years[k])
                picture(states[i - 1], 96f, -Sheet.HEIGHT / 2f + 32f, alpha = part(out, .4f, 1f) - if (i == 2) part(t, 4.2f, 4.5f) else 0f)
            }
        }
        val gone = soft(t, 2.95f, 3.6f)
        if (gone < 1f) {
            sheet(PaperTemplate.RULED, x = 60f * gone, y = 520f * gone, z = 120f * gone, turn = -7f * gone, alpha = 1f - part(gone, .6f, 1f), under = 0) {
                write(title)
                for (i in years.indices) write(years[i], alpha = 1f - part(t, .5f + .13f * (3 - i), .75f + .13f * (3 - i)))
            }
        }
        val press = part(t, 2.72f, 2.84f) - part(t, 2.98f, 3.1f)
        finger(-34f, -Sheet.HEIGHT / 2f - 2 * apart + 58f, -30f, here = spring(t - 1.95f, .75f) - soft(t, 3.1f, 3.65f), press = press, since = t - 2.8f)
    }
}

/** A time of day as the language writes it. */
private fun Painter.time(hour: Int, minute: Int): String = DateFormat.getTimeFormat(context).format(GregorianCalendar(2026, Calendar.JANUARY, 12, hour, minute).time)

/** A page falls into the trash, the others close up. Taken out again it goes back between them. */
private fun pageTrash(): Scene {
    val small = .36f
    val step = 216f
    val pages = listOf(
        hand(R.string.film_breathing, -236f, Sheet.line(-2), 62f) to hand("C₆H₁₂O₆ + 6 O₂", -236f, Sheet.line(1), 54f),
        hand(R.string.film_cell, -236f, Sheet.line(-2), 62f) to hand(R.string.film_cell_wall, -236f, Sheet.line(1), 50f),
        hand(R.string.film_photosynthesis, -236f, Sheet.line(-2), 62f) to hand("6 CO₂ + 6 H₂O", -236f, Sheet.line(1), 54f),
    )
    val numbers = Prop { Array(3) { Words((4 + it).toString()) } }
    val bin = Props.card(236f, 72f, 30f) {
        icon(R.drawable.ms_delete, -118f + 40f, 0f, 27f)
        text(string(R.string.library_nav_trash), -118f + 66f, 0f, 19f, weight = 600)
    }
    val back = Props.card(236f, 72f, 30f) {
        round(0f, 0f, 220f, 56f, 23f, colors.accent)
        icon(R.drawable.ms_restore_from_trash, -118f + 38f, 0f, 26f, colors.onAccent)
        text(string(R.string.library_trash_restore), -118f + 62f, 0f, 17.5f, colors.onAccent, 650)
    }
    val binY = 116f
    val shots = arrayOf(
        Shot(0f, 0f, x = 4f, y = -38f, zoom = 1.0f, tilt = 33f, turn = -9f),
        Shot(.8f, 2.2f, x = 0f, y = -20f, zoom = 1.04f, tilt = 34f, turn = 4f),
        Shot(3.2f, 2.2f, x = 0f, y = -34f, zoom = 1.02f, tilt = 33f, turn = -5f),
    )
    return Scene(Mood.PLUM, 5.8f, 3.62f) { t ->
        camera(t, shots)
        val fall = part(t, 1.05f, 1.75f).let { it * it }
        val rise = spring(t - 3.35f, .85f, .82f)
        val inBin = fall * (1f - rise)
        val closed = spring(t - 1.5f, .7f, .85f) - spring(t - 3.4f, .6f, .85f)
        for (i in intArrayOf(0, 2, 1)) {
            val aside = if (i == 1) 0f else (i - 1) * (step - .42f * step * closed)
            val x = if (i == 1) mix(0f, -78f, inBin) else aside
            val lift = if (i == 1) spring(t - .75f, .3f) * (1f - fall) * (1f - part(t, 1.05f, 1.2f)) else 0f
            val alpha = if (i == 1) 1f - part(inBin, .9f, 1f) else 1f
            if (alpha <= 0f) continue
            sheet(
                PaperTemplate.RULED, x = x, y = mix(-96f, binY, if (i == 1) inBin else 0f) - 16f * lift, z = 16f * lift + if (i == 1) 20f * sin(PI.toFloat() * inBin.coerceIn(0f, 1f)) else 0f,
                scale = if (i == 1) mix(small, .05f, inBin) else small, turn = if (i == 1) 26f * inBin else 0f, alpha = alpha, under = 0,
                role = if (i == 0) Role.PAGE else if (i == 1) Role.PAGE_2 else Role.PAGE_3,
            ) {
                write(pages[i].first)
                write(pages[i].second)
                val there = if (i == 1) 1f - part(inBin, 0f, .2f) else 1f
                // while the page is away the last one is number 5
                val five = if (i == 2) part(closed, .4f, .6f) else 0f
                label(numbers()[i], 0f, Sheet.HEIGHT / 2f + 44f, 46f, Color.WHITE, there * (1f - five))
                if (five > 0f) label(numbers()[1], 0f, Sheet.HEIGHT / 2f + 44f, 46f, Color.WHITE, five)
            }
        }
        val catches = sin(PI.toFloat() * part(t, 1.68f, 1.95f)) + sin(PI.toFloat() * part(t, 3.3f, 3.55f))
        val press = part(t, 3.08f, 3.18f) - part(t, 3.32f, 3.45f)
        layer(Role.CARD, bin, y = binY, z = 30f - 5f * press, scale = 1f + .06f * catches) { picture(back, alpha = part(t, 2.35f, 2.5f) - part(t, 4.2f, 4.35f)) }
        val held = part(t, .5f, .62f) - part(t, 1.0f, 1.1f)
        val to = soft(t, 1.9f, 2.7f)
        finger(
            mix(14f, 64f, to), mix(-52f, binY + 6f, to), mix(4f, 32f, to) + 30f * sin(PI.toFloat() * to), here = spring(t - .05f, .7f) - soft(t, 3.6f, 4.2f), press = max(held, press),
            since = if (t < 2f) t - .56f else t - 3.14f,
        )
    }
}

/** Of every notebook in the app one lies in the folder too. The app goes, the folder stays. */
private fun deviceCopy(): Scene {
    val size = 1.42f
    val y = 74f
    val books = listOf(Books.maths, Books.biology, Books.english)
    val cards = books.map { Shelf.card(it, named = false) }
    val back = Shelf.folder(Mood.NIGHT)
    val pocket = Shelf.pocket(Mood.NIGHT) {
        text("BetterNotes", 0f, -8f, 15.5f, Color.WHITE, 650, Paint.Align.CENTER)
        text("Documents", 0f, 11f, 10.5f, Color.WHITE, 500, Paint.Align.CENTER)
    }
    val roles = arrayOf(Role.CARD_2, Role.CARD_3, Role.CARD_4)
    val shots = arrayOf(
        Shot(0f, 0f, x = 0f, y = -96f, z = 20f, zoom = .96f, tilt = 34f, turn = 9f),
        Shot(.5f, 2.6f, x = 0f, y = -44f, z = 20f, zoom = .94f, tilt = 38f, turn = -5f),
        Shot(3.3f, 2.2f, x = 0f, y = 34f, z = 20f, zoom = 1.22f, tilt = 36f, turn = 5f),
    )
    return Scene(Mood.PINE, 5.8f, 5.3f) { t ->
        camera(t, shots)
        val open = spring(t - .35f, .6f, .8f)
        val gone = part(t, 3.35f, 3.8f).let { it * it }
        val folder = size * (.8f + .2f * open)
        val sprung = 1f + .025f * (sin(PI.toFloat() * part(t, 1.55f, 1.8f)) + sin(PI.toFloat() * part(t, 2.05f, 2.3f)) + sin(PI.toFloat() * part(t, 2.55f, 2.8f)))
        sheet(PaperTemplate.GRID) {}
        layer(Role.CARD, back, y = y, z = 12f, scale = folder * sprung, alpha = part(open, 0f, .3f))
        for (i in cards.indices) {
            val from = .75f + .5f * i
            val on = soft(t, from, from + 1f)
            if (on <= 0f) continue
            val place = Shelf.stands[i]
            val high = sin(PI.toFloat() * on)
            layer(
                roles[i], cards[i], x = place[0] * Shelf.WIDE * size, y = mix(-168f, y + (place[1] - Shelf.STAND) * Shelf.HIGH * size, on) - 34f * high, z = 16f + 4f * i + 26f * high,
                scale = mix(.26f, Shelf.IN_FOLDER * size, part(on, 0f, .75f)), turn = place[2] * on + (if (i == 1) -9f else 9f) * high, alpha = part(on, 0f, .12f),
            )
        }
        layer(Role.CARD_5, pocket, y = y + Shelf.POCKET * folder * sprung, z = 36f, scale = folder * sprung, alpha = part(open, 0f, .3f))
        if (gone < 1f) {
            val beat = sin(PI.toFloat() * part(t, .7f, .95f)) + sin(PI.toFloat() * part(t, 1.2f, 1.45f)) + sin(PI.toFloat() * part(t, 1.7f, 1.95f))
            layer(Role.CHIP, Props.app, y = -178f, z = 48f + 40f * gone, scale = 1.75f * (1f + .05f * beat) * (1f - .7f * gone), alpha = 1f - part(gone, .3f, 1f))
        }
    }
}

/** A picture of the night is pushed under the writing, and the ink turns white exactly where it is dark. */
private fun readableInk(): Scene {
    val lines = listOf(
        hand(R.string.film_moon, LEFT, Sheet.line(3), 52f), hand(R.string.film_moon_far, LEFT, Sheet.line(6), 35f), hand(R.string.film_moon_turn, LEFT, Sheet.line(8), 35f),
    )
    val wide = 356f
    val high = 316f
    val night = Picture(wide, high, 0f, shadow = false, near = 1.2f) {
        round(0f, 0f, wide, high, 0f, 0xFF0D1230.toInt())
        val stars = Random(7)
        for (i in 0..90) round(stars.nextFloat() * wide - wide / 2f, stars.nextFloat() * high - high / 2f, 1f + 1.6f * stars.nextFloat(), 1f + 1.6f * stars.nextFloat(), 1f, Color.WHITE, .25f + .6f * stars.nextFloat())
        round(104f, 98f, 78f, 78f, 39f, 0xFFF1ECD9.toInt())
        for (crater in arrayOf(floatArrayOf(92f, 88f, 15f), floatArrayOf(116f, 104f, 21f), floatArrayOf(98f, 116f, 10f), floatArrayOf(118f, 80f, 8f))) {
            round(crater[0], crater[1], crater[2], crater[2], crater[2] / 2f, 0xFFD9D2BA.toInt())
        }
    }
    val y = -82f
    val shots = arrayOf(
        Shot(0f, 0f, x = -26f, y = -92f, zoom = 1.12f, tilt = 42f, turn = 9f),
        Shot(.5f, 3f, x = -10f, y = -92f, zoom = 1.10f, tilt = 42f, turn = -3f),
        Shot(3.5f, 1.8f, x = -10f, y = -90f, zoom = 1.10f, tilt = 42f, turn = -8f),
    )
    return Scene(Mood.NIGHT, 5.2f, 2.35f) { t ->
        camera(t, shots)
        val pulled = mix(part(t, 1.05f, 3.3f), soft(t, 1.05f, 3.3f), .7f)
        val x = mix(318f, 0f, pulled)
        sheet(PaperTemplate.BLANK) {
            for (line in lines) write(line)
            within(0f, 0f, Sheet.WIDTH, Sheet.HEIGHT) {
                picture(night, x, y)
                within(x, y, wide, high) { for (line in lines) write(line, color = Color.WHITE) }
            }
        }
        val press = part(t, .9f, 1.02f) - part(t, 3.35f, 3.48f)
        finger(x - wide / 2f + 26f, y + 128f, here = spring(t - .25f, .7f) - soft(t, 3.5f, 4.1f), press = press, since = t - .96f)
    }
}

/** A notebook is held, pinned and goes to the front; the others each make room for it. */
private fun pinned(): Scene {
    val which = 4
    val books = Books.all
    val shelf = Shelf.shelf(R.string.library_nav_notes, books.map { null })
    val cards = books.map { Shelf.card(it) }
    val roles = arrayOf(Role.CARD, Role.CARD_2, Role.CARD_3, Role.CARD_4, Role.CARD_5, Role.CARD_6)
    val pin = Picture(24f, 24f, shadow = false, near = 2f) { icon(R.drawable.ms_keep_fill, 0f, 0f, 16f, colors.quiet) }
    val menu = Props.chip(152f, 46f, R.drawable.ms_keep) { string(R.string.library_action_pin) }
    val shots = arrayOf(
        Shot(0f, 0f, x = -34f, y = -40f, zoom = 1.03f, tilt = 37f, turn = -9f),
        Shot(.3f, 1.6f, x = 0f, y = 10f, zoom = 1.10f, tilt = 36f, turn = 3f),
        Shot(2.2f, 2.2f, x = -60f, y = -92f, zoom = 1.10f, tilt = 37f, turn = 7f),
    )
    return Scene(Mood.DAWN, 5.4f, 1.95f) { t ->
        camera(t, shots)
        val held = part(t, .55f, .68f) - part(t, 1.35f, 1.5f)
        val lifted = spring(t - 1f, .4f, .75f) - spring(t - 3.15f, .4f, .9f)
        val goes = soft(t, 2.3f, 3.2f)
        layer(Role.TOOLS, shelf, z = 0f)
        for (i in books.indices) {
            if (i == which) continue
            // those before its old place go one on, one after the other
            val on = if (i < which) spring(t - 2.45f - .06f * (which - i), .55f, .85f) else 0f
            val a = Shelf.x(i) + (Shelf.x(i + 1) - Shelf.x(i)) * on
            val b = Shelf.y(i) + (Shelf.y(i + 1) - Shelf.y(i)) * on
            layer(roles[i], cards[i], a, b, z = 2f, alpha = 1f)
        }
        val x = mix(Shelf.x(which), Shelf.x(0), goes)
        val y = mix(Shelf.y(which), Shelf.y(0), goes)
        layer(roles[which], cards[which], x, y, z = 3f + 22f * lifted + 40f * sin(PI.toFloat() * goes), scale = 1f + .07f * lifted) {
            val on = spring(t - 3.3f, .35f, .6f)
            if (on > 0f) picture(pin, Shelf.WIDE / 2f - 9f, Shelf.HIGH / 2f + 18f, scale = on, alpha = part(on, 0f, .3f))
        }
        val offered = spring(t - 1.12f, .4f, .8f) - part(t, 2.12f, 2.3f)
        val press = part(t, 1.84f, 1.94f) - part(t, 2.06f, 2.16f)
        if (offered > 0f) layer(Role.CHIP, menu, Shelf.x(which) + 30f, Shelf.y(which) - 34f, z = 52f - 4f * press, scale = .8f + .2f * offered, alpha = part(offered, 0f, .5f))
        val up = soft(t, 1.45f, 1.8f)
        finger(
            Shelf.x(which) + mix(16f, 62f, up), Shelf.y(which) + mix(28f, -26f, up), mix(26f * lifted, 54f, up), here = spring(t - .05f, .7f) - soft(t, 2.2f, 2.8f), press = max(held, press),
            since = if (t < 1.5f) t - .6f else t - 1.9f,
        )
    }
}
