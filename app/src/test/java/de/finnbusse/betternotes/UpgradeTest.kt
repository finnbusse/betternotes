package de.finnbusse.betternotes

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.DocumentFiles
import de.finnbusse.betternotes.core.data.EarlierState
import de.finnbusse.betternotes.core.data.SettingsRepository
import de.finnbusse.betternotes.core.data.StateRestored
import de.finnbusse.betternotes.core.data.db.AppDatabase
import de.finnbusse.betternotes.core.data.db.DatabaseSafety
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.data.db.RecordingEntity
import de.finnbusse.betternotes.core.data.db.SearchKind
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.engine.PageHealth
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.core.model.BoxElement
import de.finnbusse.betternotes.core.model.ElementJson
import de.finnbusse.betternotes.core.model.PaperStandards
import de.finnbusse.betternotes.core.model.TextPayload
import de.finnbusse.betternotes.core.model.ToolState
import de.finnbusse.betternotes.feature.audio.AdtsAudio
import de.finnbusse.betternotes.feature.editor.render.RenderOptions
import de.finnbusse.betternotes.feature.settings.backup.BackupManager
import de.finnbusse.betternotes.feature.settings.backup.RestoreResult
import de.finnbusse.betternotes.feature.widget.WidgetSource
import de.finnbusse.betternotes.feature.widget.WidgetStore
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.RealInk
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.security.MessageDigest
import kotlin.math.abs

