package de.finnbusse.betternotes.feature.library.goodnotes

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.BufferedInputStream
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipInputStream

/** What a file found in an export is, judged by its name. */
internal enum class EntryKind { PDF, GOODNOTES, OTHER, UNSAFE }

/**
 * One file of a GoodNotes export.
 *
 * @param path the folders from the export's root down to the file (empty = top level)
 * @param name the file name
 * @param size the size in bytes, -1 when unknown
 * @param modifiedAt the file's modification time (epoch ms), or null
 */
internal data class SourceEntry(
    val path: List<String>,
    val name: String,
    val size: Long,
    val modifiedAt: Long?,
    val kind: EntryKind,
) {
    /** Path inside the export, `/`-separated; identifies the file across runs. */
    val key: String get() = (path + name).joinToString("/")
}

/** The whole export cannot be read (not a zip, archive too large, folder gone). */
internal class SourceException(val reason: SourceProblem, cause: Throwable? = null) : IOException(reason.name, cause)

/** Why a whole export could not be read. */
enum class SourceProblem { UNREADABLE, TOO_MANY_ENTRIES }

/**
 * A GoodNotes export: the zip of "Export All" or the PDF backup folder. Files are listed first
 * ([scan]) and then streamed one after another ([read]); nothing is held in memory.
 */
internal interface ImportSource {
    /** True when files that an earlier run brought in are imported again instead of skipped. */
    val always: Boolean get() = false

    /** Lists the files (no folders), in the order [read] visits them. Hidden and system files are left out. */
    suspend fun scan(): List<SourceEntry>

    /**
     * Streams the files whose [SourceEntry.key] is in [wanted], in scan order. The stream handed
     * to [visit] is valid only during the call and must not be closed by it.
     */
    suspend fun read(wanted: Set<String>, visit: suspend (SourceEntry, InputStream) -> Unit)
}

internal object SourceNames {
    /** Upper bound for files in one export; beyond it the archive is treated as hostile. */
    const val MAX_ENTRIES = 50_000

    /** Upper bound for one file (uncompressed); GoodNotes PDFs are far smaller. */
    const val MAX_ENTRY_BYTES = 4L shl 30

    /**
     * Splits a zip entry name into safe path segments; null when the name tries to leave the
     * archive (`..`, absolute paths, drive letters) or contains control characters.
     */
    fun segments(raw: String): List<String>? {
        val name = raw.replace('\\', '/')
        if (name.startsWith("/") || Regex("^[A-Za-z]:").containsMatchIn(name)) return null
        val parts = name.split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.isEmpty()) return null
        if (parts.any { it == ".." || it.any { c -> c < ' ' } }) return null
        return parts.map { it.trim() }.takeIf { p -> p.all { it.isNotEmpty() } }
    }

    /** macOS metadata and dot files never are notebooks. */
    fun ignored(segments: List<String>): Boolean = segments.any { it.startsWith(".") || it == "__MACOSX" } ||
        segments.last().equals("Thumbs.db", ignoreCase = true) || segments.last().equals("desktop.ini", ignoreCase = true)

    fun kind(name: String): EntryKind {
        val lower = name.lowercase()
        return when {
            lower.endsWith(".pdf") -> EntryKind.PDF
            lower.endsWith(".goodnotes") -> EntryKind.GOODNOTES
            else -> EntryKind.OTHER
        }
    }

    /** The document title for a file: its name without the `.pdf` extension. */
    fun title(name: String): String {
        val base = if (name.endsWith(".pdf", ignoreCase = true)) name.dropLast(4) else name
        return base.trim().ifEmpty { "PDF" }
    }
}

/**
 * The "Export All" zip, read as a stream twice (list, then import). A seekable zip is not needed,
 * so any document provider works. Nested zips are files like any other and are not opened.
 */
internal class ZipSource(private val open: () -> InputStream) : ImportSource {

