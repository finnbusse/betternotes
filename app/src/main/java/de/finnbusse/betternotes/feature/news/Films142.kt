package de.finnbusse.betternotes.feature.news

import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.news.stage.Mood
import de.finnbusse.betternotes.feature.news.stage.Painter
import de.finnbusse.betternotes.feature.news.stage.Picture
import de.finnbusse.betternotes.feature.news.stage.Prop
import de.finnbusse.betternotes.feature.news.stage.Role
import de.finnbusse.betternotes.feature.news.stage.Shot
import de.finnbusse.betternotes.feature.news.stage.hand
import de.finnbusse.betternotes.feature.news.stage.mix
import de.finnbusse.betternotes.feature.news.stage.part
import de.finnbusse.betternotes.feature.news.stage.soft
import de.finnbusse.betternotes.feature.news.stage.spring

/** The films of version 1.4.2, by the name of the feature. */
internal val films142: Map<String, () -> Scene> = mapOf(
    "neuerungen" to ::changelog,
)

private class Entry(@param:DrawableRes val icon: Int, @param:StringRes val name: Int)

private val entries = listOf(
    Entry(R.drawable.ms_ink_eraser, R.string.film_news_scribble),
    Entry(R.drawable.ms_lasso_select, R.string.film_news_encircle),
    Entry(R.drawable.ms_swipe, R.string.film_news_selection),
    Entry(R.drawable.ms_change_history, R.string.film_news_corners),
)

private const val LIST = 312f
private const val ROW = 60f

/** Where the middle of entry number [i] is on the list. */
private fun rowOf(i: Int) = -118f + i * ROW

private fun Painter.entry(entry: Entry, y: Float) {
    round(-LIST / 2f + 44f, y, 40f, 40f, 20f, colors.chosen)
    icon(entry.icon, -LIST / 2f + 44f, y, 22f)
    text(string(entry.name), -LIST / 2f + 78f, y, 16f)
}

/** The list of what is new floats over a page. A finger taps an entry, and out of it comes a window in which its film plays. */
private fun changelog(): Scene {
    val list = Picture(LIST + 4f, 484f, 34f) {
        surface(LIST, 480f, 34f)
        text(string(R.string.film_news_title), -LIST / 2f + 26f, -194f, 25f, weight = 650)
        text("1.4", -LIST / 2f + 26f, -160f, 14f, colors.quiet, 600)
        entries.forEachIndexed { i, entry -> entry(entry, rowOf(i)) }
        text("1.3", -LIST / 2f + 26f, rowOf(4) - 4f, 14f, colors.quiet, 600)
        for (i in 0..1) {
            round(-LIST / 2f + 44f, rowOf(5 + i) - 16f, 40f, 40f, 20f, colors.chosen)
            round(-LIST / 2f + 78f + 70f, rowOf(5 + i) - 16f, 140f, 9f, 4.5f, colors.quiet, .35f)
        }
    }
    val touched = Picture(LIST, ROW, 20f) {
        round(0f, 0f, LIST - 16f, ROW - 6f, 20f, colors.chosen)
        entry(entries[0], 0f)
    }
    val window = Picture(WINDOW + 4f, 384f, 34f) { filmWindow() }
    val word = hand(R.string.film_nucleus, -86f, -62f, 40f, INK)
    val over = Prop { word.make(this).let { zigzag(it.x, it.end, -72f, 1.25f) } }
    val shots = arrayOf(
        Shot(0f, 0f, x = -8f, y = -84f, z = 50f, zoom = 1.12f, tilt = 40f, turn = -13f),
        Shot(1.35f, 1.8f, x = 0f, y = -74f, z = 90f, zoom = 1.14f, tilt = 30f, turn = 5f),
    )
    return Scene(Mood.SEA, 5.6f, 3.35f) { t ->
        camera(t, shots)
        sheet(PaperTemplate.GRID, y = 40f)
        val press = part(t, 1.1f, 1.22f) - part(t, 1.42f, 1.6f)
        val open = spring(t - 1.38f, .75f)
        layer(Role.CARD, list, y = 10f, z = 46f - 10f * open) {
            picture(touched, 0f, rowOf(0), alpha = press)
        }
        if (open > 0f) {
            layer(Role.CARD_2, window, y = mix(rowOf(0) + 10f, -62f, open), z = mix(48f, 116f, open), scale = mix(.3f, 1f, open), alpha = part(open, 0f, .3f)) {
                val scribbled = part(t, 2.75f, 3.75f)
                val gone = part(t, 3.9f, 4.1f)
                write(word, alpha = 1f - gone)
                val line = over()
                trace(line, scribbled, 2.8f, INK, 1f - gone)
                val last = line.size / 2 - 1
                val at = scribbled * last
                val i = at.toInt().coerceAtMost(last - 1)
                val here = soft(t, 2.2f, 2.75f) - soft(t, 4.1f, 4.7f)
                smallPen(
                    mix(line[2 * i], line[2 * i + 2], at - i) + 46f * (1f - here), mix(line[2 * i + 1], line[2 * i + 3], at - i) - 40f * (1f - here),
                    .40f, here,
                )
            }
        }
        val there = spring(t - .35f, .8f) - soft(t, 1.5f, 2.1f)
        finger(-20f, rowOf(0) + 14f, mix(46f, 118f, open), here = there, press = press, since = t - 1.18f)
    }
}

/** Ink on the small page in the window. */
private const val INK = 0xFF1B1F2E.toInt()
private const val WINDOW = 312f

/** The window of one entry: its picture up to the edges, below it the words and the button. */
private fun Painter.filmWindow() {
    val w = WINDOW / 2f
    val h = 190f
    surface(WINDOW, 2 * h, 34f)
    canvas.save()
    canvas.clipPath(Path().apply { addRoundRect(-w, -h, w, h, 34f, 34f, Path.Direction.CW) })
    canvas.clipRect(-w, -h, w, 28f)
    val ground = colors.light.ground
    paint.style = Paint.Style.FILL
    paint.color = -0x1
    paint.shader = LinearGradient(0f, -h, 10f, -90f, intArrayOf(ground[4], ground[14], ground[40]), floatArrayOf(0f, .55f, 1f), Shader.TileMode.CLAMP)
    canvas.drawRect(-w, -h, w, 30f, paint)
    val shade = colors.light.dusk
    paint.shader = RadialGradient(-20f, -66f, 210f, intArrayOf(-0x1, 0xFFF4F4F8.toInt(), shade), floatArrayOf(0f, .4f, 1f), Shader.TileMode.CLAMP)
    canvas.drawPath(Path().apply { moveTo(-w, -108f); lineTo(w, -122f); lineTo(w, 30f); lineTo(-w, 30f); close() }, paint)
    paint.shader = null
    paint.style = Paint.Style.STROKE
    paint.strokeWidth = .8f
    paint.color = shade
    paint.alpha = 60
    for (i in 0..3) canvas.drawLine(-w, -90f + 33f * i, w, -100f + 33f * i, paint)
    paint.style = Paint.Style.FILL
    canvas.restore()
    text(string(R.string.film_news_scribble), -w + 24f, 62f, 22f, weight = 650)
    round(-w + 24f + 118f, 92f, 236f, 8f, 4f, colors.quiet, .35f)
    round(-w + 24f + 84f, 109f, 168f, 8f, 4f, colors.quiet, .35f)
    round(0f, 152f, WINDOW - 40f, 44f, 22f, colors.accent)
    text(string(R.string.film_news_next), 0f, 152f, 15.5f, colors.onAccent, 600, Paint.Align.CENTER)
}
