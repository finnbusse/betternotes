package de.finnbusse.betternotes.feature.editor.canvas

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.engine.PageHealth
import kotlin.math.max
import kotlin.math.min

/**
 * The quiet sentence drawn in the middle of a page that cannot be changed: a damaged page that
 * opened empty and read-only, or a page written by a newer app version. Plain text on the paper,
 * no container. Layouts are built once (fixed width in screen pixels), so drawing a frame
 * allocates nothing.
 */
internal class ReadOnlyPageNotice(private val context: Context, private val density: Float) {
    private val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 15f * context.resources.configuration.fontScale * density
    }
    private val width = (300f * density).toInt()
    private var damaged: StaticLayout? = null
    private var newer: StaticLayout? = null
    private val clip = Rect()

    /** Draws the notice for [health] centred in the visible part of the page at [l], [t], [r], [b] (screen px). */
    fun draw(canvas: Canvas, health: PageHealth, darkPaper: Boolean, l: Float, t: Float, r: Float, b: Float) {
        val layout = when (health) {
            PageHealth.DAMAGED -> damaged ?: build(R.string.safety_page_damaged).also { damaged = it }
            PageHealth.NEWER_VERSION -> newer ?: build(R.string.safety_page_newer).also { newer = it }
            else -> return
        }
        if (!canvas.getClipBounds(clip)) return
        val left = max(l, clip.left.toFloat())
        val right = min(r, clip.right.toFloat())
        val top = max(t, clip.top.toFloat())
        val bottom = min(b, clip.bottom.toFloat())
        if (right - left < width + 32f * density || bottom - top < layout.height + 32f * density) return
        paint.color = if (darkPaper) 0xB3FFFFFF.toInt() else 0x991C1B19.toInt()
        canvas.save()
        canvas.translate((left + right - width) / 2f, (top + bottom - layout.height) / 2f)
        layout.draw(canvas)
        canvas.restore()
    }

    private fun build(res: Int): StaticLayout {
        val text = context.getString(res)
        return StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setLineSpacing(0f, 1.15f)
            .build()
    }
}
