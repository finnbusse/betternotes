package de.finnbusse.betternotes.feature.library

import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.ScrollMode
import de.finnbusse.betternotes.feature.library.create.DEFAULT_COVER_COLOR
import kotlinx.coroutines.flow.first

/**
 * Creates a document without asking anything (launcher shortcuts): the next free default title,
 * the user's default paper, the library root. Returns the new document's id.
 */
object QuickCreate {
    /** Backgrounds a whiteboard can have; other default templates fall back to dots. */
    private val WhiteboardTemplates = setOf(PaperTemplate.BLANK, PaperTemplate.DOTTED, PaperTemplate.GRID)

    /** The paper a document of [type] starts with when created from a shortcut. Pure, for tests. */
    fun specFor(type: DocumentType, settings: AppSettings): PageSpec = when (type) {
        DocumentType.WHITEBOARD -> PageSpec(
            0f,
            0f,
            settings.defaultTemplate.takeIf { it in WhiteboardTemplates } ?: PaperTemplate.DOTTED,
            settings.defaultPaperColor,
        )
        else -> settings.defaultPageSpec()
    }

    suspend fun create(app: AppContainer, type: DocumentType): String {
        val settings = app.settings.settings.value
        val doc = app.library.createDocument(
            type = type,
            title = freeTitle(app, type),
            folderId = null,
            spec = specFor(type, settings),
            coverColor = DEFAULT_COVER_COLOR,
            scrollMode = if (type == DocumentType.WHITEBOARD) ScrollMode.VERTICAL else settings.defaultScrollMode,
        )
        return doc.id
    }

    /** The default title of a document of [type] that no other one has. */
    suspend fun freeTitle(app: AppContainer, type: DocumentType): String {
        val base = app.context.getString(if (type == DocumentType.WHITEBOARD) R.string.type_whiteboard else R.string.type_notebook)
        val taken = app.library.observeDocuments().first().map { it.title } + app.library.observeTrash().first().map { it.title }
        return LibraryLogic.nextTitle(base, taken)
    }

    /**
     * A page to go on writing at the end of notebook [docId]: a new one, or the last one when
     * nothing was ever written on it. Null when [docId] is no notebook of the library with pages.
     */
    suspend fun freshPage(app: AppContainer, docId: String): String? {
        val doc = app.library.getDocument(docId)
        if (doc == null || doc.trashedAt != null || doc.type == DocumentType.WHITEBOARD) return null
        // A page has a file from its first stroke on.
        val saved = app.pageStore.flushAll()
        val last = app.pages.getPageAt(docId, doc.pageCount - 1)
        if (saved && last != null && last.pdfAsset == null && app.files.pageFiles(docId, last.id).isEmpty()) return last.id
        return app.pages.addPage(docId).id
    }
}
