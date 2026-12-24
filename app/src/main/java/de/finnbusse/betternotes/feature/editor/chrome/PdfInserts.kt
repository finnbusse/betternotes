package de.finnbusse.betternotes.feature.editor.chrome

import android.net.Uri
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.core.content.FileProvider
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.feature.pdf.ImportFailure
import de.finnbusse.betternotes.feature.pdf.ImportResult
import java.io.File
import java.util.WeakHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Puts PDF pages, picked or scanned, into notebooks. One for the whole process: a scan can be the
 * only copy of a sheet, so neither another tab nor a closed editor ends it, and what is asked for
 * while another import runs waits for its turn. Main thread only; get it with [of].
 */
@Stable
internal class PdfInserts private constructor(private val app: AppContainer) {
    /** An editor that shows how an insert went. */
    interface Listener {
        /** [count] pages are in the target's notebook, the first at index [first]. */
        fun inserted(target: InsertTarget, first: Int, count: Int)

        fun failed(reason: ImportFailure)
    }

    private class Request(val docId: String, var position: Int)

    private val requests = mutableStateListOf<Request>()
    private val listeners = ArrayList<Listener>()
    private val untold = ArrayList<ImportFailure>()
    private var last: Job? = null

    /** Progress of what the page overview adds at the end of a notebook, by notebook. */
    val progress = mutableStateMapOf<String, Float>()

    /** Why the last of those failed, by notebook, until the overview has shown it. */
    val failures = mutableStateMapOf<String, ImportFailure>()

    /** True while pages for [docId] are waiting or being inserted at a place in it. */
    fun isRunning(docId: String): Boolean = requests.any { it.docId == docId }

    /** From now on [listener] is told; first about failures nobody was there for. */
    fun listen(listener: Listener) {
        listeners += listener
        untold.toList().also { untold.clear() }.forEach(listener::failed)
    }

    fun unlisten(listener: Listener) {
        listeners -= listener
    }

    /**
     * Inserts the PDF at [uri] after the page [target] names. [askedBy] hears about it, or another
     * editor when that one is gone. The scanner's own PDF ([scanned]) is a temporary file: it goes
     * once its pages are in, or the user was told that they could not be.
     */
    fun insert(uri: Uri, target: InsertTarget, scanned: Boolean, askedBy: Listener) {
        val request = Request(target.docId, target.pageIndex + 1)
        requests += request
        inTurn { waitForTurn ->
            // The import never reads the app's private files by path: a scan the scanner left in
            // the cache is handed over through the app's own FileProvider instead.
            var scan: File? = null
            val source = if (!scanned) uri else withContext(Dispatchers.IO) {
                scanCacheFile(app.context, uri)?.let { file ->
                    val shared = shareableScan(app.context, file)
                    scan = shared ?: file
                    shared?.let { FileProvider.getUriForFile(app.context, app.context.packageName + ".files", it) }
                } ?: uri
            }
            waitForTurn()
            val first = request.position
            val result = try {
                app.pdfImporter.insertIntoDocument(request.docId, first, source)
            } finally {
                requests -= request
            }
            when (result) {
                is ImportResult.Success -> {
                    // What was asked for at the same place follows these pages.
                    requests.filter { it.docId == request.docId && it.position >= first }.forEach { it.position += result.pageCount }
                    listenerFor(askedBy)?.inserted(target, first, result.pageCount)
                }
                is ImportResult.Failed -> listenerFor(askedBy)?.failed(result.reason) ?: untold.add(result.reason)
            }
            scan?.let { discardScan(app, app.context, Uri.fromFile(it)) }
        }
    }

    /** Adds the pages of the PDF at [uri] to [docId] as its page [position] and the following ones (page overview). */
    fun add(docId: String, position: Int, uri: Uri) {
        inTurn { waitForTurn ->
            failures -= docId
            progress[docId] = 0f
            val result = try {
                waitForTurn()
                PageActions(app, docId).importPdf(position, uri) { progress[docId] = it }
            } finally {
                progress -= docId
            }
            if (result is ImportResult.Failed) failures[docId] = result.reason
        }
    }

    private fun listenerFor(askedBy: Listener): Listener? = askedBy.takeIf { it in listeners } ?: listeners.lastOrNull()

    private fun inTurn(block: suspend (waitForTurn: suspend () -> Unit) -> Unit) {
        val previous = last
        last = app.scope.launch(Dispatchers.Main.immediate) { block { previous?.join() } }
    }

    companion object {
        private val instances = WeakHashMap<AppContainer, PdfInserts>()

        /** The inserts of [app]'s process. */
        fun of(app: AppContainer): PdfInserts = synchronized(instances) { instances.getOrPut(app) { PdfInserts(app) } }
    }
}
