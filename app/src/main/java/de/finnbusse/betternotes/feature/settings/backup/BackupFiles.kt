package de.finnbusse.betternotes.feature.settings.backup

import de.finnbusse.betternotes.core.data.DocumentFiles
import de.finnbusse.betternotes.core.engine.NativeEngine
import java.io.File

/**
 * Which files of the library go into a backup archive (folder backup and server backup alike).
 *
 * - Leftovers of interrupted writes are never archived: the engine's `<page>.bnp.tmp-…`, the
 *   page transfer's `.<name>.part`. They can vanish between listing and reading.
 * - Damaged page files that were set aside (`<page>.bnp.damaged-<ms>`) stay on the device only;
 *   they cannot be read by any version.
 * - The previous generation of a page (`<page>.bnp.prev`) is archived only when the page file
 *   itself is not readable as a current page file (missing, damaged, truncated). Then it is the
 *   best copy there is, and a restore lets the engine take it over exactly as on this device.
 *   For a healthy page it would only double the archive.
 */
internal object BackupFiles {

    /** The files below [root] (a document directory, `docs` or `stickers`) that belong in an archive. */
    fun select(root: File): List<File> =
        root.walkTopDown().filter { it.isFile && belongs(it) }.toList()

    /** True when [file] belongs in an archive (see the class comment). */
    fun belongs(file: File): Boolean {
        val name = file.name
        if (name.endsWith(".part")) return false
        val pageId = DocumentFiles.pageIdOf(name) ?: return true
        val suffix = name.substring(pageId.length + DocumentFiles.PAGE_EXTENSION.length)
        return when {
            suffix.isEmpty() -> true
            suffix == DocumentFiles.PREVIOUS_SUFFIX -> !isReadable(File(file.parentFile, pageId + DocumentFiles.PAGE_EXTENSION))
            else -> false // .tmp-…, .damaged-…
        }
    }

    /**
     * True when the page file at [page] can be read by this version (header and size; the
     * checksum of the body is checked when the page is opened).
     */
    fun isReadable(page: File): Boolean {
        if (!page.isFile) return false
        return try {
            NativeEngine.pageFileCheck(page.path, false) == NativeEngine.FILE_VALID
        } catch (e: LinkageError) {
            true // no engine (cannot happen in the app): archive as before
        }
    }

    /**
     * True when the page file at [page] exists but is damaged, truncated or cannot be read at
     * all. Such a document is not uploaded over the good copy a server may still hold. (A file
     * of a newer app version is real content and is not counted.)
     */
    fun isDamagedPage(page: File): Boolean {
        if (!page.isFile) return false
        return try {
            when (NativeEngine.pageFileCheck(page.path, false)) {
                NativeEngine.FILE_DAMAGED, NativeEngine.FILE_UNREADABLE -> true
                else -> false
            }
        } catch (e: LinkageError) {
            false
        }
    }
}
