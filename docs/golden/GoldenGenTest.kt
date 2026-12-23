package de.finnbusse.betternotes

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.data.db.RecordingEntity
import de.finnbusse.betternotes.core.data.db.SearchKind
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.BoxElement
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.ElementJson
import de.finnbusse.betternotes.core.model.ImagePayload
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.TextPayload
import de.finnbusse.betternotes.core.model.ThemeMode
import de.finnbusse.betternotes.core.model.ToolState
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.core.model.TextFlow
import de.finnbusse.betternotes.feature.pdf.DefaultPdfImporter
import de.finnbusse.betternotes.feature.pdf.ImportResult
import de.finnbusse.betternotes.feature.settings.backup.BackupManager
import de.finnbusse.betternotes.testing.RealInk
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest

/**
 * Generator of a golden library (`docs/DATA-SAFETY.md`, "Golden libraries"). Not part of this
 * build: copy it to `app/src/test/java/de/finnbusse/betternotes/` of a worktree that has the
 * RELEASE checked out and run it there, so that the library, the backup archive and
 * `expected.json` are written by that release's own repositories, engine, importer and backup.
 * Output: `app/build/golden/` of that worktree.
 *
 * This is the generator as it ran for 1.2 (for 1.1 the dark notebook, the ink and text that keep
 * their colour and the moved pages were left out, for 1.0 also the pencil strokes and the page
 * text document: those versions had none of them). Add content for whatever the release introduced,
 * and keep the fields of `expected.json` in step with `UpgradeTest.describe`.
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

    @Test
    fun generate() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = (context as BetterNotesApp).container
        out.deleteRecursively()
        out.mkdirs()

        // ---- settings
        app.settings.update {
            it.copy(
                themeMode = ThemeMode.DARK, displayName = "Golden", handwritingLanguage = "en-US", keepScreenOn = true,
                onboardingDone = true, pressureSensitivity = 0.4f, fingerDrawing = true, stylusSeen = true, adaptInk = false,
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
        app.pages.updatePaper(listOf(n1.id), template = PaperTemplate.GRID, paperColor = 0xFF1E1F22.toInt(), docId = night.id)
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

        // ---- a sticker
        File(app.files.stickersDir, "stern.png").writeBytes(png)

        // ---- search index as after a search (since 1.2 pages are read when it is quiet or when somebody searches)
        app.pageStore.flushAll()
        app.indexer.catchUp()
        check(app.search.getPageText(oldPage.id, SearchKind.TEXT) != null && app.search.getPageText(nb2.id, SearchKind.TEXT) != null) { "the text boxes were not indexed" }
        delay(1500)
        app.scope.cancel()
        delay(500)

        // ---- backup archive written by this version
        File(out, "backup.zip").outputStream().use { BackupManager(app).exportTo(it) }

        // ---- what this version sees: the expectations of the upgrade test
        val folders = app.db.folderDao().getAll()
        val tagsByDoc = HashMap<String, List<String>>()
        val docs = listOf(notebook.id, board.id, imported.docId, old.id) + (app.db.documentDao().getTrashed().map { it.id }) //ALLDOCS
        val allDocs = (docs + folders.flatMap { f -> app.db.documentDao().getInFolders(listOf(f.id)).map { it.id } }).distinct()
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
                    val doc = app.library.getDocument(id)!!
                    add(buildJsonObject {
                        put("id", doc.id); put("title", doc.title); put("type", doc.type.name)
                        put("folder", folders.firstOrNull { it.id == doc.folderId }?.name)
                        put("favorite", doc.favorite); put("trashed", doc.trashedAt != null); put("coverColor", doc.coverColor)
                        put("pageCount", doc.pageCount); put("scrollMode", doc.scrollMode.name); put("lastPageIndex", doc.lastPageIndex)
                        put("createdAt", doc.createdAt)
                        put("tags", JsonArray(app.db.tagDao().getForDocument(doc.id).map { it.name }.sorted().map(::JsonPrimitive)))
                        put("pages", buildJsonArray {
                            for (page in app.pages.getPages(doc.id)) add(buildJsonObject {
                                put("id", page.id); put("position", page.position); put("width", page.width); put("height", page.height)
                                put("template", page.template.name); put("paperColor", page.paperColor); put("spacing", page.spacing)
                                put("pdfAsset", page.pdfAsset); put("pdfPageIndex", page.pdfPageIndex); put("bookmarked", page.bookmarked)
                                app.pageStore.withPage(doc.id, page.id) { ep ->
                                    put("strokes", NativeEngine.pageElementCount(ep.handle, NativeEngine.KIND_STROKE))
                                    put("highlights", NativeEngine.pageElementCount(ep.handle, NativeEngine.KIND_HIGHLIGHT))
                                    put("images", NativeEngine.pageElementCount(ep.handle, NativeEngine.KIND_IMAGE))
                                    put("textBoxes", NativeEngine.pageElementCount(ep.handle, NativeEngine.KIND_TEXT))
                                    val bounds = FloatArray(4)
                                    val has = NativeEngine.pageContentBounds(ep.handle, bounds)
                                    put("bounds", JsonArray((if (has) bounds.toList() else emptyList()).map(::JsonPrimitive)))
                                    val boxes = ElementJson.decodeFromString(ListSerializer(BoxElement.serializer()), NativeEngine.elementsJson(ep.handle, NativeEngine.KIND_TEXT))
                                    val payloads = boxes.map { ElementJson.decodeFromString(TextPayload.serializer(), it.payload) }
                                    put("texts", JsonArray(payloads.map { JsonPrimitive(it.text) }))
                                    put("textPayloads", JsonArray(boxes.map { JsonPrimitive(it.payload) }))
                                    NativeEngine.selectAll(ep.handle, NativeEngine.KIND_STROKE, FloatArray(4))
                                    put("inkAdaption", NativeEngine.selectionInk(ep.handle))
                                    NativeEngine.selectionClear(ep.handle, FloatArray(4))
                                }
                                put("fileSha256", app.files.pageFile(doc.id, page.id).takeIf { it.isFile }?.let(::sha))
                                put("searchText", app.search.getPageText(page.id, SearchKind.TEXT))
                                put("searchInk", app.search.getPageText(page.id, SearchKind.HANDWRITING))
                                put("searchPdf", app.search.getPageText(page.id, SearchKind.PDF))
                            })
                        })
                        put("recordings", buildJsonArray {
                            for (r in app.db.recordingDao().getForDocument(doc.id)) add(buildJsonObject {
                                put("id", r.id); put("pageId", r.pageId); put("title", r.title); put("fileName", r.fileName)
                                put("startedAt", r.startedAt); put("durationMs", r.durationMs); put("sizeBytes", r.sizeBytes)
                            })
                        })
                    })
                }
            })
            put("tabs", JsonArray(app.db.tabDao().getAll().sortedBy { it.position }.map { JsonPrimitive(it.docId) }))
            put("search", buildJsonArray {
                for (query in listOf("Analysis", "Hauptsatz", "Entropie", "Ableitung", "Kerning", "Wetterstation", "Randnotiz", "Verworfene", "Fluss", "Schluss", "Magnetfeld", "Kondensator", "nirgendwo")) {
                    add(buildJsonObject {
                        put("query", query)
                        put("hits", JsonArray(app.search.search(query).map { "${it.document.id}|${it.pageId}|${it.kind}" }.sorted().map(::JsonPrimitive)))
                    })
                }
            })
            val settings = app.settings.loaded()
            put("settings", buildJsonObject {
                put("themeMode", settings.themeMode.name); put("displayName", settings.displayName)
                put("handwritingLanguage", settings.handwritingLanguage); put("keepScreenOn", settings.keepScreenOn)
                put("onboardingDone", settings.onboardingDone); put("pressureSensitivity", settings.pressureSensitivity)
                put("fingerDrawing", settings.fingerDrawing); put("stylusSeen", settings.stylusSeen); put("adaptInk", settings.adaptInk)
            })
            put("toolState", Json { encodeDefaults = true }.encodeToString(ToolState.serializer(), app.settings.toolState.value))
            put("files", buildJsonObject {
                val filesDir = context.filesDir
                filesDir.walkTopDown().filter { it.isFile && !it.name.endsWith(".bnp") && !it.path.contains("/datastore/") }
                    .sortedBy { it.path }.forEach { put(it.relativeTo(filesDir).invariantSeparatorsPath, sha(it)) }
            })
        }
        File(out, "expected.json").writeText(Json { prettyPrint = true }.encodeToString(kotlinx.serialization.json.JsonObject.serializer(), expected))

        // ---- the app data as it lies on disk
        app.db.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
        app.db.close()
        val databases = context.getDatabasePath("betternotes.db").parentFile!!
        File(out, "databases").mkdirs()
        databases.listFiles()!!.filter { it.isFile && it.name.startsWith("betternotes.db") && it.length() > 0 }.forEach { it.copyTo(File(out, "databases/${it.name}"), overwrite = true) }
        for (name in listOf("docs", "stickers", "datastore")) File(context.filesDir, name).copyRecursively(File(out, "files/$name"), overwrite = true)
        println("GOLDEN written to $out: " + out.walkTopDown().filter { it.isFile }.sumOf { it.length() } + " bytes")
    }
}
