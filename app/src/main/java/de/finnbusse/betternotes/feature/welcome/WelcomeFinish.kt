package de.finnbusse.betternotes.feature.welcome

import android.util.Log
import androidx.compose.ui.graphics.toArgb
import com.materialkolor.hct.Hct
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.IntegrityEvent
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.data.newId
import de.finnbusse.betternotes.core.data.safety.SafetyFile
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.ElementJson
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperSize
import de.finnbusse.betternotes.core.model.ParagraphFormat
import de.finnbusse.betternotes.core.model.PenStyle
import de.finnbusse.betternotes.core.model.TextFont
import de.finnbusse.betternotes.core.model.TextPayload
import de.finnbusse.betternotes.core.ui.theme.BnPalette
import de.finnbusse.betternotes.core.ui.theme.colorSchemeOf
import de.finnbusse.betternotes.feature.editor.canvas.ViewStateJson
import de.finnbusse.betternotes.feature.editor.render.RichText
import de.finnbusse.betternotes.feature.editor.render.TextFonts
import de.finnbusse.betternotes.feature.library.QuickCreate
import de.finnbusse.betternotes.feature.library.components.NEUTRAL_COLOR
import de.finnbusse.betternotes.feature.paper.chosen
import de.finnbusse.betternotes.feature.paper.with
import de.finnbusse.betternotes.feature.welcome.ink.accentOfInk
import de.finnbusse.betternotes.feature.welcome.ink.inkOf
import de.finnbusse.betternotes.feature.welcome.setup.BookPaper
import de.finnbusse.betternotes.feature.welcome.setup.BookSize
import de.finnbusse.betternotes.feature.welcome.setup.BookTint
import de.finnbusse.betternotes.feature.welcome.setup.coverColors
import de.finnbusse.betternotes.feature.welcome.setup.inkOn
import de.finnbusse.betternotes.feature.welcome.setup.signatureWidthOf
import java.io.File
import java.io.IOException
import kotlin.math.abs
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

/** What somebody has said in the welcome, as it is written down at its end. [firstId] is the id of the notebook that everybody gets. */
@Serializable
internal class WelcomeAnswers(
    val firstId: String,
    val signed: List<SignedLine>,
    val usesPen: Boolean?,
    val thickness: Float,
    val notebooks: List<FirstNotebook>,
    val name: String = "",
) {
    constructor(firstId: String, state: WelcomeState) : this(firstId, state.signed.toList(), state.usesPen, state.thickness, state.notebooks.toList(), state.name.trim())

    /** Something would be lost if they were not written down. The rest of what was said is in the settings already. */
    val hasMore: Boolean get() = signed.isNotEmpty() || notebooks.isNotEmpty()
}

/**
 * Makes the notebooks of the welcome and notes that it is over. Whatever is there already stays as it is, so it may be done again
 * after the app has ended in the middle of it: until all of it is there the answers are kept in a file, and the next start goes on
 * with them ([goOn]). What cannot be made is said, and the app opens all the same.
 */
internal class WelcomeFinish(private val app: AppContainer) {
    /** There from the first look at the welcome until all of it is made. At its end the answers are written into it. */
    private val note by lazy { File(app.context.noBackupFilesDir, "welcome") }

    /** Somebody new sees the welcome: what is set from now on is set in it. */
    suspend fun begin() {
        attempt("note") { withContext(Dispatchers.IO) { note.createNewFile() } }
    }

    suspend fun hasBegun(): Boolean = withContext(Dispatchers.IO) { note.exists() }

