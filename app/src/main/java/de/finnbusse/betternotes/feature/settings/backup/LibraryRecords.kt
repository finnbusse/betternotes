package de.finnbusse.betternotes.feature.settings.backup

import de.finnbusse.betternotes.core.data.DurableFiles
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException

/**
 * What was seen of the files of the library, by their names in an archive: one memory for the copy
 * on the tablet, the one on a server and the check of the library, so that a file which one of them
 * has read is not read again by the others ([LibraryScan]).
 *
 * It is in memory only while somebody works with it ([use]) and on disk after that. Losing it costs
 * reading the files again, and that a file which vanished meanwhile is not missed ([LibraryScan.lost]).
 * [earlier] are the files in which versions up to 1.2.1 kept one memory for each of the copies.
 */
internal class LibraryRecords(private val file: File, private val earlier: List<File> = emptyList()) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; coerceInputValues = true }
    private var known: HashMap<String, FileRecord>? = null
    private var users = 0
    private var changed = false

    inline fun <T> use(work: () -> T): T {
        open()
        try {
            return work()
        } finally {
            close()
        }
    }

    @Synchronized
    fun open() {
        if (users++ == 0) known = read()
    }

    @Synchronized
    fun close() {
        save()
        if (--users == 0) known = null
    }

    operator fun get(name: String): FileRecord? = synchronized(this) { known!![name] }

    operator fun contains(name: String): Boolean = get(name) != null

    @Synchronized
    operator fun set(name: String, record: FileRecord) {
        changed = true
        known!![name] = record
    }

    /** Forgets everything but [names]. */
    @Synchronized
    fun retain(names: Set<String>) {
        if (known!!.keys.retainAll(names)) changed = true
    }

    /** Another library is there now. */
    @Synchronized
    fun clear() {
        known?.clear()
        changed = false
        (earlier + file).forEach { it.delete() }
    }

    /** Writes down what is new. */
    @Synchronized
    fun save() {
        if (!changed) return
        try {
            DurableFiles.write(file, json.encodeToString<Map<String, FileRecord>>(known!!))
            earlier.forEach { it.delete() }
            changed = false
        } catch (e: IOException) {
            // The next one tries again.
        }
    }

    private fun read(): HashMap<String, FileRecord> {
        val found = HashMap<String, FileRecord>()
        for (memory in if (file.isFile) listOf(file) else earlier) {
            val records = runCatching { json.decodeFromString<Map<String, FileRecord>>(memory.readText()) }.getOrNull() ?: continue
            // The last look counts.
            for ((name, record) in records) if ((found[name]?.checkedAt ?: -1) <= record.checkedAt) found[name] = record
        }
        return found
    }

    companion object {
        const val FILE = "library_files.json"
        val EARLIER = listOf("tablet_copy_files.json", "server_backup_files.json")
    }
}
