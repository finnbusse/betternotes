package de.finnbusse.betternotes.feature.library.goodnotes

import de.finnbusse.betternotes.core.data.DurableFiles
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * What earlier GoodNotes imports did, in a small JSON file next to the database:
 * - [Data.done]: source key (path inside the export plus size) → document id, so a second run
 *   skips what is already there;
 * - [Data.pending]: documents an import has created but not finished. A process that is killed
 *   mid-import leaves them behind; the next run deletes them, so only complete documents remain
 *   (one that turns out to be complete stays).
 *
 * Every change is written to a temporary file and renamed over the old one, so the ledger is
 * never half written. Not thread-safe; the import runs one at a time.
 */
internal class ImportLedger(private val file: File) {
    /** [keys]: which file each pending document comes from. */
    @Serializable
    data class Data(val done: Map<String, String> = emptyMap(), val pending: List<String> = emptyList(), val keys: Map<String, String> = emptyMap())

    private var data: Data = load()

    val pending: List<String> get() = data.pending

    fun documentFor(key: String): String? = data.done[key]

    fun addPending(docId: String, key: String? = null) =
        write(data.copy(pending = data.pending + docId, keys = if (key == null) data.keys else data.keys + (docId to key)))

    fun complete(key: String, docId: String) = write(Data(data.done + (key to docId), data.pending - docId, data.keys - docId))

    /** The import of the pending [docId] turned out to be finished. */
    fun completePending(docId: String) {
        val key = data.keys[docId]
        if (key != null) complete(key, docId) else clearPending(listOf(docId))
    }

    fun clearPending(ids: Collection<String>) = write(data.copy(pending = data.pending - ids.toSet(), keys = data.keys - ids.toSet()))

    private fun load(): Data = try {
        if (file.isFile) json.decodeFromString(Data.serializer(), file.readText()) else Data()
    } catch (e: Exception) {
        // A damaged ledger only means files may be imported again; never fail the import over it.
        Data()
    }

    /** On disk when this returns: what it says about a document must not be older than the document. */
    private fun write(next: Data) {
        data = next
        DurableFiles.write(file, json.encodeToString(Data.serializer(), next))
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        /** Key of a source file: its path inside the export and its size. */
        fun key(entry: SourceEntry): String = entry.key + "|" + entry.size
    }
}