    override suspend fun scan(): List<SourceEntry> {
        val result = ArrayList<SourceEntry>()
        val unsafeSeen = HashSet<String>()
        try {
            ZipInputStream(BufferedInputStream(open(), BUFFER)).use { zip ->
                var count = 0
                val skipBuffer = ByteArray(BUFFER)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val entry = zip.nextEntry ?: break
                    if (++count > SourceNames.MAX_ENTRIES) throw SourceException(SourceProblem.TOO_MANY_ENTRIES)
                    if (entry.isDirectory) continue
                    val segments = SourceNames.segments(entry.name)
                    if (segments == null) {
                        // Zip-slip and similar: reported, never imported.
                        val shown = entry.name.replace('\\', '/').substringAfterLast('/').ifEmpty { entry.name }
                        if (unsafeSeen.add(entry.name)) result += SourceEntry(emptyList(), shown, -1, null, EntryKind.UNSAFE)
                        continue
                    }
                    if (SourceNames.ignored(segments)) continue
                    val name = segments.last()
                    val kind = SourceNames.kind(name)
                    // Only PDFs need their real size (it identifies the file on the next run).
                    val size = if (kind == EntryKind.PDF) measure(zip, skipBuffer) else entry.size
                    val time = entry.time.takeIf { it > 0 }
                    result += SourceEntry(segments.dropLast(1), name, size, time, kind)
                }
            }
        } catch (e: SourceException) {
            throw e
        } catch (e: IOException) {
            throw SourceException(SourceProblem.UNREADABLE, e)
        } catch (e: IllegalArgumentException) {
            // Malformed entry names (bad encoding) end up here.
            throw SourceException(SourceProblem.UNREADABLE, e)
        }
        if (result.isEmpty()) {
            // An empty or non-zip file: ZipInputStream finds no entries at all.
            throw SourceException(SourceProblem.UNREADABLE)
        }
        return result
    }

    override suspend fun read(wanted: Set<String>, visit: suspend (SourceEntry, InputStream) -> Unit) {
        if (wanted.isEmpty()) return
        var left = wanted.size
        val seen = HashSet<String>()
        try {
            ZipInputStream(BufferedInputStream(open(), BUFFER)).use { zip ->
                var count = 0
                while (left > 0) {
                    currentCoroutineContext().ensureActive()
                    val entry = zip.nextEntry ?: break
                    if (++count > SourceNames.MAX_ENTRIES) break
                    if (entry.isDirectory) continue
                    val segments = SourceNames.segments(entry.name) ?: continue
                    val key = segments.joinToString("/")
                    // A path repeated in the archive is visited once.
                    if (key !in wanted || !seen.add(key)) continue
                    left--
                    val name = segments.last()
                    val source = SourceEntry(segments.dropLast(1), name, entry.size, entry.time.takeIf { it > 0 }, SourceNames.kind(name))
                    visit(source, Unclosable(zip))
                }
            }
        } catch (e: IOException) {
            if (e is SourceException) throw e
            throw SourceException(SourceProblem.UNREADABLE, e)
        }
    }

    /** Reads through the current entry and returns its uncompressed size (capped). */
    private suspend fun measure(zip: ZipInputStream, buffer: ByteArray): Long {
        var total = 0L
        while (true) {
            val read = zip.read(buffer)
            if (read < 0) break
            total += read
            if (total > SourceNames.MAX_ENTRY_BYTES) return total
            if (total and 0xFFFFFL < read) currentCoroutineContext().ensureActive()
        }
        return total
    }

    private companion object {
        const val BUFFER = 64 * 1024
    }
}

/** A folder on disk (tests, and providers that expose real files). */
internal class FileTreeSource(private val root: File) : ImportSource {
    override suspend fun scan(): List<SourceEntry> {
        if (!root.isDirectory) throw SourceException(SourceProblem.UNREADABLE)
        val result = ArrayList<SourceEntry>()
        fun walk(dir: File, path: List<String>) {
            val children = dir.listFiles()?.sortedBy { it.name } ?: return
            for (child in children) {
                if (child.name.startsWith(".") || child.name == "__MACOSX") continue
                if (result.size > SourceNames.MAX_ENTRIES) throw SourceException(SourceProblem.TOO_MANY_ENTRIES)
                if (child.isDirectory) {
                    walk(child, path + child.name)
                } else if (!SourceNames.ignored(listOf(child.name))) {
                    result += SourceEntry(path, child.name, child.length(), child.lastModified().takeIf { it > 0 }, SourceNames.kind(child.name))
                }
            }
        }
        walk(root, emptyList())
        return result
    }

