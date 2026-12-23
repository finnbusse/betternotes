package de.finnbusse.betternotes.core.data

import java.io.File

/**
 * What the trash says about one notebook, for whoever compares files with rows and must not take
 * something the user deleted for something that was lost (`docs/DATA-SAFETY.md`, "How the parts
 * meet"). It is told from the folders of the trash alone, so it is there without the database.
 *
 * Only what is in the trash for good is noted as deleted ([de.finnbusse.betternotes.core.data.safety.DeletionNotes]):
 * whoever acts on such a note deletes files. Until then this is how they are recognised.
 */
internal class TrashIndex private constructor(private val items: List<Entry>) {
    /** [item] is null when the description cannot be read by this version of the app. */
    private class Entry(val folder: File, val item: TrashItem?) {
        fun names(id: String): Boolean = item?.let { it.id == id } ?: (folder.name == id || folder.name.replace(NUMBERED, "") == id)
    }

    val isEmpty: Boolean get() = items.isEmpty()

    /** True when page or recording [id] was deleted and can be put back from the trash. */
    fun names(id: String): Boolean = items.any { it.names(id) }

    /** True when [file], a sound of the notebook, belongs to a recording in the trash. */
    fun namesSound(file: File): Boolean = items.any { it.item?.recording?.fileName == file.name }

    /** The page file of [pageId] in the trash. */
    fun pageFile(pageId: String): File? =
        items.filter { it.names(pageId) }.map { File(it.folder, pageId + DocumentFiles.PAGE_EXTENSION) }.firstOrNull { it.isFile }

    /** Where the page file of [pageId] belongs in the trash, whether it is there or not. */
    fun placeOf(pageId: String): File? =
        pageFile(pageId) ?: items.firstOrNull { it.names(pageId) }?.let { File(it.folder, pageId + DocumentFiles.PAGE_EXTENSION) }

    /**
     * True when page [pageId] of the notebook is what the trash names. A page file that was
     * written after the deletion says that the page came back since: nobody writes a deleted page.
     */
    fun holds(pageId: String, pageFile: File): Boolean {
        val mine = items.filter { it.names(pageId) }
        if (mine.isEmpty()) return false
        val written = pageFile.lastModified()
        return written == 0L || mine.any { it.item == null || written <= it.item.deletedAt + LAST_SAVE_MS }
    }

    companion object {
        private val NUMBERED = Regex("-\\d+$")

        /** The last ink of a page is saved while it is being deleted. */
        private const val LAST_SAVE_MS = 60_000L

        fun of(files: DocumentFiles, docId: String): TrashIndex = TrashIndex(
            files.trashDir(docId).listFiles { f -> f.isDirectory && f.name != TrashStore.ASSETS && !f.name.startsWith(TrashStore.GOING) }.orEmpty()
                .map { Entry(it, TrashStore.readItem(it)) },
        )

        /** True when the trash has a file of page [pageId]. Costs one look when it has not. */
        fun hasPageFile(files: DocumentFiles, docId: String, pageId: String): Boolean =
            files.trashDir(docId).isDirectory && of(files, docId).pageFile(pageId) != null
    }
}
