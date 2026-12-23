package de.finnbusse.betternotes.core.data

import android.content.Context
import java.io.File

/**
 * On-disk layout of user content.
 *
 * ```
 * <filesDir>/docs/<docId>/pages/<pageId>.bnp    engine page (ink, images, text)
 * <filesDir>/docs/<docId>/pages/<pageId>.bnp.prev              the page before its last save
 * <filesDir>/docs/<docId>/pages/<pageId>.bnp.damaged-<time>    an unreadable page file, kept
 * <filesDir>/docs/<docId>/pages/<pageId>.bnp.tmp-<pid>-<n>     a save in progress
 * <filesDir>/docs/<docId>/assets/<name>         imported images and PDF files
 * <filesDir>/docs/<docId>/audio/<name>.m4a      recordings
 * <filesDir>/stickers/<name>.png                user made stickers
 * <filesDir>/trash/<docId>/…                    deleted pages and recordings, see [TrashStore]
 * <filesDir>/earlier/<docId>/<pageId>/…         earlier states of a page, see [EarlierStates]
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

    /**
     * Every file the engine keeps for a page: the page file, its previous generation, damaged
     * files that were set aside and leftovers of interrupted saves.
     */
    fun pageFiles(docId: String, pageId: String): List<File> {
        val prefix = "$pageId.bnp"
        return File(peekDocDir(docId), "pages").listFiles { file -> file.name == prefix || file.name.startsWith("$prefix.") }?.toList().orEmpty()
    }

    /** Deletes everything the engine keeps for a page (the page is being deleted by the user). */
    fun deletePageFiles(docId: String, pageId: String) {
        pageFiles(docId, pageId).forEach { it.delete() }
    }

    /** Free bytes on the volume that holds the library. */
    fun freeBytes(): Long = filesDir.usableSpace

    /** The directory of [docId] without creating it (for code that only looks, like the library check). */
    fun peekDocDir(docId: String): File = File(File(filesDir, "docs"), docId)

    /** An image or PDF of [docId]; that of a notebook that is gone, for its pages in the trash, lies there. */
    fun assetFile(docId: String, name: String): File =
        if (!peekDocDir(docId).isDirectory && trashDir(docId).isDirectory) File(File(trashDir(docId), "assets"), name) else File(assetsDir(docId), name)

    /** Deleted pages and recordings ([TrashStore]); neither folder is created here. */
    val trashRoot: File get() = File(filesDir, "trash")
    fun trashDir(docId: String): File = File(trashRoot, docId)
    val trashClock: File get() = File(trashRoot, "clock.json")

    /** Earlier states of pages ([EarlierStates]); not created here either. */
    val earlierRoot: File get() = File(filesDir, "earlier")
    fun earlierDir(docId: String, pageId: String): File = File(File(earlierRoot, docId), pageId)
    val earlierDrafts: File get() = File(cacheDir, "earlier")
    fun earlierDraft(pageId: String): File = File(earlierDrafts, "$pageId$PAGE_EXTENSION")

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
            ?: trashRoot.listFiles()?.firstNotNullOfOrNull(::assetIn)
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
    fun thumbFile(docId: String, pageId: String, version: Long, widthPx: Int): File =
        File(thumbsDir(docId), "${pageId}_${version}_$widthPx.webp")

    fun deleteDocument(docId: String) {
        File(docsRoot, docId).deleteRecursively()
        File(File(cacheDir, "thumbs"), docId).deleteRecursively()
    }

    /** A new folder is on disk when this returns, see [DurableFiles.makeDirectory]. */
    private fun File.ensureDir(): File = apply { if (!isDirectory) DurableFiles.makeDirectory(this) }

    companion object {
        const val PAGE_EXTENSION = ".bnp"
        const val PREVIOUS_SUFFIX = ".prev"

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
