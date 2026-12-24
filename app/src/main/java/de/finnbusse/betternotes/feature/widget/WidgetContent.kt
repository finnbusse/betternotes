package de.finnbusse.betternotes.feature.widget

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import de.finnbusse.betternotes.MainActivity
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.LibrarySort
import de.finnbusse.betternotes.core.model.StartSort
import de.finnbusse.betternotes.feature.library.DocumentFilter
import de.finnbusse.betternotes.feature.library.LibraryData
import de.finnbusse.betternotes.feature.library.LibraryLogic

/** The cover of a notebook: nothing in here changes unless the picture of it has to. */
internal data class Cover(
    val docId: String,
    val title: String,
    val type: DocumentType,
    val coverColor: Int,
    val paperColor: Int,
    val pageId: String?,
    val pageVersion: Long,
)

/** What is seen of a single notebook: its cover shows the page the user was on last. */
internal data class NotebookFace(
    val cover: Cover,
    /** Counted from 1. */
    val pageNumber: Int,
    val pageCount: Int,
)

/** What a widget for a single notebook has to show. */
internal sealed interface NotebookContent {
    data class Shown(val face: NotebookFace) : NotebookContent

    /** Nothing was chosen for this widget. */
    data object Unset : NotebookContent

    data object InTrash : NotebookContent

    data object Deleted : NotebookContent
}

/** Why there is no notebook on a shelf. */
internal enum class EmptyShelf {
    /** There is no notebook at all yet. */
    NEW_USER,
    NOTHING_OPENED,
    NOTHING_PINNED,
    EMPTY_FOLDER,

    /** The folder was deleted. */
    FOLDER_GONE,

    /** Nothing was chosen for this widget. */
    UNSET,
}

/** What the quick access offers, the most important first: what does not fit is left out from the end. */
internal enum class QuickAction(val intent: String, @StringRes val label: Int, @StringRes val description: Int, @DrawableRes val icon: Int) {
    NOTEBOOK(MainActivity.ACTION_NEW_NOTEBOOK, R.string.widget_new_notebook, R.string.widget_new_notebook, R.drawable.ms_add),
    IMPORT(MainActivity.ACTION_IMPORT, R.string.shortcut_import_short, R.string.shortcut_import, R.drawable.ms_upload_file),
    SEARCH(MainActivity.ACTION_SEARCH, R.string.shortcut_search_short, R.string.shortcut_search, R.drawable.ms_search),
    WHITEBOARD(MainActivity.ACTION_NEW_WHITEBOARD, R.string.shortcut_new_whiteboard_short, R.string.shortcut_new_whiteboard, R.drawable.ms_draw_abstract),
}

/** Decides what widgets show. Pure: it is handed what the library holds and changes nothing. */
internal object WidgetContent {
    /**
     * A widget for one notebook. [page] is the page the user was on last ([lastPage]); null when
     * the notebook has none.
     */
    fun notebook(source: WidgetSource?, document: DocumentEntity?, page: PageEntity?): NotebookContent = when {
        source !is WidgetSource.Notebook -> NotebookContent.Unset
        document == null -> NotebookContent.Deleted
        document.trashedAt != null -> NotebookContent.InTrash
        else -> NotebookContent.Shown(NotebookFace(cover(document, page), (page?.position ?: 0) + 1, maxOf(document.pageCount, 1)))
    }

    fun cover(document: DocumentEntity, page: PageEntity?) = Cover(
        docId = document.id,
        title = document.title,
        type = document.type,
        coverColor = document.coverColor,
        paperColor = page?.paperColor ?: document.defaultPaperColor,
        pageId = page?.id,
        pageVersion = page?.thumbVersion ?: 0,
    )

    /** The index of the page the user was on last, within the pages there are. */
    fun lastPage(document: DocumentEntity): Int = document.lastPageIndex.coerceIn(0, maxOf(document.pageCount - 1, 0))

    /**
     * The notebooks on a shelf in their order. Opened last: only what was ever opened, whether it
     * is pinned or not. Pinned ones and those of a folder stand as the app shows them.
     */
    fun shelf(source: WidgetSource?, library: LibraryData, startSort: StartSort, folderSort: LibrarySort, nameOrder: Comparator<String>): List<DocumentEntity> = when (source) {
        WidgetSource.Recent -> LibraryLogic.startDocuments(library.documents, null, StartSort.OPENED).filter { it.lastOpenedAt != null }
        WidgetSource.Pinned -> LibraryLogic.startDocuments(library.documents, null, startSort, nameOrder).filter { it.favorite }
        is WidgetSource.Folder ->
            if (source.folderId in library.foldersById) LibraryLogic.visibleDocuments(library, source.folderId, DocumentFilter(), folderSort, nameOrder) else emptyList()
        is WidgetSource.Notebook, null -> emptyList()
    }

    /** Why [shelf] has no notebook for [source]. */
    fun whyEmpty(source: WidgetSource?, library: LibraryData): EmptyShelf = when {
        source == null || source is WidgetSource.Notebook -> EmptyShelf.UNSET
        source is WidgetSource.Folder && source.folderId !in library.foldersById -> EmptyShelf.FOLDER_GONE
        library.documents.isEmpty() -> EmptyShelf.NEW_USER
        source is WidgetSource.Folder -> EmptyShelf.EMPTY_FOLDER
        source == WidgetSource.Pinned -> EmptyShelf.NOTHING_PINNED
        else -> EmptyShelf.NOTHING_OPENED
    }

    /**
     * One widget of every kind as the user could have it, with the notebook and the folder they
     * were in last. Nobody without a folder is offered a widget for one.
     */
    fun examples(library: LibraryData): Map<WidgetKind, WidgetSource?> {
        val latest = LibraryLogic.startDocuments(library.documents, null, StartSort.OPENED)
        val folder = latest.firstNotNullOfOrNull { it.folderId?.takeIf(library.foldersById::containsKey) } ?: library.folders.firstOrNull()?.id
        return buildMap {
            put(WidgetKind.NOTEBOOK, latest.firstOrNull()?.let { WidgetSource.Notebook(it.id) })
            if (folder != null) put(WidgetKind.FOLDER, WidgetSource.Folder(folder))
            put(WidgetKind.RECENT, WidgetSource.Recent)
            put(WidgetKind.PINNED, WidgetSource.Pinned)
            put(WidgetKind.QUICK, null)
        }
    }
}
