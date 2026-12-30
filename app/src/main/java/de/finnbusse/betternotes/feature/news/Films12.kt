package de.finnbusse.betternotes.feature.news

import android.graphics.Color
import android.graphics.Paint
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.editor.render.PaperPainter
import de.finnbusse.betternotes.feature.news.stage.Books
import de.finnbusse.betternotes.feature.news.stage.Mood
import de.finnbusse.betternotes.feature.news.stage.Painter
import de.finnbusse.betternotes.feature.news.stage.Pencil
import de.finnbusse.betternotes.feature.news.stage.Picture
import de.finnbusse.betternotes.feature.news.stage.Props
import de.finnbusse.betternotes.feature.news.stage.Role
import de.finnbusse.betternotes.feature.news.stage.Sheet
import de.finnbusse.betternotes.feature.news.stage.Shelf
import de.finnbusse.betternotes.feature.news.stage.Shot
import de.finnbusse.betternotes.feature.news.stage.StageScope
import de.finnbusse.betternotes.feature.news.stage.hand
import de.finnbusse.betternotes.feature.news.stage.mix
import de.finnbusse.betternotes.feature.news.stage.part
import de.finnbusse.betternotes.feature.news.stage.soft
import de.finnbusse.betternotes.feature.news.stage.spring
import kotlin.math.PI
import kotlin.math.sin

/** The films of version 1.2. */
internal val films12: Map<String, () -> Scene> = mapOf(
    "ziehen" to ::pullPage,
    "seiten" to ::pagesBeside,
    "scannen" to ::scan,
    "goodnotes" to ::fromGoodNotes,
    "server" to ::toServer,
    "ordner" to ::intoFolder,
)

/** Writes as a hand does: neither at one speed nor from a standstill. */
private fun written(t: Float, from: Float, to: Float) = mix(part(t, from, to), soft(t, from, to), .5f)

/** Half a turn of a wave between two times: up and back. */
private fun hop(t: Float, from: Float, to: Float) = sin(PI.toFloat() * part(t, from, to))

/** The last page is pulled on, the circle below it fills, and when the finger lets go there is a new page. */
private fun pullPage(): Scene {
    val edge = Sheet.HEIGHT / 2f
    val left = -150f
    val above = listOf(hand("F = m · a", left, edge - 184f, 44f, Pencil.COLOURED), hand("m = 4 kg", left, edge - 120f, 38f), hand("a = 3 m/s²", left, edge - 64f, 38f))
    val first = hand("F = 4 · 3", left, -edge + 78f, 42f)
    val second = hand("F = 12 N", left, -edge + 142f, 42f)
    val waits = Picture(58f, 58f, 27f) {
        surface(54f, 54f, 27f)
        icon(R.drawable.ms_add, 0f, 0f, 30f, colors.text)
    }
    val armed = Picture(58f, 58f, 27f, shadow = false) {
        round(0f, 0f, 54f, 54f, 27f, colors.accent)
        icon(R.drawable.ms_add, 0f, 0f, 30f, colors.onAccent)
    }
    val shots = arrayOf(
        Shot(0f, 0f, x = -24f, y = -36f, zoom = 1.20f, tilt = 41f, turn = -8f),
        Shot(.7f, 2f, x = -6f, y = -4f, zoom = 1.26f, tilt = 39f, turn = 3f),
        Shot(2.5f, 2.4f, x = -30f, y = -100f, zoom = 1.32f, tilt = 42f, turn = 7f),
    )
    return Scene(Mood.NIGHT, 5.8f, 2.15f) { t ->
        camera(t, shots)
        val pulled = soft(t, .7f, 2f)
        val let = spring(t - 2.35f, .8f, .9f)
        // where the last page ends, and where the new one begins
        val end = 92f - 116f * pulled - 176f * let
        val begins = end + 12f
        val disc = end + mix(12f, 56f, pulled)
        sheet(PaperTemplate.GRID, y = end - edge, under = 1) { for (line in above) write(line) }
        if (let > .001f) {
            // it comes out of the circle
            sheet(PaperTemplate.GRID, y = mix(disc, begins + edge, let), z = 14f * (1f - let), scale = mix(.09f, 1f, let), under = 0, alpha = part(let, 0f, .06f), role = Role.PAGE_2) {
                write(first, written(t, 3.25f, 4.05f))
                write(second, written(t, 4.2f, 5f))
            }
        }
        val gone = part(t, 2.35f, 2.55f)
        val there = part(pulled, .1f, .35f)
        if (there > 0f && gone < 1f) {
            val full = part(pulled, .25f, .92f)
            val ready = spring(t - 1.86f, .35f, .6f)
            layer(Role.CHIP, waits, y = disc, z = 14f, scale = mix(.7f, 1f, there) + .10f * ready + .25f * gone, alpha = there * (1f - gone)) {
                arc(0f, 0f, 23.5f, full, 3f, colors.accent, 1f - ready.coerceIn(0f, 1f))
                picture(armed, alpha = ready.coerceIn(0f, 1f))
            }
        }
        val press = part(t, .52f, .64f) - part(t, 2.28f, 2.4f)
        finger(96f, 74f - 116f * pulled, here = spring(t - .1f, .7f) - soft(t, 2.4f, 3f), press = press, since = t - .58f)
        val next = soft(t, 4.05f, 4.2f)
        val one = tip(first, written(t, 3.25f, 4.05f))
        val x = one[0]
        val y = one[1]
        val z = one[2]
        val two = tip(second, written(t, 4.2f, 5f))
        pen(mix(x, two[0], next), begins + edge + mix(y, two[1], next), mix(z, two[2], next), here = spring(t - 2.75f, .7f) - soft(t, 5.05f, 5.6f), sway = 4f * t)
    }
}