    /** Everything one has chosen, and the signature on the first page of the first notebook. */
    suspend fun write(answers: WelcomeAnswers) = turn.withLock {
        val isKept = attempt("answers") { withContext(Dispatchers.IO) { SafetyFile.write(note, WelcomeAnswers.serializer(), answers) } } != null
        val settings = app.settings.loaded()
        val hasFirst = attempt("first notebook") {
            // It is called what stands on its label.
            make(answers.firstId, answers.name.ifBlank { app.context.getString(R.string.welcome_first_notebook) }, settings.cover(), settings.usualPaper(), settings)
            sign(answers, settings)
        } != null
        val made = answers.notebooks.zip(coverColors(answers.notebooks)).mapNotNull { (notebook, cover) ->
            attempt("notebook") { make(notebook.id, titleOf(notebook), cover, settings.paperFor(notebook), settings) }
        }
        // The library puts what was changed last in front: they lie in it as they were chosen, behind the first one.
        attempt("order") {
            val first = app.library.getDocument(answers.firstId)?.createdAt ?: return@attempt
            made.forEachIndexed { i, doc -> app.library.updateDocument(doc.copy(modifiedAt = first - i - 1)) }
        }
        val areThere = attempt("look") { (answers.notebooks.map { it.id } + answers.firstId).all { app.library.getDocument(it) != null } } == true
        if (!areThere) app.integrity.report(IntegrityEvent.NotebooksNotMade)
        // Neither made nor kept: then the next start asks again.
        val isWhole = hasFirst && areThere
        if (!isWhole && !isKept) return@withLock
        val isNoted = attempt("settings") { app.settings.update { it.afterWelcome(answers) } } != null
        if (isWhole && isNoted) withContext(Dispatchers.IO) { note.delete() }
    }

    /** Somebody has notebooks already and goes to fetch them: only what was chosen before that is made. */
    suspend fun leave(answers: WelcomeAnswers) {
        if (answers.hasMore) return write(answers)
        attempt("settings") {
            app.settings.update { it.copy(onboardingDone = true) }
            withContext(Dispatchers.IO) { note.delete() }
        }
    }

    /** Makes what an earlier process did not get to. */
    suspend fun goOn() {
        attempt("rest") { withContext(Dispatchers.IO) { SafetyFile.read(note, WelcomeAnswers.serializer()) }?.let { write(it) } }
    }

    /** Puts away the notebook of a tour that ended with its process. */
    suspend fun tidy() {
        attempt("trash") {
            val trials = trials().map { it.id }.filter { it != app.tour.docId }
            if (trials.isNotEmpty()) app.library.trashDocuments(trials)
        }
    }

    /**
     * A notebook to try things out in, for somebody who watches the tour once more. One that was left over is taken again if nothing
     * is in it; otherwise it goes into the trash, where the tour puts them.
     */
    suspend fun trialNotebook(): String = turn.withLock {
        val trials = trials()
        val empty = trials.firstOrNull { doc -> doc.pageCount == 1 && app.pages.getFirstPage(doc.id)?.let { app.files.pageFiles(doc.id, it.id).isEmpty() } == true }
        val used = trials.filter { it != empty }
        if (used.isNotEmpty()) attempt("trash") { app.library.trashDocuments(used.map { it.id }) }
        val settings = app.settings.loaded()
        val id = empty?.id ?: (TRIAL + newId())
        make(id, app.context.getString(R.string.tour_notebook), NEUTRAL_COLOR, settings.usualPaper(), settings)
        id
    }

    private suspend fun trials(): List<DocumentEntity> = app.library.observeDocuments().first().filter { it.id.startsWith(TRIAL) }

    /** The notebook [id], or null when it was there before. */
    private suspend fun make(id: String, title: String, cover: Int, paper: PageSpec, settings: AppSettings): DocumentEntity? {
        if (app.library.getDocument(id) != null) return null
        suspend fun on(spec: PageSpec) = app.library.createDocument(DocumentType.NOTEBOOK, title, null, spec, cover, settings.defaultScrollMode, id)
        return try {
            on(paper)
        } catch (e: IOException) {
            // Better on another paper than not at all.
            if (paper.own == null) throw e
            on(QuickCreate.specFor(DocumentType.NOTEBOOK, settings))
        }
    }

