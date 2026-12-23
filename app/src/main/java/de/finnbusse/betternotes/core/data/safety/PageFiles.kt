package de.finnbusse.betternotes.core.data.safety

import android.util.Log
import de.finnbusse.betternotes.core.data.DocumentFiles
import de.finnbusse.betternotes.core.data.TrashIndex
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Tells one saved state of a page file from any other without reading it whole: its size and its
 * header, which holds the checksum of the content. Null when there is no such file.
 */
internal fun stateOf(file: File): String? = try {
    if (!file.isFile) null else file.inputStream().use { input ->
        val header = ByteArray(PAGE_HEADER_BYTES)
        val n = input.read(header)
        file.length().toString() + "-" + header.take(maxOf(n, 0)).joinToString("") { "%02x".format(it) }
    }
} catch (e: IOException) {
    null
}

private const val PAGE_HEADER_BYTES = 20

/** One look into a document's `pages` folder: which files each page has. */
internal class PageFiles private constructor(private val sizes: MutableMap<String, MutableMap<String, Long>>) {
    /** Pages that have a file of any kind. */
    val pageIds: Set<String> get() = sizes.keys

    fun hasAny(pageId: String): Boolean = pageId in sizes

    fun add(pageId: String) {
        sizes[pageId] = mutableMapOf(pageId + DocumentFiles.PAGE_EXTENSION to 0L)
    }

    /** Whether there is (or was) something on the page, as far as its files tell without reading them. */
    fun content(pageId: String): PageContent {
        val names = sizes[pageId] ?: return PageContent(false, 0)
        val main = pageId + DocumentFiles.PAGE_EXTENSION
        val size = names[main]
        val written = when {
            // Empty files are what is left of a page: nobody saves one.
            size == 0L || (size ?: 0) > EMPTY_PAGE_BYTES -> true
            // A log is only there when something was written since; the page file follows a moment later.
            (names[main + DocumentFiles.LOG_SUFFIX] ?: 0) > 0 -> true
            size != null -> false
            else -> (names[main + DocumentFiles.PREVIOUS_SUFFIX] ?: 0) > EMPTY_PAGE_BYTES
        }
        return PageContent(written, size ?: 0)
    }

    companion object {
        /** The engine's file of a page with nothing on it is smaller than this, any other larger. */
        const val EMPTY_PAGE_BYTES = 32L

        /** Null when the folder is there but cannot be listed: then nothing can be said. */
        fun of(files: DocumentFiles, docId: String): PageFiles? {
            val dir = File(files.peekDocDir(docId), "pages")
            val listed = dir.listFiles() ?: return if (dir.exists()) null else PageFiles(HashMap())
            val sizes = HashMap<String, MutableMap<String, Long>>()
            for (file in listed) {
                val pageId = DocumentFiles.pageIdOf(file.name) ?: continue
                sizes.getOrPut(pageId, ::HashMap)[file.name] = file.length()
            }
            return PageFiles(sizes)
        }
    }
}

/**
 * Pages whose file is gone although something was on them (`docs/DATA-SAFETY.md`, "A page that lost
 * its files"). Such a page must not open as an empty one that can be written on as if nothing had
 * been there. An empty file is put in the place of the lost one ([mark]): the engine takes it for a
 * damaged page, so the page opens read-only with a notice, "Start over" works as for any damaged
 * page, and the state lasts whatever else is lost. Never replaces a file.
 */
class LostPages(private val files: DocumentFiles) {
    private class Known(val modified: Long, val size: Long, val written: Set<String>)

    private val descriptions = ConcurrentHashMap<String, Known>()

    /**
     * Called before a page without a file is opened: marks it when the document's description says
     * that something was on it. A page nobody wrote on (most pages without a file) costs one look
     * at the description of its document, which is remembered.
     */
    fun check(docId: String, pageId: String): Boolean {
        val description = files.descriptionFile(docId)
        val modified = description.lastModified()
        if (modified == 0L) return false
        val known = descriptions[docId]?.takeIf { it.modified == modified && it.size == description.length() }
            ?: Known(
                modified,
                description.length(),
                SafetyFile.read(description, NotebookDescription.serializer())?.pages.orEmpty().filter { it.content }.mapTo(HashSet()) { it.id },
            ).also {
                if (descriptions.size >= REMEMBERED) descriptions.clear()
                descriptions[docId] = it
            }
        return pageId in known.written && mark(docId, pageId)
    }

    /** Puts the empty file in place when the page has no file of any kind. Returns true when it did. */
    fun mark(docId: String, pageId: String): Boolean {
        val dir = File(files.peekDocDir(docId), "pages")
        if (dir.exists() && dir.list() == null) return false
        if (files.pageFiles(docId, pageId).isNotEmpty()) return false
        // Its files are not lost but in the trash, and must find their place free when they come back.
        if (TrashIndex.hasPageFile(files, docId, pageId)) return false
        return try {
            files.pageFile(docId, pageId).createNewFile().also {
                if (it) Log.w(TAG, "a page has lost its file")
            }
        } catch (e: IOException) {
            false
        }
    }

    private companion object {
        const val TAG = "LostPages"

        /** Documents whose description is remembered at a time. */
        const val REMEMBERED = 8
    }
}