/** While one writes the page is in the overview beside it, too. A tap there turns to another page. */
private fun pagesBeside(): Scene {
    val left = -146f
    val title = hand(R.string.film_breathing, left, Sheet.line(3), 42f)
    val text = hand("C₆H₁₂O₆ + 6 O₂", left, Sheet.line(5), 34f)
    val other = hand(R.string.film_photosynthesis, left, Sheet.line(3), 42f)
    val otherText = hand("6 CO₂ + 6 H₂O", left, Sheet.line(5), 34f)
    val small = .20f
    val wide = Sheet.WIDTH * small
    val high = Sheet.HEIGHT * small
    val apart = high + 30f
    val panel = Props.card(wide + 28f, 2 * apart + 150f, 28f) {
        for (i in -1..1) {
            page(PaperTemplate.RULED, 0f, i * apart, small)
            text((4 + i).toString(), 0f, i * apart + high / 2f + 15f, 13f, colors.quiet, 600, Paint.Align.CENTER)
        }
    }
    val frame = Pencil.frame(0f, 0f, wide + 9f, high + 9f, 9f)
    val x = 126f
    val middle = -58f
    val shots = arrayOf(
        Shot(0f, 0f, x = -18f, y = -84f, zoom = 1.08f, tilt = 40f, turn = -8f),
        Shot(.4f, 2.6f, x = 2f, y = -72f, zoom = 1.12f, tilt = 36f, turn = 3f),
        Shot(3.2f, 2.2f, x = 6f, y = -40f, zoom = 1.06f, tilt = 36f, turn = 6f),
    )
    return Scene(Mood.PINE, 5.6f, 2.3f) { t ->
        camera(t, shots)
        val one = written(t, .7f, 1.65f)
        val two = written(t, 1.85f, 2.95f)
        val turned = spring(t - 3.85f, .7f, .9f)
        if (turned < .999f) {
            sheet(PaperTemplate.RULED, x = -26f, y = -900f * turned, under = 0) {
                write(title, one)
                write(text, two)
            }
        }
        if (turned > .001f) {
            sheet(PaperTemplate.RULED, x = -26f, y = 900f * (1f - turned), under = 0, role = Role.PAGE_2) {
                write(other)
                write(otherText)
            }
        }
        layer(Role.CARD, panel, x, middle, z = 34f) {
            at(0f, 0f, small) {
                write(title, one, color = StageScope.INK)
                write(text, two, color = StageScope.INK)
            }
            at(0f, apart, small) {
                write(other, color = StageScope.INK)
                write(otherText, color = StageScope.INK)
            }
            moved(0f, apart * turned) { trace(frame, 1f, 3f, mood.pale, closed = true) }
        }
        val press = part(t, 3.68f, 3.78f) - part(t, 3.92f, 4.05f)
        finger(x + 10f, middle + apart - 30f, 35f, here = spring(t - 3.05f, .7f) - soft(t, 4.2f, 4.8f), press = press, since = t - 3.74f)
        val next = soft(t, 1.65f, 1.85f)
        val a = tip(title, one)
        val ax = a[0]
        val ay = a[1]
        val az = a[2]
        val b = tip(text, two)
        pen(mix(ax, b[0], next) - 26f, mix(ay, b[1], next), mix(az, b[2], next) + 9f * sin(PI.toFloat() * next), here = spring(t - .1f, .7f) - soft(t, 3f, 3.6f), sway = 4f * t)
    }
}

