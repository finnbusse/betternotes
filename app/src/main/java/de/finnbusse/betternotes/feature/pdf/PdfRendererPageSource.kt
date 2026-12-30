package de.finnbusse.betternotes.feature.pdf

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import de.finnbusse.betternotes.app.AppContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** An open PDF that draws its pages, one open page at a time (what `PdfRenderer` can do). */
internal interface PdfDrawing : Closeable {
    val pageCount: Int

    /** Reads the page [index]; no other one may be open. */
    fun openPage(index: Int): Page

    interface Page : Closeable {
        /** Whole points. */
        val width: Int
        val height: Int

        /** Draws the page over [dst], mapped by [matrix] from whole points to pixels. */
        fun draw(dst: Bitmap, matrix: Matrix)
    }
}

/** [PdfDrawing] of a [file] on top of `android.graphics.pdf.PdfRenderer`. */
private class PlatformPdf(file: File) : PdfDrawing {
    private val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    private val renderer = try {
        PdfRenderer(fd)
    } catch (e: Exception) {
        runCatching { fd.close() }
        throw e
    }

    override val pageCount: Int get() = renderer.pageCount

    override fun openPage(index: Int): PdfDrawing.Page {
        val page = renderer.openPage(index)
        return object : PdfDrawing.Page {
            override val width: Int get() = page.width
            override val height: Int get() = page.height
            override fun draw(dst: Bitmap, matrix: Matrix) = page.render(dst, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            override fun close() = page.close()
        }
    }

    override fun close() {
        runCatching { renderer.close() }
        runCatching { fd.close() }
    }
}

/**
 * [PdfPageSource] on top of `android.graphics.pdf.PdfRenderer`.
 *
 * Renderers are kept open per (document, asset) in a small LRU. `PdfRenderer` allows only one
 * open page at a time, so every renderer access runs on one dedicated thread; the LRU itself is
 * only touched from that thread. A page stays open from one tile to the next, since reading it can
 * take longer than drawing the tile, and is closed when nobody asked for one for a moment.
 */
class PdfRendererPageSource internal constructor(
    private val app: AppContainer,
    private val toolkit: PdfToolkit,
    private val openFile: (File) -> PdfDrawing = ::PlatformPdf,
    private val idleMs: Long = IDLE_MS,
    /** Where the file of an asset is; by default in its notebook. */
    private val fileOf: (docId: String, asset: String) -> File = app.files::assetFile,
) : PdfPageSource {
    constructor(app: AppContainer) : this(app, NativePdfToolkit)

    private class OpenPdf(
        val docId: String,
        val drawing: PdfDrawing,
        /** Display sizes from the native toolkit (float pt); null when unavailable. */
        val displaySizes: List<PdfPageSize>?,
    ) {
        private var page: PdfDrawing.Page? = null
        private var pageIndex = -1

        fun page(index: Int): PdfDrawing.Page {
            page?.let { if (pageIndex == index) return it }
            closePage()
            return drawing.openPage(index).also {
                page = it
                pageIndex = index
            }
        }

        fun closePage() {
            val open = page ?: return
            page = null
            runCatching { open.close() }
        }

        fun close() {
            closePage()
            drawing.close()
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

    private var lastRender = 0L
    private var idleClose: Job? = null

    private val linkCache = ConcurrentHashMap<String, List<PdfLink>>()
    private val outlineCache = ConcurrentHashMap<String, List<PdfOutlineItem>>()

    override suspend fun render(docId: String, asset: String, pageIndex: Int, region: RectF, dst: Bitmap): Boolean {
        if (region.width() <= 0f || region.height() <= 0f || dst.isRecycled || !dst.isMutable) return false
        return withContext(renderThread) {
            val pdf = obtain(docId, asset) ?: return@withContext false
            try {
                if (pageIndex !in 0 until pdf.drawing.pageCount) return@withContext false
                val page = pdf.page(pageIndex)
                // PdfRenderer works in whole points; map that space onto our float display space.
                val display = pdf.displaySizes?.getOrNull(pageIndex)
                val pw = page.width.coerceAtLeast(1).toFloat()
                val ph = page.height.coerceAtLeast(1).toFloat()
                val matrix = renderMatrix(pw, ph, display?.w ?: pw, display?.h ?: ph, region, dst.width, dst.height)
                dst.eraseColor(Color.WHITE)
                page.draw(dst, matrix)
                closePagesWhenIdle()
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
            val file = fileOf(docId, asset)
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
            val file = fileOf(docId, asset)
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

    /** Closes the pages once no tile was asked for in [idleMs]: one wait for however many tiles. Runs on [renderThread]. */
    private fun closePagesWhenIdle() {
        lastRender = System.nanoTime()
        if (idleClose?.isActive == true) return
        idleClose = app.scope.launch(renderThread) {
            while (true) {
                val rest = idleMs - (System.nanoTime() - lastRender) / 1_000_000
                if (rest <= 0) break
                delay(rest)
            }
            open.values.forEach { it.closePage() }
        }
    }

    /** Runs on [renderThread]. */
    private fun obtain(docId: String, asset: String): OpenPdf? {
        val key = key(docId, asset)
        open[key]?.let { return it }
        val file: File = fileOf(docId, asset)
        if (!file.isFile) return null
        val drawing = try {
            openFile(file)
        } catch (e: Exception) {
            // Unreadable, password protected (SecurityException) or missing file.
            return null
        }
        val sizes = try {
            toolkit.inspect(file.absolutePath).pages.takeIf { it.size == drawing.pageCount }
        } catch (e: Exception) {
            null
        } catch (e: LinkageError) {
            null
        }
        return OpenPdf(docId, drawing, sizes).also { open[key] = it }
    }

    private fun key(docId: String, asset: String) = "$docId/$asset"

    internal companion object {
        const val MAX_OPEN = 4

        /** How long a page stays open after its last tile. */
        const val IDLE_MS = 1_000L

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
