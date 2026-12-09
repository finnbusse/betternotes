package de.finnbusse.betternotes.feature.library.goodnotes

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException

/**
 * What earlier GoodNotes imports did, in a small JSON file next to the database:
 * - [Data.done]: source key (path inside the export plus size) → document id, so a second run
 *   skips what is already there;
 * - [Data.pending]: documents an import has created but not finished. A process that is killed
 *   mid-import leaves them behind; the next run deletes them, so only complete documents remain.
 *
 * Every change is written to a temporary file and renamed over the old one, so the ledger is
 * never half written. Not thread-safe; the import runs one at a time.
 */
internal class ImportLedger(private val file: File) {
    @Serializable
    data class Data(val done: Map<String, String> = emptyMap(), val pending: List<String> = emptyList())

    private var data: Data = load()

    val pending: List<String> get() = data.pending

    fun documentFor(key: String): String? = data.done[key]

    fun addPending(docId: String) = write(data.copy(pending = data.pending + docId))

    fun complete(key: String, docId: String) = write(Data(data.done + (key to docId), data.pending - docId))

    fun clearPending(ids: Collection<String>) = write(data.copy(pending = data.pending - ids.toSet()))

    private fun load(): Data = try {
        if (file.isFile) json.decodeFromString(Data.serializer(), file.readText()) else Data()
    } catch (e: Exception) {
        // A damaged ledger only means files may be imported again; never fail the import over it.
        Data()
    }

    private fun write(next: Data) {
        data = next
        val temp = File(file.parentFile, file.name + ".tmp")
        try {
            file.parentFile?.mkdirs()
            temp.writeText(json.encodeToString(Data.serializer(), next))
            if (!temp.renameTo(file)) {
                file.delete()
                if (!temp.renameTo(file)) throw IOException("cannot replace ledger")
            }
        } catch (e: IOException) {
            temp.delete()
            throw e
        }
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        /** Key of a source file: its path inside the export and its size. */
        fun key(entry: SourceEntry): String = entry.key + "|" + entry.size
    }
}
