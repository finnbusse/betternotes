package de.finnbusse.betternotes.core.data

import android.content.Context
import java.io.File

/**
 * On-disk layout of user content.
 *
 * ```
 * <filesDir>/docs/<docId>/pages/<pageId>.bnp    engine page (ink, images, text)
 * <filesDir>/docs/<docId>/assets/<name>         imported images and PDF files
 * <filesDir>/docs/<docId>/audio/<name>.m4a      recordings
 * <filesDir>/stickers/<name>.png                user made stickers
 * <cacheDir>/thumbs/<docId>/<pageId>_<v>.webp   page thumbnails (re-creatable)
 * <cacheDir>/exports/                           files shared through the FileProvider
 * ```
 */
class DocumentFiles(private val filesDir: File, private val cacheDir: File) {
    constructor(context: Context) : this(context.filesDir, context.cacheDir)

    val docsRoot: File get() = File(filesDir, "docs").ensureDir()
    val stickersDir: File get() = File(filesDir, "stickers").ensureDir()
    val exportsDir: File get() = File(cacheDir, "exports").ensureDir()

    fun docDir(docId: String): File = File(docsRoot, docId).ensureDir()
    fun pagesDir(docId: String): File = File(docDir(docId), "pages").ensureDir()
    fun assetsDir(docId: String): File = File(docDir(docId), "assets").ensureDir()
    fun audioDir(docId: String): File = File(docDir(docId), "audio").ensureDir()

    fun pageFile(docId: String, pageId: String): File = File(pagesDir(docId), "$pageId.bnp")
    fun assetFile(docId: String, name: String): File = File(assetsDir(docId), name)
    fun audioFile(docId: String, name: String): File = File(audioDir(docId), name)

    fun thumbsDir(docId: String): File = File(File(cacheDir, "thumbs"), docId).ensureDir()
    fun thumbFile(docId: String, pageId: String, version: Long, widthPx: Int): File =
        File(thumbsDir(docId), "${pageId}_${version}_$widthPx.webp")

    fun deleteDocument(docId: String) {
        File(docsRoot, docId).deleteRecursively()
        File(File(cacheDir, "thumbs"), docId).deleteRecursively()
    }

    private fun File.ensureDir(): File = apply { if (!isDirectory) mkdirs() }
}
