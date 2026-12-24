package de.finnbusse.betternotes.core.data.safety

import de.finnbusse.betternotes.core.data.DocumentFiles
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.PaperSize
import java.io.File
import java.io.RandomAccessFile

/**
 * What the files of a page tell when nothing else is known about it. Only reads: an intact file is
 * opened as it is, one that cannot be read is judged by its size and never opened (opening it
 * would set it aside).
 */
internal class FoundPage(
    val id: String,
    /** When the first element was written, else when the file was. */
    val time: Long,
    /** When the file was written last. */
    val modifiedAt: Long,
    /** Left, top, right and bottom of what is on the page; null when it cannot be read. */
    private val bounds: FloatArray?,
) {
    /** The page has no edges, or has something beyond them. */
    val isBoard: Boolean get() = bounds != null && paperFor(bounds) == null

    /** The usual paper when everything on the page fits, else the next one that is large enough. */
    val width: Float get() = size.first
    val height: Float get() = size.second

    private val size: Pair<Float, Float> by lazy {
        val paper = bounds?.let(::paperFor)
        when {
            bounds == null -> A4_WIDTH to A4_HEIGHT
            paper != null -> paper
            else -> maxOf(A4_WIDTH, bounds[2] + EDGE) to maxOf(A4_HEIGHT, bounds[3] + EDGE)
        }
    }

    companion object {
        private const val EDGE = 8f

        private fun paperFor(b: FloatArray): Pair<Float, Float>? {
            if (b[0] < -EDGE || b[1] < -EDGE) return null
            return (listOf(PaperSize.A4) + PaperSize.entries).flatMap { listOf(it.width to it.height, it.landscape()) }
                .firstOrNull { (w, h) -> b[2] <= w + EDGE && b[3] <= h + EDGE }
        }

        /** Null when page [pageId] of [docId] has no file with something in it. */
        fun of(files: DocumentFiles, docId: String, pageId: String): FoundPage? = of(files.peekPageFile(docId, pageId), pageId)

        /** The same for the page file [main], wherever it is. */
        fun of(main: File, pageId: String): FoundPage? {
            val previous = File(main.path + DocumentFiles.PREVIOUS_SUFFIX)
            val log = File(main.path + DocumentFiles.LOG_SUFFIX)
            val modified = listOf(main, previous, log).firstNotNullOfOrNull { file -> file.lastModified().takeIf { it > 0 } } ?: 0
            val intact = try {
                listOf(main, previous).firstOrNull { it.isFile && NativeEngine.pageFileCheck(it.path, true) == NativeEngine.FILE_VALID }
            } catch (e: LinkageError) {
                null
            } ?: main.takeIf { log.length() > 0 && !main.exists() && !previous.exists() } // written on for the first time, and never saved
            if (intact == null) {
                // Damaged or of a newer version: something is there, and the page says so when it is opened.
                val size = maxOf(main.length(), previous.length())
                return if (size > PageFiles.EMPTY_PAGE_BYTES) FoundPage(pageId, modified, modified, null) else null
            }
            val page = try {
                NativeEngine.pageOpen(intact.path)
            } catch (e: IllegalStateException) {
                return FoundPage(pageId, modified, modified, null)
            }
            try {
                if (NativeEngine.pageElementCount(page, NativeEngine.KIND_ALL) == 0) return null
                val bounds = FloatArray(4)
                val known = NativeEngine.pageContentBounds(page, bounds)
                NativeEngine.selectAll(page, NativeEngine.KIND_ALL, FloatArray(4))
                val first = NativeEngine.selectionIds(page).minOfOrNull { id -> NativeEngine.elementTime(page, id).takeIf { it > 0 } ?: Long.MAX_VALUE }
                return FoundPage(pageId, first?.takeIf { it < Long.MAX_VALUE } ?: modified, modified, bounds.takeIf { known })
            } finally {
                NativeEngine.pageClose(page)
            }
        }
    }
}

/** True when both files exist and hold the same bytes. */
internal fun sameBytes(a: File, b: File): Boolean {
    if (!a.isFile || !b.isFile || a.length() != b.length()) return false
    return try {
        RandomAccessFile(a, "r").use { first ->
            RandomAccessFile(b, "r").use { second ->
                val x = ByteArray(64 * 1024)
                val y = ByteArray(64 * 1024)
                while (true) {
                    val n = first.read(x)
                    if (n < 0) return true
                    second.readFully(y, 0, n)
                    for (i in 0 until n) if (x[i] != y[i]) return false
                }
                @Suppress("UNREACHABLE_CODE") false
            }
        }
    } catch (e: java.io.IOException) {
        false
    }
}
