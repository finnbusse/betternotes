package de.finnbusse.betternotes.feature.news.tryout

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import de.finnbusse.betternotes.feature.news.stage.Pictures
import de.finnbusse.betternotes.feature.news.stage.Show
import de.finnbusse.betternotes.feature.news.stage.StageColors
import de.finnbusse.betternotes.feature.news.stage.Words
import kotlin.math.roundToInt

/** Draws try-outs without a window, with a finger that does what it is told. */
internal object TryoutStrips {
    /**
     * What the try-out [id] looks like in a room of [w] x [h] dp while [script] is done: a number lets so many seconds go by and
     * takes a picture, `down:x:y`, `to:x:y` (in 20 small steps) and `up` touch it, `still` goes to the picture without movement,
     * `next:id` to another try-out.
     */
    fun moments(context: Context, id: String, w: Int, h: Int, density: Float, colors: StageColors, script: List<String>): List<Bitmap> {
        val pictures = Pictures(context, colors, Show.unitOf(w.toFloat(), h.toFloat()) * density)
        val glow = Glow(pictures, w * density, h * density, density)
        val place = Place(glow, Words("Jetzt du"))
        fun show(id: String, isStill: Boolean = false) = checkNotNull(Tryouts.of(id)) { id }.let {
            it.fit(glow.wide / 2f, glow.high / 2f)
            it.prepare(glow)
            place.show(it, isStill)
        }
        show(id)
        var x = 0f
        var y = 0f
        val taken = ArrayList<Bitmap>()
        fun take() {
            taken += Bitmap.createBitmap((w * density).roundToInt(), (h * density).roundToInt(), Bitmap.Config.ARGB_8888).also { px ->
                place.draw(Canvas(px))
            }
        }
        for (step in script) {
            val words = step.split(":")
            when (words[0]) {
                "down" -> {
                    x = words[1].toFloat()
                    y = words[2].toFloat()
                    place.down(x, y)
                }
                "to" -> repeat(20) {
                    place.move(x + (words[1].toFloat() - x) * (it + 1) / 20f, y + (words[2].toFloat() - y) * (it + 1) / 20f)
                    place.advance(1 / 60f)
                    if (it == 19) { x = words[1].toFloat(); y = words[2].toFloat() }
                }
                "up" -> place.up(true)
                "still" -> {
                    show(id, isStill = true)
                    take()
                }
                "next" -> show(words[1])
                else -> {
                    repeat((words[0].toFloat() * 60).roundToInt()) { place.advance(1 / 60f) }
                    take()
                }
            }
        }
        return taken
    }
}
