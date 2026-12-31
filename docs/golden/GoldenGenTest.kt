package de.finnbusse.betternotes

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.data.db.RecordingEntity
import de.finnbusse.betternotes.core.data.db.SearchKind
import de.finnbusse.betternotes.core.data.paper
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.BoxElement
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.ElementJson
import de.finnbusse.betternotes.core.model.ImagePayload
import de.finnbusse.betternotes.core.model.OwnPaper
import de.finnbusse.betternotes.core.model.PaperPattern
import de.finnbusse.betternotes.core.model.PaperStandards
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.TextPayload
import de.finnbusse.betternotes.core.model.ThemeMode
import de.finnbusse.betternotes.core.model.ToolState
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.core.model.TextFlow
import de.finnbusse.betternotes.feature.audio.AdtsAudio
import de.finnbusse.betternotes.feature.audio.AudioCore
import de.finnbusse.betternotes.feature.audio.AudioPlatform
import de.finnbusse.betternotes.feature.audio.RecorderEngine
import de.finnbusse.betternotes.feature.audio.recordingTitle
import de.finnbusse.betternotes.feature.pdf.DefaultPdfImporter
import de.finnbusse.betternotes.feature.pdf.ImportResult
import de.finnbusse.betternotes.feature.pdf.PaperResult
import de.finnbusse.betternotes.feature.settings.backup.BackupFiles
import de.finnbusse.betternotes.feature.settings.backup.BackupManager
import de.finnbusse.betternotes.feature.widget.WidgetSource
import de.finnbusse.betternotes.feature.widget.WidgetStore
import de.finnbusse.betternotes.testing.RealInk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

/**
 * Generator of a golden library (`docs/DATA-SAFETY.md`, "Golden libraries"). Not part of this
 * build: copy it to `app/src/test/java/de/finnbusse/betternotes/` of a worktree that has the
 * RELEASE checked out and run it there, so that the library, the backup archive and
 * `expected.json` are written by that release's own repositories, engine, importer and backup.
 * Output: `app/build/golden/` of that worktree.
 *
 * This is the generator as it ran for 1.6.0 (for 1.5.0 and 1.5.1 without `showsDebugging`, for 1.3.0 to 1.4.2 without the own paper and the
 * notebook "Geometrie", for 1.2.2 and 1.2.3 the notebook "Funktionen" with a
 * graph and its sliders was left out, for 1.2.1 also the widgets, for 1.2 also the
 * notebook "Chemie" with the ways back and
 * the `.aac` recordings were left out, for 1.1 also the dark notebook, the ink and text that keep
 * their colour and the moved pages, for 1.0 also the pencil strokes and the page text document).
 * Add content for whatever the release introduced, and keep the fields of `expected.json` in step
 * with `UpgradeTest.describe`.
 *
 * Since 1.2.1 there are two processes: the first one writes the library and is killed while there is
 * ink only in the log of a page. What it leaves on the disk is the golden library. The next start of
 * the same version finishes that page, makes the backup and says what it sees.
 */
@RunWith(AndroidJUnit4::class)
class GoldenGenTest {
    private val out = File("build/golden")