/** An empty small page as part of a picture, its middle at ([x], [y]). */
private fun Painter.page(paper: PaperTemplate, x: Float, y: Float, scale: Float) {
    canvas.save()
    canvas.translate(x, y)
    canvas.scale(scale, scale)
    round(0f, 0f, Sheet.WIDTH, Sheet.HEIGHT, 5f / scale, Color.WHITE)
    canvas.translate(-Sheet.WIDTH / 2f, -Sheet.HEIGHT / 2f)
    PaperPainter().draw(canvas, paper, paper.defaultSpacing, Color.WHITE, Sheet.WIDTH, Sheet.HEIGHT, 0f, 0f, Sheet.WIDTH, Sheet.HEIGHT, scale, drawPaper = false)
    canvas.restore()
}

/** A frame finds the edges of a worksheet that lies askew. The sheet straightens, and one writes on it. */
private fun scan(): Scene {
    val lies = .60f
    val word = hand(R.string.film_vein, 122f, -158f, 38f, Pencil.COLOURED)
    // the corners as the camera first guesses them, and then those of the sheet
    val guess = floatArrayOf(-170f, -196f, 176f, -210f, 188f, 214f, -186f, 196f)
    val w = Sheet.WIDTH / 2f
    val h = Sheet.HEIGHT / 2f
    val found = floatArrayOf(-w, -h, w, -h, w, h, -w, h)
    val frame = FloatArray(8)
    val button = Picture(76f, 76f, 36f) {
        surface(72f, 72f, 36f)
        round(0f, 0f, 54f, 54f, 27f, Color.WHITE)
    }
    val shots = arrayOf(
        Shot(0f, 0f, x = 4f, y = -8f, zoom = .96f, tilt = 28f, turn = 6f),
        Shot(.4f, 1.6f, x = 0f, y = -10f, zoom = .98f, tilt = 25f, turn = -3f),
        Shot(2.2f, 2.4f, x = 52f, y = -74f, zoom = 1.14f, tilt = 38f, turn = -7f),
    )
    return Scene(Mood.CLAY, 5.8f, 1.45f) { t ->
        camera(t, shots)
        val finds = spring(t - .75f, .6f, .72f)
        val flash = part(t, 1.72f, 1.78f) - part(t, 1.8f, 2.15f)
        val straight = spring(t - 2.1f, .9f, .9f)
        val framed = part(t, .1f, .35f) - part(t, 2f, 2.25f)
        val scale = mix(lies, 1f, straight)
        sheet(PaperTemplate.BLANK, x = 0f, y = 0f, scale = scale, turn = -13f * (1f - straight), under = 0) {
            picture(worksheet, 0f, 0f, 1.38f)
            write(word, written(t, 3.5f, 4.5f))
            if (flash > 0f) rect(0f, 0f, Sheet.WIDTH, Sheet.HEIGHT, 0f, Color.WHITE, .85f * flash)
            if (framed > 0f) {
                for (i in frame.indices) frame[i] = mix(guess[i] / lies, found[i], finds)
                area(frame, mood.ink, .13f * framed)
                trace(frame, 1f, 5f, mood.ink, framed, closed = true)
                for (i in 0 until 4) handle(frame[2 * i], frame[2 * i + 1], 2.3f, mood.ink, framed)
            }
        }
        val leaves = part(t, 2f, 2.3f)
        val press = part(t, 1.6f, 1.72f) - part(t, 1.84f, 1.96f)
        if (leaves < 1f) layer(Role.CHIP, button, y = 132f + 40f * leaves, z = 40f, scale = 1f - .08f * press, alpha = (1f - leaves) * part(t, 0f, .25f))
        finger(4f, 136f, 41f, here = spring(t - .95f, .6f) - soft(t, 2.05f, 2.6f), press = press, since = t - 1.68f)
        val tip = tip(word, written(t, 3.5f, 4.5f))
        pen(tip[0], tip[1], tip[2], here = spring(t - 2.95f, .7f) - soft(t, 4.55f, 5.2f), sway = 4f * t)
    }
}

