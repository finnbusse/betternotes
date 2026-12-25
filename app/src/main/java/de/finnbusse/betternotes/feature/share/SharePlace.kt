package de.finnbusse.betternotes.feature.share

import de.finnbusse.betternotes.core.data.db.DocumentEntity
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
         * [pictures] is how many pictures were shared if nothing else was, otherwise 0.
         */
        fun likely(documents: List<DocumentEntity>, pictures: Int): List<SharePlace> {
            val recent = documents.sortedWith(compareByDescending<DocumentEntity> { it.lastOpenedAt ?: Long.MIN_VALUE }.thenByDescending { it.modifiedAt })
            val board = recent.firstOrNull()?.takeIf { pictures > 0 && it.type == DocumentType.WHITEBOARD }
            val notebook = recent.firstOrNull { it.type != DocumentType.WHITEBOARD }
            return buildList {
                if (board != null) add(of(board))
                if (notebook != null) add(of(notebook))
                // Several would lie on top of each other there.
                if (board == null && notebook != null && notebook.pageCount > 0 && pictures == 1) add(On(notebook, shown(notebook)))
            }
        }

        /** The place in [document]: behind the page it was left at. One that was never opened goes on at its end. */
        fun of(document: DocumentEntity): SharePlace = when {
            document.type == DocumentType.WHITEBOARD -> On(document, 0)
            document.lastOpenedAt == null -> After(document, document.pageCount)
            else -> After(document, (shown(document) + 1).coerceAtMost(document.pageCount))
        }

        private fun shown(document: DocumentEntity): Int = document.lastPageIndex.coerceIn(0, (document.pageCount - 1).coerceAtLeast(0))
    }
}
