package de.finnbusse.betternotes.feature.library

import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.isImported
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.ScrollMode
import de.finnbusse.betternotes.feature.editor.render.PaperLimits
import de.finnbusse.betternotes.feature.library.create.DEFAULT_COVER_COLOR
import java.io.IOException
import kotlinx.coroutines.flow.first

/**
 * Creates a document without asking anything (launcher shortcuts): the next free default title,
 * the user's default paper, the library root. Returns the new document's id.
 */
object QuickCreate {
    /**
     * The paper a document of [type] starts with when nobody says otherwise: the user's own one if
     * it is there ([hasPaper], by its id), else the pattern they begin with.
     */
    fun specFor(type: DocumentType, settings: AppSettings, hasPaper: (String) -> Boolean = { false }): PageSpec =
        PaperLimits.fit(if (type == DocumentType.WHITEBOARD) settings.paper.board() else settings.paper.spec(hasPaper))

    suspend fun create(app: AppContainer, type: DocumentType): String {
        // What is stored, also while a rehearsal shows something else.
        val settings = app.settings.loaded()
        val title = freeTitle(app, type)
        suspend fun on(spec: PageSpec) = app.library.createDocument(
            type = type,
            title = title,
            folderId = null,
            spec = spec,
            coverColor = DEFAULT_COVER_COLOR,
            scrollMode = if (type == DocumentType.WHITEBOARD) ScrollMode.VERTICAL else settings.defaultScrollMode,
        ).id
        val spec = specFor(type, settings, app.ownPapers::has)
        return try {
            on(spec)
        } catch (e: IOException) {
            // Better on another paper than not at all.
            if (spec.own == null) throw e
            on(specFor(type, settings))
        }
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
        if (saved && last != null && !last.isImported && app.files.pageFiles(docId, last.id).isEmpty()) return last.id
        return app.pages.addPage(docId).id
    }
}