/** One file, and all notebooks with their folders are in the library. */
private fun fromGoodNotes(): Scene {
    val shelf = Shelf.shelf(R.string.library_nav_notes, emptyList())
    val things = listOf(
        Shelf.folderCard(R.string.film_exam_folder, Mood.NIGHT, Books.history, Books.physics), Shelf.card(Books.biology), Shelf.card(Books.maths),
        Shelf.folderCard(R.string.film_languages, Mood.PLUM, Books.english), Shelf.card(Books.chemistry), Shelf.card(Books.physics),
    )
    val roles = arrayOf(Role.CARD, Role.CARD_2, Role.CARD_3, Role.CARD_4, Role.CARD_5, Role.CARD_6)
    val file = Picture(216f, 76f, 30f) {
        surface(212f, 72f, 30f, colors.accent)
        icon(R.drawable.ms_folder_zip, -212f / 2f + 36f, 0f, 29f, colors.onAccent)
        text("GoodNotes.zip", -212f / 2f + 62f, 0f, 18f, colors.onAccent, 650)
    }
    val fromY = -30f
    val shots = arrayOf(
        Shot(0f, 0f, x = 0f, y = 2f, z = 40f, zoom = 1.24f, tilt = 36f, turn = 8f),
        Shot(.7f, 2.2f, x = -14f, y = -66f, zoom = 1.0f, tilt = 38f, turn = -5f),
        Shot(3f, 2f, x = -54f, y = -84f, zoom = 1.06f, tilt = 36f, turn = 5f),
    )
    return Scene(Mood.PLUM, 5.4f, 3.6f) { t ->
        camera(t, shots)
        layer(Role.TOOLS, shelf, z = 0f)
        val press = part(t, .95f, 1.06f) - part(t, 1.2f, 1.32f)
        for (i in things.indices.reversed()) {
            val from = 1.25f + .13f * i
            val on = spring(t - from, .95f, .86f)
            if (on <= .001f) continue
            val high = hop(t, from, from + .75f)
            layer(
                roles[i], things[i], x = mix(0f, Shelf.x(i), on), y = mix(fromY, Shelf.y(i), on) - 26f * high, z = 3f + 9f * (5 - i) * (1f - part(on, .6f, 1f)) + 40f * high,
                scale = mix(.25f, 1f, on), turn = (if (i % 2 == 0) -10f else 10f) * high, alpha = part(t, from, from + .12f),
            )
        }
        val gone = part(t, 1.9f, 2.3f)
        if (gone < 1f) {
            val gives = hop(t, 1.2f, 2f)
            layer(Role.CHIP, file, y = fromY, z = 96f, scale = 1f - .05f * press + .05f * gives - .3f * gone, alpha = 1f - gone)
        }
        finger(58f, fromY + 12f, 97f, here = spring(t - .25f, .7f) - soft(t, 1.35f, 1.9f), press = press, since = t - 1.02f)
    }
}