    private fun sha(file: File): String = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }

    /** A straight pen stroke that keeps its stored colour on every paper (since 1.2). */
    private fun exactLine(page: Long, argb: Int, x0: Float, y0: Float, x1: Float, y1: Float) {
        val points = FloatArray(24 * 5) { k ->
            val i = k / 5
            when (k % 5) { 0 -> x0 + (x1 - x0) * i / 23; 1 -> y0 + (y1 - y0) * i / 23; 2 -> 0.5f; 3 -> 0f; else -> i * 8f }
        }
        val stroke = NativeEngine.strokeBegin(page, NativeEngine.BRUSH_BALLPOINT, argb, 1.6f, 0f, NativeEngine.STROKE_EXACT, System.currentTimeMillis())
        NativeEngine.strokeAdd(stroke, points, 24, null, 0)
        NativeEngine.strokeEnd(stroke, FloatArray(4))
    }

    private fun pen(page: Long, y: Float, seed: Float = 0f) = RealInk.scribble(page, NativeEngine.BRUSH_BALLPOINT, 0xFF1F1F1F.toInt(), 1.4f, 60f, 360f, y, seed = seed)

    /** f(x) = a·x² − 2 and g(x) = b·x with their sliders right of the axes, as the formula keyboard writes them. */
    private fun graph(x: Float, y: Float, a: String) = """
        origin $x $y
        ticks 28.3465 28.3465
        units 1 1
        area ${x - 90.04f} ${y - 99.04f} ${x + 99.04f} ${y + 90.04f}
        let a $a
        let b -1
        axes ff1f1f1f 0.95
        graph ff1b4fd8 1.9 solid a*x^(2)-2
        graph ffc62828 1.9 solid b*x
        name ff1b4fd8 f a*x^(2)-2
        name ffc62828 g b*x
        slider ff1f1f1f 1.9 a -3 3 1 ${x + 220f} ${y - 60f}
        slider ff1f1f1f 1.9 b -3 3 1 ${x + 220f} ${y - 16f}
    """.trimIndent() + "\n"

    /** Every slider on a page and the graph it belongs to: `UpgradeTest.describeGraphs`. */
    private suspend fun describeGraphs(app: AppContainer, docId: String, pageId: String): JsonArray = app.pageStore.withPage(docId, pageId) { ep ->
        JsonArray(NativeEngine.plotKnobs(ep.handle).toList().chunked(11).map { knob ->
            buildJsonObject {
                put("knob", JsonArray(knob.map { JsonPrimitive(it.toString()) }))
                put("graph", NativeEngine.plotAt(ep.handle, knob[2], knob[3], 0f, FloatArray(11)))
            }
        })
    }

    /** A pen stroke along [corners], held still at its end: it becomes a figure, or the check fails. Returns its id. */
    private fun figure(page: Long, argb: Int, vararg corners: Float): Long {
        val points = corners.toList().chunked(2).zipWithNext().flatMap { (a, b) ->
            val n = (kotlin.math.hypot(b[0] - a[0], b[1] - a[1]) / 2).toInt()
            (0..n).map { floatArrayOf(a[0] + (b[0] - a[0]) * it / n, a[1] + (b[1] - a[1]) * it / n) }
        }
        val stroke = NativeEngine.strokeBegin(page, NativeEngine.BRUSH_BALLPOINT, argb, 1.6f, 1f, 0, System.currentTimeMillis())
        NativeEngine.strokeFeed(stroke, FloatArray(points.size * 5) { i -> when (i % 5) { 0 -> points[i / 5][0]; 1 -> points[i / 5][1]; 2 -> 0.5f; 3 -> 0f; else -> i / 5 * 4f } }, points.size)
        val shape = NativeEngine.strokeSnapShape(stroke, NativeEngine.SHAPE_MASK_ALL, 0.35f, null, NativeEngine.SNAP_CATCHES or NativeEngine.SNAP_ALWAYS)
        check(shape != NativeEngine.SHAPE_NONE) { "no figure" }
        return NativeEngine.strokeEnd(stroke, FloatArray(4))
    }

    /** A notebook with a line with bends, a triangle with a corner pulled afterwards, and an ellipse (since 1.5). Returns its only page. */
    private suspend fun geometry(app: AppContainer, folder: String): PageEntity {
        val notebook = app.library.createDocument(DocumentType.NOTEBOOK, "Geometrie", folder, coverColor = 2)
        val first = app.pages.getFirstPage(notebook.id)!!
        RealInk.fill(app, notebook.id, first.id) { page ->
            figure(page, 0xFF1F1F1F.toInt(), 80f, 120f, 180f, 200f, 300f, 130f, 420f, 220f)
            val triangle = figure(page, 0xFF1B4FD8.toInt(), 100f, 420f, 300f, 420f, 220f, 290f, 100f, 419f)
            val corners = NativeEngine.figureState(page, triangle)!!
            check(corners[3] == 3f) { corners.toList().toString() }
            val pull = NativeEngine.figureBegin(page, triangle, 1, corners[7], corners[8], 0.35f, null, NativeEngine.SNAP_CATCHES)
            NativeEngine.figureMove(pull, corners[7] + 57f, corners[8] + 23f, Float.NaN)
            check(NativeEngine.figureEnd(pull, FloatArray(4)))
            RealInk.shape(page, NativeEngine.SHAPE_ELLIPSE, 0xFFC62828.toInt(), 1.6f, 120f, 500f, 360f, 640f)
        }
        return first
    }

    /** Every figure on [page] as geometry, in the order of its ink: `UpgradeTest.describeFigures`. */
    private suspend fun describeFigures(app: AppContainer, page: PageEntity): JsonObject = app.pageStore.withPage(page.docId, page.id) { ep ->
        NativeEngine.selectAll(ep.handle, NativeEngine.KIND_STROKE, FloatArray(4))
        val states = NativeEngine.selectionIds(ep.handle).sorted().mapNotNull { NativeEngine.figureState(ep.handle, it) }
        NativeEngine.selectionClear(ep.handle, FloatArray(4))
        check(states.size == 3) { "${states.size} figures" }
        buildJsonObject {
            put("docId", page.docId); put("pageId", page.id)
            put("states", JsonArray(states.map { state -> JsonArray(state.map { JsonPrimitive(it.toString()) }) }))
        }
    }

    /** [pdf] in the collection under a name and with a sheet the user chose, kept for new notebooks, and a notebook written on it (since 1.5). */
    private suspend fun ownPaper(app: AppContainer, pdf: File, folder: String): OwnPaper {
        val letter = File(pdf.parentFile, "Papier.pdf").also { pdf.copyTo(it, overwrite = true) }
        val paper = (app.ownPapers.add(Uri.fromFile(letter)) as PaperResult.Added).paper
        app.ownPapers.rename(paper.id, "Briefpapier")
        app.ownPapers.choose(paper.id, 1)
        val sheet = paper.sheets[1]
        app.settings.update {
            it.withPaper(PaperStandards(PaperPattern.SQUARED, margin = false, distances = mapOf(PaperPattern.SQUARED.name to 20f), dark = true, own = sheet))
        }
        val notebook = app.library.createDocument(DocumentType.NOTEBOOK, "Auf eigenem Papier", folder, spec = sheet.spec(), coverColor = 7)
        app.pages.addPage(notebook.id)
        RealInk.fill(app, notebook.id, app.pages.getFirstPage(notebook.id)!!.id) { page -> for (i in 0 until 3) pen(page, 120f + 30f * i, seed = 17f * i) }
        return app.ownPapers.papers.value.single()
    }

    private suspend fun describePaper(app: AppContainer, own: OwnPaper): JsonObject = buildJsonObject {
        put("standards", Json { encodeDefaults = true }.encodeToJsonElement(PaperStandards.serializer(), app.settings.loaded().paper))
        put("own", buildJsonObject { put("id", own.id); put("name", own.name); put("chosen", own.chosen); put("sheets", own.sheets.size); put("addedAt", own.addedAt) })
    }

    private fun image(page: Long, asset: String, x: Float, y: Float) = NativeEngine.elementAdd(
        page, NativeEngine.KIND_IMAGE, floatArrayOf(1f, 0f, 0f, 1f, x, y), 120f, 90f,
        ElementJson.encodeToString(ImagePayload.serializer(), ImagePayload(asset = asset)), System.currentTimeMillis(),
    )

    /** Everything of the tablet a recording needs. The microphone hears [frames] AAC frames, small ones with a header each, as the system writes them. */
    private class Lesson(private val context: Context, private val frames: Int, private val tone: Int) : AudioPlatform {
        private fun sound(): ByteArray {
            val length = 24
            val frame = ByteArray(length) { (it * tone).toByte() }
            val header = intArrayOf(0xFF, 0xF1, 1 shl 6 or (4 shl 2), 1 shl 6 or (length shr 11), length shr 3 and 0xFF, (length and 7 shl 5) or 0x1F, 0xFC)
            header.forEachIndexed { i, b -> frame[i] = b.toByte() }
            return ByteArray(length * frames) { frame[it % length] }
        }

        override fun createRecorder(onError: () -> Unit) = object : RecorderEngine {
            override fun start(file: File) = file.writeBytes(sound())
            override fun maxAmplitude() = 0
            override fun stop() = Unit
            override fun release() = Unit
        }

        override fun hasMicPermission() = true
        override suspend fun openPlayer(file: File, onCompleted: () -> Unit, onError: () -> Unit) = throw IOException()
        override fun probeDurationMs(file: File) = AdtsAudio.durationMs(file)
        override fun requestFocus(onLoss: () -> Unit) = true
        override fun abandonFocus() = Unit
        override fun registerNoisy(onNoisy: () -> Unit) = Unit
        override fun unregisterNoisy() = Unit
        override fun startForegroundService() = Unit
        override fun stopForegroundService() = Unit
        override fun defaultTitle(index: Int, startedAt: Long) = recordingTitle(context, index, startedAt)
        override fun wallClockMs() = System.currentTimeMillis()
        override fun monotonicMs() = System.nanoTime() / 1_000_000
    }

    /** Records and stops, as the audio bar does; returns the id of the recording. */
    private suspend fun record(app: AppContainer, docId: String, pageId: String, frames: Int, tone: Int): String {
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val before = app.db.recordingDao().getForDocument(docId).map { it.id }.toSet()
        val core = AudioCore(app.files, app.db.recordingDao(), Lesson(app.context, frames, tone), scope, Dispatchers.IO)
        check(core.startRecording(docId, pageId))
        delay(200)
        core.stopRecording()
        core.unfinished.first { it.isEmpty() }
        scope.cancel()
        val made = app.db.recordingDao().getForDocument(docId).single { it.id !in before }
        check(made.durationMs == frames * 1024 * 1000L / 44_100 && made.fileName.endsWith(AdtsAudio.EXTENSION)) { "$made" }
        return made.id
    }

    /** Runs [block] on what the page file [file] holds by itself, without the files that belong to it. */
    private fun <T> readAlone(file: File, block: (Long) -> T): T {
        val copy = File.createTempFile("look", ".bnp").also { file.copyTo(it, overwrite = true) }
        val handle = NativeEngine.pageOpen(copy.path)
        try {
            return block(handle)
        } finally {
            NativeEngine.pageClose(handle)
            copy.delete()
        }
    }

    private fun texts(handle: Long): List<BoxElement> =
        ElementJson.decodeFromString(ListSerializer(BoxElement.serializer()), NativeEngine.elementsJson(handle, NativeEngine.KIND_TEXT))

    private fun textsIn(handle: Long) = JsonArray(texts(handle).map { JsonPrimitive(ElementJson.decodeFromString(TextPayload.serializer(), it.payload).text) })

    /** A page as [app] sees it: `UpgradeTest.describePage`. */
    private suspend fun describePage(app: AppContainer, page: PageEntity): JsonObject = buildJsonObject {
        put("id", page.id); put("position", page.position); put("width", page.width); put("height", page.height)
        put("template", page.template.name); put("paperColor", page.paperColor); put("spacing", page.spacing)
        put("pdfAsset", page.pdfAsset); put("pdfPageIndex", page.pdfPageIndex); put("bookmarked", page.bookmarked)
        app.pageStore.withPage(page.docId, page.id) { ep ->
            put("strokes", NativeEngine.pageElementCount(ep.handle, NativeEngine.KIND_STROKE))
            put("highlights", NativeEngine.pageElementCount(ep.handle, NativeEngine.KIND_HIGHLIGHT))
            put("images", NativeEngine.pageElementCount(ep.handle, NativeEngine.KIND_IMAGE))
            put("textBoxes", NativeEngine.pageElementCount(ep.handle, NativeEngine.KIND_TEXT))
            val bounds = FloatArray(4)
            val has = NativeEngine.pageContentBounds(ep.handle, bounds)
            put("bounds", JsonArray((if (has) bounds.toList() else emptyList()).map(::JsonPrimitive)))
            put("texts", textsIn(ep.handle))
            put("textPayloads", JsonArray(texts(ep.handle).map { JsonPrimitive(it.payload) }))
            NativeEngine.selectAll(ep.handle, NativeEngine.KIND_STROKE, FloatArray(4))
            put("inkAdaption", NativeEngine.selectionInk(ep.handle))
            NativeEngine.selectionClear(ep.handle, FloatArray(4))
        }
        put("fileSha256", app.files.pageFile(page.docId, page.id).takeIf { it.isFile }?.let(::sha))
        put("searchText", app.search.getPageText(page.id, SearchKind.TEXT))
        put("searchInk", app.search.getPageText(page.id, SearchKind.HANDWRITING))
        put("searchPdf", app.search.getPageText(page.id, SearchKind.PDF))
    }

    private fun describeRecording(r: RecordingEntity) = buildJsonObject {
        put("id", r.id); put("pageId", r.pageId); put("title", r.title); put("fileName", r.fileName)
        put("startedAt", r.startedAt); put("durationMs", r.durationMs); put("sizeBytes", r.sizeBytes)
    }

    @Test
    fun generate() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val started = context as BetterNotesApp
        val app = started.container
        // What the app does by itself in its first seconds is over before there is a library.
        started.startUp.join()
        // Since 1.2.2 its last step waits until somebody looks at the app, and here nobody ever does. The
        // steps before it are done here: only then does the app trust the library enough to describe it.
        started.quietly.cancelAndJoin()
        app.librarySafety.afterStart(settle = 0)
        out.deleteRecursively()
        out.mkdirs()

        // ---- settings
        app.settings.update {
            it.copy(
                themeMode = ThemeMode.DARK, displayName = "Golden", handwritingLanguage = "en-US", keepScreenOn = true,
                onboardingDone = true, pressureSensitivity = 0.4f, fingerDrawing = true, stylusSeen = true, adaptInk = false,
                showsDebugging = true,
            )
        }
        app.settings.updateToolState { it.copy(active = Tool.HIGHLIGHTER, adaptInk = false) }

        // ---- folders and tags
        val uni = app.library.createFolder("Uni", colorIndex = 3)
        val mathe = app.library.createFolder("Mathe", parentId = uni.id, colorIndex = 1)
        val klausur = app.library.createTag("Klausur", 2)
        val wichtig = app.library.createTag("Wichtig", 5)

        // ---- notebook with ink, text boxes and an image
        val notebook = app.library.createDocument(DocumentType.NOTEBOOK, "Analysis II", mathe.id, coverColor = 5)
        app.library.setFavorite(notebook.id, true)
        app.library.setDocumentTags(notebook.id, listOf(klausur.id, wichtig.id))
        val nb1 = app.pages.getFirstPage(notebook.id)!!
        val nb2 = app.pages.addPage(notebook.id)
        app.pages.setBookmarked(nb2.id, true)
        val png = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0x0D, 0x49, 0x48, 0x44, 0x52, 0, 0, 0, 1, 0, 0, 0, 1, 8, 6, 0, 0, 0,
            0x1F, 0x15, 0xC4.toByte(), 0x89.toByte(), 0, 0, 0, 0x0D, 0x49, 0x44, 0x41, 0x54, 0x78, 0x9C.toByte(), 0x63, 0xF8.toByte(), 0xCF.toByte(),
            0xC0.toByte(), 0xF0.toByte(), 0x1F, 0, 0x05, 0x00, 0x01, 0xFF.toByte(), 0x89.toByte(), 0x99.toByte(), 0x3D, 0x1D, 0, 0, 0, 0,
            0x49, 0x45, 0x4E, 0x44, 0xAE.toByte(), 0x42, 0x60, 0x82.toByte(),
        )
        app.files.assetFile(notebook.id, "scan.png").writeBytes(png)
        RealInk.fill(app, notebook.id, nb1.id) { page ->
            RealInk.text(page, 56f, 34f, 460f, 40f, TextPayload(text = "Thermodynamik Vorlesung 4", fontSize = 22f))
            RealInk.scribble(page, NativeEngine.BRUSH_FOUNTAIN, 0xFF1B2A4A.toInt(), 1.8f, 60f, 330f, 108f)
            RealInk.scribble(page, NativeEngine.BRUSH_BALLPOINT, 0xFF1F1F1F.toInt(), 1.2f, 60f, 400f, 146f, seed = 40f)
            RealInk.scribble(page, NativeEngine.BRUSH_FELT, 0xFFD9483B.toInt(), 2.4f, 60f, 260f, 184f, seed = 90f)
            RealInk.scribble(page, NativeEngine.BRUSH_PENCIL, 0xFF3A3A3C.toInt(), 1.4f, 290f, 520f, 184f, seed = 23f)
            RealInk.scribble(page, NativeEngine.BRUSH_PENCIL, 0xFFC62828.toInt(), 2.2f, 60f, 300f, 420f, seed = 5f, tilt = 1.2f)
            RealInk.text(page, 56f, 214f, 300f, 30f, TextPayload(text = "Erster Hauptsatz: ΔU = Q − W", fontSize = 16f))
            RealInk.line(page, NativeEngine.BRUSH_HIGHLIGHTER, 0xFFFFE14D.toInt(), 14f, 62f, 230f, 228f, 230f)
            RealInk.shape(page, NativeEngine.SHAPE_RECTANGLE, 0xFF1B4FD8.toInt(), 1.6f, 380f, 210f, 530f, 320f)
            RealInk.shape(page, NativeEngine.SHAPE_ARROW, 0xFF1F1F1F.toInt(), 1.4f, 260f, 290f, 370f, 265f)
            NativeEngine.elementAdd(
                page, NativeEngine.KIND_IMAGE, floatArrayOf(1f, 0f, 0f, 1f, 400f, 500f), 120f, 90f,
                ElementJson.encodeToString(ImagePayload.serializer(), ImagePayload(asset = "scan.png")), System.currentTimeMillis(),
            )
        }
        RealInk.fill(app, notebook.id, nb2.id) { page ->
            RealInk.text(page, 60f, 60f, 300f, 30f, TextPayload(text = "Zweite Seite mit Entropie", fontSize = 16f))
            for (i in 0 until 6) RealInk.scribble(page, NativeEngine.BRUSH_BALLPOINT, 0xFF1B4FD8.toInt(), 1.2f, 60f, 420f, 140f + 40f * i, seed = 11f * i)
        }
        app.search.setPageText(notebook.id, nb1.id, SearchKind.HANDWRITING, "Die Ableitung von Sinus ist Kosinus")
        app.library.setViewState(notebook.id, 1, null)
        app.library.openTab(notebook.id)

        // ---- recording entry with its file
        val audio = ByteArray(1536) { (it * 31 % 251).toByte() }
        app.files.audioFile(notebook.id, "rec-golden.m4a").writeBytes(audio)
        app.db.recordingDao().upsert(
            RecordingEntity("rec-golden", notebook.id, nb1.id, "Vorlesung 4", "rec-golden.m4a", 1_760_000_000_000, 61_000, audio.size.toLong()),
        )

        // ---- whiteboard
        val board = app.library.createDocument(DocumentType.WHITEBOARD, "Ideen")
        app.library.setDocumentTags(board.id, listOf(wichtig.id))
        val boardPage = app.pages.getFirstPage(board.id)!!
        RealInk.fill(app, board.id, boardPage.id) { page ->
            RealInk.scribble(page, NativeEngine.BRUSH_FELT, 0xFF1E8E5A.toInt(), 3f, -900f, -500f, -300f)
            RealInk.scribble(page, NativeEngine.BRUSH_FOUNTAIN, 0xFF1F1F1F.toInt(), 1.8f, 2400f, 2900f, 1800f, seed = 3f)
            RealInk.shape(page, NativeEngine.SHAPE_ELLIPSE, 0xFF8A4FD3.toInt(), 2f, 100f, 100f, 400f, 300f)
            RealInk.text(page, 120f, 160f, 220f, 60f, TextPayload(text = "Projektidee Wetterstation", fontSize = 18f, background = 0xFFFFF3B0.toInt(), cornerRadius = 8f))
        }

        // ---- imported PDF with annotations
        val pdf = File(java.nio.file.Files.createTempDirectory("bn-golden").toFile(), "Skript Mathe.pdf")
        GoldenGenTest::class.java.classLoader!!.getResourceAsStream("pdf/fixture.pdf")!!.use { input -> pdf.outputStream().use { input.copyTo(it) } }
        val imported = DefaultPdfImporter(app).importAsDocument(Uri.fromFile(pdf), uni.id) as ImportResult.Success
        val pdfPages = app.pages.getPages(imported.docId)
        RealInk.fill(app, imported.docId, pdfPages[0].id) { page ->
            RealInk.line(page, NativeEngine.BRUSH_HIGHLIGHTER, 0xFF7CE38B.toInt(), 16f, 80f, 120f, 380f, 120f)
            RealInk.scribble(page, NativeEngine.BRUSH_BALLPOINT, 0xFFD9483B.toInt(), 1.4f, 80f, 300f, 220f)
        }
        RealInk.fill(app, imported.docId, pdfPages[2].id) { page ->
            RealInk.text(page, 30f, 40f, 200f, 30f, TextPayload(text = "Randnotiz zur Kurve", fontSize = 12f))
        }

        // ---- a document in the trash
        val old = app.library.createDocument(DocumentType.NOTEBOOK, "Alte Mitschrift", uni.id, coverColor = 2)
        val oldPage = app.pages.getFirstPage(old.id)!!
        RealInk.fill(app, old.id, oldPage.id) { page ->
            RealInk.scribble(page, NativeEngine.BRUSH_FOUNTAIN, 0xFF1F1F1F.toInt(), 1.6f, 60f, 300f, 120f)
            RealInk.text(page, 60f, 160f, 240f, 30f, TextPayload(text = "Verworfene Notiz", fontSize = 14f))
        }
        // Found by a search while it was still in the library: nothing in the trash is indexed.
        app.indexer.start()
        app.indexer.catchUp()
        app.library.trashDocuments(listOf(old.id))

        // ---- page text running over two pages
        val essay = app.library.createDocument(DocumentType.NOTEBOOK, "Aufsatz", uni.id, coverColor = 7)
        val e1 = app.pages.getFirstPage(essay.id)!!
        val e2 = app.pages.addPage(essay.id)
        RealInk.fill(app, essay.id, e1.id) { page ->
            RealInk.text(page, 56f, 76.5f, 483f, 714f, TextPayload(text = "Der Fluss beginnt auf der ersten Seite und läuft", fontSize = 15f, padding = 0f, flow = TextFlow(story = "story-golden", pitch = 25.5f)))
            RealInk.scribble(page, NativeEngine.BRUSH_PENCIL, 0xFF3A3A3C.toInt(), 1.4f, 60f, 300f, 800f, seed = 2f)
        }
        RealInk.fill(app, essay.id, e2.id) { page ->
            RealInk.text(page, 56f, 76.5f, 483f, 714f, TextPayload(text = "auf der zweiten Seite weiter bis zum Schluss.", fontSize = 15f, padding = 0f, flow = TextFlow(story = "story-golden", pitch = 25.5f, joined = true, ownsPage = true)))
        }

        // ---- dark paper: ink that adapts, ink and text that keep their colour, a stroke cut by the eraser
        val night = app.library.createDocument(DocumentType.NOTEBOOK, "Nachtheft", mathe.id, coverColor = 1)
        val n1 = app.pages.getFirstPage(night.id)!!
        app.pages.updatePaper(listOf(n1.id), night.id) { it.paper().copy(template = PaperTemplate.GRID, paperColor = 0xFF1E1F22.toInt()) }
        app.files.assetFile(night.id, "weiss.png").writeBytes(png)
        RealInk.fill(app, night.id, n1.id) { page ->
            RealInk.scribble(page, NativeEngine.BRUSH_BALLPOINT, 0xFF1F1F1F.toInt(), 1.4f, 60f, 400f, 100f)
            exactLine(page, 0xFF1F1F1F.toInt(), 60f, 150f, 400f, 150f)
            exactLine(page, 0xFFFFFFFF.toInt(), 60f, 180f, 400f, 180f)
            RealInk.text(page, 60f, 210f, 300f, 30f, TextPayload(text = "Passt sich dem Papier an", fontSize = 14f))
            RealInk.text(page, 60f, 250f, 300f, 30f, TextPayload(text = "Bleibt immer Schwarz", fontSize = 14f, exactColor = true))
            RealInk.line(page, NativeEngine.BRUSH_FELT, 0xFFD9483B.toInt(), 3f, 60f, 320f, 400f, 320f)
            val erase = NativeEngine.eraseBegin(page, NativeEngine.ERASE_PIXEL, 8f, NativeEngine.KIND_STROKE or NativeEngine.KIND_HIGHLIGHT)
            check(NativeEngine.eraseMove(erase, floatArrayOf(230f, 300f, 230f, 320f, 230f, 340f), 3, FloatArray(4)))
            check(NativeEngine.eraseEnd(erase))
            NativeEngine.elementAdd(
                page, NativeEngine.KIND_IMAGE, floatArrayOf(1f, 0f, 0f, 1f, 60f, 380f), 200f, 150f,
                ElementJson.encodeToString(ImagePayload.serializer(), ImagePayload(asset = "weiss.png")), System.currentTimeMillis(),
            )
            RealInk.scribble(page, NativeEngine.BRUSH_FOUNTAIN, 0xFF1F1F1F.toInt(), 1.8f, 40f, 320f, 450f, seed = 9f)
        }

        // ---- pages that came from another notebook, one moved and one copied, with their image
        val source = app.library.createDocument(DocumentType.NOTEBOOK, "Quelle", uni.id, coverColor = 4)
        val s1 = app.pages.getFirstPage(source.id)!!
        val s2 = app.pages.addPage(source.id)
        app.files.assetFile(source.id, "skizze.png").writeBytes(png)
        for ((page, text) in listOf(s1 to "Kopierte Seite Magnetfeld", s2 to "Verschobene Seite Kondensator")) {
            RealInk.fill(app, source.id, page.id) { p ->
                RealInk.text(p, 60f, 60f, 300f, 30f, TextPayload(text = text, fontSize = 16f))
                RealInk.scribble(p, NativeEngine.BRUSH_BALLPOINT, 0xFF1B4FD8.toInt(), 1.2f, 60f, 420f, 140f)
                NativeEngine.elementAdd(
                    p, NativeEngine.KIND_IMAGE, floatArrayOf(1f, 0f, 0f, 1f, 60f, 200f), 120f, 90f,
                    ElementJson.encodeToString(ImagePayload.serializer(), ImagePayload(asset = "skizze.png")), System.currentTimeMillis(),
                )
            }
        }
        app.pages.transferPages(source.id, listOf(s1.id), night.id, move = false)
        app.pages.transferPages(source.id, listOf(s2.id), night.id, move = true)

        // ---- a graph with two sliders, and one whose slider was pulled after it was ink (since 1.3)
        val graphs = app.library.createDocument(DocumentType.NOTEBOOK, "Funktionen", mathe.id, coverColor = 3)
        val g1 = app.pages.getFirstPage(graphs.id)!!
        RealInk.fill(app, graphs.id, g1.id) { page ->
            RealInk.text(page, 60f, 60f, 300f, 30f, TextPayload(text = "Parabel und Gerade", fontSize = 16f))
            check(NativeEngine.plotCommit(page, graph(200f, 260f, "1.5"), System.currentTimeMillis(), FloatArray(4)) > 0)
            check(NativeEngine.plotCommit(page, graph(200f, 560f, "0.5"), System.currentTimeMillis(), FloatArray(4)) > 0)
        }
        RealInk.fill(app, graphs.id, g1.id) { page ->
            val knob = NativeEngine.plotKnobs(page).toList().chunked(11).last { it[0].toInt().toChar() == 'a' }
            val text = NativeEngine.plotAt(page, knob[2], knob[3], 0f, FloatArray(11))!!
            check(NativeEngine.plotLift(page, knob[2], knob[3], 0f, FloatArray(4)))
            val pulled = text.lines().joinToString("\n") { if (it.startsWith("let a ")) "let a -2" else it }
            check(NativeEngine.plotReplace(page, pulled, System.currentTimeMillis(), FloatArray(4)) > 0)
        }

        // ---- figures, and a PDF of one's own as paper (since 1.5)
        val figures = geometry(app, mathe.id)
        val own = ownPaper(app, pdf, uni.id)

        // ---- a sticker
        File(app.files.stickersDir, "stern.png").writeBytes(png)

        // ---- a recording in the format that survives a kill, beside the older one (since 1.2.1)
        record(app, notebook.id, nb2.id, frames = 215, tone = 31)

        // ---- the ways back (since 1.2.1): a deleted page and recording, earlier states, ink in the log
        val chemie = app.library.createDocument(DocumentType.NOTEBOOK, "Chemie", uni.id, coverColor = 6)
        val c1 = app.pages.getFirstPage(chemie.id)!!
        val c2 = app.pages.addPage(chemie.id)
        val c3 = app.pages.addPage(chemie.id)
        val c4 = app.pages.addPage(chemie.id)
        app.files.assetFile(chemie.id, "apparatur.png").writeBytes(png)
        app.pages.setBookmarked(c2.id, true)
        RealInk.fill(app, chemie.id, c1.id) { page ->
            RealInk.text(page, 60f, 60f, 300f, 30f, TextPayload(text = "Titration und Puffer", fontSize = 16f))
            pen(page, 120f)
        }
        RealInk.fill(app, chemie.id, c2.id) { page ->
            RealInk.text(page, 60f, 60f, 300f, 30f, TextPayload(text = "Gelöschte Seite Redoxreaktion", fontSize = 16f))
            for (i in 0 until 3) pen(page, 120f + 40f * i, seed = 13f * i)
            RealInk.line(page, NativeEngine.BRUSH_HIGHLIGHTER, 0xFFFFE14D.toInt(), 14f, 62f, 76f, 260f, 76f)
        }
        // Saved a second time: its previous generation goes into the trash as well.
        RealInk.fill(app, chemie.id, c2.id) { page -> image(page, "apparatur.png", 380f, 120f) }

        // Three sessions on different days. A state is kept when the page file had stood for some time before
        // the next save; the date of the file is all that has to be older for that.
        val day = 24 * 60 * 60 * 1000L
        for ((session, daysAgo) in listOf(0 to 3, 1 to 1, 2 to 0)) {
            RealInk.fill(app, chemie.id, c3.id) { page ->
                if (session == 0) RealInk.text(page, 60f, 60f, 300f, 30f, TextPayload(text = "Orbitalmodell", fontSize = 16f))
                for (i in 0..session) pen(page, 120f + 100f * session + 30f * i, seed = 7f * i)
            }
            app.pageStore.awaitClosed()
            if (daysAgo > 0) check(app.files.pageFile(chemie.id, c3.id).setLastModified(System.currentTimeMillis() - daysAgo * day))
        }
        check(app.pageHistory.of(chemie.id, c3.id).size == 2) { "no two earlier states" }

        var box = 0L
        RealInk.fill(app, chemie.id, c4.id) { page ->
            box = RealInk.text(page, 60f, 60f, 300f, 30f, TextPayload(text = "Messwerte", fontSize = 16f))
            pen(page, 120f)
            pen(page, 150f, seed = 5f)
        }

        app.indexer.catchUp()
        val deletedPage = describePage(app, app.pages.getPage(c2.id)!!)
        val wholeOrder = app.pages.getPages(chemie.id).map { it.id }
        val deletion = app.pages.deletePages(chemie.id, listOf(c2.id))
        check(deletion.kept.isEmpty() && deletion.items.single().folder != null)
        val deletedSound = record(app, chemie.id, c1.id, frames = 130, tone = 17)
        val deletedRecording = describeRecording(app.db.recordingDao().get(deletedSound)!!)
        check(app.trash.deleteRecording(deletedSound)?.folder != null)

        // ---- search index as after a search (since 1.2 pages are read when it is quiet or when somebody searches)
        app.pageStore.flushAll()
        app.indexer.catchUp()
        check(app.search.getPageText(oldPage.id, SearchKind.TEXT) != null && app.search.getPageText(nb2.id, SearchKind.TEXT) != null) { "the text boxes were not indexed" }

        // ---- what the user chose for the widgets on the home screen (since 1.2.2)
        val chosen = mapOf(41 to WidgetSource.Notebook(chemie.id), 42 to WidgetSource.Recent, 43 to WidgetSource.Pinned, 44 to WidgetSource.Folder(mathe.id))
        WidgetStore(File(context.noBackupFilesDir, "widgets.json")).let { store -> chosen.forEach { (id, source) -> store.setSource(id, source) } }

        // ---- the app was left: the library is described (since 1.2.1)
        app.librarySafety.describe()
        check(app.files.descriptionFile(chemie.id).isFile && app.files.libraryDescriptionFile.isFile) { "the library was not described" }
        delay(1500)

        // ---- the app is killed while somebody writes: three strokes, a deleted one and the text of an
        // open box are in the log of the page, whose file is one step older (since 1.2.1)
        val olderFile = sha(app.files.pageFile(chemie.id, c4.id))
        val writing = app.pageStore.acquire(chemie.id, c4.id)
        for (i in 0 until 3) {
            pen(writing.handle, 200f + 30f * i, seed = 3f * i)
            app.pageStore.markChanged(writing, delayMs = 60_000)
        }
        NativeEngine.selectAll(writing.handle, NativeEngine.KIND_STROKE, FloatArray(4))
        val oldest = NativeEngine.selectionIds(writing.handle).min()
        NativeEngine.selectionClear(writing.handle, FloatArray(4))
        check(NativeEngine.selectIds(writing.handle, longArrayOf(oldest), FloatArray(4)) == 1 && NativeEngine.selectionDelete(writing.handle, FloatArray(4)))
        app.pageStore.markChanged(writing, delayMs = 60_000)
        app.pageStore.draft(writing, box, ElementJson.encodeToString(TextPayload.serializer(), TextPayload(text = "Messwerte vom Freitag", fontSize = 16f)), 30f)
        val log = app.files.pageLogFile(chemie.id, c4.id)
        var length = -1L
        while (log.length() == 0L || log.length() != length) {
            length = log.length()
            delay(100)
        }
        app.pageStore.invalidateAll(save = false)
        check(log.length() == length && sha(app.files.pageFile(chemie.id, c4.id)) == olderFile) { "the page was saved" }
        app.scope.cancel()
        delay(500)

        // ---- the app data as it lies on disk
        app.db.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
        app.db.close()
        val databases = context.getDatabasePath("betternotes.db").parentFile!!
        File(out, "databases").mkdirs()
        databases.listFiles()!!.filter { it.isFile && it.name.startsWith("betternotes.db") && it.length() > 0 }.forEach { it.copyTo(File(out, "databases/${it.name}"), overwrite = true) }
        for (name in listOf("docs", "stickers", "datastore", "trash", "earlier", "library.json")) File(context.filesDir, name).copyRecursively(File(out, "files/$name"), overwrite = true)
        File(context.noBackupFilesDir, "widgets.json").copyTo(File(out, "no_backup/widgets.json"), overwrite = true)

        // ---- the next start of this version
        val next = AppContainer(context)
        check(BackupManager(next).recoverInterruptedRestore())
        next.librarySafety.settleLeftovers()
        next.pageStore.awaitClosed()
        check(!next.files.pageLogFile(chemie.id, c4.id).exists() && next.integrity.pending.value.isEmpty()) { "${next.integrity.pending.value}" }

        // ---- backup archive written by this version
        File(out, "backup.zip").outputStream().use { check(BackupManager(next).exportTo(it).let { made -> made.allSaved && made.incomplete.isEmpty() }) }

        // ---- what this version sees: the expectations of the upgrade test
        val folders = next.db.folderDao().getAll()
        val tagsByDoc = HashMap<String, List<String>>()
        val docs = listOf(notebook.id, board.id, imported.docId, old.id) + (next.db.documentDao().getTrashed().map { it.id }) //ALLDOCS
        val allDocs = (docs + folders.flatMap { f -> next.db.documentDao().getInFolders(listOf(f.id)).map { it.id } }).distinct()
        val expected = buildJsonObject {
            put("appVersion", BuildConfig.VERSION_NAME)
            put("folders", buildJsonArray {
                for (f in folders.sortedBy { it.name }) add(buildJsonObject {
                    put("id", f.id); put("name", f.name); put("parent", folders.firstOrNull { it.id == f.parentId }?.name); put("colorIndex", f.colorIndex)
                })
            })
            put("tags", buildJsonArray {
                for (t in listOf(klausur, wichtig)) add(buildJsonObject { put("id", t.id); put("name", t.name); put("colorIndex", t.colorIndex) })
            })
            put("documents", buildJsonArray {
                for (id in allDocs) {
                    val doc = next.library.getDocument(id)!!
                    add(buildJsonObject {
                        put("id", doc.id); put("title", doc.title); put("type", doc.type.name)
                        put("folder", folders.firstOrNull { it.id == doc.folderId }?.name)
                        put("favorite", doc.favorite); put("trashed", doc.trashedAt != null); put("coverColor", doc.coverColor)
                        put("pageCount", doc.pageCount); put("scrollMode", doc.scrollMode.name); put("lastPageIndex", doc.lastPageIndex)
                        put("createdAt", doc.createdAt)
                        put("tags", JsonArray(next.db.tagDao().getForDocument(doc.id).map { it.name }.sorted().map(::JsonPrimitive)))
                        put("pages", buildJsonArray {
                            for (page in next.pages.getPages(doc.id)) add(describePage(next, page))
                        })
                        put("recordings", buildJsonArray {
                            for (r in next.db.recordingDao().getForDocument(doc.id)) add(describeRecording(r))
                        })
                    })
                }
            })
            put("tabs", JsonArray(next.db.tabDao().getAll().sortedBy { it.position }.map { JsonPrimitive(it.docId) }))
            put("search", buildJsonArray {
                for (query in listOf("Analysis", "Hauptsatz", "Entropie", "Ableitung", "Kerning", "Wetterstation", "Randnotiz", "Verworfene", "Fluss", "Schluss", "Magnetfeld", "Kondensator", "Titration", "Redoxreaktion", "nirgendwo")) {
                    add(buildJsonObject {
                        put("query", query)
                        put("hits", JsonArray(next.search.search(query).map { "${it.document.id}|${it.pageId}|${it.kind}" }.sorted().map(::JsonPrimitive)))
                    })
                }
            })
            val settings = next.settings.loaded()
            put("settings", buildJsonObject {
                put("themeMode", settings.themeMode.name); put("displayName", settings.displayName)
                put("handwritingLanguage", settings.handwritingLanguage); put("keepScreenOn", settings.keepScreenOn)
                put("onboardingDone", settings.onboardingDone); put("pressureSensitivity", settings.pressureSensitivity)
                put("fingerDrawing", settings.fingerDrawing); put("stylusSeen", settings.stylusSeen); put("adaptInk", settings.adaptInk)
            })
            put("toolState", Json { encodeDefaults = true }.encodeToString(ToolState.serializer(), next.settings.toolState.value))
            // What a backup holds as well. The rest (previous generations, descriptions, earlier states) is only on the device.
            put("files", buildJsonObject {
                val filesDir = context.filesDir
                listOf(next.files.docsRoot, next.files.stickersDir, next.files.trashRoot).flatMap { BackupFiles.select(it) }.filter { !it.name.endsWith(".bnp") }
                    .sortedBy { it.path }.forEach { put(it.relativeTo(filesDir).invariantSeparatorsPath, sha(it)) }
            })
            // As they were before they were deleted; [order]: the pages of the notebook with this one in its place.
            put("trash", buildJsonArray {
                add(buildJsonObject { put("docId", chemie.id); put("page", deletedPage); put("order", JsonArray(wholeOrder.map(::JsonPrimitive))) })
                add(buildJsonObject { put("docId", chemie.id); put("recording", deletedRecording) })
            })
            put("earlierStates", buildJsonArray {
                add(buildJsonObject {
                    put("docId", chemie.id); put("pageId", c3.id)
                    put("states", buildJsonArray {
                        for (state in next.pageHistory.of(chemie.id, c3.id)) add(buildJsonObject {
                            put("savedAt", state.savedAt); put("keptAt", state.keptAt); put("fileSha256", sha(state.file))
                            readAlone(state.file) { put("strokes", NativeEngine.pageElementCount(it, NativeEngine.KIND_STROKE)); put("texts", textsIn(it)) }
                        })
                    })
                })
            })
            put("graphs", buildJsonObject { put("docId", graphs.id); put("pageId", g1.id); put("sliders", describeGraphs(next, graphs.id, g1.id)) })
            put("figures", describeFigures(next, figures))
            put("paper", describePaper(next, own))
            put("widgets", buildJsonArray {
                add(buildJsonObject { put("id", 41); put("notebook", chemie.id) })
                add(buildJsonObject { put("id", 42); put("shows", "recent") })
                add(buildJsonObject { put("id", 43); put("shows", "pinned") })
                add(buildJsonObject { put("id", 44); put("folder", mathe.id) })
            })
            // The page file as the kill left it; what it has with its log is in "documents".
            put("journal", buildJsonObject {
                put("docId", chemie.id); put("pageId", c4.id); put("fileSha256", olderFile)
                readAlone(File(out, "files/docs/${chemie.id}/pages/${c4.id}.bnp")) { put("strokes", NativeEngine.pageElementCount(it, NativeEngine.KIND_STROKE)); put("texts", textsIn(it)) }
            })
        }
        File(out, "expected.json").writeText(Json { prettyPrint = true }.encodeToString(JsonObject.serializer(), expected))

        next.scope.cancel()
        next.db.close()
        println("GOLDEN written to $out: " + out.walkTopDown().filter { it.isFile }.sumOf { it.length() } + " bytes")
    }
}
