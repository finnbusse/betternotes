package de.finnbusse.betternotes.feature.pdf

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import de.finnbusse.betternotes.core.data.newId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream

/** Brings a PDF from outside into the app's cache and looks whether it can be used. */
internal class PdfIntake(
    private val context: Context,
    private val toolkit: PdfToolkit,
    private val io: CoroutineDispatcher,
) {
    /** A PDF copied to the temporary [file], which whoever asked for it moves away or deletes. */
    class Prepared(val file: File, val info: PdfInfo, val displayName: String?)

    /** The PDF cannot be used, for a [reason] the user is told. */
    class Refused(val reason: ImportFailure) : Exception()

    /** Copies [uri] to a temporary file and inspects it (progress 0 … [PREPARED]). */
    suspend fun prepare(uri: Uri, onProgress: (Float) -> Unit): Prepared = withContext(io) {
        val resolver = context.contentResolver
        val staging = File(context.cacheDir, "pdf-import").apply { mkdirs() }
        val temp = File(staging, "${newId()}.pdf")
        try {
            val (input, size) = openInput(resolver, uri)
            input.use { source ->
                temp.outputStream().use { sink ->
                    val buffer = ByteArray(64 * 1024)
                    var copied = 0L
                    while (true) {
                        val read = source.read(buffer)
                        if (read < 0) break
                        sink.write(buffer, 0, read)
                        copied += read
                        if (size > 0) onProgress(0.25f * (copied.toFloat() / size).coerceAtMost(1f))
                    }
                }
            }
            val info = inspect(temp)
            onProgress(PREPARED)
            Prepared(temp, info, displayName(resolver, uri))
        } catch (e: Exception) {
            temp.delete()
            throw e
        }
    }

    /** What is in [file]: at least one page, and nothing that needs a password. Blocking. */
    @Throws(Refused::class)
    fun inspect(file: File): PdfInfo {
        val info = try {
            toolkit.inspect(file.absolutePath)
        } catch (e: IllegalStateException) {
            throw Refused(ImportFailure.UNREADABLE)
        }
        if (info.encrypted) throw Refused(ImportFailure.PASSWORD_PROTECTED)
        if (info.pageCount <= 0 || info.pages.size != info.pageCount) throw Refused(ImportFailure.UNREADABLE)
        return info
    }

    private fun openInput(resolver: ContentResolver, uri: Uri): Pair<InputStream, Long> {
        if (uri.scheme == ContentResolver.SCHEME_FILE || uri.scheme == null) {
            val file = File(requireNotNull(uri.path) { "uri without path" }).canonicalFile
            // Never read the app's own private files on behalf of a caller.
            val private = listOfNotNull(context.dataDir, context.filesDir, context.cacheDir, context.noBackupFilesDir)
                .map { it.canonicalFile }
            if (private.any { file.startsWith(it) }) throw SecurityException("private file")
            return file.inputStream() to file.length()
        }
        val size = runCatching {
            resolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
        }.getOrDefault(-1L)
        val input = resolver.openInputStream(uri) ?: throw IOException("cannot open $uri")
        return input to size
    }

    private fun displayName(resolver: ContentResolver, uri: Uri): String? {
        if (uri.scheme == ContentResolver.SCHEME_FILE || uri.scheme == null) return uri.lastPathSegment
        return runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment
    }

    companion object {
        /** The progress at which a PDF is [Prepared]. */
        const val PREPARED = 0.3f

        fun reasonOf(e: Exception): ImportFailure = when (e) {
            is Refused -> e.reason
            is IOException, is SecurityException -> ImportFailure.IO
            else -> ImportFailure.UNREADABLE
        }
    }
}