/** What was written goes to the server by itself, and only the notebook that has changed. */
private fun toServer(): Scene {
    val i = 1
    val book = Books.physics
    val order = listOf(Books.biology, null, Books.maths, Books.history, Books.english, Books.chemistry)
    val shelf = Shelf.shelf(R.string.library_nav_notes, order)
    val card = Shelf.card(book)
    val copy = Shelf.card(book, named = false)
    val barX = -96f
    val barY = -224f
    val bar = Picture(240f, 72f, 30f) {
        surface(236f, 68f, 30f, colors.chosen)
        icon(R.drawable.ms_dns, -236f / 2f + 38f, 0f, 27f, colors.text)
        text(string(R.string.film_server), -236f / 2f + 64f, 0f, 17.5f, weight = 600)
    }
    val done = Picture(34f, 34f, 16f, shadow = false) {
        round(0f, 0f, 32f, 32f, 16f, colors.accent)
        icon(R.drawable.ms_check, 0f, 0f, 21f, colors.onAccent)
    }
    val result = hand("F = 12 N", Shelf.x(i) - 44f, Shelf.y(i) + 30f, 17f, Pencil.COLOURED)
    val shots = arrayOf(
        Shot(0f, 0f, x = -6f, y = -54f, zoom = 1.44f, tilt = 37f, turn = -8f),
        Shot(.2f, 1.6f, x = 6f, y = -78f, zoom = 1.62f, tilt = 38f, turn = -4f),
        Shot(1.8f, 1.8f, x = -52f, y = -148f, z = 20f, zoom = 1.24f, tilt = 34f, turn = 5f),
    )
    return Scene(Mood.SEA, 5.4f, 4.4f) { t ->
        camera(t, shots)
        val upTo = written(t, .75f, 1.75f)
        layer(Role.TOOLS, shelf, z = 0f)
        layer(Role.CARD, card, Shelf.x(i), Shelf.y(i), z = 3f) { moved(-Shelf.x(i), -Shelf.y(i)) { write(result, upTo) } }
        val lifted = spring(t - 2.35f, .5f)
        val flies = soft(t, 2.7f, 3.7f)
        val into = part(t, 3.45f, 3.7f)
        layer(Role.CARD_3, bar, x = barX, y = mix(-360f, barY, spring(t - 1.95f, .7f, .85f)), z = 40f, scale = 1f + .04f * hop(t, 3.55f, 3.85f), alpha = part(t, 1.95f, 2.2f) - part(t, 5f, 5.3f)) {
            val x = 236f / 2f - 34f
            val full = part(t, 2.9f, 3.9f)
            val ready = spring(t - 3.95f, .4f, .6f)
            arc(x, 0f, 12f, 1f, 3f, colors.quiet, .5f * part(t, 2.6f, 2.8f) * (1f - ready.coerceIn(0f, 1f)))
            arc(x, 0f, 12f, full, 3f, colors.accent, 1f - ready.coerceIn(0f, 1f))
            if (ready > 0f) picture(done, x, 0f, ready)
        }
        if (lifted > 0f && into < 1f) {
            layer(
                Role.CARD_2, copy, x = mix(Shelf.x(i), barX, flies), y = mix(Shelf.y(i), barY + 6f, flies) - 8f * lifted, z = 3f + 38f * lifted + 14f * sin(PI.toFloat() * flies),
                scale = mix(1f + .04f * lifted, .22f, flies), turn = 5f * sin(PI.toFloat() * flies), alpha = part(lifted, 0f, .2f) * (1f - into),
            ) { moved(-Shelf.x(i), -Shelf.y(i)) { write(result) } }
        }
        val tip = tip(result, upTo)
        pen(tip[0], tip[1], 3f + tip[2], here = spring(t - .1f, .7f) - soft(t, 1.8f, 2.4f), sway = 4f * t, on = 3f)
    }
}

