package de.finnbusse.betternotes.feature.settings.backup

import de.finnbusse.betternotes.core.data.DurableFiles
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream

/** A library that a restore replaced and that is still here. */
data class ReplacedLibrary(
    val id: String,
    /** When it was replaced, by the tablet's clock. */
    val replacedAt: Long,
    val notebooks: Int,
    val bytes: Long,
)

/** What a restore does with the library that is here now. */
enum class ReplacedPlan {
    /** There is none: nothing has to be kept. */
    NOTHING,

    /** It is kept for 30 days. */
    KEPT,

    /** There is not enough room to keep it: it is gone afterwards. */
    NO_ROOM,
}

/**
 * The libraries that restores replaced, each in a folder of its own below `files/replaced`: the
 * folders with the files as they were (renamed, not copied) and [TABLES], a backup archive with
 * the tables and settings. They stay for [KEEP_MS] of [UsageClock] time.
 *
 * [BackupManager] calls in the order that a process death or a power cut can come between any
 * two: [prepare] before the restore changes anything; [take] once it is certain that the new
 * library is on disk, and again after an interruption; [ENTRY] is written last and makes it one.
 */
internal class ReplacedLibraries(filesDir: File) {
    private val root = File(filesDir, FOLDER)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Serializable
    private data class Entry(val replacedAt: Long = 0, val notebooks: Int = 0, val bytes: Long = 0, val since: Long = 0, val clock: UsageClock = UsageClock())

    private fun folderOf(id: String) = File(root, id)

    private fun hasFiles(folder: File) = File(folder, FILES).walk().any { it.isFile }

    /** Writes the tables of the library that is about to be replaced by the restore [token]. */
    fun prepare(token: String, write: (OutputStream) -> Unit) {
        val folder = folderOf(token)
        if (!DurableFiles.makeDirectory(File(folder, FILES))) throw IOException("no folder for the library that is replaced")
        FileOutputStream(File(folder, TABLES)).use {
            write(it)
            it.flush()
            it.fd.sync()
        }
        DurableFiles.syncDirectory(folder)
        DurableFiles.syncDirectory(root)
    }

    /** True when the library that the restore [token] replaced is to be kept. */
    fun wants(token: String): Boolean = token.isNotEmpty() && File(folderOf(token), TABLES).isFile

    /** Moves the previous files, by their name in the library, into the folder of [token]. Can be repeated. */
    fun take(token: String, previous: Map<String, File>, notebooks: () -> Int, now: Long, onStep: () -> Unit = {}) {
        val folder = folderOf(token)
        if (File(folder, ENTRY).isFile) return
        for ((name, from) in previous) {
            val to = File(folder, "$FILES/$name")
            if (!from.exists()) continue
            if (to.exists() || !from.renameTo(to)) throw IOException("could not keep $name")
            DurableFiles.syncDirectory(to.parentFile!!)
            onStep()
        }
        val clock = UsageClock().at(now)
        write(folder, Entry(now, notebooks(), folder.walk().filter { it.isFile }.sumOf { it.length() }, since = clock.time, clock))
    }

    private fun write(folder: File, entry: Entry) = DurableFiles.write(File(folder, ENTRY), json.encodeToString(entry))

    /** The restore [token] was taken back: the library is where it was, and what [prepare] wrote may go. */
    fun forget(token: String) {
        val folder = folderOf(token)
        if (token.isNotEmpty() && folder.exists() && !hasFiles(folder)) folder.deleteRecursively()
        root.delete() // only when nothing is left in it
    }

    private fun entries(): List<Pair<File, Entry>> = root.listFiles().orEmpty().filter { it.isDirectory && !it.name.endsWith(GONE) }.mapNotNull { folder ->
        val file = File(folder, ENTRY)
        if (!file.isFile) return@mapNotNull null
        // One that cannot be read says nothing about its time: it stays, and its time starts anew.
        folder to (runCatching { json.decodeFromString<Entry>(file.readText()) }.getOrNull() ?: Entry(replacedAt = file.lastModified()))
    }

    /** What is kept, the latest first. */
    fun list(): List<ReplacedLibrary> = entries().map { (folder, entry) -> ReplacedLibrary(folder.name, entry.replacedAt, entry.notebooks, entry.bytes) }
        .sortedByDescending { it.replacedAt }

    fun tables(id: String) = File(folderOf(id), TABLES)

    fun files(id: String) = File(folderOf(id), FILES)

    fun delete(id: String) {
        val folder = folderOf(id)
        // Half of a library must not look like one, should this be interrupted.
        val gone = File(root, id + GONE)
        if (!folder.renameTo(gone)) return
        DurableFiles.syncDirectory(root)
        gone.deleteRecursively()
        root.delete() // only when nothing is left in it
    }

    /** Time goes on ([UsageClock]); what has been here for [KEEP_MS] goes. Only while no restore is under way. */
    fun age(now: Long) {
        for ((folder, entry) in entries()) {
            // Once a day is enough, and a date that jumps cannot add up.
            if (now - entry.clock.seen in 0 until DAY_MS) continue
            val clock = entry.clock.at(now)
            val since = if (entry.clock.seen == 0L) clock.time else entry.since
            if (clock.time - since >= KEEP_MS) delete(folder.name) else runCatching { write(folder, entry.copy(since = since, clock = clock)) }
        }
        clearLeftovers()
    }

    /**
     * Without a restore under way: folders whose deletion was interrupted go, and those that
     * [prepare] made and nothing was moved into. Files that are there without an entry are a
     * library all the same.
     */
    fun clearLeftovers() {
        for (folder in root.listFiles().orEmpty()) {
            when {
                folder.name.endsWith(GONE) -> folder.deleteRecursively()
                File(folder, ENTRY).isFile -> Unit
                !hasFiles(folder) -> folder.deleteRecursively()
                else -> runCatching { write(folder, Entry(folder.lastModified(), bytes = folder.walk().filter { it.isFile }.sumOf { it.length() })) }
            }
        }
        root.delete() // only when nothing is left in it
    }

    /** Bytes of everything that is kept. */
    fun size(): Long = root.walk().filter { it.isFile }.sumOf { it.length() }

    companion object {
        const val FOLDER = "replaced"
        const val TABLES = "library.zip"
        const val ENTRY = "replaced.json"
        private const val FILES = "files"
        private const val GONE = ".gone"
        private const val DAY_MS = 24L * 60 * 60 * 1000

        /** How long a replaced library stays, counted in days on which the tablet was used. */
        const val KEEP_MS = 30 * DAY_MS

        /** So much must stay free after a restore for the library before it to be kept, too. */
        const val KEEP_FREE = 512L * 1024 * 1024
    }
}
