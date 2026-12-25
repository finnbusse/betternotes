package de.finnbusse.betternotes.feature.share

import android.net.Uri
import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.newId
import de.finnbusse.betternotes.feature.library.importing.FileFormat
import de.finnbusse.betternotes.feature.library.importing.ImagePdf
import de.finnbusse.betternotes.feature.library.importing.PickedFiles
import de.finnbusse.betternotes.feature.pdf.DefaultPdfImporter
import de.finnbusse.betternotes.feature.pdf.ImportFailure
import de.finnbusse.betternotes.feature.pdf.NativePdfToolkit
import de.finnbusse.betternotes.feature.pdf.PdfInfo
import de.finnbusse.betternotes.feature.pdf.PdfToolkit
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** What became of a shared file. */
internal sealed interface SharedFile {
    val name: String

    /**
     * It can go into a notebook: its pages show [pdf], [texts] is what is printed on them. A
     * [picture] is still there as it came, to be laid on a page.
     */
    class Pages(override val name: String, val pdf: File, val info: PdfInfo, val texts: List<String>, val picture: File?) : SharedFile

    /** It stays outside. [isPicture]: it is one, or was said to be. */
    class LeftOut(override val name: String, val reason: ImportFailure, val isPicture: Boolean) : SharedFile
}

/** How far a share is. */
internal sealed interface ShareStage {
    data object Choosing : ShareStage

    /** A place was chosen; the files are on their way there. */
    data object Working : ShareStage

    /** Nothing of it could be taken, and nothing was changed. */
    data class Failed(val why: SharedFile.LeftOut?) : ShareStage

    data class Done(val arrival: Arrival) : ShareStage
}

/**
 * Files another app has handed over, on their way into a notebook.
 *
 * They are copied into a folder of their own in the cache at once, since the permission to read
 * them ends with the activity, and made ready there: every file becomes a PDF that can go into a
 * notebook as it is, a photo upright on a page of its own. Nothing in the library changes before a
 * place was chosen, and then in one step ([ShareImport]).
 *
 * It belongs to the process, not to the activity, which finds it again by its [id]. In a new
 * process it goes on with the copies that are complete; whether its pages arrived before the old
 * one ended is told by the library, not by a note about it.
 *
 * Nothing the other app says about a file is believed: what it is decides its content, its name is
 * only shown and never part of a path, and copying ends before the storage is full. Main thread only.
 */
