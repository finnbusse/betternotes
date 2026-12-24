package de.finnbusse.betternotes.core.ui

import android.content.ComponentCallbacks2
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.util.LruCache
import de.finnbusse.betternotes.core.Count
import de.finnbusse.betternotes.core.Meter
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
 *
 * Registered with the application it gives memory back when Android asks for it: a thumbnail comes
 * back from the disk, and what is on screen is held by the screen itself.
 */
class ThumbnailStore(
    private val files: DocumentFiles,
    private val rasterizer: PageRasterizer,
) : ComponentCallbacks2 {
    private val memory = object : LruCache<String, Bitmap>(MEMORY_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    /** The picture of each page that was seen last, whatever its width and version (keys of [memory]). */
    private val latest = LruCache<String, String>(512)
    private val renderSlots = Dispatchers.IO.limitedParallelism(2)
    private val locks = HashMap<String, Mutex>()

    /** How the pages are drawn at the moment ([PageRasterizer.look]). */
    val look: String get() = rasterizer.look

    private fun key(page: PageEntity, widthPx: Int, look: String) = "${page.id}_${page.thumbVersion}_${look}_$widthPx"

    /** Thumbnail from memory only (no I/O), or null. */
    fun peek(page: PageEntity, widthPx: Int): Bitmap? = memory.get(key(page, widthPx, look))

    /** What is in memory of the page: its thumbnail, or one of another width or an earlier version that can stand in for it; or null. */
    fun peekAny(page: PageEntity, widthPx: Int): Bitmap? = peek(page, widthPx) ?: latest.get(page.id)?.let(memory::get)

    override fun onTrimMemory(level: Int) {
        @Suppress("DEPRECATION")
        when {
            // Out of sight only: about one screen stays for whoever comes back.
            level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> memory.trimToSize(MEMORY_BYTES / 4)
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> memory.evictAll()
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> memory.trimToSize(MEMORY_BYTES / 4)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onLowMemory() = memory.evictAll()

    override fun onConfigurationChanged(newConfig: Configuration) = Unit

    /**
     * Loads or renders the thumbnail of [page], [widthPx] wide. Returns null if rendering failed.
     * [board] is the shape an infinite page is shown in; other pages have their own.
     */
    suspend fun load(page: PageEntity, widthPx: Int, board: BoardFrame? = null): Bitmap? {
        val look = look
        val frame = board?.takeIf { page.isInfinite }
        val drawn = if (frame == null) look else "${look}_${(frame.ratio * 1000).roundToInt()}-${(frame.head * 1000).roundToInt()}-${(frame.foot * 1000).roundToInt()}"
        val key = key(page, widthPx, drawn)
        memory.get(key)?.let { return it }
        val mutex = synchronized(locks) { locks.getOrPut(key) { Mutex() } }
        try {
            return mutex.withLock {
                memory.get(key)?.let { return@withLock it }
                withContext(renderSlots) {
                    val file = files.thumbFile(page.docId, page.id, page.thumbVersion, widthPx, drawn)
                    val cached = if (file.exists()) BitmapFactory.decodeFile(file.absolutePath) else null
                    if (cached == null) Meter.sink?.add(Count.THUMBNAIL)
                    val bitmap = cached ?: runCatching { rasterizer.render(page, widthPx, RenderOptions(allowReadOnly = true, board = frame)) }.getOrNull()?.also { if (look == rasterizer.look) write(it, file, page, look) }
                    if (bitmap != null && look == rasterizer.look) {
                        memory.put(key, bitmap)
                        // A board cut to the shape of a widget stands in for no card.
                        if (frame == null) latest.put(page.id, key)
                    }
                    bitmap
                }
            }
        } finally {
            synchronized(locks) { locks.remove(key) }
        }
    }

    /** A picture made by [loadFile], from memory only. */
    fun peekFile(key: String, widthPx: Int): Bitmap? = memory.get("file_${key}_$widthPx")

    /**
     * A picture of [page] with the content of [files] (in the trash, an earlier state); [key]
     * names that content. Kept in memory only: these are looked at now and then. Null if it failed.
     */
    suspend fun loadFile(key: String, page: PageEntity, files: List<File>, widthPx: Int): Bitmap? {
        peekFile(key, widthPx)?.let { return it }
        return withContext(renderSlots) {
            peekFile(key, widthPx) ?: runCatching { rasterizer.renderFile(page, files, widthPx) }.getOrNull()?.also { memory.put("file_${key}_$widthPx", it) }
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

    private companion object {
        const val MEMORY_BYTES = 48 shl 20
    }
}
