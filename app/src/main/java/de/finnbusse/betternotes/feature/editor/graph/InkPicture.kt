package de.finnbusse.betternotes.feature.editor.graph

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import de.finnbusse.betternotes.feature.editor.canvas.PageGuide
import de.finnbusse.betternotes.feature.editor.render.InkGround
import de.finnbusse.betternotes.feature.editor.render.InkTone
import kotlin.math.roundToInt

/** Strokes of one colour, in pt of the page. */
internal class InkPart(val argb: Int, val path: Path) {
    val bounds = RectF().also { path.computeBounds(it, true) }
}

/** Ink as the engine outlines it, from the bottom to the top. Never changes. */
internal class InkPicture(val parts: List<InkPart>) {
    val bounds = RectF().also { b -> for (p in parts) b.union(p.bounds) }
    val isEmpty: Boolean get() = parts.isEmpty()

    companion object {
        /** Strokes of the same colour that lie on each other become one part. */
        fun of(strokes: List<AxisStroke>): InkPicture {
            val parts = ArrayList<InkPart>()
            var path: Path? = null
            for (i in strokes.indices) {
                val s = strokes[i]
                val p = path ?: Path().apply { fillType = Path.FillType.WINDING }.also { path = it }
                p.addPath(s.path)
                if (i == strokes.lastIndex || strokes[i + 1].argb != s.argb) {
                    parts += InkPart(s.argb, p)
                    path = null
                }
            }
            return InkPicture(parts)
        }
    }
}

/**
 * Draws one [InkPicture] after the other in the colours the ground gives them, as the tiles show the
 * same ink. Looks at the ground only for a new picture. Main thread, no allocation while a picture stays.
 */
internal class InkPainter {
    private val tones = ArrayList<InkTone>()
    private var toned: InkPicture? = null
    private var ground: InkGround? = null
    private var exact = false
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val area = RectF()
    private var shiftX = 0f
    private var shiftY = 0f

    /** The colour of the lowest part of the picture that was drawn last. */
    val argb: Int get() = tones.firstOrNull()?.argb ?: 0

    /** [dx] and [dy]: how far the picture lies beside the place on the page its measures say (pt). */
    fun tone(picture: InkPicture, ground: InkGround, exact: Boolean, dx: Float = 0f, dy: Float = 0f) {
        if (picture === toned && ground === this.ground && exact == this.exact && dx == shiftX && dy == shiftY) return
        shiftX = dx
        shiftY = dy
        toned = picture
        this.ground = ground
        this.exact = exact
        while (tones.size < picture.parts.size) tones += InkTone()
        for (i in picture.parts.indices) {
            val p = picture.parts[i]
            tones[i].set(ground, p.argb, exact, p.bounds.left + dx, p.bounds.top + dy, p.bounds.right + dx, p.bounds.bottom + dy)
        }
    }

    /** Draws [alpha] of [picture] on [canvas], which is in pt of the page, from ([dx], [dy]) on; see [tone]. */
    fun draw(canvas: Canvas, picture: InkPicture, ground: InkGround, exact: Boolean, alpha: Float = 1f, dx: Float = 0f, dy: Float = 0f) {
        if (picture.isEmpty || alpha <= 0f) return
        tone(picture, ground, exact, dx, dy)
        for (i in picture.parts.indices) {
            val part = picture.parts[i]
            val tone = tones[i]
            val split = tone.isSplit
            if (split) {
                area.set(part.bounds)
                area.inset(-EDGE_PT, -EDGE_PT)
                canvas.saveLayerAlpha(area, (alpha * 255).roundToInt())
            }
            paint.color = PageGuide.faded(tone.argb or OPAQUE, if (split) 1f else alpha)
            canvas.drawPath(part.path, paint)
            if (split) {
                canvas.translate(-dx, -dy)
                tone.recolor(canvas)
                canvas.restore()
            }
        }
    }

    private companion object {
        const val OPAQUE = 0xFF shl 24

        /** Room for smoothed edges. */
        const val EDGE_PT = 2f
    }
}