@Stable
internal class IncomingShare private constructor(
    private val app: AppContainer,
    val id: String,
    uris: List<Uri>,
    private val claimedType: String?,
    private val resumed: Boolean,
    private val toolkit: PdfToolkit,
) {
    /** How many files were shared; [MAX_FILES] of them at most are taken. */
    val offered: Int = uris.size
    private val uris: List<Uri> = uris.take(MAX_FILES)
    private val dir = File(folder(app), id)

    /** The names of those that are taken, as soon as they are known. */
    var names: List<String> by mutableStateOf(emptyList())
        private set

    /**
     * How many pictures there are if there is nothing else, otherwise 0. What the other app says
     * holds until they were looked at, and decides nothing but what is offered.
     */
    var pictures: Int by mutableStateOf(if (claimedType.isImage()) this.uris.size else 0)
        private set

    /** The files were looked at, or that takes so long that the sheet does not wait for it. */
    var isKnown: Boolean by mutableStateOf(false)
        private set
    var progress: Float by mutableFloatStateOf(0f)
        private set
    var stage: ShareStage by mutableStateOf(ShareStage.Choosing)
        private set

    private val looked = CompletableDeferred<Unit>()
    private lateinit var files: Deferred<List<SharedFile>>
    private var job: Job? = null

    /** The pages go into the library now: from here on it is too late to change one's mind. */
    private var isCommitted = false

    private fun start() {
        val others = live.keys - id
        files = app.scope.async(Dispatchers.Main.immediate) {
            if (resumed) {
                app.awaitLibrary()
                val arrival = try {
                    ShareImport.find(app, id)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Whether its pages are there already is not known, so they are not brought there again.
                    looked.complete(Unit)
                    fail(emptyList())
                    return@async emptyList()
                }
                if (arrival != null) {
                    isCommitted = true
                    stage = ShareStage.Done(arrival)
                    return@async emptyList()
                }
                withContext(Dispatchers.IO) { ShareImport.fetchBack(app, id, dir.apply { mkdirs() }) }
            }
            val all = try {
                takeAll(others)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                uris.map { SharedFile.LeftOut("", ImportFailure.IO, claimedType.isImage()) }
            }
            looked.complete(Unit)
            if (stage == ShareStage.Choosing && all.none { it is SharedFile.Pages }) fail(all)
            all
        }
        app.scope.launch(Dispatchers.Main.immediate) {
            withTimeoutOrNull(LOOK_MS) { looked.await() }
            isKnown = true
        }
    }

    /** Puts the files at [place]; the first answer counts. */
    fun choose(place: SharePlace) {
        if (stage != ShareStage.Choosing) return
        stage = ShareStage.Working
        job = app.scope.launch(Dispatchers.Main.immediate) {
            val all = files.await()
            // An earlier process had brought them there already.
            if (isCommitted) return@launch
            val whole = all.filterIsInstance<SharedFile.Pages>()
            // What was called a picture and is none cannot lie on a page.
            val (pages, pagesOnly) = if (place is SharePlace.On) whole.partition { it.picture != null } else whole to emptyList()
            val leftOut = all.filterIsInstance<SharedFile.LeftOut>() + pagesOnly.map { SharedFile.LeftOut(it.name, ImportFailure.UNREADABLE, isPicture = true) }
            if (pages.isEmpty()) return@launch fail(leftOut)
            app.awaitLibrary()
            isCommitted = true
            stage = try {
                val arrival = withContext(NonCancellable) { ShareImport.put(app, id, pages, place) }
                ShareStage.Done(arrival.copy(leftOut = leftOut))
            } catch (e: Exception) {
                isCommitted = false
                ShareStage.Failed(SharedFile.LeftOut(pages.first().name, ImportFailure.IO, pages.all { it.picture != null }))
            }
        }
    }

    private fun fail(all: List<SharedFile>) {
        stage = ShareStage.Failed(all.filterIsInstance<SharedFile.LeftOut>().firstOrNull())
    }

    /**
     * Nothing shall become of it: every trace of it goes. False when its pages are in the library
     * already, or just on their way there; then it ends as if nobody had asked.
     */
    fun discard(): Boolean {
        if (isCommitted) return false
        job?.cancel()
        files.cancel()
        end()
        return true
    }

    /** Its activity is gone for good: like [discard], and what has arrived already is not announced any more. */
    fun abandon() {
        if (!discard() && stage is ShareStage.Done && live[id] === this) end()
    }

    /** The files are where they belong. Pictures that are still to be laid on a page go once they are there. */
    fun handedOver(arrival: Arrival) {
        if (arrival.pictures.isEmpty()) end() else live.remove(id)
    }

    private fun end() {
        live.remove(id)
        app.scope.launch(Dispatchers.IO) {
            runCatching { files.join() }
            dir.deleteRecursively()
        }
    }

    // ------------------------------------------------------------------- files

    private suspend fun takeAll(others: Set<String>): List<SharedFile> = withContext(Dispatchers.IO) {
        sweep(app, keep = others + id)
        dir.mkdirs()
        dir.setLastModified(System.currentTimeMillis())
        val names = uris.map { cleanName(PickedFiles.nameOf(app.context, it)) }
        withContext(Dispatchers.Main.immediate) { this@IncomingShare.names = names }
        // All of them before anything is done with one: who knows how long they may be read.
        val copies = uris.mapIndexed { i, uri -> copy(uri, i).also { progress = COPIED * (i + 1) / uris.size } }
        val formats = copies.mapIndexed { i, file -> file?.let { formatOf(names[i], it) } }
        withContext(Dispatchers.Main.immediate) {
            val taken = formats.filter { it == FileFormat.PDF || it == FileFormat.IMAGE }
            pictures = if (taken.all { it == FileFormat.IMAGE }) taken.size else 0
            looked.complete(Unit)
        }
        val part = (1f - COPIED) / uris.size
        copies.mapIndexed { i, file ->
            currentCoroutineContext().ensureActive()
            when {
                file == null -> SharedFile.LeftOut(names[i], ImportFailure.IO, claimedType.isImage())
                formats[i] == FileFormat.PDF -> pages(names[i], file, picture = null) { progress = COPIED + part * (i + it) }
                formats[i] == FileFormat.IMAGE -> picture(names[i], file)
                else -> SharedFile.LeftOut(names[i], ImportFailure.UNREADABLE, claimedType.isImage())
            }.also { progress = COPIED + part * (i + 1) }
        }
    }

    /** The file at [uri] as number [index] of the folder; null when it cannot be read or there is no room for it. */
    private suspend fun copy(uri: Uri, index: Int): File? {
        val target = File(dir, "$index")
        if (target.isFile) return target
        val part = File(dir, "$index.part")
        return try {
            if (isPrivate(uri)) throw SecurityException("private file")
            PickedFiles.open(app.context, uri).use { source ->
                part.outputStream().use { sink ->
                    val buffer = ByteArray(64 * 1024)
                    var unchecked = ROOM_CHECK_BYTES
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        if (unchecked >= ROOM_CHECK_BYTES) {
                            // The ink that is written at the same time needs room as well.
                            if (dir.usableSpace < RESERVE_BYTES) throw IOException("storage is running out")
                            unchecked = 0
                        }
                        val read = source.read(buffer)
                        if (read < 0) break
                        sink.write(buffer, 0, read)
                        unchecked += read
                    }
                }
            }
            target.takeIf { part.renameTo(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Gone, not allowed, no room, or a provider that throws whatever it likes.
            null
        } finally {
            part.delete()
        }
    }

    /** A file of this app that another one names. Only what is shared from here lies among the exports. */
    private fun isPrivate(uri: Uri): Boolean =
        uri.authority?.substringAfterLast('@') == "${app.context.packageName}.files" && uri.pathSegments.firstOrNull() != "exports"

    private fun formatOf(name: String, file: File): FileFormat = try {
        PickedFiles.format(name) { file.inputStream() }
    } catch (e: Exception) {
        FileFormat.UNREADABLE
    }

    private suspend fun picture(name: String, file: File): SharedFile {
        val pdf = File(dir, "${file.name}.pdf")
        if (dir.usableSpace < RESERVE_BYTES) return SharedFile.LeftOut(name, ImportFailure.IO, isPicture = true)
        return if (ImagePdf.write(file, pdf, dir)) pages(name, pdf, file) {} else SharedFile.LeftOut(name, ImportFailure.UNREADABLE, isPicture = true)
    }

    private suspend fun pages(name: String, pdf: File, picture: File?, onProgress: (Float) -> Unit): SharedFile {
        fun leftOut(reason: ImportFailure) = SharedFile.LeftOut(name, reason, picture != null)
        val info = try {
            toolkit.inspect(pdf.absolutePath)
        } catch (e: Exception) {
            return leftOut(ImportFailure.UNREADABLE)
        }
        if (info.encrypted) return leftOut(ImportFailure.PASSWORD_PROTECTED)
        if (info.pageCount <= 0 || info.pages.size != info.pageCount) return leftOut(ImportFailure.UNREADABLE)
        val texts = ArrayList<String>()
        // Nothing is printed on a photo that could be read here.
        while (picture == null && texts.size < info.pageCount) {
            currentCoroutineContext().ensureActive()
            val from = texts.size
            val to = minOf(from + DefaultPdfImporter.TEXT_BATCH, info.pageCount)
            val batch = try {
                toolkit.extractText(pdf.absolutePath, from, to)
            } catch (e: Exception) {
                emptyList()
            }
            for (i in from until to) texts += batch.getOrNull(i - from).orEmpty()
            onProgress(to.toFloat() / info.pageCount)
        }
        return SharedFile.Pages(name, pdf, info, texts, picture)
    }

    companion object {
        /** More than a class set of worksheets; whoever shares a whole gallery did not mean to. */
        const val MAX_FILES = 30

        /** So long the sheet waits to know what was shared before it comes. */
        private const val LOOK_MS = 400L

        /** The part of the progress that copying takes. */
        private const val COPIED = 0.4f

        /** What stays free for the notes. */
        private const val RESERVE_BYTES = 100L shl 20
        private const val ROOM_CHECK_BYTES = 4 shl 20
        private const val KEPT_MS = 24L * 60 * 60 * 1000
        private const val MAX_NAME = 120

        /** The shares of this process that are not over yet. */
        private val live = HashMap<String, IncomingShare>()

        /** As if the process had ended: nobody knows of its shares any more, and their work stops where it is. */
        @VisibleForTesting
        internal fun forgetAll() {
            live.values.forEach {
                it.job?.cancel()
                it.files.cancel()
            }
            live.clear()
        }

        internal fun folder(app: AppContainer) = File(app.context.cacheDir, "shared")

        private fun String?.isImage() = this?.startsWith("image/") == true

        /** The share [id] that an activity takes up again, or a new one without it. */
        fun of(app: AppContainer, id: String?, uris: List<Uri>, claimedType: String?, toolkit: PdfToolkit = NativePdfToolkit): IncomingShare =
            live[id] ?: IncomingShare(app, id ?: newId(), uris, claimedType, resumed = id != null, toolkit).also {
                live[it.id] = it
                it.start()
            }

        /**
         * Removes what is left of shares nobody came back to: their process ended, and their sheet
         * was never opened again. Not those that are [keep]. Blocking.
         */
        fun sweep(app: AppContainer, keep: Set<String> = emptySet(), now: Long = System.currentTimeMillis()) {
            folder(app).listFiles()?.filter { it.name !in keep && now - it.lastModified() !in 0 until KEPT_MS }?.forEach { it.deleteRecursively() }
        }

        /** [name] as it can be shown and be a title: without anything that breaks, reverses or hides text. */
        fun cleanName(name: String): String = name
            .map { if (it.isWhitespace() || it.isISOControl()) ' ' else it }
            .filter { it.category != CharCategory.FORMAT }
            .joinToString("")
            .replace(Regex(" +"), " ")
            .trim()
            .let { if (it.length > MAX_NAME) it.take(MAX_NAME).trimEnd { last -> last.isWhitespace() || last.isHighSurrogate() } else it }
    }
}