/**
 * Release gate: the current app opens the library of every released version without losing
 * anything, and restores every released version's backup archive into the same library.
 *
 * `src/test/resources/golden/<version>/` holds what that version itself wrote (its own code built
 * the library, see `docs/DATA-SAFETY.md`, "Golden libraries"): the app data as it lay on disk
 * (`databases/`, `files/`), the backup archive it exported (`backup.zip`) and what it saw in its
 * own library (`expected.json`). This test puts the app data in place, starts the current app on
 * it and compares what the current app sees with `expected.json`, field by field.
 *
 * A new release adds its folder here before the next version is developed; nothing in an existing
 * folder is ever regenerated or edited.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
// A plain Application: the app must not start on an empty library before the old one is in place.
@Config(application = Application::class, qualifiers = Devices.TABLET)
class UpgradeTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val containers = ArrayList<AppContainer>()

    @After
    fun tearDown() {
        containers.forEach {
            it.scope.cancel()
            runCatching { it.db.close() }
        }
    }

    @Test fun theLibraryOfVersion10IsCompleteInTheCurrentApp() = upgradeInPlace("1.0")
    @Test fun theLibraryOfVersion11IsCompleteInTheCurrentApp() = upgradeInPlace("1.1")
    @Test fun theLibraryOfVersion12IsCompleteInTheCurrentApp() = upgradeInPlace("1.2")
    @Test fun theLibraryOfVersion121IsCompleteInTheCurrentApp() = upgradeInPlace("1.2.1")
    @Test fun theLibraryOfVersion122IsCompleteInTheCurrentApp() = upgradeInPlace("1.2.2")
    @Test fun theLibraryOfVersion123IsCompleteInTheCurrentApp() = upgradeInPlace("1.2.3")
    @Test fun theLibraryOfVersion130IsCompleteInTheCurrentApp() = upgradeInPlace("1.3.0")
    @Test fun theLibraryOfVersion140IsCompleteInTheCurrentApp() = upgradeInPlace("1.4.0")
    @Test fun theLibraryOfVersion141IsCompleteInTheCurrentApp() = upgradeInPlace("1.4.1")
    @Test fun theLibraryOfVersion142IsCompleteInTheCurrentApp() = upgradeInPlace("1.4.2")
    @Test fun theLibraryOfVersion150IsCompleteInTheCurrentApp() = upgradeInPlace("1.5.0")
    @Test fun theLibraryOfVersion151IsCompleteInTheCurrentApp() = upgradeInPlace("1.5.1")
    @Test fun theLibraryOfVersion160IsCompleteInTheCurrentApp() = upgradeInPlace("1.6.0")
    @Test fun theBackupOfVersion10RestoresTheSameLibrary() = restoreBackup("1.0")
    @Test fun theBackupOfVersion11RestoresTheSameLibrary() = restoreBackup("1.1")
    @Test fun theBackupOfVersion12RestoresTheSameLibrary() = restoreBackup("1.2")
    @Test fun theBackupOfVersion121RestoresTheSameLibrary() = restoreBackup("1.2.1")
    @Test fun theBackupOfVersion122RestoresTheSameLibrary() = restoreBackup("1.2.2")
    @Test fun theBackupOfVersion123RestoresTheSameLibrary() = restoreBackup("1.2.3")
    @Test fun theBackupOfVersion130RestoresTheSameLibrary() = restoreBackup("1.3.0")
    @Test fun theBackupOfVersion140RestoresTheSameLibrary() = restoreBackup("1.4.0")
    @Test fun theBackupOfVersion141RestoresTheSameLibrary() = restoreBackup("1.4.1")
    @Test fun theBackupOfVersion142RestoresTheSameLibrary() = restoreBackup("1.4.2")
    @Test fun theBackupOfVersion150RestoresTheSameLibrary() = restoreBackup("1.5.0")
    @Test fun theBackupOfVersion151RestoresTheSameLibrary() = restoreBackup("1.5.1")

    @Test fun theBackupOfVersion160RestoresTheSameLibrary() = restoreBackup("1.6.0")

    /** The widgets on the home screen do not ask again what they should show after an update. */
    @Test
    fun theWidgetsOfVersion122StillKnowWhatTheyShow() {
        val store = WidgetStore(File(golden("1.2.2"), "no_backup/widgets.json").copyTo(File(context.noBackupFilesDir, "widgets.json"), overwrite = true))
        val expected = expected("1.2.2")["widgets"]!!.jsonArray.map { it.jsonObject }
        assertEquals(4, expected.size)
        for (widget in expected) {
            val chosen = when {
                "notebook" in widget -> WidgetSource.Notebook(widget.text("notebook"))
                "folder" in widget -> WidgetSource.Folder(widget.text("folder"))
                else -> if (widget.text("shows") == "pinned") WidgetSource.Pinned else WidgetSource.Recent
            }
            assertEquals(chosen, store.source(widget["id"]!!.jsonPrimitive.int))
        }
    }

    /** Fails when a golden library exists without a test above, or when the last release has none. */
    @Test
    fun everyReleasedVersionHasAGoldenLibrary() {
        val present = File(goldenRoot()).list().orEmpty().sorted()
        assertEquals("every folder in golden/ needs its two tests in this class", TESTED_VERSIONS, present)
        for (version in present) {
            val dir = golden(version)
            for (name in listOf("expected.json", "backup.zip", "databases/${AppDatabase.NAME}", "files/docs")) {
                assertTrue("golden/$version/$name is missing", File(dir, name).exists())
            }
            val size = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
            assertTrue("golden/$version is $size bytes; keep it below 500 KB", size < 500_000)
            val expected = expected(version)
            // The folder 1.2 was written by 1.2.0 (any 1.2.x); a folder that names a patch release only by that one.
            val writtenBy = expected["appVersion"]!!.jsonPrimitive.content
            assertTrue("golden/$version was written by $writtenBy", writtenBy.startsWith("$version.") || (version.count { it == '.' } == 2 && writtenBy == version))
            // A golden library that holds nothing would make the gate pass for nothing.
            val documents = expected["documents"]!!.jsonArray.map { it.jsonObject }
            val pages = documents.flatMap { it["pages"]!!.jsonArray }.map { it.jsonObject }
            assertTrue(documents.size >= 4 && documents.any { it["trashed"]!!.jsonPrimitive.content == "true" })
            assertTrue(documents.map { it["type"]!!.jsonPrimitive.content }.toSet().containsAll(listOf("NOTEBOOK", "WHITEBOARD", "PDF")))
            assertTrue(pages.sumOf { it["strokes"]!!.jsonPrimitive.content.toInt() } >= 10 && pages.sumOf { it["textBoxes"]!!.jsonPrimitive.content.toInt() } >= 4)
            assertTrue(expected["folders"]!!.jsonArray.size >= 2 && expected["tags"]!!.jsonArray.size >= 2 && expected["tabs"]!!.jsonArray.isNotEmpty())
            assertTrue(documents.any { it["recordings"]!!.jsonArray.isNotEmpty() })
            assertTrue(expected["search"]!!.jsonArray.count { it.jsonObject["hits"]!!.jsonArray.isNotEmpty() } >= 5)
            if (version !in BEFORE_THE_WAYS_BACK) assertHoldsTheWaysBack(version, expected)
        }
        // The release before the version under development must be here: 1.2.x needs golden/1.1.
        val (major, minor) = Regex("""^(\d+)\.(\d+)""").find(BuildConfig.VERSION_NAME)!!.destructured.toList().map { it.toInt() }
        // Its folder is named 1.2 or, as every one since 1.2.1, by the release itself: 1.3.0.
        fun has(m: Int) = present.any { it == "$major.$m" || it.startsWith("$major.$m.") }
        if (minor > 0) assertTrue("add the golden library of $major.${minor - 1} (docs/DATA-SAFETY.md)", has(minor - 1))
        for (m in 0 until minor) assertTrue("golden library of $major.$m was removed", has(m))
    }

    /** What there is since 1.2.1: things in the trash, earlier states, sound as `.aac` and ink that is only in the log of its page. */
    private fun assertHoldsTheWaysBack(version: String, expected: JsonObject) {
        val files = File(golden(version), "files")
        val trash = expected["trash"]!!.jsonArray.map { it.jsonObject }
        assertTrue(trash.any { "recording" in it } && trash.any { (it["page"]?.jsonObject?.get("strokes")?.jsonPrimitive?.int ?: 0) > 0 })
        for (item in trash) {
            val id = (item["page"] ?: item["recording"])!!.jsonObject.text("id")
            assertTrue("golden/$version has nothing in the trash for $id", File(files, "trash/${item.text("docId")}/$id").list().orEmpty().size >= 2)
        }
        assertTrue(expected["earlierStates"]!!.jsonArray.any { it.jsonObject["states"]!!.jsonArray.size >= 2 })

        val documents = expected["documents"]!!.jsonArray.map { it.jsonObject }
        assertTrue(documents.flatMap { it["recordings"]!!.jsonArray }.any { it.jsonObject.text("fileName").endsWith(AdtsAudio.EXTENSION) })

        // The log is there, and the page file by itself is not the page that is expected.
        val journal = expected["journal"]!!.jsonObject
        val page = documents.flatMap { it["pages"]!!.jsonArray }.map { it.jsonObject }.single { it.text("id") == journal.text("pageId") }
        val file = File(files, "docs/${journal.text("docId")}/pages/${journal.text("pageId")}${DocumentFiles.PAGE_EXTENSION}")
        assertEquals(journal.text("fileSha256"), sha(file))
        assertTrue(File(file.path + DocumentFiles.LOG_SUFFIX).length() > 0)
        assertTrue(journal["strokes"] != page["strokes"] && journal["texts"] != page["texts"])
    }

    // ------------------------------------------------------------------------- the two gates

    private fun upgradeInPlace(version: String) = runBlocking {
        val golden = golden(version)
        val expected = expected(version)

        // The device as the old version left it.
        val databases = context.getDatabasePath(AppDatabase.NAME).parentFile!!
        File(golden, "databases").copyRecursively(databases, overwrite = true)
        File(golden, "files").copyRecursively(context.filesDir, overwrite = true)
        val untouched = libraryFiles()

        // What BetterNotesApp.onCreate does.
        val app = AppContainer(context).also(containers::add)
        BackupManager(app).recoverInterruptedRestore()
        app.librarySafety.settleLeftovers()
        withTimeout(10_000) { app.pageStore.awaitClosed() }
        val report = app.libraryCheck.run()

        assertFalse("the library check of the current app finds nothing wrong: $report", report.hasProblems)
        assertTrue(report.restorablePages.isEmpty() && report.orphanDocumentDirs.isEmpty() && report.orphanPageFiles == 0)
        assertTrue(app.integrity.pending.value.isEmpty())
        assertTrue("same schema: no safety copy, nothing migrated", DatabaseSafety.copies(context).isEmpty())

        val settings = SettingsRepository(
            PreferenceDataStoreFactory.create(scope = app.scope) { File(context.filesDir, "datastore/settings.preferences_pb") },
            app.scope,
        )
        val journal = expected["journal"]?.jsonObject
        val loggedPage = journal?.text("pageId")
        assertSameLibrary(expected, app, settings.loaded(), withTimeout(10_000) { settings.toolState.first { it != ToolState() } }, loggedPage)

        // One page was not finished when the old version was killed: its last strokes were only in its
        // log. Finishing it is what has to happen to it, so its own three files are the only ones
        // that may differ, and what they are now is known: no log, and the file of the old version as
        // the previous generation. (That the strokes are there was compared above.)
        val finished = if (journal == null) emptySet() else {
            val page = app.files.pageFile(journal.text("docId"), journal.text("pageId"))
            val previous = File(page.path + DocumentFiles.PREVIOUS_SUFFIX)
            val log = File(page.path + DocumentFiles.LOG_SUFFIX)
            assertEquals(NativeEngine.FILE_VALID, NativeEngine.pageFileCheck(page.path, true))
            assertEquals("the page file the log belonged to", journal.text("fileSha256"), sha(previous))
            assertFalse("the log is in the page file and still there", log.exists())
            setOf(page, previous, log).map { it.relativeTo(context.filesDir).invariantSeparatorsPath }.toSet()
        }
        assertEquals("opening and reading the library changes no file", untouched - finished, libraryFiles() - finished)

        assertEveryPageRenders(app, expected)
        assertGraphsAreAlive(app, expected)
        assertFiguresAreFigures(app, expected)
        assertPapersAreThere(app, settings.loaded(), expected)
        assertPagesCanBeWrittenAndReopened(app, expected, loggedPage)
        assertEarlierStatesAreThere(app, expected)
        assertTrashComesBack(app, expected)
        assertSoundIsAsLongAsItSays(app)
    }

    private fun restoreBackup(version: String) = runBlocking {
        val expected = expected(version)
        val archive = File(golden(version), "backup.zip")
        val app = AppContainer(context).also(containers::add)
        try {
            assertTrue(app.db.safetyDao().getDocumentIds().isEmpty())
            val result = BackupManager(app).restoreFrom(archive.inputStream(), archive.length())
            assertTrue("restore of the $version archive: $result", result is RestoreResult.Success)

            val tools = withTimeout(10_000) { app.settings.toolState.first { it.active.name == expectedTools(expected)["active"]!!.jsonPrimitive.content } }
            assertSameLibrary(expected, app, app.settings.loaded(), tools)
            assertFalse(app.libraryCheck.run().hasProblems)
            assertEveryPageRenders(app, expected)
            assertGraphsAreAlive(app, expected)
            assertFiguresAreFigures(app, expected)
            assertPapersAreThere(app, app.settings.loaded(), expected)
            // A backup holds the trash, and the strokes of a page log in the page file. It does not hold
            // the earlier states of the pages (docs/DATA-SAFETY.md, section 16), so nothing is asked of them.
            assertTrashComesBack(app, expected)
            assertSoundIsAsLongAsItSays(app)
        } finally {
            // The settings store is one per process; leave it as other tests expect it.
            app.settings.update { AppSettings() }
            app.settings.updateToolState { ToolState() }
        }
    }

    // --------------------------------------------------------------------------- comparisons

    private val problems = ArrayList<String>()

    private fun check(what: String, expected: Any?, actual: Any?) {
        if (expected != actual) problems += "$what: expected <$expected> but the current app has <$actual>"
    }

    /**
     * Everything the old version saw in its library is what the current app sees. The file of
     * [loggedPage] was written just now, from the log the old version left: its bytes may differ, not what is on it.
     */
    private suspend fun assertSameLibrary(expected: JsonObject, app: AppContainer, settings: AppSettings, tools: ToolState, loggedPage: String? = null) {
        problems.clear()
        val actual = describe(app)

        check("folders", expected["folders"], actual["folders"])
        check("tags", expected["tags"], actual["tags"])
        check("open tabs", expected["tabs"], actual["tabs"])
        // An older library was asked fewer questions.
        val found = actual["search"]!!.jsonArray.associateBy { it.jsonObject["query"] }
        for (want in expected["search"]!!.jsonArray) check("search results", want, found[want.jsonObject["query"]])

        val wantDocs = expected["documents"]!!.jsonArray.associateBy { it.jsonObject["id"]!!.jsonPrimitive.content }
        val haveDocs = actual["documents"]!!.jsonArray.associateBy { it.jsonObject["id"]!!.jsonPrimitive.content }
        check("documents", wantDocs.keys, haveDocs.keys)
        for ((id, want) in wantDocs) {
            val have = haveDocs[id]?.jsonObject ?: continue
            val title = want.jsonObject["title"]!!.jsonPrimitive.content
            for ((key, value) in want.jsonObject) {
                if (key == "pages") continue
                check("document \"$title\" $key", value, have[key])
            }
            val wantPages = want.jsonObject["pages"]!!.jsonArray
            val havePages = have["pages"]!!.jsonArray
            check("document \"$title\" pages", wantPages.map { it.jsonObject["id"] }, havePages.map { it.jsonObject["id"] })
            for ((index, wantPage) in wantPages.withIndex()) {
                val havePage = havePages.getOrNull(index)?.jsonObject ?: continue
                checkPage("document \"$title\" page ${index + 1}", wantPage.jsonObject, havePage, newFile = wantPage.jsonObject.text("id") == loggedPage)
            }
        }

        val wantSettings = expected["settings"]!!.jsonObject
        missingIn(buildJsonObject {
            put("themeMode", settings.themeMode.name); put("displayName", settings.displayName)
            put("handwritingLanguage", settings.handwritingLanguage); put("keepScreenOn", settings.keepScreenOn)
            put("onboardingDone", settings.onboardingDone); put("pressureSensitivity", settings.pressureSensitivity)
            put("fingerDrawing", settings.fingerDrawing); put("stylusSeen", settings.stylusSeen); put("adaptInk", settings.adaptInk)
        }, wantSettings, "settings")
        // No version before 1.5 has a paper of its own: all begin with the standards of today.
        if (settings.storedPaper == null) check("the paper of new notebooks", PaperStandards(), settings.paper)
        // The tool state may have gained fields since; everything the old version stored must still be there.
        val haveTools = toolJson.encodeToJsonElement(ToolState.serializer(), tools)
        missingIn(haveTools, expectedTools(expected), "tool state")

        val root = context.filesDir
        for ((path, hash) in expected["files"]!!.jsonObject) {
            val file = File(root, path)
            check("file $path", hash.jsonPrimitive.content, if (file.isFile) sha(file) else null)
        }
        assertTrue("the current app does not see the library the old version wrote:\n" + problems.joinToString("\n"), problems.isEmpty())
    }

    private fun checkPage(what: String, want: JsonObject, have: JsonObject, newFile: Boolean = false) {
        for ((key, value) in want) {
            if (newFile && key == "fileSha256") continue
            val same = if (key == "bounds") sameNumbers(value, have[key], tolerance = 0.5f) else value == have[key]
            if (!same) problems += "$what $key: expected <$value> but the current app has <${have[key]}>"
        }
    }

    private val toolJson = Json { encodeDefaults = true }
    private fun expectedTools(expected: JsonObject): JsonObject = Json.parseToJsonElement(expected["toolState"]!!.jsonPrimitive.content).jsonObject

    /** Records every value of [want] that [have] does not hold (objects are compared key by key). */
    private fun missingIn(have: JsonElement?, want: JsonElement, path: String) {
        if (want is JsonObject && have is JsonObject) {
            for ((key, value) in want) missingIn(have[key], value, "$path.$key")
        } else if (want != have) {
            problems += "$path: expected <$want> but the current app has <$have>"
        }
    }

    private fun sameNumbers(a: JsonElement?, b: JsonElement?, tolerance: Float): Boolean {
        if (a !is JsonArray || b !is JsonArray || a.size != b.size) return a == b
        return a.indices.all { i ->
            val x = a[i].jsonPrimitive.floatOrNull
            val y = b[i].jsonPrimitive.floatOrNull
            x != null && y != null && abs(x - y) <= tolerance
        }
    }

    /** The library as the current app sees it, in the shape of `expected.json`. */
    private suspend fun describe(app: AppContainer): JsonObject = buildJsonObject {
        val folders = app.db.folderDao().getAll()
        put("folders", buildJsonArray {
            for (f in folders.sortedBy { it.name }) add(buildJsonObject {
                put("id", f.id); put("name", f.name); put("parent", folders.firstOrNull { it.id == f.parentId }?.name); put("colorIndex", f.colorIndex)
            })
        })
        put("tags", buildJsonArray {
            for (t in app.library.observeTags().first().sortedBy { it.name }) add(buildJsonObject { put("id", t.id); put("name", t.name); put("colorIndex", t.colorIndex) })
        })
        put("documents", buildJsonArray {
            for (id in app.db.safetyDao().getDocumentIds()) {
                val doc = app.library.getDocument(id)!!
                add(buildJsonObject {
                    put("id", doc.id); put("title", doc.title); put("type", doc.type.name)
                    put("folder", folders.firstOrNull { it.id == doc.folderId }?.name)
                    put("favorite", doc.favorite); put("trashed", doc.trashedAt != null); put("coverColor", doc.coverColor)
                    put("pageCount", doc.pageCount); put("scrollMode", doc.scrollMode.name); put("lastPageIndex", doc.lastPageIndex)
                    put("createdAt", doc.createdAt)
                    put("tags", JsonArray(app.db.tagDao().getForDocument(doc.id).map { it.name }.sorted().map(::JsonPrimitive)))
                    put("pages", buildJsonArray {
                        for (page in app.pages.getPages(doc.id)) add(describePage(app, page))
                    })
                    put("recordings", buildJsonArray {
                        for (r in app.db.recordingDao().getForDocument(doc.id)) add(describeRecording(r))
                    })
                })
            }
        })
        put("tabs", JsonArray(app.db.tabDao().getAll().sortedBy { it.position }.map { JsonPrimitive(it.docId) }))
        put("search", buildJsonArray {
            for (query in SEARCHES) add(buildJsonObject {
                put("query", query)
                put("hits", JsonArray(app.search.search(query).map { "${it.document.id}|${it.pageId}|${it.kind}" }.sorted().map(::JsonPrimitive)))
            })
        })
    }

    private suspend fun describePage(app: AppContainer, page: PageEntity): JsonObject = buildJsonObject {
        put("id", page.id); put("position", page.position); put("width", page.width); put("height", page.height)
        put("template", page.template.name); put("paperColor", page.paperColor); put("spacing", page.spacing)
        put("pdfAsset", page.pdfAsset); put("pdfPageIndex", page.pdfPageIndex); put("bookmarked", page.bookmarked)
        app.pageStore.withPage(page.docId, page.id) { ep ->
            assertEquals("page file of ${page.id}", PageHealth.OK, ep.health)
            put("strokes", NativeEngine.pageElementCount(ep.handle, NativeEngine.KIND_STROKE))
            put("highlights", NativeEngine.pageElementCount(ep.handle, NativeEngine.KIND_HIGHLIGHT))
            put("images", NativeEngine.pageElementCount(ep.handle, NativeEngine.KIND_IMAGE))
            put("textBoxes", NativeEngine.pageElementCount(ep.handle, NativeEngine.KIND_TEXT))
            val bounds = FloatArray(4)
            val has = NativeEngine.pageContentBounds(ep.handle, bounds)
            put("bounds", JsonArray((if (has) bounds.toList() else emptyList()).map(::JsonPrimitive)))
            val boxes = textBoxes(ep.handle)
            put("texts", textsOf(boxes))
            put("textPayloads", JsonArray(boxes.map { JsonPrimitive(it.payload) }))
            // Ink that follows the paper and ink that keeps its colour (recorded since 1.2).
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

    private fun textBoxes(handle: Long): List<BoxElement> =
        ElementJson.decodeFromString(ListSerializer(BoxElement.serializer()), NativeEngine.elementsJson(handle, NativeEngine.KIND_TEXT))

    private fun textsOf(boxes: List<BoxElement>) = JsonArray(boxes.map { JsonPrimitive(ElementJson.decodeFromString(TextPayload.serializer(), it.payload).text) })

    /** Every page with content draws something; every page draws without failing. */
    private suspend fun assertEveryPageRenders(app: AppContainer, expected: JsonObject) {
        for (doc in expected["documents"]!!.jsonArray) {
            val title = doc.jsonObject["title"]!!.jsonPrimitive.content
            val wanted = doc.jsonObject["pages"]!!.jsonArray.associateBy { it.jsonObject["id"]!!.jsonPrimitive.content }
            for (page in app.pages.getPages(doc.jsonObject["id"]!!.jsonPrimitive.content)) {
                val want = wanted.getValue(page.id).jsonObject
                val elements = listOf("strokes", "highlights", "images", "textBoxes").sumOf { want[it]!!.jsonPrimitive.content.toInt() }
                // The platform's PDF renderer does not exist in unit tests; PDF pages are drawn without it.
                val full = app.rasterizer.render(page, 300, RenderOptions(pdfBackground = false))
                assertTrue(full.width == 300 && full.height > 0)
                full.recycle()
                if (elements == 0) continue
                // Without paper and PDF only the page's own content is drawn, on transparent.
                val content = app.rasterizer.render(page, 300, RenderOptions(paper = false, pdfBackground = false))
                assertTrue("\"$title\" page ${page.position + 1} has $elements elements and renders empty", content.hasInk())
                content.recycle()
            }
        }
    }

    private fun Bitmap.hasInk(): Boolean {
        val pixels = IntArray(width * height)
        getPixels(pixels, 0, width, 0, 0, width, height)
        return pixels.any { it ushr 24 != 0 }
    }

    /**
     * Writing on an old page and saving it keeps everything that was on it, keeps the old file
     * as the previous generation, and what is on disk afterwards reads back with the new stroke.
     * The old file of [loggedPage] is its previous generation already, see [upgradeInPlace].
     */
    private suspend fun assertPagesCanBeWrittenAndReopened(app: AppContainer, expected: JsonObject, loggedPage: String?) {
        for (doc in expected["documents"]!!.jsonArray) {
            val docId = doc.jsonObject["id"]!!.jsonPrimitive.content
            for (want in doc.jsonObject["pages"]!!.jsonArray.map { it.jsonObject }) {
                val pageId = want["id"]!!.jsonPrimitive.content
                val wantHash = (want["fileSha256"] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content ?: continue
                val oldHash = if (pageId == loggedPage) sha(app.files.pageFile(docId, pageId)) else wantHash
                val strokes = want["strokes"]!!.jsonPrimitive.content.toInt()
                RealInk.fill(app, docId, pageId) { RealInk.scribble(it, NativeEngine.BRUSH_BALLPOINT, 0xFF1F1F1F.toInt(), 1.2f, 40f, 200f, 60f) }
                withTimeout(10_000) { app.pageStore.awaitClosed() }

                val file = app.files.pageFile(docId, pageId)
                assertEquals(NativeEngine.FILE_VALID, NativeEngine.pageFileCheck(file.absolutePath, true))
                assertEquals("the old version's file is kept as the previous generation", oldHash, sha(app.files.previousPageFile(docId, pageId)))
                assertTrue(app.files.pageFiles(docId, pageId).none { DocumentFiles.DAMAGED_MARKER in it.name })

                // A fresh read from disk, not the page that is still in memory.
                readFromDisk(file) { handle ->
                    assertEquals(strokes + 1, NativeEngine.pageElementCount(handle, NativeEngine.KIND_STROKE))
                    for (kind in listOf("highlights" to NativeEngine.KIND_HIGHLIGHT, "images" to NativeEngine.KIND_IMAGE, "textBoxes" to NativeEngine.KIND_TEXT)) {
                        assertEquals(kind.first, want[kind.first]!!.jsonPrimitive.content.toInt(), NativeEngine.pageElementCount(handle, kind.second))
                    }
                    assertEquals(want["textPayloads"], JsonArray(textBoxes(handle).map { JsonPrimitive(it.payload) }))
                }
            }
        }
    }

    /** Every slider can still be pulled, where it was and with its value, and still finds the graph it belongs to (recorded since 1.3). */
    private suspend fun assertGraphsAreAlive(app: AppContainer, expected: JsonObject) {
        val graphs = expected["graphs"]?.jsonObject ?: return
        val sliders = graphs["sliders"]!!.jsonArray
        assertTrue(sliders.size >= 4)
        app.pageStore.withPage(graphs.text("docId"), graphs.text("pageId")) { ep ->
            val knobs = NativeEngine.plotKnobs(ep.handle).toList().chunked(11)
            assertEquals(sliders.map { it.jsonObject["knob"] }, knobs.map { knob -> JsonArray(knob.map { JsonPrimitive(it.toString()) }) })
            for ((knob, slider) in knobs.zip(sliders)) {
                assertEquals("the slider can be pulled", 1f, knob[10])
                assertEquals(slider.jsonObject.text("graph"), NativeEngine.plotAt(ep.handle, knob[2], knob[3], 0f, FloatArray(11)))
            }
        }
    }

    /** A figure is still one, with every node where it was, and can be taken by its corners (recorded since 1.5). */
    private suspend fun assertFiguresAreFigures(app: AppContainer, expected: JsonObject) {
        val figures = expected["figures"]?.jsonObject ?: return
        val states = figures["states"]!!.jsonArray
        assertTrue(states.size >= 3)
        app.pageStore.withPage(figures.text("docId"), figures.text("pageId")) { ep ->
            NativeEngine.selectAll(ep.handle, NativeEngine.KIND_STROKE, FloatArray(4))
            val ids = NativeEngine.selectionIds(ep.handle).sorted()
            NativeEngine.selectionClear(ep.handle, FloatArray(4))
            val have = ids.mapNotNull { id -> NativeEngine.figureState(ep.handle, id)?.let { id to it } }
            assertEquals(states.toList(), have.map { (_, state) -> JsonArray(state.map { JsonPrimitive(it.toString()) }) })
            for ((id, state) in have) {
                val pull = NativeEngine.figureBegin(ep.handle, id, 0, state[4], state[5], 0.35f, null, 0)
                assertTrue("the figure can be taken by its first corner", pull != 0L)
                NativeEngine.figureCancel(pull)
            }
        }
    }

    /** The user's own papers with their names and the sheet they chose, and the paper of new notebooks (recorded since 1.5). */
    private suspend fun assertPapersAreThere(app: AppContainer, settings: AppSettings, expected: JsonObject) {
        val paper = expected["paper"]?.jsonObject ?: return
        assertEquals(Json.decodeFromJsonElement(PaperStandards.serializer(), paper["standards"]!!), settings.storedPaper)
        val want = paper["own"]!!.jsonObject
        val own = withTimeout(10_000) { app.ownPapers.papers.first { it.isNotEmpty() } }.single()
        assertEquals(want, buildJsonObject { put("id", own.id); put("name", own.name); put("chosen", own.chosen); put("sheets", own.sheets.size); put("addedAt", own.addedAt) })
        assertEquals("new notebooks begin with it", settings.paper.own, own.sheet)
        assertTrue(app.ownPapers.has(own.id))
    }

    /** The earlier states of a page outlive the start of the app, are listed, can be read, and the page goes back to the oldest. */
    private suspend fun assertEarlierStatesAreThere(app: AppContainer, expected: JsonObject) {
        val pages = expected["earlierStates"]?.jsonArray?.map { it.jsonObject } ?: return
        val kept = fileHashes(app.files.earlierRoot)
        // The tidying BetterNotesApp does some seconds after the start.
        app.earlierStates.tidy(app.db.safetyDao().getPageFileRefs().mapTo(HashSet()) { it.id })
        assertEquals("tidying up takes no state away", kept, fileHashes(app.files.earlierRoot))

        for (page in pages) {
            val docId = page.text("docId")
            val pageId = page.text("pageId")
            val want = page["states"]!!.jsonArray.map { it.jsonObject }
            val have = app.pageHistory.of(docId, pageId)
            assertEquals(want.map { it["savedAt"]!!.jsonPrimitive.long to it["keptAt"]!!.jsonPrimitive.long }, have.map { it.savedAt to it.keptAt })
            for ((state, wanted) in have.zip(want)) {
                assertEquals(wanted.text("fileSha256"), sha(state.file))
                assertHolds(state.file, wanted)
            }
            val oldest: EarlierState = have.last()
            assertTrue(app.pageHistory.restore(oldest) is StateRestored.Done)
            withTimeout(10_000) { app.pageStore.awaitClosed() }
            assertHolds(app.files.pageFile(docId, pageId), want.last())
        }
    }

    private fun assertHolds(file: File, want: JsonObject) = readFromDisk(file) { handle ->
        assertEquals(want["strokes"]!!.jsonPrimitive.int, NativeEngine.pageElementCount(handle, NativeEngine.KIND_STROKE))
        assertEquals(want["texts"], textsOf(textBoxes(handle)))
    }

    /** What the old version had in its trash is listed there, and comes back as it was before it was deleted. */
    private suspend fun assertTrashComesBack(app: AppContainer, expected: JsonObject) {
        val trash = expected["trash"]?.jsonArray?.map { it.jsonObject } ?: return
        val pages = trash.filter { "page" in it }
        val recordings = trash.filter { "recording" in it }
        app.trash.refresh()
        val items = app.trash.items.value
        assertEquals(pages.map { it["page"]!!.jsonObject.text("id") }.toSet(), items.filter { it.page != null }.map { it.id }.toSet())
        assertEquals(recordings.map { it["recording"]!!.jsonObject.text("id") }.toSet(), items.filter { it.recording != null }.map { it.id }.toSet())

        val back = app.trash.restore(items)
        assertEquals(0, back.failed)
        assertTrue(app.trash.items.value.isEmpty())

        problems.clear()
        for (item in pages) {
            val want = item["page"]!!.jsonObject
            val order = app.pages.getPages(item.text("docId"))
            check("order of the pages", item["order"]!!.jsonArray.map { it.jsonPrimitive.content }, order.map { it.id })
            val page = order.singleOrNull { it.id == want.text("id") } ?: continue
            checkPage("page out of the trash", want, describePage(app, page))
        }
        for (item in recordings) {
            val want = item["recording"]!!.jsonObject
            val docId = item.text("docId")
            val row = app.db.recordingDao().getForDocument(docId).singleOrNull { it.id == want.text("id") }
            check("recording out of the trash", want, row?.let(::describeRecording))
            val sound = app.files.audioFile(docId, want.text("fileName"))
            val hash = expected["files"]!!.jsonObject["trash/$docId/${want.text("id")}/${want.text("fileName")}"]!!.jsonPrimitive.content
            check("sound out of the trash", hash, if (sound.isFile) sha(sound) else null)
        }
        assertTrue("the trash does not give back what the old version put into it:\n" + problems.joinToString("\n"), problems.isEmpty())
        assertFalse(app.libraryCheck.run().hasProblems)
    }

    /** The app tells the length of an `.aac` recording from its frames; that must be the length in its row. */
    private suspend fun assertSoundIsAsLongAsItSays(app: AppContainer) {
        for (docId in app.db.safetyDao().getDocumentIds()) {
            for (recording in app.db.recordingDao().getForDocument(docId).filter { it.fileName.endsWith(AdtsAudio.EXTENSION) }) {
                val file = app.files.audioFile(docId, recording.fileName)
                assertTrue(recording.durationMs > 0)
                assertEquals("length of ${recording.title}", recording.durationMs, AdtsAudio.durationMs(file))
                assertEquals(recording.sizeBytes, file.length())
            }
        }
    }

    // ------------------------------------------------------------------------------- helpers

    private fun goldenRoot(): String {
        val fromSources = File("src/test/resources/golden")
        if (fromSources.isDirectory) return fromSources.path
        return File(javaClass.classLoader!!.getResource("golden/1.0/expected.json")!!.toURI()).parentFile!!.parentFile!!.path
    }

    private fun golden(version: String): File = File(goldenRoot(), version).also { assertTrue("no golden library for $version", it.isDirectory) }
    private fun expected(version: String): JsonObject = Json.parseToJsonElement(File(golden(version), "expected.json").readText()).jsonObject

    private fun JsonObject.text(key: String): String = getValue(key).jsonPrimitive.content

    /** Runs [block] on a copy of a page file, opened by itself. */
    private fun readFromDisk(file: File, block: (Long) -> Unit) {
        val copy = File(context.cacheDir, "reread-${file.name}")
        file.copyTo(copy, overwrite = true)
        val handle = NativeEngine.pageOpen(copy.absolutePath)
        try {
            assertEquals(NativeEngine.HEALTH_OK, NativeEngine.pageHealth(handle))
            block(handle)
        } finally {
            NativeEngine.pageClose(handle)
            copy.delete()
        }
    }

    /** Hashes of everything that belongs to the library, with what waits in the trash and the earlier states. */
    private fun libraryFiles(): Map<String, String> =
        listOf("docs", "stickers", "trash", "earlier").map { fileHashes(File(context.filesDir, it)) }.reduce { all, more -> all + more }

    private fun sha(file: File): String = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
    private fun fileHashes(root: File): Map<String, String> =
        root.walkTopDown().filter { it.isFile }.associate { it.relativeTo(root.parentFile!!).invariantSeparatorsPath to sha(it) }

    private companion object {
        /** The versions with a golden library; each has its two tests above. */
        val TESTED_VERSIONS = listOf("1.0", "1.1", "1.2", "1.2.1", "1.2.2", "1.2.3", "1.3.0", "1.4.0", "1.4.1", "1.4.2", "1.5.0", "1.5.1", "1.6.0")

        /** The versions without a page trash, earlier states, page logs and `.aac` recordings. */
        val BEFORE_THE_WAYS_BACK = setOf("1.0", "1.1", "1.2")

        /** The queries `expected.json` holds results for. */
        val SEARCHES = listOf("Analysis", "Hauptsatz", "Entropie", "Ableitung", "Kerning", "Wetterstation", "Randnotiz", "Verworfene", "Fluss", "Schluss", "Magnetfeld", "Kondensator", "Titration", "Redoxreaktion", "nirgendwo")
    }
}
