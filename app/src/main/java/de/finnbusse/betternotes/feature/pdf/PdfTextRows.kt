package de.finnbusse.betternotes.feature.pdf

import de.finnbusse.betternotes.core.Count
import de.finnbusse.betternotes.core.Meter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File

/**
 * A printed line of a PDF page, in display space (pt): its box from the tops of the tall letters to
 * the ends of the descenders, and in [w] the left and right end of each word from left to right.
 */
@Serializable
internal class PdfTextRow(val l: Float, val t: Float, val r: Float, val b: Float, val w: FloatArray) {
    val height: Float get() = b - t
    val middle: Float get() = (t + b) / 2
}

/**
 * The printed lines of the PDF pages of one notebook, the last [KEPT] pages that were read. They
 * are never stored: reading a page again costs less than keeping what was read true.
 *
 * Main thread, apart from the reading itself. [file] says where a PDF of the notebook lies.
 */
internal class PdfTextRows(private val file: (asset: String) -> File, private val toolkit: PdfToolkit = NativePdfToolkit) {
    private data class Page(val asset: String, val index: Int)

    private val pages = object : LinkedHashMap<Page, List<PdfTextRow>>(KEPT, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<Page, List<PdfTextRow>>): Boolean = size > KEPT
    }

    /** The printed lines of a page, none for one without text; null while it was not read. */
    fun of(asset: String, index: Int): List<PdfTextRow>? = pages[Page(asset, index)]

    /** Reads a page off the main thread. A file that cannot be read has no lines, and is not asked again. */
    suspend fun read(asset: String, index: Int) {
        pages[Page(asset, index)] = withContext(Dispatchers.IO) {
            val file = file(asset)
            if (!file.isFile) return@withContext emptyList()
            Meter.sink?.add(Count.PRINT_READ)
            try {
                Meter.spend(Count.PRINT_READ) { toolkit.textRows(file.absolutePath, index) }
            } catch (e: Exception) {
                emptyList()
            } catch (e: LinkageError) {
                emptyList()
            }
        }
    }

    companion object {
        const val KEPT = 24
    }
}