    override suspend fun read(wanted: Set<String>, visit: suspend (SourceEntry, InputStream) -> Unit) {
        for (entry in scan()) {
            currentCoroutineContext().ensureActive()
            if (entry.key !in wanted) continue
            val file = File(root, entry.key)
            val input = try {
                file.inputStream()
            } catch (e: IOException) {
                visit(entry, FailingInput(e))
                continue
            }
            input.use { visit(entry, Unclosable(it)) }
        }
    }
}

/**
 * A folder picked with the Storage Access Framework (`OpenDocumentTree`), e.g. the cloud folder
 * GoodNotes backs up into.
 */
internal class DocumentTreeSource(private val resolver: ContentResolver, private val tree: Uri) : ImportSource {
    private val documents = HashMap<String, Uri>()

    override suspend fun scan(): List<SourceEntry> {
        documents.clear()
        val result = ArrayList<SourceEntry>()
        try {
            val rootId = DocumentsContract.getTreeDocumentId(tree)
            walk(rootId, emptyList(), result)
        } catch (e: SourceException) {
            throw e
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            throw SourceException(SourceProblem.UNREADABLE, e)
        }
        return result
    }

    private suspend fun walk(parentId: String, path: List<String>, out: MutableList<SourceEntry>) {
        currentCoroutineContext().ensureActive()
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        data class Child(val id: String, val name: String, val dir: Boolean, val size: Long, val time: Long?)
        val rows = ArrayList<Child>()
        resolver.query(children, columns, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0) ?: continue
                val name = c.getString(1) ?: continue
                val dir = c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR
                val size = if (c.isNull(3)) -1L else c.getLong(3)
                val time = if (c.isNull(4)) null else c.getLong(4).takeIf { it > 0 }
                rows += Child(id, name, dir, size, time)
            }
        } ?: throw SourceException(SourceProblem.UNREADABLE)
        for (child in rows.sortedBy { it.name }) {
            if (child.name.startsWith(".") || child.name == "__MACOSX") continue
            if (out.size > SourceNames.MAX_ENTRIES) throw SourceException(SourceProblem.TOO_MANY_ENTRIES)
            if (child.dir) {
                walk(child.id, path + child.name.trim(), out)
            } else if (!SourceNames.ignored(listOf(child.name))) {
                val entry = SourceEntry(path, child.name.trim(), child.size, child.time, SourceNames.kind(child.name))
                documents[entry.key] = DocumentsContract.buildDocumentUriUsingTree(tree, child.id)
                out += entry
            }
        }
    }

    override suspend fun read(wanted: Set<String>, visit: suspend (SourceEntry, InputStream) -> Unit) {
        val entries = scan()
        for (entry in entries) {
            currentCoroutineContext().ensureActive()
            if (entry.key !in wanted) continue
            val uri = documents[entry.key] ?: continue
            val input = try {
                resolver.openInputStream(uri) ?: throw IOException("cannot open")
            } catch (e: Exception) {
                visit(entry, FailingInput(e as? IOException ?: IOException(e)))
                continue
            }
            input.use { visit(entry, Unclosable(it)) }
        }
    }
}

/** Keeps the visitor from closing a shared stream (the zip). */
private class Unclosable(input: InputStream) : FilterInputStream(input) {
    override fun close() = Unit
}

/** A file that could not be opened: reading reports the original error. */
private class FailingInput(private val error: IOException) : InputStream() {
    override fun read(): Int = throw error
    override fun read(b: ByteArray, off: Int, len: Int): Int = throw error
}
