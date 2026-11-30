package de.finnbusse.betternotes.feature.editor.render

import android.graphics.Bitmap
import android.graphics.Canvas
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.db.PageEntity

/** Placeholder until the canvas implementation lands: paper colour only. */
class CanvasPageRasterizer(private val app: AppContainer) : PageRasterizer {
    override suspend fun render(page: PageEntity, widthPx: Int, options: RenderOptions): Bitmap {
        val aspect = if (page.isInfinite) 0.75f else page.height / page.width
        val bitmap = Bitmap.createBitmap(widthPx, (widthPx * aspect).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(page.paperColor)
        return bitmap
    }

    override suspend fun draw(canvas: Canvas, page: PageEntity, options: RenderOptions) {
        if (options.paper) canvas.drawColor(page.paperColor)
    }
}
