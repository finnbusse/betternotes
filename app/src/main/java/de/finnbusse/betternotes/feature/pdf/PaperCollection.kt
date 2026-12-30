package de.finnbusse.betternotes.feature.pdf

import android.graphics.Bitmap
import android.graphics.RectF
import android.net.Uri
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.DurableFiles
import de.finnbusse.betternotes.core.data.safety.SafetyFile
import de.finnbusse.betternotes.core.model.OwnPaper
import de.finnbusse.betternotes.core.model.OwnSheet
import de.finnbusse.betternotes.feature.settings.backup.hashOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException
import kotlin.math.roundToInt

/**
 * [OwnPapers] in the folder `DocumentFiles.papersDir`. The PDFs in it are the truth: one whose
 * note is gone or damaged is still there, under a general name. The id of a paper is the hash of
 * its file, so the same file is the same paper on every device.
 */
internal class PaperCollection(
    private val app: AppContainer,
    private val toolkit: PdfToolkit = NativePdfToolkit,
    private val pages: PdfPageSource = PdfRendererPageSource(app, toolkit, fileOf = { _, asset -> app.files.paperFile(OwnPaper.of(asset).orEmpty()) }),
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : OwnPapers {
    /** What the PDF does not say, and the sizes of its pages in pt, so that nobody has to read it for them. */
    @Serializable
    private data class Note(val name: String, val chosen: Int = 0, val addedAt: Long = 0, val pages: List<PdfPageSize> = emptyList())

    private val files get() = app.files
    private val intake = PdfIntake(app.context, toolkit, io)

    /** Papers that were taken out, as long as they can be put back. The name keeps the folder out of backups. */
    private val removed: File get() = File(files.papersDir, ".removed")

    private val _papers = MutableStateFlow<List<OwnPaper>>(emptyList())
    override val papers: StateFlow<List<OwnPaper>> get() = _papers

    private val lock = Mutex()

    /** The first look. Not before the library is whole: an interrupted restore may bring another collection. */
    private val firstLook = app.scope.launch {
        app.awaitLibrary()
        lock.withLock {
            withContext(io) {
                clearUp()
                look()
            }
        }
    }

    override fun has(id: String): Boolean = files.paperFile(id).isFile

    override suspend fun add(uri: Uri, onProgress: (Float) -> Unit): PaperResult {
        var copy: File? = null
        return try {
            val prepared = intake.prepare(uri) { onProgress(it / PdfIntake.PREPARED * COPIED) }
            copy = prepared.file
            val id = withContext(io) { hashOf(prepared.file) }.take(ID_LENGTH)
            change { place(id, prepared) }.also { onProgress(1f) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            PaperResult.Failed(PdfIntake.reasonOf(e))
        } finally {
            withContext(NonCancellable + io) { copy?.delete() }
        }
    }

    /** A paper that is there already gets its file again: that costs nothing and heals a damaged one. */
    private fun place(id: String, prepared: PdfIntake.Prepared): PaperResult.Added {
        val file = files.paperFile(id)
        if (!DurableFiles.makeDirectory(files.papersDir)) throw IOException("no folder for own papers")
        DurableFiles.sync(prepared.file)
        if (DurableFiles.rename(prepared.file, file)) DurableFiles.syncDirectory(files.papersDir) else DurableFiles.copy(prepared.file, file)
        _papers.value.firstOrNull { it.id == id }?.let { return PaperResult.Added(it, isNew = false) }
        val note = Note(
            name = DefaultPdfImporter.documentTitle(prepared.displayName, prepared.info.title),
            // Behind all others, even when the clock was put back.
            addedAt = maxOf(System.currentTimeMillis(), (_papers.value.lastOrNull()?.addedAt ?: 0) + 1),
            pages = prepared.info.pages,
        )
        try {
            write(id, note)
        } catch (e: IOException) {
            DurableFiles.delete(file)
            throw e
        }
        val paper = paper(id, note)
        _papers.value += paper
        return PaperResult.Added(paper, isNew = true)
    }

    override suspend fun picture(sheet: OwnSheet, widthPx: Int): Bitmap? {
        if (widthPx <= 0 || sheet.width <= 0f || sheet.height <= 0f) return null
        val width = widthPx.coerceAtMost(MAX_SIDE)
        val height = (width * sheet.height / sheet.width).roundToInt().coerceIn(1, MAX_SIDE)
        val picture = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        if (pages.render(COLLECTION, OwnPaper.asset(sheet.paper), sheet.page, RectF(0f, 0f, sheet.width, sheet.height), picture)) return picture
        picture.recycle()
        return null
    }

    override suspend fun choose(id: String, page: Int) = adjust(id) { if (page in it.sheets.indices) it.copy(chosen = page) else it }

    override suspend fun rename(id: String, name: String) = adjust(id) { it.copy(name = name.trim().ifEmpty { it.name }) }

    /** What cannot be written down is not shown either: after the next start it would be gone. */
    private suspend fun adjust(id: String, edit: (OwnPaper) -> OwnPaper) = change {
        val paper = _papers.value.firstOrNull { it.id == id } ?: return@change
        val next = edit(paper)
        if (next == paper) return@change
        try {
            write(id, Note(next.name, next.chosen, next.addedAt, next.sheets.map { PdfPageSize(it.width, it.height) }))
        } catch (e: IOException) {
            return@change
        }
        _papers.value = _papers.value.map { if (it.id == id) next else it }
    }

    override suspend fun remove(id: String): RemovedPaper? = change {
        val paper = _papers.value.firstOrNull { it.id == id } ?: return@change null
        if (!DurableFiles.makeDirectory(removed) || !move(id, files.papersDir, removed)) return@change null
        _papers.value -= paper
        var standard: OwnSheet? = null
        app.settings.update { settings ->
            val own = settings.paper.own?.takeIf { it.paper == id }
            standard = own
            if (own == null) settings else settings.withPaper(settings.paper.copy(own = null))
        }
        RemovedPaper(paper, standard)
    }

    override suspend fun putBack(removed: RemovedPaper) = change {
        val id = removed.paper.id
        if (_papers.value.any { it.id == id } || !move(id, this.removed, files.papersDir)) return@change
        _papers.value = (_papers.value + removed.paper).inOrder()
        val standard = removed.standard ?: return@change
        app.settings.update { if (it.paper.own == null) it.withPaper(it.paper.copy(own = standard)) else it }
    }

    override suspend fun forget(removed: RemovedPaper) = change {
        val id = removed.paper.id
        names(id).forEach { DurableFiles.delete(File(this.removed, it)) }
        // Not while it is in the collection again: its pictures may be on the way.
        if (!has(id)) pages.release(COLLECTION)
    }

    /** Must not wait for [firstLook]: a restore that is finished at the start opens the library only afterwards. */
    override suspend fun refresh() = lock.withLock { withContext(io) { look() } }

    // ---------------------------------------------------------------- files

    /** One change after the other, each as a whole, on the collection as it is. */
    private suspend fun <T> change(work: suspend () -> T): T {
        firstLook.join()
        return lock.withLock { withContext(NonCancellable + io) { work() } }
    }

    /** What an earlier process took out for good, and what it left when it ended in the middle of that. */
    private fun clearUp() {
        if (removed.exists()) DurableFiles.deleteTree(removed)
        files.papersDir.listFiles { file -> file.name.endsWith(".part") || (file.name.endsWith(NOTE) && !has(file.name.removeSuffix(NOTE))) }
            ?.forEach(DurableFiles::delete)
    }

    private fun look() {
        val ids = files.papersDir.list().orEmpty().filter { it.endsWith(PDF) }.map { it.removeSuffix(PDF) }.filter { OwnPaper.of(OwnPaper.asset(it)) == it }
        _papers.value = ids.mapNotNull(::read).inOrder()
    }

    private fun read(id: String): OwnPaper? {
        val note = SafetyFile.read(files.paperNote(id), Note.serializer())?.takeIf { it.pages.isNotEmpty() }
        if (note != null) return paper(id, note)
        val file = files.paperFile(id)
        val pages = try {
            intake.inspect(file).pages
        } catch (e: PdfIntake.Refused) {
            return null
        } catch (e: LinkageError) {
            return null
        }
        return paper(id, Note(app.context.getString(R.string.pdf_own_paper), addedAt = file.lastModified(), pages = pages))
    }

    private fun paper(id: String, note: Note) = OwnPaper(
        id = id,
        name = note.name,
        sheets = note.pages.mapIndexed { index, size -> OwnSheet(id, index, size.w, size.h) },
        chosen = note.chosen.coerceIn(note.pages.indices),
        addedAt = note.addedAt,
    )

    private fun write(id: String, note: Note) = SafetyFile.write(files.paperNote(id), Note.serializer(), note)

    /** Without its note a paper is still whole, so only the PDF counts. */
    private fun move(id: String, from: File, to: File): Boolean {
        val (pdf, note) = names(id)
        if (!DurableFiles.rename(File(from, pdf), File(to, pdf))) return false
        DurableFiles.rename(File(from, note), File(to, note))
        DurableFiles.syncDirectory(to)
        DurableFiles.syncDirectory(from)
        return true
    }

    private fun names(id: String): List<String> = listOf(files.paperFile(id).name, files.paperNote(id).name)

    private fun List<OwnPaper>.inOrder() = sortedWith(compareBy({ it.addedAt }, { it.id }))

    private companion object {
        const val PDF = ".pdf"
        const val NOTE = ".json"

        /** Hex digits of the hash: 128 bits, no two files of a user have the same. */
        const val ID_LENGTH = 32

        /** The part of the progress that is over when the file has been copied and read. */
        const val COPIED = 0.9f

        /** In place of a notebook, for [pages]. */
        const val COLLECTION = ""

        /** No picture of a sheet is larger than that, whatever its form. */
        const val MAX_SIDE = 4096
    }
}
