package de.finnbusse.betternotes.feature.widget

import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.model.DocumentType

/** What is seen of one notebook: nothing in here changes unless the picture of it has to. */
internal data class NotebookFace(
    val docId: String,
    val title: String,
    val type: DocumentType,
    val coverColor: Int,
    val paperColor: Int,
    /** Counted from 1. */
    val pageNumber: Int,
    val pageCount: Int,
    val pageId: String?,
    val pageVersion: Long,
)

/** What a widget for a single notebook has to show. */
internal sealed interface NotebookContent {
    data class Shown(val face: NotebookFace) : NotebookContent

    /** Nothing was chosen for this widget. */
    data object Unset : NotebookContent

    data object InTrash : NotebookContent

    data object Deleted : NotebookContent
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
        else -> NotebookContent.Shown(face(document, page))
    }

    fun face(document: DocumentEntity, page: PageEntity?) = NotebookFace(
        docId = document.id,
        title = document.title,
        type = document.type,
        coverColor = document.coverColor,
        paperColor = page?.paperColor ?: document.defaultPaperColor,
        pageNumber = (page?.position ?: 0) + 1,
        pageCount = maxOf(document.pageCount, 1),
        pageId = page?.id,
        pageVersion = page?.thumbVersion ?: 0,
    )

    /** The index of the page the user was on last, within the pages there are. */
    fun lastPage(document: DocumentEntity): Int = document.lastPageIndex.coerceIn(0, maxOf(document.pageCount - 1, 0))
}
