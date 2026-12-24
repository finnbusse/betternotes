package de.finnbusse.betternotes.feature.settings.backup

import de.finnbusse.betternotes.core.data.DocumentFiles
import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** What a look at a library file found. Valid while its size and time stay the same, for a day. */
@Serializable
internal data class FileRecord(
    val size: Long,
    val modified: Long,
    /** SHA-256 of the content; null when it could not be read. */
    val hash: String? = null,
    /** False when the file is damaged: a page the engine refuses, or bytes that changed on their own. */
    val sound: Boolean = true,
    val checkedAt: Long = 0,
)

/**
 * Looks at the files of the library for the server backup and remembers what it saw, so that a
 * file which did not change is not read again. Failing flash changes neither size nor time of a
 * file, therefore every file is read and verified completely again once a day, and whatever goes
 * into an archive is compared with what was seen here ([agrees]).
 *
 * [records] are those of the sync before; [empty] is an empty file. Not thread-safe.
 */
internal class LibraryScan(
    records: Map<String, FileRecord>,
    private val now: Long,
    private val empty: File,
    private val onRead: (File) -> Unit = {},
) {
    private val known = HashMap(records)
    private val seen = HashSet<String>()

    /** What to remember for the next sync. */
    val records: Map<String, FileRecord> get() = known

    /** One file of an archive: its path there, where its content comes from, and the hash of it. */
    class Item(val name: String, val file: File, val hash: String)

    /** The files of one archive; [damaged] names those whose content is lost on this device. */
    class Content(val items: List<Item>, val damaged: List<String>) {
        val files: List<Pair<String, File>> get() = items.map { it.name to it.file }
    }

    /**
     * The files below [dir] that belong in an archive, under [prefix]. A page file that cannot be
     * read at all is archived as an empty file: restored, the page is then a damaged one and not
     * an empty one that looks whole. Any other file that cannot be read is left out.
     */
    fun look(dir: File, prefix: String): Content {
        if (!dir.isDirectory) return Content(emptyList(), emptyList())
        fun nameOf(file: File) = "$prefix/${file.relativeTo(dir).invariantSeparatorsPath}"
        val found = BackupFiles.select(dir) { page -> page.isFile && record(nameOf(page), page).sound }
            .map { file -> nameOf(file) to file }.sortedBy { it.first }
        val items = found.mapNotNull { (name, file) ->
            val hash = record(name, file).hash
            when {
                hash != null -> Item(name, file, hash)
                isPageFile(file) -> Item(name, empty, EMPTY_HASH)
                else -> null
            }
        }
        val (sound, broken) = found.map { it.first }.partition { known.getValue(it).sound }
        // An intact previous generation makes the page whole again wherever the archive is restored.
        val damaged = broken.map { it.removeSuffix(DocumentFiles.PREVIOUS_SUFFIX) }.distinct().filter { it + DocumentFiles.PREVIOUS_SUFFIX !in sound }
        return Content(items, damaged)
    }

    /**
     * True when the archive that was just written holds what [look] saw. [archived] are the
     * hashes of the bytes that went into it. A file that was saved again meanwhile is fine; one
     * with other bytes under the same size and time is damaged.
     */
    fun agrees(content: Content, archived: Map<String, String>): Boolean = content.items.all { item ->
        archived[item.name] == item.hash || (item.file !== empty && known[item.name]?.matches(item.file) != true)
    }

    /** Forgets that the files of [content] were verified: the next look reads them again. */
    fun distrust(content: Content) {
        for (item in content.items) known.computeIfPresent(item.name) { _, record -> record.copy(checkedAt = Long.MAX_VALUE) }
    }

    /**
     * Those of the files [names] in [dir] that an earlier look found and that are gone although
     * the library still needs them (the caller knows it from the database). They are remembered,
     * so the next look says so again: until they are back, no archive that has them may go.
     */
    fun lost(dir: File, prefix: String, names: Collection<String>): List<String> = names.filter { name ->
        "$prefix/$name" in known && !File(dir, name).exists() && !File(dir, name + DocumentFiles.PREVIOUS_SUFFIX).exists()
    }.map { "$prefix/$it" }.onEach { seen += it }

    /** After a look at the whole library: forgets files that do not exist any more. */
    fun retainSeen() {
        known.keys.retainAll(seen)
    }

    private fun isPageFile(file: File) = DocumentFiles.pageIdOf(file.name) != null

    private fun FileRecord.matches(file: File) = size == file.length() && modified == file.lastModified()

    private fun record(name: String, file: File): FileRecord {
        seen += name
        val before = known[name]?.takeIf { it.matches(file) }
        if (before != null && now - before.checkedAt in 0 until RECHECK_MS) return before
        val size = file.length()
        val modified = file.lastModified()
        onRead(file)
        val hash = hashOf(file)
        val sound = when {
            hash == null -> false
            isPageFile(file) -> !BackupFiles.isDamagedPage(file)
            else -> before?.hash == null || (before.sound && before.hash == hash)
        }
        return FileRecord(size, modified, hash, sound, now).also { known[name] = it }
    }

    private fun hashOf(file: File): String? = try {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        digest.digest().toHex()
    } catch (e: IOException) {
        null
    }

    companion object {
        /** A file is read and verified again after this time at the latest, changed or not. */
        const val RECHECK_MS = 24L * 60 * 60 * 1000
        private val EMPTY_HASH = MessageDigest.getInstance("SHA-256").digest().toHex()
    }
}

internal fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
