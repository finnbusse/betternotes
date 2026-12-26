package de.finnbusse.betternotes.feature.editor.chrome

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.pdf.DefaultDocumentExporter
import de.finnbusse.betternotes.feature.pdf.DocumentExporter
import de.finnbusse.betternotes.feature.pdf.ExportFormat
import de.finnbusse.betternotes.feature.pdf.ExportRequest
import de.finnbusse.betternotes.feature.pdf.ExportResult
import de.finnbusse.betternotes.feature.pdf.ExportSupport
import de.finnbusse.betternotes.feature.share.ShareActivity
import de.finnbusse.betternotes.testing.RealInk
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.testContainer
import de.finnbusse.betternotes.testing.waitFor
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.zip.ZipFile
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Sharing pages: which ones are offered, which are meant, and what the file is called. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w800dp-h1280dp-port-mdpi")
class ExportSheetTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private lateinit var app: AppContainer
    private lateinit var docId: String

    /** Until four in the morning it is still the day before. */
    private val today = LocalDateTime.now().minusHours(4).format(DateTimeFormatter.ofPattern("dd.MM."))
    private var isClosed = false

    /** What was asked of the exporter. `PdfDocument` has no implementation on the JVM, so a PDF is only a name here. */
    private val requests = mutableListOf<ExportRequest>()

    /** What the exporter does instead of its work. */
    private var instead: (suspend ((Float) -> Unit) -> ExportResult)? = null

    private inner class Exporter(private val real: DocumentExporter = DefaultDocumentExporter(app)) : DocumentExporter by real {
        override suspend fun export(request: ExportRequest, onProgress: (Float) -> Unit): ExportResult {
            requests += request
            instead?.let { return it(onProgress) }
            if (request.format == ExportFormat.PNG) return real.export(request, onProgress)
            return ExportResult.Success(File(app.files.exportsDir, ExportSupport.fileName(request.name!!, "pdf")).apply { writeText("x") }, "application/pdf")
        }
    }

    @Before
    fun setUp() {
        app = testContainer()
        AppContainer::class.java.getDeclaredField("exporter\$delegate").apply { isAccessible = true }.set(app, lazyOf<DocumentExporter>(Exporter()))
        app.files.exportsDir.listFiles()?.forEach { it.deleteRecursively() }
        // FileProvider caches its roots statically, and every Robolectric test has its own data dir.
        val roots = FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }.get(null) as MutableMap<*, *>
        synchronized(roots) { roots.clear() }
        docId = runBlocking {
            app.library.createDocument(DocumentType.NOTEBOOK, "Analysis II", spec = PageSpec(595f, 842f, PaperTemplate.GRID, -1)).id.also { id -> repeat(4) { app.pages.addPage(id) } }
        }
    }

    @After
    fun tearDown() = app.db.close()

    private fun ids() = runBlocking { app.pages.getPages(docId) }.map { it.id }

    private fun write(vararg pages: Int) = pages.forEach { page ->
        RealInk.fill(app, docId, ids()[page]) { RealInk.scribble(it, NativeEngine.BRUSH_FOUNTAIN, -0x1000000, 1.5f, 60f, 300f, 100f) }
    }

    private fun open(selection: List<String>? = null, fromLibrary: Boolean = false) {
        val current = ids().first().takeUnless { fromLibrary }
        compose.setContent {
            TestApp(app) { ExportSheet(docId, "Analysis II", current, 5, selection, onDismiss = { isClosed = true }, onSaved = {}, fromLibrary = fromLibrary) }
        }
        compose.waitFor("the sheet") { compose.onAllNodesWithText("Teilen").fetchSemanticsNodes().size == 2 }
    }

    private var chooser: Intent? = null

    private fun shared(): File {
        compose.waitFor("the share menu") { shadowOf(compose.activity.application as Application).nextStartedActivity?.also { chooser = it } != null }
        assertEquals(Intent.ACTION_CHOOSER, chooser!!.action)
        val send = IntentCompat.getParcelableExtra(chooser!!, Intent.EXTRA_INTENT, Intent::class.java)!!
        val uri = IntentCompat.getParcelableExtra(send, Intent.EXTRA_STREAM, Uri::class.java)!!
        return File(app.files.exportsDir, uri.lastPathSegment!!)
    }

    private fun share() = compose.onAllNodesWithText("Teilen")[1].performClick()

    /** They are there to be chosen; what is shared without a choice is everything, as ever. */
    @Test
    fun thePagesOfTodayAreOfferedAndCarryTheDate() {
        write(1, 3)
        open()
        compose.waitFor("the pages of today") { compose.onAllNodesWithText("Heute (2)").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Alle (5)").assertIsOn()
        compose.onAllNodes(hasSetTextAction()).assertCountEquals(0)
        compose.onNodeWithText("Heute (2)").performClick()
        compose.waitForIdle()
        share()
        assertEquals("Analysis II ${today.trimEnd('.')}.pdf", shared().name)
        assertEquals(ExportRequest(docId, listOf(ids()[1], ids()[3]), ExportFormat.PDF, includePaper = true, name = "Analysis II $today"), requests.single())
        compose.waitFor("the end of the sheet") { isClosed }
    }

    @Test
    fun everythingIsMeantAndCalledLikeTheNotebook() {
        write(1)
        open()
        compose.waitFor("the pages of today") { compose.onAllNodesWithText("Heute (1)").fetchSemanticsNodes().isNotEmpty() }
        share()
        assertEquals("Analysis II.pdf", shared().name)
        assertEquals(null, requests.single().pageIds)
    }

    /** A notebook that is not open has no page of its own to offer: the sheet says which one is meant. */
    @Test
    fun fromTheLibraryItIsTheWholeNotebook() {
        write(1)
        open(fromLibrary = true)
        compose.waitForIdle()
        compose.onNodeWithText("Analysis II").assertExists()
        for (range in listOf("Seiten", "Alle (5)", "Diese Seite", "Heute (1)")) compose.onAllNodesWithText(range).assertCountEquals(0)
        share()
        assertEquals("Analysis II.pdf", shared().name)
        assertEquals(null, requests.single().pageIds)
    }

    @Test
    fun theWorkSaysHowFarItIsAndCanBeStopped() {
        var isStopped = false
        instead = { onProgress ->
            onProgress(0.4f)
            try {
                awaitCancellation()
            } finally {
                isStopped = true
            }
        }
        open()
        share()
        compose.waitFor("how far it is") { compose.onAllNodesWithText("40", substring = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Abbrechen").performClick()
        compose.waitFor("the choices") { compose.onAllNodesWithText("Teilen").fetchSemanticsNodes().size == 2 }
        assertTrue(isStopped)
        assertFalse(isClosed)
        // and it can begin again
        instead = null
        share()
        assertEquals("Analysis II.pdf", shared().name)
    }

    @Test
    fun whatWentWrongIsSaidWithItsReason() {
        instead = { ExportResult.Failed("Der Speicher ist voll.") }
        open()
        share()
        compose.waitFor("the reason") { compose.onAllNodesWithText("Der Speicher ist voll.").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Erneut versuchen").performClick()
        compose.waitFor("the choices") { compose.onAllNodesWithText("Teilen").fetchSemanticsNodes().size == 2 }
    }

    @Test
    fun withoutInkOfTodayThereIsNothingToSayAboutIt() {
        open()
        compose.waitForIdle()
        compose.onNodeWithText("Alle (5)").assertIsOn()
        compose.onAllNodesWithText("Heute", substring = true).assertCountEquals(0)
    }

    @Test
    fun whenAllPagesAreOfTodayNothingIsAddedToSayIt() {
        write(0, 1, 2, 3, 4)
        open()
        compose.onNodeWithText("Alle (5)").assertIsOn()
        compose.onAllNodesWithText("Heute", substring = true).assertCountEquals(0)
    }

    @Test
    fun whatWasMarkedComesFirst() {
        write(1)
        open(selection = ids().take(3))
        compose.onNodeWithText("Auswahl (3)").assertIsOn()
        compose.onAllNodesWithText("Heute", substring = true).assertCountEquals(0)
        share()
        shared()
        assertEquals(ids().take(3), requests.single().pageIds)
    }

    /** The pages come from here. */
    @Test
    fun theShareMenuLeavesThisAppOut() {
        open()
        share()
        shared()
        val left = chooser!!.getParcelableArrayExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, ComponentName::class.java)!!
        assertEquals(listOf(ComponentName(app.context, ShareActivity::class.java)), left.toList())
    }

    @Test
    fun picturesHaveTheNameTooAndTheFilesOfYesterdayGo() {
        write(1, 3)
        val old = File(app.files.exportsDir, "Analysis II 01.02.pdf").apply { writeText("x"); setLastModified(System.currentTimeMillis() - 25L * 60 * 60 * 1000) }
        val recent = File(app.files.exportsDir, "Physik.pdf").apply { writeText("x") }
        open()
        compose.waitFor("the pages of today") { compose.onAllNodesWithText("Heute (2)").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Heute (2)").performClick()
        compose.onNodeWithText("Bilder (PNG)").performClick()
        share()
        val file = shared()
        val name = "Analysis II ${today.trimEnd('.')}"
        assertEquals("$name.zip", file.name)
        assertEquals(listOf("$name 1.png", "$name 2.png"), ZipFile(file).use { zip -> zip.entries().toList().map { it.name } })
        assertTrue("whoever got a file a day ago has read it", !old.exists() && recent.exists())
    }
}
