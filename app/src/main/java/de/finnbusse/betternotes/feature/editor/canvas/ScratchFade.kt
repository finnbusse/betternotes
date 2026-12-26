package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import de.finnbusse.betternotes.core.engine.EnginePage
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.feature.editor.render.EnginePixels
import de.finnbusse.betternotes.feature.editor.render.GpuUploads
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Ink that was scratched out, as it fades. It is off the page already, and the tiles lose it one by
 * one as they are drawn again. So they keep what they show until there is a picture of it ([prepare]).
 * That takes its place in every tile that has lost it, and fades once all of them have: it goes as a
 * whole, and what lies between it and stays is not touched.
 *
 * [area] is the part of it in view (pt on [ps]), [revision] the state of the [page] without it.
 */
internal class ScratchFade(
    private val c: CanvasEditorController,
    private val ps: PageSlot,
    private val page: EnginePage,
    private val area: RectF,
    private val revision: Long,
) : OverlayEffect {
    private var picture: Bitmap? = null

    /** When it was looked at first, and since when it fades (uptime ms). */
    private var began = 0L
    private var since = 0L
    private var left = 1f

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val shown = RectF()
    private val range = IntArray(4)
    private val hasIt: (Tile) -> Boolean = { it.upTo < revision }

    override val isBelowInk get() = true
    override val isStill: Boolean get() = since == 0L

    override fun isAbout(ps: PageSlot) = ps === this.ps

    override fun holds(ps: PageSlot, layer: Int, l: Float, t: Float, r: Float, b: Float) =
        picture == null && ps === this.ps && layer == TileGrid.LAYER_INK && area.left < r && area.right > l && area.top < b && area.bottom > t

    /** Has the picture made; without one the ink goes with the tiles. */
    suspend fun prepare() {
        val scale = min(c.viewport.scale, MAX_PX / max(area.width(), area.height()))
        val w = ceil(area.width() * scale).toInt().coerceIn(1, MAX_PX.toInt())
        val h = ceil(area.height() * scale).toInt().coerceIn(1, MAX_PX.toInt())
        // the picture has whole pixels
        area.right = area.left + w / scale
        area.bottom = area.top + h / scale
        val ground = ps.ground
        val made = withContext(Dispatchers.Default) { render(w, h, scale, ground.flags or NativeEngine.RENDER_ONLY_INK, ground.native) }
        if (made == null) return c.effects.end(this)
        picture = made
        c.host?.invalidatePages()
    }

    private fun render(w: Int, h: Int, scale: Float, flags: Int, ground: ByteBuffer?): Bitmap? = try {
        val pixels = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        if (NativeEngine.renderTaken(page.handle, revision, area.left, area.top, scale, w, h, pixels, flags, ground) == 0) {
            null
        } else {
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { EnginePixels.copy(pixels, it); GpuUploads.shared.upload(it) }
        }
    } catch (e: IllegalStateException) {
        null // the page was closed meanwhile
    } catch (e: LinkageError) {
        null
    } catch (e: OutOfMemoryError) {
        null
    }

    override fun animate(now: Long): Boolean {
        if (began == 0L) began = now
        if (ps.engine !== page) return false
        if (since == 0L && now - began > PATIENCE_MS) {
            if (picture == null) c.host?.invalidatePages()
            return false
        }
        if (picture == null) return true
        if (since == 0L) {
            shown.set(area)
            if (!c.renderer.cutToView(ps, shown)) return false
            if (!c.tiles.isCurrent(ps.slot, TileGrid.LAYER_INK, c.renderLevel, shown.left, shown.top, shown.right, shown.bottom, ps.clipW, ps.clipH, revision, range)) return true
            since = now
        }
        val t = ((now - since) / FADE_MS).coerceIn(0f, 1f)
        left = 1f - t * t * (3f - 2f * t)
        return t < 1f
    }

    override fun draw(canvas: Canvas) {
        val picture = picture ?: return
        if (ps.engine !== page) return
        shown.set(area)
        if (!c.renderer.cutToView(ps, shown)) return
        val s = c.viewport.scale
        canvas.save()
        c.renderer.clipOutTiles(canvas, ps, TileGrid.LAYER_INK, shown, hasIt)
        canvas.translate(c.toScreenX(ps, 0f), c.toScreenY(ps, 0f))
        canvas.scale(s, s)
        if (!ps.infinite) canvas.clipRect(0f, 0f, ps.entity.width, ps.entity.height)
        paint.alpha = (255 * left + 0.5f).toInt()
        canvas.drawBitmap(picture, null, area, paint)
        canvas.restore()
    }

    companion object {
        const val FADE_MS = 160f

        /** Tiles that take longer than this (ms) lose the ink without it. */
        private const val PATIENCE_MS = 1500L
        private const val MAX_PX = 2048f
    }
}
