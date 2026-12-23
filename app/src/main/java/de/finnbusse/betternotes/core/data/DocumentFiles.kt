package de.finnbusse.betternotes.core.data

import android.content.Context
import java.io.File

/**
 * On-disk layout of user content.
 *
 * ```
 * <filesDir>/docs/<docId>/pages/<pageId>.bnp    engine page (ink, images, text)
 * <filesDir>/docs/<docId>/pages/<pageId>.bnp.prev              the page before its last save
 * <filesDir>/docs/<docId>/pages/<pageId>.bnp.log               what was written since the last save
 * <filesDir>/docs/<docId>/pages/<pageId>.bnp.damaged-<time>    an unreadable page file, kept
 * <filesDir>/docs/<docId>/pages/<pageId>.bnp.tmp-<pid>-<n>     a save in progress
 * <filesDir>/docs/<docId>/assets/<name>         imported images and PDF files
 * <filesDir>/docs/<docId>/audio/<name>.aac      recordings (.m4a up to version 1.1)
 * <filesDir>/stickers/<name>.png                user made stickers
 * <cacheDir>/thumbs/<docId>/<pageId>_<v>.webp   page thumbnails (re-creatable)
 * <cacheDir>/exports/                           files shared through the FileProvider
 * ```
 */
class DocumentFiles(private val filesDir: File, private val cacheDir: File) {
    constructor(context: Context) : this(context.filesDir, context.cacheDir)

    val docsRoot: File get() = File(filesDir, "docs").ensureDir()
    val stickersDir: File get() = File(filesDir, "stickers").ensureDir()
    val exportsDir: File get() = File(cacheDir, "exports").apply { if (!isDirectory) mkdirs() }

    fun docDir(docId: String): File = File(docsRoot, docId).ensureDir()
    fun pagesDir(docId: String): File = File(docDir(docId), "pages").ensureDir()
    fun assetsDir(docId: String): File = File(docDir(docId), "assets").ensureDir()
    fun audioDir(docId: String): File = File(docDir(docId), "audio").ensureDir()

    fun pageFile(docId: String, pageId: String): File = File(pagesDir(docId), "$pageId.bnp")

    /** The page file as it was before its last save (written by the engine, may not exist). */
    fun previousPageFile(docId: String, pageId: String): File = File(pagesDir(docId), "$pageId.bnp$PREVIOUS_SUFFIX")

    /** What was written on the page since its file was saved (written by the engine, may not exist). */
    fun pageLogFile(docId: String, pageId: String): File = File(pagesDir(docId), "$pageId.bnp$LOG_SUFFIX")

    /**
     * Every file the engine keeps for a page: the page file, its previous generation, its log,
     * damaged files that were set aside and leftovers of interrupted saves.
     */
    fun pageFiles(docId: String, pageId: String): List<File> {
        val prefix = "$pageId.bnp"
        return File(peekDocDir(docId), "pages").listFiles { file -> file.name == prefix || file.name.startsWith("$prefix.") }?.toList().orEmpty()
    }

    /** Deletes everything the engine keeps for a page (the page is being deleted by the user). */
    fun deletePageFiles(docId: String, pageId: String) {
        pageFiles(docId, pageId).forEach { it.delete() }
    }

    /** Document and page id of every page with a log on disk (see `PageStore.settleLogs`). Blocking. */
    fun pagesWithLog(): List<Pair<String, String>> = File(filesDir, "docs").listFiles().orEmpty().flatMap { doc ->
        File(doc, "pages").list().orEmpty().filter { it.endsWith(PAGE_EXTENSION + LOG_SUFFIX) }.map { doc.name to it.removeSuffix(PAGE_EXTENSION + LOG_SUFFIX) }
    }

    /** Free bytes on the volume that holds the library. */
    fun freeBytes(): Long = filesDir.usableSpace

    /** The directory of [docId] without creating it (for code that only looks, like the library check). */
    fun peekDocDir(docId: String): File = File(File(filesDir, "docs"), docId)

    fun assetFile(docId: String, name: String): File = File(assetsDir(docId), name)

    /**
     * Makes sure [docId] has the asset [name], copying it from [from] or, when that is null or does
     * not have it, from whichever document does. Asset names are unique (random), so a file of the
     * same name is the same asset. Returns false when it is nowhere or cannot be copied. Blocking.
     */
    @Synchronized
    fun ensureAsset(docId: String, name: String, from: String? = null): Boolean {
        val target = File(File(peekDocDir(docId), "assets"), name)
        if (target.isFile) return true
        // The document may have been deleted meanwhile: never bring its folder back.
        if (!peekDocDir(docId).isDirectory) return false
        fun assetIn(dir: File) = File(File(dir, "assets"), name).takeIf { it.isFile }
        val source = from?.let { assetIn(peekDocDir(it)) }
            ?: File(filesDir, "docs").listFiles()?.firstNotNullOfOrNull(::assetIn)
            ?: return false
        return try {
            DurableFiles.copy(source, target)
            true
        } catch (e: java.io.IOException) {
            false
        }
    }

    fun audioFile(docId: String, name: String): File = File(audioDir(docId), name)

    fun thumbsDir(docId: String): File = File(File(cacheDir, "thumbs"), docId).apply { if (!isDirectory) mkdirs() }

    /** [look] names how pages were drawn when the thumbnail was made (`PageRasterizer.look`). */
    fun thumbFile(docId: String, pageId: String, version: Long, widthPx: Int, look: String = ""): File =
        File(thumbsDir(docId), "${pageId}_${version}_${look}_$widthPx.webp")

    fun deleteDocument(docId: String) {
        File(docsRoot, docId).deleteRecursively()
        File(File(cacheDir, "thumbs"), docId).deleteRecursively()
    }

    /** A new folder is on disk when this returns, see [DurableFiles.makeDirectory]. */
    private fun File.ensureDir(): File = apply { if (!isDirectory) DurableFiles.makeDirectory(this) }

    companion object {
        const val PAGE_EXTENSION = ".bnp"
        const val PREVIOUS_SUFFIX = ".prev"

        /** What was written on a page since its file was saved; superfluous after `PageStore.flush`. */
        const val LOG_SUFFIX = ".log"

        /** Followed by the time in Unix milliseconds. */
        const val DAMAGED_MARKER = ".damaged-"

        /** Followed by process id and a counter. */
        const val TEMP_MARKER = ".tmp-"

        /** The page id a file in a `pages` directory belongs to, or null when it is not a page file of any kind. */
        fun pageIdOf(fileName: String): String? {
            val at = fileName.indexOf(PAGE_EXTENSION)
            if (at <= 0) return null
            val rest = fileName.substring(at + PAGE_EXTENSION.length)
            return if (rest.isEmpty() || rest.startsWith(".")) fileName.substring(0, at) else null
        }
    }
}