/** A notebook is held, carried over the folder and let go, and the shelf closes up. */
private fun intoFolder(): Scene {
    val shelf = Shelf.shelf(R.string.library_nav_notes, emptyList())
    val home = 1
    val from = 3
    val books = listOf(Books.biology, null, Books.maths, Books.english, Books.history, Books.chemistry)
    val cards = books.map { book -> book?.let { Shelf.card(it) } }
    val roles = arrayOf(Role.CARD_2, Role.CARD_3, Role.CARD_4, Role.CARD, Role.CARD_5, Role.CARD_6)
    val held = Shelf.card(Books.english, named = false)
    val name = Picture(Shelf.WIDE, 24f, shadow = false) { text(string(Books.english.title), -Shelf.WIDE / 2f + 2f, 0f, 14.5f, weight = 600) }
    val back = Shelf.folder(Mood.NIGHT)
    val inside = Shelf.card(Books.physics, named = false)
    val pocket = Shelf.pocket(Mood.NIGHT) { text(string(R.string.film_school), 0f, 2f, 17f, Color.WHITE, 650, Paint.Align.CENTER) }
    val fx = Shelf.x(home)
    val fy = Shelf.y(home)
    val shots = arrayOf(
        Shot(0f, 0f, x = -52f, y = -40f, zoom = 1.06f, tilt = 37f, turn = -9f),
        Shot(.4f, 2f, x = -38f, y = -72f, z = 30f, zoom = 1.12f, tilt = 36f, turn = 3f),
        Shot(3f, 2f, x = -40f, y = -70f, zoom = 1.08f, tilt = 37f, turn = 7f),
    )
    return Scene(Mood.DAWN, 5.2f, 2.3f) { t ->
        camera(t, shots)
        val lifted = spring(t - .85f, .4f, .8f)
        val carried = soft(t, 1.15f, 2.2f)
        val drops = soft(t, 2.45f, 2.95f)
        val opens = spring(t - 1.95f, .4f, .75f) - spring(t - 2.95f, .5f, .7f)
        val closes = spring(t - 2.75f, .7f, .88f)
        layer(Role.TOOLS, shelf, z = 0f)
        for (i in cards.indices) {
            val card = cards[i] ?: continue
            if (i == from) continue
            val to = if (i > from) i - 1 else i
            layer(roles[i], card, mix(Shelf.x(i), Shelf.x(to), closes), mix(Shelf.y(i), Shelf.y(to), closes) - 10f * sin(PI.toFloat() * closes.coerceIn(0f, 1f)), z = 3f)
        }
        layer(Role.CHIP, back, fx, fy, z = 3.2f, scale = 1f + .05f * opens)
        val stand = Shelf.stands[1]
        layer(Role.CHIP_2, inside, fx + stand[0] * Shelf.WIDE, fy + (stand[1] - Shelf.STAND) * Shelf.HIGH, z = 4.5f, scale = Shelf.IN_FOLDER, turn = stand[2])
        // over the folder first, then down between what is in it and its front
        val z = 3f + 60f * lifted * (1f - part(t, 2.25f, 2.5f)) + 3f * part(t, 2.25f, 2.5f)
        val x = mix(Shelf.x(from), fx, carried)
        val above = fy - .60f * Shelf.HIGH
        val y = mix(mix(Shelf.y(from), above, carried), fy + (Shelf.stands[2][1] - Shelf.STAND) * Shelf.HIGH, drops)
        val scale = mix(1f + .05f * lifted, Shelf.IN_FOLDER, max(carried, drops))
        val front = 9f
        val named = 1f - part(t, .9f, 1.15f)
        if (z < front) layer(Role.CARD, held, x, y, z, scale, turn = mix(-5f * lifted, Shelf.stands[2][2], drops)) { if (named > 0f) picture(name, 0f, Shelf.HIGH / 2f + 18f, alpha = named) }
        layer(Role.BAR, pocket, fx, fy + Shelf.POCKET + 5f * opens, z = front, scale = 1f + .05f * opens)
        if (z >= front) layer(Role.CARD, held, x, y, z, scale, turn = -5f * lifted) { if (named > 0f) picture(name, 0f, Shelf.HIGH / 2f + 18f, alpha = named) }
        val press = part(t, .55f, .68f) - part(t, 2.3f, 2.45f)
        finger(x + 12f, mix(mix(Shelf.y(from), above, carried), fy, drops) + 20f, max(z, front) + 1f, here = spring(t - .1f, .7f) - soft(t, 2.45f, 3.05f), press = press, since = t - .62f)
    }
}

private fun max(a: Float, b: Float) = if (a > b) a else b
