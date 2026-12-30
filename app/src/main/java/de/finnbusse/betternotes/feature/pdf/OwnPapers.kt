package de.finnbusse.betternotes.feature.pdf

import android.graphics.Bitmap
import android.net.Uri
import de.finnbusse.betternotes.core.model.OwnPaper
import de.finnbusse.betternotes.core.model.OwnSheet
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

sealed interface PaperResult {
    /** [isNew] is false when the collection had this very file already. */
    data class Added(val paper: OwnPaper, val isNew: Boolean) : PaperResult
    data class Failed(val reason: ImportFailure) : PaperResult
}

/** An own paper taken out of the collection, enough to put it back; [standard] when it was the paper of new notebooks. */
data class RemovedPaper(val paper: OwnPaper, val standard: OwnSheet? = null)

/**
 * The PDFs a user keeps as paper to write on (letter paper, other rulings). A notebook has its own
 * copy of what it uses ([OwnPaper.asset]), so nothing here can take a page its paper.
 */
interface OwnPapers {
    /** In the order they came. */
    val papers: StateFlow<List<OwnPaper>>

    /** Whether the collection has the paper [id], known from the start of the process on, before [papers] is read. */
    fun has(id: String): Boolean

    /** Takes the PDF at [uri] into the collection. The same file twice is one paper. */
    suspend fun add(uri: Uri, onProgress: (Float) -> Unit = {}): PaperResult

    /** [sheet] as a picture of this width; null when it cannot be read. The caller keeps it. */
    suspend fun picture(sheet: OwnSheet, widthPx: Int): Bitmap?

    /** Makes [page] the sheet that the paper [id] begins with. */
    suspend fun choose(id: String, page: Int)

    suspend fun rename(id: String, name: String)

    /** Takes the paper [id] out of the collection; notebooks keep theirs. Null when it is not there. */
    suspend fun remove(id: String): RemovedPaper?

    /** Undoes [remove]. */
    suspend fun putBack(removed: RemovedPaper)

    /** Nobody can ask for [removed] any more: its file goes. */
    suspend fun forget(removed: RemovedPaper)

    /** A restore has put another collection in the place of this one. */
    suspend fun refresh() = Unit
}

/** A collection that stays empty. */
internal object NoOwnPapers : OwnPapers {
    override val papers: StateFlow<List<OwnPaper>> = MutableStateFlow(emptyList())
    override fun has(id: String): Boolean = false
    override suspend fun add(uri: Uri, onProgress: (Float) -> Unit): PaperResult = PaperResult.Failed(ImportFailure.IO)
    override suspend fun picture(sheet: OwnSheet, widthPx: Int): Bitmap? = null
    override suspend fun choose(id: String, page: Int) = Unit
    override suspend fun rename(id: String, name: String) = Unit
    override suspend fun remove(id: String): RemovedPaper? = null
    override suspend fun putBack(removed: RemovedPaper) = Unit
    override suspend fun forget(removed: RemovedPaper) = Unit
}
