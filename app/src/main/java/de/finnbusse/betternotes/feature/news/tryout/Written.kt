package de.finnbusse.betternotes.feature.news.tryout

import android.graphics.BlurMaskFilter
import android.graphics.Paint
import de.finnbusse.betternotes.feature.news.stage.Picture
import de.finnbusse.betternotes.feature.news.stage.Prop
import de.finnbusse.betternotes.feature.news.stage.Writing

/** The handwriting of the films as light: [line] with its baseline from (0, 0). The glow round it is painted once. */
internal class Written(private val line: Prop<Writing>) {
    private var halo: Picture? = null
    lateinit var writing: Writing
        private set

    /** Paints it. Not on the main thread. */
    fun prepare(glow: Glow) {
        writing = glow.pictures[line]
        val wide = writing.end + 2 * ROOM
        val high = writing.size * 1.3f + 2 * ROOM
        halo = Picture(wide, high, near = .7f, shadow = false) {
            canvas.translate(-writing.end / 2f, writing.size * .3f)
            paint.style = Paint.Style.FILL_AND_STROKE
            for ((blur, alpha) in listOf(13f to .55f, 5f to .8f)) {
                paint.color = glow.shine
                paint.alpha = (255 * alpha).toInt()
                paint.strokeWidth = blur * .5f
                paint.maskFilter = BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL)
                for (stroke in writing.strokes) canvas.drawPath(stroke.whole, paint)
            }
            paint.maskFilter = null
        }.also { glow.pictures[it] }
    }

    /** As much as is written at [upTo] (0..1), its baseline from ([x], [y]). */
    fun draw(glow: Glow, x: Float, y: Float, upTo: Float = 1f, alpha: Float = 1f) {
        val halo = halo ?: return
        glow.pencil.picture(halo, x + writing.end / 2f, y - writing.size * .3f, alpha = alpha * upTo * .8f)
        glow.pencil.write(line, upTo, alpha, x, y, -0x1)
    }

    private companion object {
        const val ROOM = 26f
    }
}
