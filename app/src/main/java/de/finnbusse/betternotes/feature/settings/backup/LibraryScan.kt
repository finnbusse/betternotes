package de.finnbusse.betternotes.feature.settings.backup

import de.finnbusse.betternotes.core.data.DocumentFiles
import de.finnbusse.betternotes.core.data.safety.FilesBefore
import de.finnbusse.betternotes.feature.settings.backup.ServerBackup.Companion.DOCUMENT_FILES
import de.finnbusse.betternotes.feature.settings.backup.ServerBackup.Companion.STICKER_FILES
import de.finnbusse.betternotes.feature.settings.backup.ServerBackup.Companion.TRASH_FILES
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
 * Looks at the files of the library for the copies and remembers what it saw, so that a file which
 * did not change is not read again. Failing flash changes neither size nor time of a file, therefore
 * every file is read and verified completely again after a day ([recheck]), and whatever goes into an
 * archive is compared with what was seen here ([agrees]).
 *
 * [known] is what every look before has found, whoever it was for; it has to be open for as long as
 * this is used ([LibraryRecords.use]). [empty] is an empty file. [onRead] is told every file that is
 * read, [onBytes] is called for every piece of it and may throw to give up. Not thread-safe.
 */
internal class LibraryScan(
    private val known: LibraryRecords,
    private val now: Long,
    private val empty: File,
    private val recheck: Long = RECHECK_MS,
    private val onRead: (File) -> Unit = {},
    private val onBytes: () -> Unit = {},
) {
    private val seen = HashSet<String>()

    /** One file of an archive: its path there, where its content comes from, and the hash of it. [isMade] for this archive: nobody else writes what is read for it. */
    class Item(val name: String, val file: File, val hash: String, val isMade: Boolean = false)

    /** The files of one archive; [damaged] names those whose content is lost on this device. */
    class Content(val items: List<Item>, val damaged: List<String>) {
        val files: List<Pair<String, File>> get() = items.map { it.name to it.file }

        /** About what the archive takes: ink, scans and sound get hardly smaller in it. */
        val bytes: Long get() = items.sumOf { it.file.length() }
    }

    /**
     * The files below [dir] that belong in an archive, under [prefix]. A page file that cannot be
     * read at all is archived as an empty file: restored, the page is then a damaged one and not
     * an empty one that looks whole. Any other file that cannot be read is left out. A page that is
     * another one in the copy that is being made ([before]) counts as it is there; the archive has to
     * read the files in the same way.
     */
    fun look(dir: File, prefix: String, before: FilesBefore.Session? = null): Content {
        if (!dir.isDirectory) return Content(emptyList(), emptyList())
        fun nameOf(file: File) = "$prefix/${file.relativeTo(dir).invariantSeparatorsPath}"
        val found = BackupFiles.select(dir) { page -> page.isFile && record(nameOf(page), page).sound }
            .map { file -> nameOf(file) to file }.sortedBy { it.first }
        val items = found.mapNotNull { (name, file) ->
            val hash = record(name, file).hash
            // asked after the file was read: what goes from it from now on was still on it
            val instead = before?.of(file)?.let(::hashOf)
            when {
                instead != null -> Item(name, file, instead, isMade = true)
                hash != null -> Item(name, file, hash)
                isPageFile(file) -> Item(name, empty, EMPTY_HASH, isMade = true)
                else -> null
            }
        }
        val (sound, broken) = found.map { it.first }.partition { known[it]!!.sound }
        // An intact previous generation makes the page whole again wherever the archive is restored.
        val damaged = broken.map { it.removeSuffix(DocumentFiles.PREVIOUS_SUFFIX) }.distinct().filter { it + DocumentFiles.PREVIOUS_SUFFIX !in sound }
        return Content(items, damaged)
    }

    /** The files of a notebook and of what was deleted from it. Damage in the trash is no damage of the notebook. */
    fun lookAtNotebook(files: DocumentFiles, id: String, before: FilesBefore.Session? = null): Content {
        val notebook = look(File(files.docsRoot, id), "$DOCUMENT_FILES/$id", before)
        return Content(notebook.items + look(files.trashDir(id), "$TRASH_FILES/$id", before).items, notebook.damaged)
    }

    fun lookAtStickers(files: DocumentFiles): Content = look(files.stickersDir, STICKER_FILES)

    /**
     * True when the archive that was just written holds what [look] saw. [archived] are the
     * hashes of the bytes that went into it. A file that was saved again meanwhile is fine; one
     * with other bytes under the same size and time is damaged.
     */
    fun agrees(content: Content, archived: Map<String, String>): Boolean = content.items.all { item ->
        archived[item.name] == item.hash || (!item.isMade && known[item.name]?.matches(item.file) != true)
    }

    /** Forgets that the files of [content] were verified: the next look reads them again. */
    fun distrust(content: Content) {
        for (item in content.items) known[item.name]?.let { known[item.name] = it.copy(checkedAt = Long.MAX_VALUE) }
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
    fun retainSeen() = known.retain(seen)

    /** True when [file], called [name] in an archive, is whole: as an earlier look found, or read now. */
    fun isWhole(name: String, file: File): Boolean = record(name, file).sound

    /** True when an earlier look found [file] damaged and it is still that one. Reads nothing. */
    fun isKnownDamaged(name: String, file: File): Boolean = known[name]?.let { !it.sound && it.matches(file) } == true

    private fun isPageFile(file: File) = DocumentFiles.pageIdOf(file.name) != null

    private fun FileRecord.matches(file: File) = size == file.length() && modified == file.lastModified()

    private fun record(name: String, file: File): FileRecord {
        seen += name
        val before = known[name]?.takeIf { it.matches(file) }
        if (before != null && now - before.checkedAt in 0 until recheck) return before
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
        file.inputStream().use { copyAndHash(it, null, onBytes) }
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
