package de.finnbusse.betternotes.feature.pdf

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import de.finnbusse.betternotes.app.AppContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * [PdfPageSource] on top of `android.graphics.pdf.PdfRenderer`.
 *
 * Renderers are kept open per (document, asset) in a small LRU. `PdfRenderer` allows only one
 * open page at a time, so every renderer access runs on one dedicated thread; the LRU itself is
 * only touched from that thread.
 */
class PdfRendererPageSource internal constructor(
    private val app: AppContainer,
    private val toolkit: PdfToolkit,
) : PdfPageSource {
    constructor(app: AppContainer) : this(app, NativePdfToolkit)

    private class OpenPdf(
        val docId: String,
        val fd: ParcelFileDescriptor,
        val renderer: PdfRenderer,
        /** Display sizes from the native toolkit (float pt); null when unavailable. */
        val displaySizes: List<PdfPageSize>?,
    ) {
        fun close() {
            runCatching { renderer.close() }
            runCatching { fd.close() }
        }
    }

    private val renderThread = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "pdf-render").apply { isDaemon = true }
    }.asCoroutineDispatcher()

    private val open = object : LinkedHashMap<String, OpenPdf>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, OpenPdf>): Boolean {
            if (size <= MAX_OPEN) return false
            eldest.value.close()
            return true
        }
    }

    private val linkCache = ConcurrentHashMap<String, List<PdfLink>>()
    private val outlineCache = ConcurrentHashMap<String, List<PdfOutlineItem>>()

    override suspend fun render(docId: String, asset: String, pageIndex: Int, region: RectF, dst: Bitmap): Boolean {
        if (region.width() <= 0f || region.height() <= 0f || dst.isRecycled || !dst.isMutable) return false
        return withContext(renderThread) {
            val pdf = obtain(docId, asset) ?: return@withContext false
            try {
                if (pageIndex !in 0 until pdf.renderer.pageCount) return@withContext false
                pdf.renderer.openPage(pageIndex).use { page ->
                    // PdfRenderer works in whole points; map that space onto our float display space.
                    val display = pdf.displaySizes?.getOrNull(pageIndex)
                    val pw = page.width.coerceAtLeast(1).toFloat()
                    val ph = page.height.coerceAtLeast(1).toFloat()
                    val matrix = renderMatrix(pw, ph, display?.w ?: pw, display?.h ?: ph, region, dst.width, dst.height)
                    dst.eraseColor(Color.WHITE)
                    page.render(dst, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                }
                true
            } catch (e: Exception) {
                // Corrupt page or a renderer closed underneath us: drop it so the next call reopens.
                open.remove(key(docId, asset))?.close()
                false
            }
        }
    }

    override suspend fun links(docId: String, asset: String, pageIndex: Int): List<PdfLink> {
        val cacheKey = "${key(docId, asset)}#$pageIndex"
        linkCache[cacheKey]?.let { return it }
        val links = withContext(Dispatchers.IO) {
            val file = app.files.assetFile(docId, asset)
            if (!file.isFile) return@withContext emptyList()
            try {
                toolkit.pageLinks(file.absolutePath, pageIndex).map { it.toPdfLink() }
            } catch (e: Exception) {
                emptyList()
            } catch (e: LinkageError) {
                emptyList()
            }
        }
        linkCache[cacheKey] = links
        return links
    }

    override suspend fun outline(docId: String, asset: String): List<PdfOutlineItem> {
        val cacheKey = key(docId, asset)
        outlineCache[cacheKey]?.let { return it }
        val outline = withContext(Dispatchers.IO) {
            val file = app.files.assetFile(docId, asset)
            if (!file.isFile) return@withContext null
            try {
                toolkit.inspect(file.absolutePath).outline
            } catch (e: Exception) {
                emptyList()
            } catch (e: LinkageError) {
                emptyList()
            }
        } ?: return emptyList()
        outlineCache[cacheKey] = outline
        return outline
    }

    override fun release(docId: String) {
        linkCache.keys.removeAll { it.startsWith("$docId/") }
        outlineCache.keys.removeAll { it.startsWith("$docId/") }
        app.scope.launch(renderThread) {
            val doomed = open.entries.filter { it.value.docId == docId }
            doomed.forEach {
                it.value.close()
                open.remove(it.key)
            }
        }
    }

    /** Runs on [renderThread]. */
    private fun obtain(docId: String, asset: String): OpenPdf? {
        val key = key(docId, asset)
        open[key]?.let { return it }
        val file: File = app.files.assetFile(docId, asset)
        if (!file.isFile) return null
        var fd: ParcelFileDescriptor? = null
        return try {
            fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            val renderer = PdfRenderer(fd)
            val sizes = try {
                toolkit.inspect(file.absolutePath).pages.takeIf { it.size == renderer.pageCount }
            } catch (e: Exception) {
                null
            } catch (e: LinkageError) {
                null
            }
            OpenPdf(docId, fd, renderer, sizes).also { open[key] = it }
        } catch (e: Exception) {
            // Unreadable, password protected (SecurityException) or missing file.
            runCatching { fd?.close() }
            null
        }
    }

    private fun key(docId: String, asset: String) = "$docId/$asset"

    internal companion object {
        const val MAX_OPEN = 4

        /**
         * Matrix from PdfRenderer page space (`pw x ph`, whole points) to the bitmap: first onto
         * our display space (`dw x dh`), then [region] scaled to fill `dstW x dstH`.
         */
        fun renderMatrix(pw: Float, ph: Float, dw: Float, dh: Float, region: RectF, dstW: Int, dstH: Int): Matrix =
            Matrix().apply {
                setScale(dw / pw, dh / ph)
                postTranslate(-region.left, -region.top)
                postScale(dstW / region.width(), dstH / region.height())
            }
    }
}

internal fun PdfLinkEntry.toPdfLink(): PdfLink = PdfLink(RectF(l, t, r, b), uri, page)
