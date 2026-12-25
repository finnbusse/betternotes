package de.finnbusse.betternotes.feature.share

import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.model.DocumentType

/** Where shared files can go. */
internal sealed interface SharePlace {
    /** As new pages of [document] behind its page [position] (counted from 1); 0 is in front of all. */
    data class After(val document: DocumentEntity, val position: Int) : SharePlace

    /** Pictures only: laid on page [index] of [document], or on that whiteboard. */
    data class On(val document: DocumentEntity, val index: Int) : SharePlace

    data object NewNotebook : SharePlace

    companion object {
        /**
         * The places that are offered by name, the most likely one first. That is where somebody was
         * last: whoever shares a worksheet in a lesson has the notebook of this lesson open.
         * [pictures] is how many pictures were shared if nothing else was, otherwise 0. [pages] are
         * those of the [lastNotebook].
         */
        fun likely(documents: List<DocumentEntity>, pictures: Int, pages: List<PageEntity>): List<SharePlace> {
            val board = documents.maxWithOrNull(ByUse)?.takeIf { pictures > 0 && it.type == DocumentType.WHITEBOARD }
            val notebook = lastNotebook(documents)
            return buildList {
                if (board != null) add(On(board, 0))
                if (notebook != null) add(of(notebook, pages))
                // Several would lie on top of each other there.
                if (board == null && notebook != null && notebook.pageCount > 0 && pictures == 1) add(On(notebook, shown(notebook)))
            }
        }

        /** The notebook somebody had open last. */
        fun lastNotebook(documents: List<DocumentEntity>): DocumentEntity? = documents.filter { it.type != DocumentType.WHITEBOARD }.maxWithOrNull(ByUse)

        /**
         * The place in [document], whose pages are [pages]: behind the page it was left at. If that
         * one is of a sheet that was shared, behind all of the sheet, for the next one does not
         * belong in its middle. A notebook that was never opened goes on at its end.
         */
        fun of(document: DocumentEntity, pages: List<PageEntity>): SharePlace {
            if (document.type == DocumentType.WHITEBOARD) return On(document, 0)
            if (document.lastOpenedAt == null) return After(document, document.pageCount)
            var end = shown(document) + 1
            val sheet = ShareImport.shareOf(pages.getOrNull(end - 1)?.pdfAsset)
            // A notebook that was made of a share is one large sheet, and worked through from its second page on.
            if (sheet != null && (sheet != document.id || end == 1)) while (ShareImport.shareOf(pages.getOrNull(end)?.pdfAsset) == sheet) end++
            return After(document, end.coerceAtMost(document.pageCount))
        }

        /** The page [document] was left at. */
        fun shown(document: DocumentEntity): Int = document.lastPageIndex.coerceIn(0, (document.pageCount - 1).coerceAtLeast(0))

        private val ByUse = compareBy<DocumentEntity> { it.lastOpenedAt ?: Long.MIN_VALUE }.thenBy { it.modifiedAt }
    }
}
