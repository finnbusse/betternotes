package de.finnbusse.betternotes.feature.share

import androidx.room.withTransaction
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.DurableFiles
import de.finnbusse.betternotes.core.data.db.CommitDurability
import de.finnbusse.betternotes.core.data.db.SearchKind
import de.finnbusse.betternotes.core.data.newId
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.editor.canvas.SharedPages
import de.finnbusse.betternotes.feature.editor.chrome.PageActions
import de.finnbusse.betternotes.feature.library.QuickCreate
import de.finnbusse.betternotes.feature.pdf.DefaultPdfImporter
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Where a share has arrived. */
internal data class Arrival(
    val docId: String,
    /** The new pages in their order, or the page [pictures] go on. */
    val pageIds: List<String>,
    /** The notebook was made for them. */
    val isNew: Boolean = false,
    /** Files that are still to be laid on that page. Only an editor can do that: it is a step that can be undone there. */
    val pictures: List<File> = emptyList(),
    val leftOut: List<SharedFile.LeftOut> = emptyList(),
)

/** Puts shared files into the library in one step: all of them are there, or nothing has changed. */
internal object ShareImport {
    /** The PDF of file [index] of the share [id]. By this name a share that is taken up again finds its pages. */
    private fun asset(id: String, index: Int) = "pdf-$id-$index.pdf"

    /** Where the share [id] has arrived already, or null. */
    suspend fun find(app: AppContainer, id: String): Arrival? {
        if (app.library.getDocument(id)?.trashedAt == null) {
            val made = app.pages.getPages(id)
            if (made.isNotEmpty()) return Arrival(id, made.map { it.id }, isNew = true)
        }
        val pages = app.db.safetyDao().getPageFileRefs().filter { it.pdfAsset?.startsWith("pdf-$id-") == true }
        val docId = pages.firstOrNull()?.docId ?: return null
        val ids = pages.mapTo(HashSet()) { it.id }
        return Arrival(docId, app.pages.getPages(docId).filter { it.id in ids }.map { it.id })
    }

    /**
     * Fetches files of the share [id] back into its folder [dir] that lie in a notebook without a
     * page that shows them: the app ended in the moment between the two. Only after [find]. Blocking.
     */
    fun fetchBack(app: AppContainer, id: String, dir: File) {
        val prefix = "pdf-$id-"
        app.files.docsRoot.listFiles().orEmpty().forEach { folder ->
            File(folder, "assets").listFiles { file -> file.name.startsWith(prefix) }.orEmpty().forEach { file ->
                val copy = File(dir, file.name.removePrefix(prefix).removeSuffix(".pdf"))
                // Of a picture there is still the one it was made from.
                if (copy.exists()) file.delete() else file.renameTo(copy)
            }
        }
    }

    /** Puts [files] of the share [id] at [place], in their order. Has to run to its end once it was begun. */
    suspend fun put(app: AppContainer, id: String, files: List<SharedFile.Pages>, place: SharePlace): Arrival = when (place) {
        is SharePlace.On -> {
            val page = app.pages.getPageAt(place.document.id, place.index) ?: throw IOException("the page is gone")
            Arrival(place.document.id, listOf(page.id), pictures = files.mapNotNull { it.picture })
        }
        is SharePlace.After -> into(app, id, files, place.document.id, place.position)
        SharePlace.NewNotebook -> newNotebook(app, id, files)
    }

    private suspend fun into(app: AppContainer, id: String, files: List<SharedFile.Pages>, docId: String, position: Int): Arrival {
        if (app.library.getDocument(docId) == null) throw IOException("the notebook is gone")
        val targets = files.indices.map { app.files.assetFile(docId, asset(id, it)) }
        return try {
            withContext(Dispatchers.IO) {
                files.zip(targets).forEach { (file, target) ->
                    move(file.pdf, target)
                    // On disk before the pages that show it.
                    DurableFiles.syncTree(target)
                }
            }
            app.db.withTransaction {
                if (app.library.getDocument(docId) == null) throw IOException("the notebook is gone")
                Arrival(docId, addPages(app, id, files, docId, position))
            }
        } catch (e: Exception) {
            // Only when no page shows them, now or after the next start.
            withContext(Dispatchers.IO) { if (CommitDurability.failedCommitIsGone(app.db)) targets.forEach { it.delete() } }
            throw e
        }
    }