    /**
     * Writes the signature with the pen one has, where it was written and in the ink it was written in, on a page nobody has written on.
     * What was printed there belongs to it.
     */
    private suspend fun sign(answers: WelcomeAnswers, settings: AppSettings) {
        if (answers.signed.all { it.size == 0 }) return
        val page = app.pages.getFirstPage(answers.firstId) ?: return
        val tools = app.settings.toolState.value
        // A page of another format shows it as large as fits, at the same place.
        val scale = min(page.width / PaperSize.A4.width, page.height / PaperSize.A4.height)
        val shift = (page.width - PaperSize.A4.width * scale) / 2
        val isNew = app.pageStore.withPage(page.docId, page.id) { open ->
            if (NativeEngine.pageElementCount(open.handle, NativeEngine.KIND_STROKE) > 0) return@withPage false
            val changed = FloatArray(4)
            print(open.handle, scale, shift)
            val ink = settings.ink().let { inkOn(BookPaper(page.template, 0f, page.paperColor), BookTint(it, it)) }
            for (line in answers.signed) {
                if (line.size == 0) continue
                val stroke = NativeEngine.strokeBegin(
                    open.handle, tools.penStyle.brush, ink, signatureWidthOf(answers.thickness) * scale,
                    if (answers.usesPen == true) settings.pressureSensitivity else 0f,
                    if (tools.adaptInk) 0 else NativeEngine.STROKE_EXACT, System.currentTimeMillis(),
                )
                NativeEngine.strokeFeed(stroke, line.samples(scale, shift), line.size)
                NativeEngine.strokeEnd(stroke, changed)
            }
            app.pageStore.markChanged(open, 0)
            if (!app.pageStore.flush(page.id)) throw IOException("the signature could not be saved")
            true
        }
        if (!isNew) return
        // Where only a part of the page is seen it is this one.
        val heights = answers.signed.flatMap { line -> List(line.size) { line.points[it * 4 + 1] * scale } }
        val window = app.context.resources.configuration
        val (middle, zoom) = lookAt(heights.min(), heights.max(), page.width * window.screenHeightDp / window.screenWidthDp.coerceAtLeast(1))
        app.library.setViewState(page.docId, 0, ElementJson.encodeToString(ViewStateJson.serializer(), ViewStateJson(0, page.width / 2, middle, zoom, m = true)))
    }

    /** The words over the signature and the line under it, as text and ink like everything else on a page. */
    private fun print(page: Long, scale: Float, shift: Float) {
        TextFonts.install(app.context)
        val now = System.currentTimeMillis()
        val words = app.context.getString(R.string.welcome_book_owner)
        val left = BookSize.SIGN_LEFT * scale + shift
        val width = (BookSize.SIGN_RIGHT - BookSize.SIGN_LEFT) * scale
        val text = TextPayload(words, paragraphs = listOf(ParagraphFormat(0, words.length, align = 1)), fontSize = BookSize.OWNER_SIZE * scale, color = PRINT, font = TextFont.SERIF, padding = 0f)
        val layout = RichText.layout(RichText.toSpannable(text), text, width)
        NativeEngine.elementAdd(
            page, NativeEngine.KIND_TEXT, floatArrayOf(1f, 0f, 0f, 1f, left, BookSize.OWNER_LINE * scale - layout.getLineBaseline(0)), width, RichText.measuredHeight(layout, text),
            ElementJson.encodeToString(TextPayload.serializer(), text), now,
        )
        val line = NativeEngine.strokeBegin(page, NativeEngine.BRUSH_BALLPOINT, PRINT, 1.1f * scale, 0f, 0, now)
        val points = FloatArray(5 * 5) { i -> if (i % 5 == 0) left + width * (i / 5) / 4f else if (i % 5 == 1) BookSize.SIGN_LINE * scale else if (i % 5 == 2) .5f else if (i % 5 == 4) i * 4f else 0f }
        NativeEngine.strokeFeed(line, points, 5)
        NativeEngine.strokeEnd(line, FloatArray(4))
    }

