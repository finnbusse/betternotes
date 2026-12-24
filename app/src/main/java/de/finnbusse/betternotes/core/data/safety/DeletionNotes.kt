package de.finnbusse.betternotes.core.data.safety

import android.util.Log
import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * What the user deleted for good (or moved elsewhere), noted on disk before the database and the
 * files change (`docs/DATA-SAFETY.md`, "Deleted stays deleted"). It is how the app tells, whatever
 * was interrupted, a deliberate deletion from a loss: a document or page without a row comes back
 * unless it is noted here.
 *
 * The notes lie inside the `docs` folder and so belong to the library in it: a restore exchanges
 * both together. [Content.library] names that library; the safety copies of the database carry the
 * same name, so that those of a library that was replaced are never used for the one that came.
 *
 * Every note has a number that only grows. Rows, descriptions and database copies that were read
 * at or after that number know better than the note: the document was still there, the deletion had
 * been taken back.
 *
 * A note that cannot be written (full storage) does not stop the deletion; without it the app
 * brings back rather than loses. Blocking; every call reads the file, deletions are rare.
 */
class DeletionNotes internal constructor(docsRoot: File) {
    @Serializable
    data class Content(
        /** Random name of the library these notes belong to; empty when it has none yet. */
        val library: String = "",
        /** Number of the last note. */
        val number: Long = 0,
        /** Deleted documents and the number of their note. */
        val documents: Map<String, Long> = emptyMap(),
        val pages: Map<String, Page> = emptyMap(),
    ) {
        /** True when document [id] was deleted after [known], the number at which something still knew it. */
        fun isDeleted(id: String, known: Long = -1): Boolean = (documents[id] ?: return false) > known

        /** The same for a page that was deleted or moved away. */
        fun isPageGone(id: String, known: Long = -1): Boolean = (pages[id]?.number ?: return false) > known
    }

    @Serializable
    data class Page(
        /** The document whose folder holds (or held) the page's files. */
        val document: String,
        val number: Long,
        /** Where a moved page is now; null for a page that was deleted. */
        val movedToDocument: String? = null,
        val movedToPage: String? = null,
        /** What a moved page's file looked like when it was carried along ([stateOf]): a file that says something else holds newer ink. */
        val carried: String? = null,
    )

    private val file = File(docsRoot, FILE_NAME)

    @Synchronized
    fun read(): Content = SafetyFile.read(file, Content.serializer()) ?: Content()

    /** The name of the library in the `docs` folder; it gets one when it has none. Null when that cannot be stored. */
    @Synchronized
    fun library(): String? {
        val content = read()
        if (content.library.isNotEmpty()) return content.library
        val named = content.copy(library = UUID.randomUUID().toString(), number = System.currentTimeMillis())
        return if (write(named)) named.library else null
    }

    /** What [library] says, without giving a name: empty when there is none yet. Whoever only looks at the library asks this. */
    val libraryName: String get() = read().library

    /** The user deletes [documents] and [pages] (page id to document id) for good. Returns false when that could not be noted. */
    fun deleting(documents: Collection<String> = emptyList(), pages: Map<String, String> = emptyMap()): Boolean = change { content, number ->
        content.copy(
            documents = content.documents + documents.associateWith { number },
            pages = content.pages + pages.mapValues { Page(it.value, number) },
        )
    }

    /** [pages] of [sourceDocId] (old id to new id) move to [targetDocId]; [carried] tells the state of the file a new page starts with. */
    fun moving(sourceDocId: String, targetDocId: String, pages: Map<String, String>, carried: (newId: String) -> String?): Boolean = change { content, number ->
        content.copy(pages = content.pages + pages.mapValues { Page(sourceDocId, number, targetDocId, it.value, carried(it.value)) })
    }

    /** [documents] and [pages] are in the library after all, or nothing of them is left anywhere. */
    fun forget(documents: Collection<String> = emptyList(), pages: Collection<String> = emptyList()): Boolean {
        val content = read()
        if (documents.none { it in content.documents } && pages.none { it in content.pages }) return true
        return change { now, _ -> now.copy(documents = now.documents - documents.toSet(), pages = now.pages - pages.toSet()) }
    }

    @Synchronized
    private fun change(edit: (Content, Long) -> Content): Boolean {
        val content = read()
        // Without earlier notes (or when they were lost) the numbers go on far above the ones used so far.
        val number = if (content.number == 0L) System.currentTimeMillis() else content.number + 1
        return write(edit(content, number).copy(number = number, library = content.library.ifEmpty { UUID.randomUUID().toString() }))
    }

    private fun write(content: Content): Boolean = try {
        SafetyFile.write(file, Content.serializer(), content)
        true
    } catch (e: IOException) {
        Log.w(TAG, "a deletion could not be noted: ${e.javaClass.simpleName}")
        false
    }

    companion object {
        private const val TAG = "DeletionNotes"

        /** Inside `docs/`. The dot keeps it from being taken for a document. */
        const val FILE_NAME = ".deleted.json"
    }
}
