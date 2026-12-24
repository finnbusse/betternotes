package de.finnbusse.betternotes.core.data

import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.data.db.PageSearchText
import de.finnbusse.betternotes.core.data.db.RecordingEntity
import de.finnbusse.betternotes.core.data.safety.A4_HEIGHT
import de.finnbusse.betternotes.core.data.safety.A4_WIDTH
import de.finnbusse.betternotes.core.data.safety.FoundPage
import de.finnbusse.betternotes.core.data.safety.SafetyFile
import de.finnbusse.betternotes.core.data.safety.WHITE
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PaperTemplate
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException

/**
 * `search.json`: the search index of a deleted page (the text of a PDF is read only once, at the
 * import), and the second copy of the [record].
 */
@Serializable
internal data class TrashedSearch(
    val rows: List<PageSearchText> = emptyList(),
    val indexedModifiedAt: Long? = null,
    val language: String? = null,
    val record: TrashRecord? = null,
)

/**
 * One folder of the trash and what describes it (`docs/DATA-SAFETY.md`, "Deleted pages and
 * recordings"). The [TrashRecord] is what puts the page back and what shows it in the trash, so it
 * is there twice, in `search.json`, written first, and in `about.json`; both have a checksum, and
 * one damaged file costs nothing. A folder nobody can read any more still has the ink: [again]
 * makes a new record from it.
 *
 * Until `about.json` is there nothing has happened to the page: a folder without it that holds
 * neither page nor recording is what is left of a deletion that never began, and says nothing.
 */
internal object TrashFolder {
    const val ABOUT = "about.json"
    const val SEARCH = "search.json"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    /** What one of the two files says. [later]: it is whole, but of a version that writes it differently. */
    private class Reading<T>(val value: T?, val sealed: Boolean, val later: Boolean)

    @Throws(IOException::class)
    fun write(folder: File, record: TrashRecord, search: TrashedSearch?) {
        write(File(folder, SEARCH), TrashedSearch.serializer(), (search ?: TrashedSearch()).copy(record = record))
        write(File(folder, ABOUT), TrashRecord.serializer(), record)
    }

    /** What lies in [folder]; null when neither copy of the record can be read, or there is nothing to put back yet. */
    fun read(folder: File): TrashItem? {
        val about = about(folder)
        val record = when {
            about.value != null -> about.value
            about.later || (!File(folder, ABOUT).isFile && contentOf(folder).isNullOrEmpty()) -> null
            else -> search(folder).value?.record
        } ?: return null
        return TrashItem(record, folder).takeIf { record.id.isNotEmpty() && record.docId == folder.parentFile?.name }
    }

    fun readSearch(folder: File): TrashedSearch? = search(folder).value

    /** False when one of the two copies is missing or damaged, or was written without a checksum. */
    fun isWhole(folder: File): Boolean = about(folder).let { it.value != null && it.sealed && search(folder).let { s -> s.sealed && s.value?.record == it.value } }

    /** True when a later version of the app wrote the record. Nobody shows it then, and nobody touches it. */
    fun isOfLaterVersion(folder: File): Boolean = about(folder).later || search(folder).later

    /** The files of the page or recording itself; null when the storage does not answer. */
    fun contentOf(folder: File): List<File>? =
        folder.listFiles { f -> f.isFile && f.name != ABOUT && f.name != SEARCH && !f.name.startsWith(".") }?.toList()

    /**
     * A new record for the page or recording in [folder], of which only its own files are left. It
     * goes to the end of [document], and has been here since the folder was filled. Null when it
     * cannot be told what is in the folder. Blocking.
     */
    fun again(folder: File, document: DocumentEntity?, title: () -> String): TrashItem? {
        val docId = folder.parentFile?.name ?: return null
        val content = contentOf(folder).orEmpty().ifEmpty { return null }
        val now = System.currentTimeMillis()
        val since = folder.lastModified().takeIf { it in 1..now } ?: now
        val ids = content.mapNotNullTo(HashSet()) { DocumentFiles.pageIdOf(it.name) }
        if (ids.isEmpty()) {
            val sound = content.singleOrNull() ?: return null
            val home = document ?: unknown(docId, title(), since, null)
            val written = sound.lastModified()
            val recording = RecordingEntity(folder.name, docId, null, title(), sound.name, startedAt = written, durationMs = 0, sizeBytes = sound.length())
            return TrashItem(TrashRecord(docId, since, home, recording = recording), folder)
        }
        val id = ids.singleOrNull() ?: return null
        val file = File(folder, id + DocumentFiles.PAGE_EXTENSION)
        val found = FoundPage.of(file, id)
        val home = document ?: unknown(docId, title(), since, found)
        val written = found?.modifiedAt ?: file.lastModified()
        val board = home.type == DocumentType.WHITEBOARD
        val page = PageEntity(
            id = id, docId = docId, position = home.pageCount,
            width = if (board) 0f else maxOf(home.defaultWidth, found?.width ?: 0f),
            height = if (board) 0f else maxOf(home.defaultHeight, found?.height ?: 0f),
            template = home.defaultTemplate, paperColor = home.defaultPaperColor, spacing = home.defaultSpacing,
            createdAt = found?.time ?: written, modifiedAt = written, thumbVersion = 1,
        )
        return TrashItem(TrashRecord(docId, since, home, page = page), folder)
    }

    /** A notebook only its deleted pages are left of. */
    private fun unknown(id: String, title: String, at: Long, page: FoundPage?): DocumentEntity {
        val board = page?.isBoard == true
        return DocumentEntity(
            id = id, folderId = null, type = if (board) DocumentType.WHITEBOARD else DocumentType.NOTEBOOK, title = title, coverColor = 0,
            createdAt = at, modifiedAt = at, lastOpenedAt = null, defaultTemplate = PaperTemplate.BLANK, defaultPaperColor = WHITE, defaultSpacing = 0f,
            defaultWidth = if (board) 0f else A4_WIDTH, defaultHeight = if (board) 0f else A4_HEIGHT,
        )
    }

    private fun about(folder: File) = read(File(folder, ABOUT), TrashRecord.serializer())
    private fun search(folder: File) = read(File(folder, SEARCH), TrashedSearch.serializer())

    private fun <T> write(file: File, serializer: KSerializer<T>, value: T) = DurableFiles.write(file, SafetyFile.seal(json.encodeToString(serializer, value)))

    private fun <T> read(file: File, serializer: KSerializer<T>): Reading<T> {
        val text = try {
            file.readText()
        } catch (e: IOException) {
            return Reading(null, sealed = false, later = false)
        }
        val body = SafetyFile.unseal(text)
        val value = try {
            // Without a checksum it is of a version before 1.2 was finished; text with a damaged one is no JSON.
            json.decodeFromString(serializer, body ?: text)
        } catch (e: IllegalArgumentException) {
            null
        }
        return Reading(value, sealed = body != null, later = body != null && value == null)
    }
}
