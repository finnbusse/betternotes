package de.finnbusse.betternotes.core.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.util.LruCache
import de.finnbusse.betternotes.core.data.DocumentFiles
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.feature.editor.render.BoardFrame
import de.finnbusse.betternotes.feature.editor.render.PageRasterizer
import de.finnbusse.betternotes.feature.editor.render.RenderOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

/**
 * Page thumbnails with a memory LRU and a disk cache. A thumbnail is identified by
 * (page id, `thumbVersion`, [look], width), so it refreshes automatically when the page changes,
 * and when all pages look different (a setting, or a new version of the app).
 */
class ThumbnailStore(
    private val files: DocumentFiles,
    private val rasterizer: PageRasterizer,
) {
    private val memory = object : LruCache<String, Bitmap>(48 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    private val renderSlots = Dispatchers.IO.limitedParallelism(2)
    private val locks = HashMap<String, Mutex>()

    /** How the pages are drawn at the moment ([PageRasterizer.look]). */
    val look: String get() = rasterizer.look

    private fun key(page: PageEntity, widthPx: Int, look: String) = "${page.id}_${page.thumbVersion}_${look}_$widthPx"

    /** Thumbnail from memory only (no I/O), or null. */
    fun peek(page: PageEntity, widthPx: Int): Bitmap? = memory.get(key(page, widthPx, look))

    /**
     * Loads or renders the thumbnail of [page], [widthPx] wide. Returns null if rendering failed.
     * [board] is the shape an infinite page is shown in; other pages have their own.
     */
    suspend fun load(page: PageEntity, widthPx: Int, board: BoardFrame? = null): Bitmap? {
        val look = look
        val frame = board?.takeIf { page.isInfinite }
        val drawn = if (frame == null) look else "${look}_${(frame.ratio * 1000).roundToInt()}-${(frame.foot * 1000).roundToInt()}"
        val key = key(page, widthPx, drawn)
        memory.get(key)?.let { return it }
        val mutex = synchronized(locks) { locks.getOrPut(key) { Mutex() } }
        try {
            return mutex.withLock {
                memory.get(key)?.let { return@withLock it }
                withContext(renderSlots) {
                    val file = files.thumbFile(page.docId, page.id, page.thumbVersion, widthPx, drawn)
                    val cached = if (file.exists()) BitmapFactory.decodeFile(file.absolutePath) else null
                    val bitmap = cached ?: runCatching { rasterizer.render(page, widthPx, RenderOptions(allowReadOnly = true, board = frame)) }.getOrNull()?.also { if (look == rasterizer.look) write(it, file, page, look) }
                    if (bitmap != null && look == rasterizer.look) memory.put(key, bitmap)
                    bitmap
                }
            }
        } finally {
            synchronized(locks) { locks.remove(key) }
        }
    }

    /**
     * Writes the thumbnail atomically (temp file + rename, so a reader never sees a half-written
     * image) and removes thumbnails of older versions and other looks of the page; other widths of
     * the current one are kept.
     */
    private fun write(bitmap: Bitmap, file: File, page: PageEntity, look: String) {
        runCatching {
            val dir = file.parentFile ?: return
            val current = "${page.id}_${page.thumbVersion}_${look}_"
            dir.listFiles { f -> f.name.startsWith("${page.id}_") && !f.name.startsWith(current) }?.forEach { it.delete() }
            val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Bitmap.CompressFormat.WEBP_LOSSY else @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP
            val temp = File(dir, ".tmp-${file.name}")
            temp.outputStream().use { bitmap.compress(format, 88, it) }
            if (!temp.renameTo(file)) temp.delete()
        }
    }
}
