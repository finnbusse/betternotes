package de.finnbusse.betternotes.feature.pdf

import de.finnbusse.betternotes.core.engine.NativePdf
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/** Display size of one PDF page in pt. */
@Serializable
data class PdfPageSize(val w: Float, val h: Float)

@Serializable
data class PdfOutlineItem(val title: String, val page: Int, val level: Int)

/** Result of [PdfToolkit.inspect]. */
@Serializable
data class PdfInfo(
    val pageCount: Int = 0,
    val encrypted: Boolean = false,
    val title: String? = null,
    val pages: List<PdfPageSize> = emptyList(),
    val outline: List<PdfOutlineItem> = emptyList(),
)

/** One entry of [PdfToolkit.pageLinks] (display space, pt). */
@Serializable
data class PdfLinkEntry(
    val l: Float,
    val t: Float,
    val r: Float,
    val b: Float,
    val uri: String? = null,
    val page: Int? = null,
)

internal val PdfJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = true
    encodeDefaults = true
}

/**
 * The native PDF functions the feature needs, typed. An interface so tests can replace the
 * native library with a fake.
 */
internal interface PdfToolkit {
    /** @throws IllegalStateException when the file cannot be read as a PDF. */
    fun inspect(path: String): PdfInfo

    /** @throws IllegalStateException when the file or page cannot be read. */
    fun pageLinks(path: String, pageIndex: Int): List<PdfLinkEntry>

    /** The printed lines of each of the [pages]. @throws IllegalStateException when the file cannot be read. */
    fun textRows(path: String, pages: List<Int>): List<List<PdfTextRow>>

    /** One string per page of `[from, to)`; never throws for malformed content. */
    fun extractText(path: String, from: Int, to: Int): List<String>

    /** Empty string on success, otherwise the error. */
    fun compose(planJson: String): String
}

/** [PdfToolkit] backed by [NativePdf]. */
internal object NativePdfToolkit : PdfToolkit {
    private val texts = ListSerializer(String.serializer())
    private val links = ListSerializer(PdfLinkEntry.serializer())
    private val rows = ListSerializer(ListSerializer(PdfTextRow.serializer()))

    override fun inspect(path: String): PdfInfo = PdfJson.decodeFromString(PdfInfo.serializer(), NativePdf.inspect(path))

    override fun pageLinks(path: String, pageIndex: Int): List<PdfLinkEntry> =
        PdfJson.decodeFromString(links, NativePdf.pageLinks(path, pageIndex))

    override fun textRows(path: String, pages: List<Int>): List<List<PdfTextRow>> =
        PdfJson.decodeFromString(rows, NativePdf.textRows(path, pages.toIntArray()))

    override fun extractText(path: String, from: Int, to: Int): List<String> =
        PdfJson.decodeFromString(texts, NativePdf.extractText(path, from, to))

    override fun compose(planJson: String): String = NativePdf.compose(planJson)
}
