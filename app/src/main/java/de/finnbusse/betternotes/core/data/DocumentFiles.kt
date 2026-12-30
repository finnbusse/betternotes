package de.finnbusse.betternotes.core.data

import android.content.Context
import de.finnbusse.betternotes.core.data.safety.ArrivalNotes
import de.finnbusse.betternotes.core.data.safety.DeletionNotes
import de.finnbusse.betternotes.core.data.safety.FilesBefore
import de.finnbusse.betternotes.core.model.OwnPaper
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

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
 * <filesDir>/docs/<docId>/notebook.json         what the document is, to rebuild the library from
 * <filesDir>/docs/.deleted.json                 what the user deleted for good (`DeletionNotes`)
 * <filesDir>/docs/.copy-<docId>/                a copy of a document that is not finished
 * <filesDir>/docs/.going-<docId>/               a document that is being deleted for good
 * <filesDir>/library.json                       folders and tags, to rebuild the library from
 * <filesDir>/stickers/<name>.png                user made stickers
 * <filesDir>/stickers/papers/<id>.pdf           own papers, each with <id>.json beside it
 * <filesDir>/trash/<docId>/…                    deleted pages and recordings, see [TrashStore]
 * <filesDir>/earlier/<docId>/<pageId>/…         earlier states of a page, see [EarlierStates]
 * <cacheDir>/thumbs/<docId>/<pageId>_<v>.webp   page thumbnails (re-creatable)
 * <cacheDir>/exports/                           files shared through the FileProvider
 * ```
 */
class DocumentFiles(private val filesDir: File, private val cacheDir: File) {
    constructor(context: Context) : this(context.filesDir, context.cacheDir)

    /** What the user deleted for good; written before rows and files go. */
    val notes = DeletionNotes(File(filesDir, DOCS))

    /** Lines that are between two pages right now, see [ArrivalNotes]. */
    val arrivals = ArrivalNotes(File(filesDir, DOCS))

    /** Pages as they were before content left them, while a backup copies one file after the other. */
    val before = FilesBefore(cacheDir)

    /**
     * Ids of documents and pages whose files this process has in hand (copies and imports, which
     * put files in place before the rows; pages that are being moved): files without a row are no
     * leftovers of a loss there. Added before the first file; they stay until the process ends.
     */
    val busy: MutableSet<String> = ConcurrentHashMap.newKeySet()

    val docsRoot: File get() = File(filesDir, DOCS).ensureDir()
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

    /** The page file, without creating the folder it is in. */
    fun peekPageFile(docId: String, pageId: String): File = File(File(peekDocDir(docId), "pages"), pageId + PAGE_EXTENSION)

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
        pageFiles(docId, pageId).forEach(DurableFiles::delete)
    }

    /**
     * Deletes the files of a page whose content is elsewhere. What was set aside as damaged is not:
     * nobody could read it, so nobody knows what is in it.
     */
    fun deleteCarriedPageFiles(docId: String, pageId: String) {
        pageFiles(docId, pageId).filterNot { DAMAGED_MARKER in it.name }.forEach(DurableFiles::delete)
    }

    /** Document and page id of every page with a log on disk (see `PageStore.settleLogs`). Blocking. */
    fun pagesWithLog(): List<Pair<String, String>> = File(filesDir, "docs").listFiles().orEmpty().flatMap { doc ->
        if (doc.name.startsWith(".")) return@flatMap emptyList()
        File(doc, "pages").list().orEmpty().filter { it.endsWith(PAGE_EXTENSION + LOG_SUFFIX) }.map { doc.name to it.removeSuffix(PAGE_EXTENSION + LOG_SUFFIX) }
    }

    /** Free bytes on the volume that holds the library. */
    fun freeBytes(): Long = filesDir.usableSpace

    /**
     * Deletes what can be made again: pictures of pages and files that were shared. What came into
     * the folder of shared files just now may be in use, or a photo that is on its way to a page.
     */
    fun clearCaches(now: Long = System.currentTimeMillis()) {
        File(cacheDir, "thumbs").deleteRecursively()
        exportsDir.walkBottomUp().filter { it.isFile && now - it.lastModified() !in 0 until IN_USE_MS }.forEach { it.delete() }
    }

    /** The directory of [docId] without creating it (for code that only looks, like the library check). */
    fun peekDocDir(docId: String): File = File(File(filesDir, DOCS), docId)

    /** The document's description of itself, see `LibraryDescriber`; may not exist. */
    fun descriptionFile(docId: String): File = File(peekDocDir(docId), DESCRIPTION)

    /** Folders and tags, see `LibraryDescriber`; may not exist. */
    val libraryDescriptionFile: File get() = File(filesDir, LIBRARY_DESCRIPTION)

    /** Every folder below `docs`, without looking into them. Null when the storage does not answer. */
    fun documentDirs(): List<String>? = File(filesDir, DOCS).let { root ->
        if (root.exists()) root.list()?.filterNot { it.startsWith(".") } else emptyList()
    }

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
            ?: OwnPaper.of(name)?.let(::paperFile)?.takeIf { it.isFile }
            ?: File(filesDir, DOCS).listFiles()?.firstNotNullOfOrNull(::assetIn)
            ?: trashRoot.listFiles()?.firstNotNullOfOrNull(::assetIn)
            ?: return false
        return try {
            DurableFiles.copy(source, target)
            true
        } catch (e: IOException) {
            false
        }
    }

    /**
     * The own papers of the user; not created here. Below the stickers, because a version before
     * 1.5 carries everything there along when it restores a backup and makes the next one, and
     * lists only the pictures that lie directly in it.
     */
    val papersDir: File get() = File(File(filesDir, "stickers"), "papers")

    /** The PDF of the own paper [id] in the collection of the user; may not exist. */
    fun paperFile(id: String): File = File(papersDir, "$id.pdf")

    /** What the user chose for the own paper [id]; may not exist. */
    fun paperNote(id: String): File = File(papersDir, "$id.json")

    /**
     * Makes sure [docId] has the PDF of the own paper [id], to be called before a row names it
     * ([OwnPaper.asset]): from the collection, or from another notebook when it was taken out of
     * there. Returns false when it is nowhere or cannot be copied. Blocking.
     */
    fun ensurePaper(docId: String, id: String): Boolean = ensureAsset(docId, OwnPaper.asset(id))

    fun audioFile(docId: String, name: String): File = File(audioDir(docId), name)

    fun thumbsDir(docId: String): File = File(File(cacheDir, "thumbs"), docId).apply { if (!isDirectory) mkdirs() }

    /** [look] names how pages were drawn when the thumbnail was made (`PageRasterizer.look`). */
    fun thumbFile(docId: String, pageId: String, version: Long, widthPx: Int, look: String = ""): File =
        File(thumbsDir(docId), "${pageId}_${version}_${look}_$widthPx.webp")

    /**
     * Deletes everything of [docId]. In one step for whoever looks at the documents, also after a
     * power cut: half of a notebook would come back as a notebook that was lost.
     * Synchronized: a description that is just being written must not bring the folder back.
     */
    @Synchronized
    fun deleteDocument(docId: String) {
        val folder = peekDocDir(docId)
        if (folder.exists()) {
            val going = File(docsRoot, GOING + docId)
            if (going.exists()) DurableFiles.deleteTree(going)
            if (DurableFiles.rename(folder, going)) {
                DurableFiles.syncDirectory(docsRoot)
                DurableFiles.deleteTree(going)
            } else {
                DurableFiles.deleteTree(folder)
            }
        }
        File(File(cacheDir, "thumbs"), docId).deleteRecursively()
    }

    /**
     * Where the files of a new document [docId] are put together that has others to copy from. It
     * is no document before [finishCopy]: what a copy leaves that was cut short is not one that was lost.
     */
    fun copyDir(docId: String): File = File(docsRoot, COPY + docId).ensureDir()

    /** Everything is in [copyDir]: on disk, and the folder of [docId], when this returns. */
    @Throws(IOException::class)
    fun finishCopy(docId: String) {
        val copy = copyDir(docId)
        DurableFiles.syncTree(copy)
        if (!DurableFiles.rename(copy, peekDocDir(docId))) throw IOException("could not finish the copy")
        DurableFiles.syncDirectory(docsRoot)
    }

    /** The copy failed: nothing of it stays. */
    fun dropCopy(docId: String) {
        DurableFiles.deleteTree(File(docsRoot, COPY + docId))
    }

    /** Removes what an earlier process left of copies and deletions it did not get to the end of. */
    @Synchronized
    fun clearUnfinished() {
        for (dir in docsRoot.listFiles().orEmpty()) {
            val name = dir.name
            if (name.startsWith(GOING) || (name.startsWith(COPY) && name.removePrefix(COPY) !in busy)) DurableFiles.deleteTree(dir)
        }
    }

    /** A new folder is on disk when this returns, see [DurableFiles.makeDirectory]. */
    private fun File.ensureDir(): File = apply { if (!isDirectory) DurableFiles.makeDirectory(this) }

    companion object {
        /** How long a shared file is left alone when room is made. */
        private const val IN_USE_MS = 60 * 60 * 1000L

        private const val DOCS = "docs"

        /** In front of the id of a document that is being deleted for good. */
        private const val GOING = ".going-"

        /** In front of the id of a document that is being put together. */
        private const val COPY = ".copy-"
        const val DESCRIPTION = "notebook.json"
        const val LIBRARY_DESCRIPTION = "library.json"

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
