package de.finnbusse.betternotes.feature.settings.backup

import de.finnbusse.betternotes.core.data.DocumentFiles
import de.finnbusse.betternotes.core.data.TrashStore
import de.finnbusse.betternotes.core.data.safety.ArrivalNotes
import de.finnbusse.betternotes.core.data.safety.DeletionNotes
import de.finnbusse.betternotes.core.engine.NativeEngine
import java.io.File

/**
 * Which files of the library go into a backup archive (folder backup and server backup alike).
 *
 * - Leftovers of interrupted writes are never archived: the engine's `<page>.bnp.tmp-…`, the
 *   page transfer's `.<name>.part`. They can vanish between listing and reading.
 * - The log of a page (`<page>.bnp.log`) holds nothing its page file lacks: whoever makes an
 *   archive calls `PageStore.flushAll` first. When a page could not be saved, that is reported.
 * - What the app notes for itself to rebuild the library from (`notebook.json`, the notes of
 *   deletions, of lines between two pages): the archive holds the tables, and they are written anew
 *   after a restore.
 * - Damaged page files that were set aside (`<page>.bnp.damaged-<ms>`) stay on the device only;
 *   they cannot be read by any version.
 * - The previous generation of a page (`<page>.bnp.prev`) is archived only when the page file
 *   itself does not pass the engine's full check (missing, damaged anywhere, truncated). Then it is the
 *   best copy there is, and a restore lets the engine take it over exactly as on this device.
 *   For a healthy page it would only double the archive.
 * - Folders below `docs` that are no document (yet, or any more): a copy that is being made, a
 *   notebook that is being deleted.
 * - From the trash neither what is just being deleted for good, nor its clock: on another device,
 *   or later on this one, everything in it has its full time again ([TrashStore]).
 */
internal object BackupFiles {
    private const val TRASH = "trash"
    private const val TRASH_CLOCK = "clock.json"

    /**
     * The files below [root] (a document directory, `docs`, `stickers` or `trash`) that belong in an
     * archive. [readable] tells whether a page file is ([isReadable], or what is known about it).
     */
    fun select(root: File, readable: (File) -> Boolean = ::isReadable): List<File> =
        root.walkTopDown().onEnter { it == root || !it.name.startsWith(".") }.filter { it.isFile && belongs(it, readable) }.toList()

    /** True when [file] belongs in an archive (see the class comment). */
    fun belongs(file: File, readable: (File) -> Boolean = ::isReadable): Boolean {
        val name = file.name
        val parent = file.parentFile?.name.orEmpty()
        if (name.endsWith(".part") || name == DocumentFiles.DESCRIPTION || name == DeletionNotes.FILE_NAME || name == ArrivalNotes.FILE_NAME) return false
        if ((name == TRASH_CLOCK && parent == TRASH) || parent.startsWith(TrashStore.GOING)) return false
        val pageId = DocumentFiles.pageIdOf(name) ?: return true
        val suffix = name.substring(pageId.length + DocumentFiles.PAGE_EXTENSION.length)
        return when {
            suffix.isEmpty() -> true
            suffix == DocumentFiles.PREVIOUS_SUFFIX -> !readable(File(file.parentFile, pageId + DocumentFiles.PAGE_EXTENSION))
            else -> false // .log, .tmp-…, .damaged-…
        }
    }

    /**
     * True when the page file at [page] can be read by this version, body checksum included: a
     * bit flip inside the body keeps the file's length and header, and only the full check sees it.
     */
    fun isReadable(page: File): Boolean {
        if (!page.isFile) return false
        return try {
            check(page) == NativeEngine.FILE_VALID
        } catch (e: LinkageError) {
            true // no engine (cannot happen in the app): archive as before
        }
    }

    /**
     * True when the page file at [page] exists but is damaged (anywhere, body included), truncated
     * or cannot be read at all. (A file of a newer app version is real content and is not counted.)
     */
    fun isDamagedPage(page: File): Boolean {
        if (!page.isFile) return false
        return try {
            when (check(page)) {
                NativeEngine.FILE_DAMAGED, NativeEngine.FILE_UNREADABLE -> true
                else -> false
            }
        } catch (e: LinkageError) {
            false
        }
    }

    /**
     * Not cached here: flash damage changes neither length nor modification time, so an earlier
     * result says nothing certain about the bytes now. The folder backup reads every file anyway;
     * the copies of single notebooks remember results for a day and compare what they store ([LibraryScan]).
     */
    private fun check(page: File): Int = NativeEngine.pageFileCheck(page.path, true)
}