    private suspend fun titleOf(notebook: FirstNotebook): String =
        notebook.subject?.let { app.context.getString(it.title) } ?: notebook.title.ifBlank { QuickCreate.freeTitle(app, DocumentType.NOTEBOOK) }

    private fun AppSettings.usualPaper(): PageSpec = QuickCreate.specFor(DocumentType.NOTEBOOK, this, app.ownPapers::has)

    private fun AppSettings.paperFor(notebook: FirstNotebook): PageSpec = notebook.subject?.pattern?.let { paper.with(it, board = false).chosen() } ?: usualPaper()

    /** The ink of the welcome, as it was on the notebook and on its first page. */
    private fun AppSettings.ink(): Int = inkOf(colorSchemeOf(app.context, dynamicColor, accent, dark = false).accentOfInk, dark = false).second.toArgb()

    /** The colour of the palette that comes closest to the ink. */
    private fun AppSettings.cover(): Int {
        val ink = Hct.fromInt(ink())
        return (0 until BnPalette.size).filter { it != NEUTRAL_COLOR }.minBy { i ->
            val away = abs(Hct.fromInt(BnPalette.tone(i, dark = false).accent.toArgb()).hue - ink.hue)
            min(away, 360 - away)
        }
    }

    private suspend fun <T> attempt(what: String, block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("BnWelcome", "$what not made: ${e.javaClass.simpleName}")
        null
    }

    private companion object {
        /** Of the process: the window may have been made anew meanwhile, or there are two. */
        val turn = Mutex()

        /** What the ids of notebooks begin with that are there for the tour only. */
        const val TRIAL = "tour-"

        /** What is printed is grey, and light on dark paper. */
        const val PRINT = 0xFF6B6A69.toInt()
    }
}

/**
 * How the first page is seen when it opens, in a window that shows [high] pt of it when it is as wide as the window: which height of it
 * lies in the middle, and how large it is. The signature between [top] and [bottom] is there as a whole, also a tall one in a window that
 * is wider than high, and below it are lines to go on writing on, as far as there is room.
 */
internal fun lookAt(top: Float, bottom: Float, high: Float): Pair<Float, Float> {
    val zoom = (high / (OVER_SIGNATURE + bottom - top + UNDER_SIGNATURE)).coerceIn(.4f, 1f)
    return min((top + bottom) / 2 + BELOW, top - OVER_SIGNATURE + high / zoom / 2) to zoom
}

/** So far below the signature lies the middle of what is seen (pt), if that leaves [OVER_SIGNATURE] over it; and what the bars take there. */
private const val BELOW = 70f
private const val OVER_SIGNATURE = 20f
private const val UNDER_SIGNATURE = 52f

/**
 * How the app is set once the welcome is over. The canvas need not say once more that it sees a pen; what a scribble does is still to be
 * said, by the tour or by the editor when it happens.
 */
private fun AppSettings.afterWelcome(answers: WelcomeAnswers): AppSettings = copy(stylusSeen = stylusSeen || answers.usesPen == true, onboardingDone = true)

/** What the engine takes: x, y, pressure, the tilt of the pen, ms. */
private fun SignedLine.samples(scale: Float, shift: Float): FloatArray {
    val out = FloatArray(size * 5)
    for (i in 0 until size) {
        out[i * 5] = points[i * 4] * scale + shift
        out[i * 5 + 1] = points[i * 4 + 1] * scale
        out[i * 5 + 2] = points[i * 4 + 2]
        out[i * 5 + 4] = points[i * 4 + 3]
    }
    return out
}

private val PenStyle.brush: Int
    get() = when (this) {
        PenStyle.FOUNTAIN -> NativeEngine.BRUSH_FOUNTAIN
        PenStyle.BALLPOINT -> NativeEngine.BRUSH_BALLPOINT
        PenStyle.FELT -> NativeEngine.BRUSH_FELT
        PenStyle.PENCIL -> NativeEngine.BRUSH_PENCIL
    }
