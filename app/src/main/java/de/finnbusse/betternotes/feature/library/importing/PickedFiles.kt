package de.finnbusse.betternotes.feature.library.importing

import android.content.ContentResolver
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import de.finnbusse.betternotes.feature.library.goodnotes.GoodNotesImporter
import de.finnbusse.betternotes.feature.settings.backup.BackupManager
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipInputStream

/** What a picked file is. */
enum class FileFormat {
    PDF,
    IMAGE,

    /** A zip of PDFs, such as the one GoodNotes makes with "Export All". */
    ARCHIVE,

    /** A backup BetterNotes made itself. */
    BACKUP,

    /** GoodNotes' own format, which only GoodNotes can read. */
    GOODNOTES,

    /** Anything else (Word, PowerPoint, audio, ...). */
    OTHER,

    /** It cannot be opened (any more). */
    UNREADABLE,
}

/** A file the user picked, with what it turned out to be. */
class PickedFile(val uri: Uri, val name: String, val size: Long, val format: FileFormat) {
    /** The name without its extension: the title of what is made of it. */
    val title: String get() = name.substringBeforeLast('.', name).trim().ifEmpty { name }
}

/**
 * Tells what a picked file is from its content. Names and the types file providers claim are not
 * reliable: a PDF from a school server often comes without extension or as "octet-stream".
 */
object PickedFiles {
    /** What the file picker offers; the rest is greyed out there. */
    val PICKER_TYPES = arrayOf(
        "application/pdf",
        "image/*",
        "application/zip",
        "application/x-zip-compressed",
        "application/x-zip",
        // .goodnotes files, and PDFs whose provider does not know better.
        "application/octet-stream",
    )

    /** Looks at [uri]. Blocking; call on an I/O dispatcher. */
    fun look(context: Context, uri: Uri): PickedFile {
        val (name, size) = describe(context, uri)
        val format = try {
            format(name) { open(context, uri) }
        } catch (e: IOException) {
            FileFormat.UNREADABLE
        } catch (e: SecurityException) {
            FileFormat.UNREADABLE
        } catch (e: IllegalArgumentException) {
            // Damaged entry names in a zip, or a provider that does not know the file.
            FileFormat.UNREADABLE
        }
        return PickedFile(uri, name, size, format)
    }

    internal fun format(name: String, open: () -> InputStream): FileFormat {
        val head = ByteArray(GoodNotesImporter.SIGNATURE_WINDOW)
        val length = open().use { input ->
            var read = 0
            while (read < head.size) {
                val n = input.read(head, read, head.size - read)
                if (n < 0) break
                read += n
            }
            read
        }
        return when {
            GoodNotesImporter.hasPdfSignature(head, length) -> FileFormat.PDF
            length >= 4 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte() -> when {
                name.endsWith(".goodnotes", ignoreCase = true) -> FileFormat.GOODNOTES
                open().use(BackupManager::isBackup) -> FileFormat.BACKUP
                else -> open().use(::archive)
            }
            name.endsWith(".goodnotes", ignoreCase = true) -> FileFormat.GOODNOTES
            isImage(open) -> FileFormat.IMAGE
            else -> FileFormat.OTHER
        }
    }

    /** Office documents and GoodNotes files are zips too; their first entries give them away. */
    private fun archive(input: InputStream): FileFormat {
        ZipInputStream(input.buffered()).use { zip ->
            repeat(TELLING_ENTRIES) {
                val entry = zip.nextEntry ?: return FileFormat.ARCHIVE
                when {
                    entry.name == "[Content_Types].xml" || entry.name == "mimetype" -> return FileFormat.OTHER
                    '/' !in entry.name && entry.name.endsWith(".pb") -> return FileFormat.GOODNOTES
                    entry.name.endsWith(".pdf", ignoreCase = true) -> return FileFormat.ARCHIVE
                }
            }
        }
        return FileFormat.ARCHIVE
    }

    private fun isImage(open: () -> InputStream): Boolean {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open().use { BitmapFactory.decodeStream(it.buffered(), null, bounds) }
        return bounds.outWidth > 0 && bounds.outHeight > 0
    }

    /** Opens [uri], but never one of the app's own private files on behalf of another app. */
    fun open(context: Context, uri: Uri): InputStream {
        if (uri.scheme == ContentResolver.SCHEME_FILE || uri.scheme == null) {
            val file = File(uri.path ?: throw IOException("no path")).canonicalFile
            val private = listOfNotNull(context.dataDir, context.filesDir, context.cacheDir, context.noBackupFilesDir).map { it.canonicalFile }
            if (private.any { file.startsWith(it) }) throw SecurityException("private file")
            return file.inputStream()
        }
        return context.contentResolver.openInputStream(uri) ?: throw IOException("cannot open")
    }

    /** What the file at [uri] is called; its provider may say anything. Blocking. */
    fun nameOf(context: Context, uri: Uri): String = describe(context, uri).first

    private fun describe(context: Context, uri: Uri): Pair<String, Long> {
        val fallback = uri.lastPathSegment?.substringAfterLast('/').orEmpty().ifBlank { "Import" }
        if (uri.scheme == ContentResolver.SCHEME_FILE || uri.scheme == null) return fallback to File(uri.path.orEmpty()).length()
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (!c.moveToFirst()) return@use null
                val name = c.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 && !c.isNull(it) }?.let(c::getString)
                val size = c.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 && !c.isNull(it) }?.let(c::getLong)
                (name?.trim()?.ifEmpty { null } ?: fallback) to (size ?: -1L)
            }
        }.getOrNull() ?: (fallback to -1L)
    }

    private const val TELLING_ENTRIES = 24
}