    private suspend fun newNotebook(app: AppContainer, id: String, files: List<SharedFile.Pages>): Arrival {
        // The share gives the notebook its id, so that it is not made twice.
        val docId = id.takeIf { app.library.getDocument(it) == null && !app.files.peekDocDir(it).exists() } ?: newId()
        val sheet = files.firstOrNull { it.picture == null }
        // A camera calls its photos by numbers: nobody wants that on a notebook.
        val title = sheet?.let { DefaultPdfImporter.documentTitle(it.name, it.info.title) } ?: QuickCreate.freeTitle(app, DocumentType.NOTEBOOK)
        val first = files.first().info.pages.first()
        app.files.busy += docId
        withContext(Dispatchers.IO) {
            try {
                val assets = File(app.files.copyDir(docId), "assets").apply { mkdirs() }
                files.forEachIndexed { i, file -> move(file.pdf, File(assets, asset(id, i))) }
                app.files.finishCopy(docId)
            } catch (e: IOException) {
                app.files.dropCopy(docId)
                throw e
            }
        }
        return try {
            app.db.withTransaction {
                app.library.createDocument(DocumentType.PDF, title, spec = PageSpec(first.w, first.h, PaperTemplate.BLANK, DefaultPdfImporter.WHITE), id = docId)
                Arrival(docId, addPages(app, id, files, docId, 0), isNew = true)
            }
        } catch (e: Exception) {
            withContext(Dispatchers.IO) { if (CommitDurability.failedCommitIsGone(app.db) && app.library.getDocument(docId) == null) app.files.deleteDocument(docId) }
            throw e
        }
    }

    private suspend fun addPages(app: AppContainer, id: String, files: List<SharedFile.Pages>, docId: String, position: Int): List<String> {
        val ids = ArrayList<String>()
        var at = position
        files.forEachIndexed { i, file ->
            val created = app.pages.addPages(docId, at, DefaultPdfImporter.pdfPages(asset(id, i), file.info))
            created.zip(file.texts).forEach { (page, text) -> if (text.isNotBlank()) app.search.setPageText(docId, page.id, SearchKind.PDF, text) }
            at = created.last().position + 1
            ids += created.map { it.id }
        }
        return ids
    }

    private fun move(from: File, to: File) {
        if (from.renameTo(to)) return
        from.copyTo(to, overwrite = true)
        from.delete()
    }

    /** What [takeBack] did: how many pages stay because something is on them, and whether others could not go. */
    data class TakenBack(val written: Int, val stuck: Boolean)

    /**
     * Takes the pages of [arrival] out again, except those somebody has written on since. Like all
     * pages that are deleted they lie in the trash then.
     */
    suspend fun takeBack(app: AppContainer, arrival: Arrival): TakenBack {
        val there = app.pages.getPages(arrival.docId).map { it.id }.filter { it in arrival.pageIds }
        SharedPages.finishTyping(arrival.docId, there)
        val written = there.filterTo(HashSet()) { isWrittenOn(app, arrival.docId, it) }
        val blank = there - written
        if (blank.isEmpty()) return TakenBack(written.size, stuck = false)
        val untouched = blank.filterTo(HashSet()) { app.files.pageFiles(arrival.docId, it).isEmpty() }
        val deletion = PageActions(app, arrival.docId).delete(blank)
        // The pen does not wait: what was written in the moment in between brings its page back.
        val since = deletion.items.filter { it.id in untouched && it.pageFiles.isNotEmpty() }
        if (since.isNotEmpty()) app.pages.restorePages(deletion.copy(items = since))
        return TakenBack(written.size + since.size, deletion.kept.isNotEmpty())
    }

    /** Whether anything lies on the page over what is printed there. One that cannot be read counts as written on. */
    private suspend fun isWrittenOn(app: AppContainer, docId: String, pageId: String): Boolean = try {
        app.pageStore.withPage(docId, pageId, allowReadOnly = true) { NativeEngine.pageElementCount(it.handle, NativeEngine.KIND_ALL) > 0 }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        true
    }
}
