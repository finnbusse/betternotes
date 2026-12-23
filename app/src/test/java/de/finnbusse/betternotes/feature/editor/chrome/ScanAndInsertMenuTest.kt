package de.finnbusse.betternotes.feature.editor.chrome

import de.finnbusse.betternotes.feature.pdf.PdfImporter
import de.finnbusse.betternotes.feature.pdf.ImportResult
import de.finnbusse.betternotes.feature.pdf.ImportFailure
import kotlinx.coroutines.channels.Channel
import android.app.Activity
import android.content.Context
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runAndroidComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.ToolbarAnchor
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.editor.EditorScaffold
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.resetSettings
import de.finnbusse.betternotes.feature.editor.canvas.waitUntil
import de.finnbusse.betternotes.feature.editor.canvas.warmUpNativeGraphics
import de.finnbusse.betternotes.feature.pdf.PdfFixtures
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.screenshot
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A scanner that "scans" [pdf] at once (or is unavailable), standing in for the ML Kit scanner. */
private class FakeScanner(private val pdf: Uri?, private val available: Boolean = true) : WorksheetScanner {
    var started = 0
    override fun isAvailable(context: Context) = available
    override fun start(activity: Activity, launch: (IntentSenderRequest) -> Unit, onPdf: (Uri) -> Unit, onFailed: () -> Unit) {
        started++
        if (pdf != null) onPdf(pdf) else onFailed()
    }
    override fun pdfOf(result: ActivityResult): Uri? = null
}

/** Scanning a worksheet through the real editor (fake scanner, real PDF import and canvas). */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class ScanInsertTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var controller: CanvasEditorController? = null

    @After
    fun tearDown() {
        controller?.dispose()
    }

    /** FileProvider caches its roots statically, and every Robolectric test has its own data dir. */
    @org.junit.Before
    fun forgetFileProviderRoots() {
        val cache = androidx.core.content.FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }
        synchronized(cache.get(null)!!) { (cache.get(null) as MutableMap<*, *>).clear() }
    }

    @Test
    fun aScanIsInsertedAsPdfPagesAfterTheCurrentPageAndTheEditorGoesThere() {
        warmUpNativeGraphics()
        val app = testContainer()
        resetSettings(app)
        val doc = runBlocking {
            app.library.createDocument(DocumentType.NOTEBOOK, "Physik", spec = PageSpec(595f, 842f, PaperTemplate.RULED, 0xFFFFFFFF.toInt()))
                .also { d -> repeat(2) { app.pages.addPage(d.id) } }
        }
        val before = runBlocking { app.pages.getPages(doc.id) }
        val scanner = FakeScanner(Uri.fromFile(PdfFixtures.copy("fixture.pdf")))
        val c = CanvasEditorController(app, doc.id, before[0].id)
        controller = c
        val chrome = EditorChromeState().apply { popover = ChromePopover.Insert }
        compose.setContent {
            TestApp(app) {
                CompositionLocalProvider(LocalWorksheetScanner provides scanner) {
                    EditorScaffold(doc.id, c, onBack = {}, onSwitchDocument = {}, onOpenInNewWindow = {}, chrome = chrome)
                }
            }
        }
        compose.waitForIdle()
        waitUntil(message = "canvas") { c.slots.size == 3 && c.viewport.hasSize }
        assertEquals(0, c.currentPageIndex.value)
        compose.onNode(hasText(compose.activity.getString(R.string.canvas_insert_scan))).performClick()
        compose.waitForIdle()
        assertEquals(1, scanner.started)
        assertNull("the menu closed", chrome.popover)
        // the four scanned pages follow the current page; the notebook's own pages keep their order
        // (polled through the controller: blocking on the database here would run the editor's
        // coroutines on this thread's event loop instead of the main looper)
        waitUntil(20_000, message = "scanned pages") { compose.waitForIdle(); c.pages.value.size == 7 }
        val after = c.pages.value
        assertEquals(before[0].id, after[0].id)
        assertEquals(listOf(0, 1, 2, 3), after.subList(1, 5).map { it.pdfPageIndex })
        assertTrue(after.subList(1, 5).all { it.pdfAsset != null })
        assertEquals(listOf(before[1].id, before[2].id), after.subList(5, 7).map { it.id })
        // and the editor shows the first scanned page
        waitUntil(20_000, message = "first scanned page") { compose.waitForIdle(); c.currentPageIndex.value == 1 && !c.animator.isRunning }
    }

    /** Scans [pdf] through the editor's insert menu and returns the controller. */
    private fun scanThroughTheMenu(app: de.finnbusse.betternotes.app.AppContainer, pdf: Uri): CanvasEditorController {
        val doc = runBlocking {
            app.library.createDocument(DocumentType.NOTEBOOK, "Physik", spec = PageSpec(595f, 842f, PaperTemplate.RULED, 0xFFFFFFFF.toInt()))
                .also { d -> app.pages.addPage(d.id) }
        }
        val c = CanvasEditorController(app, doc.id, null)
        controller = c
        val chrome = EditorChromeState().apply { popover = ChromePopover.Insert }
        compose.setContent {
            TestApp(app) {
                CompositionLocalProvider(LocalWorksheetScanner provides FakeScanner(pdf)) {
                    EditorScaffold(doc.id, c, onBack = {}, onSwitchDocument = {}, onOpenInNewWindow = {}, chrome = chrome)
                }
            }
        }
        compose.waitForIdle()
        waitUntil(message = "canvas") { c.slots.size == 2 && c.viewport.hasSize }
        compose.onNode(hasText(compose.activity.getString(R.string.canvas_insert_scan))).performClick()
        compose.waitForIdle()
        return c
    }

    @Test
    fun theScannersPdfInTheCacheIsDeletedOnceItsPagesAreIn() {
        warmUpNativeGraphics()
        val app = testContainer()
        resetSettings(app)
        val scan = PdfFixtures.copy("fixture.pdf", java.io.File(compose.activity.cacheDir, "scanner").apply { mkdirs() })
        val c = scanThroughTheMenu(app, Uri.fromFile(scan))
        waitUntil(20_000, message = "scanned pages") { compose.waitForIdle(); c.pages.value.size == 6 }
        waitUntil(message = "scan deleted") { !scan.exists() && java.io.File(compose.activity.cacheDir, "scans").listFiles().isNullOrEmpty() }
    }

    @Test
    fun theScannersPdfIsDeletedWhenItsImportFailsButNothingOutsideTheCacheIs() {
        val app = testContainer()
        resetSettings(app)
        val scan = java.io.File(compose.activity.cacheDir, "scanner/broken.pdf").apply { parentFile!!.mkdirs(); writeText("not a pdf") }
        val c = scanThroughTheMenu(app, Uri.fromFile(scan))
        waitUntil(20_000, message = "scan deleted") { compose.waitForIdle(); !scan.exists() }
        assertEquals("no pages were added", 2, c.pages.value.size)

        // a file the scanner did not leave in the cache is never deleted
        val outside = java.io.File(compose.activity.filesDir, "kept.pdf").apply { writeText("x") }
        runBlocking {
            discardScan(app, compose.activity, Uri.fromFile(outside))?.join()
            discardScan(app, compose.activity, Uri.fromFile(java.io.File(compose.activity.cacheDir, "../files/kept.pdf")))?.join()
        }
        assertNull(discardScan(app, compose.activity, Uri.parse("content://elsewhere/kept.pdf")))
        assertTrue(outside.exists())
    }

    /** An importer that waits for [gate] before each insert, then imports for real. */
    private class SlowImporter(private val real: PdfImporter) : PdfImporter by real {
        val gate = Channel<Unit>(Channel.UNLIMITED)
        @Volatile var asked = 0
        override suspend fun insertIntoDocument(docId: String, position: Int, uri: Uri, onProgress: (Float) -> Unit): ImportResult {
            asked++
            gate.receive()
            return real.insertIntoDocument(docId, position, uri, onProgress)
        }
    }

    private fun slowDown(app: de.finnbusse.betternotes.app.AppContainer): SlowImporter = SlowImporter(app.pdfImporter).also { slow ->
        app.javaClass.getDeclaredField("pdfImporter\$delegate").apply { isAccessible = true }.set(app, lazyOf<PdfImporter>(slow))
    }

    private fun scanFile(name: String) =
        PdfFixtures.copy("fixture.pdf", java.io.File(compose.activity.cacheDir, "scanner-$name").apply { mkdirs() }).let { java.io.File(it.parentFile, "$name.pdf").apply { it.renameTo(this) } }

    private class Recorder : PdfInserts.Listener {
        val inserted = ArrayList<Pair<Int, Int>>()
        val failed = ArrayList<ImportFailure>()
        override fun inserted(target: InsertTarget, first: Int, count: Int) { inserted += first to count }
        override fun failed(reason: ImportFailure) { failed += reason }
    }

    @Test
    fun aSecondScanWaitsForTheFirstAndFollowsIt() {
        warmUpNativeGraphics()
        val app = testContainer()
        resetSettings(app)
        val slow = slowDown(app)
        val scans = listOf(scanFile("a"), scanFile("b"))
        val c = scanThroughTheMenu(app, Uri.fromFile(scans[0]))
        waitUntil(message = "first import") { slow.asked == 1 }
        val editor = Recorder()
        PdfInserts.of(app).listen(editor)
        PdfInserts.of(app).insert(Uri.fromFile(scans[1]), InsertTarget(c.docId, 0), scanned = true, askedBy = editor)
        repeat(2) { slow.gate.trySend(Unit) }
        waitUntil(20_000, message = "both scans") { compose.waitForIdle(); c.pages.value.size == 10 }
        waitUntil(message = "the answer") { editor.inserted.isNotEmpty() }
        assertEquals(listOf(5 to 4), editor.inserted)
        assertEquals(listOf(0, 1, 2, 3, 0, 1, 2, 3), c.pages.value.subList(1, 9).map { it.pdfPageIndex })
        waitUntil(message = "scans deleted") { scans.none { it.exists() } && java.io.File(compose.activity.cacheDir, "scans").listFiles().isNullOrEmpty() }
    }

    @Test
    fun aScanGoesInAlsoWhenTheEditorIsLeftMeanwhile() {
        warmUpNativeGraphics()
        val app = testContainer()
        resetSettings(app)
        val slow = slowDown(app)
        val open = androidx.compose.runtime.mutableStateOf(true)
        val doc = runBlocking { app.library.createDocument(DocumentType.NOTEBOOK, "Physik") }
        val c = CanvasEditorController(app, doc.id, null)
        controller = c
        val chrome = EditorChromeState().apply { popover = ChromePopover.Insert }
        compose.setContent {
            TestApp(app) {
                CompositionLocalProvider(LocalWorksheetScanner provides FakeScanner(Uri.fromFile(scanFile("a")))) {
                    if (open.value) EditorScaffold(doc.id, c, onBack = {}, onSwitchDocument = {}, onOpenInNewWindow = {}, chrome = chrome)
                }
            }
        }
        compose.waitForIdle()
        waitUntil(message = "canvas") { c.slots.size == 1 && c.viewport.hasSize }
        compose.onNode(hasText(compose.activity.getString(R.string.canvas_insert_scan))).performClick()
        compose.waitForIdle()
        waitUntil(message = "import") { slow.asked == 1 }
        open.value = false
        compose.waitForIdle()
        slow.gate.trySend(Unit)
        waitUntil(20_000, message = "scanned pages") { compose.waitForIdle(); c.pages.value.size == 5 }
    }

    @Test
    fun aFailureNobodyWasThereForIsToldToTheNextEditor() {
        val app = testContainer()
        val broken = java.io.File(compose.activity.cacheDir, "scanner/broken.pdf").apply { parentFile!!.mkdirs(); writeText("not a pdf") }
        val doc = runBlocking { app.library.createDocument(DocumentType.NOTEBOOK, "Physik") }
        val inserts = PdfInserts.of(app)
        compose.runOnUiThread { inserts.insert(Uri.fromFile(broken), InsertTarget(doc.id, 0), scanned = true, askedBy = Recorder()) }
        waitUntil(message = "import over") { !inserts.isRunning(doc.id) }
        val next = Recorder()
        compose.runOnUiThread { inserts.listen(next) }
        assertEquals(listOf(ImportFailure.UNREADABLE), next.failed)
    }

    @Test
    fun withoutPlayServicesThereIsNoScanEntry() {
        val app = testContainer()
        val fixture = EditorFixture(app)
        val chrome = EditorChromeState().apply { popover = ChromePopover.Insert }
        compose.setContent {
            TestApp(app) {
                CompositionLocalProvider(LocalWorksheetScanner provides FakeScanner(null, available = false)) {
                    EditorScaffold(fixture.document.id, fixture.controller(), onBack = {}, onSwitchDocument = {}, onOpenInNewWindow = {}, chrome = chrome)
                }
            }
        }
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithText(R.string.editor_insert_camera).isNotEmpty())
        assertTrue(compose.onAllNodesWithText(R.string.canvas_insert_scan).isEmpty())
    }

    private fun androidx.compose.ui.test.junit4.AndroidComposeTestRule<*, ComponentActivity>.onAllNodesWithText(res: Int) =
        onAllNodes(hasText(activity.getString(res)), useUnmergedTree = true).fetchSemanticsNodes()

    @Test
    fun theRealScannerIsHiddenWithoutPlayServices() {
        // Robolectric has no Google Play services: the entry must not show up there
        assertNotNull(compose.activity)
        assertEquals(false, MlKitWorksheetScanner.isAvailable(compose.activity))
    }
}

/** The "+" menu with Scan next to Camera, and emoji in the sticker sheet. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class InsertMenuScreenshotTest {
    private fun menuShot(name: String, dark: Boolean = false, scanner: Boolean = true) {
        val fixture = EditorFixture()
        val state = EditorChromeState().apply { popover = ChromePopover.Insert }
        @OptIn(ExperimentalTestApi::class)
        runAndroidComposeUiTest<ComponentActivity> {
            setContent {
                TestApp(fixture.container, dark) {
                    CompositionLocalProvider(LocalWorksheetScanner provides FakeScanner(null, available = scanner)) {
                        EditorScaffold(
                            docId = fixture.document.id,
                            controller = fixture.controller(),
                            onBack = {},
                            onSwitchDocument = {},
                            onOpenInNewWindow = {},
                            chrome = state,
                            dockState = ToolbarDockState(ToolbarAnchor.BOTTOM),
                            canvas = { modifier, padding -> PagePlaceholder(modifier, padding) },
                        )
                    }
                }
            }
            repeat(4) {
                mainClock.advanceTimeBy(500)
                waitForIdle()
            }
            val scan = activity!!.getString(R.string.canvas_insert_scan)
            assertEquals(scanner, onAllNodes(hasText(scan), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
            onRoot().captureRoboImage("build/outputs/roborazzi/$name.png")
        }
    }

    @Test
    fun tablet() = menuShot("editor_insert_menu_scan")

    @Test
    fun tabletDark() = menuShot("editor_insert_menu_scan_dark", dark = true)

    @Test
    fun tabletWithoutScanner() = menuShot("editor_insert_menu_no_scanner", scanner = false)

    @Test
    @Config(qualifiers = "de-" + Devices.TABLET)
    fun germanTablet() = menuShot("editor_de_insert_menu_scan")

    @Test
    @Config(qualifiers = Devices.PHONE)
    fun phone() = menuShot("editor_phone_insert_menu_scan")

    @Test
    @Config(qualifiers = "de-" + Devices.PHONE)
    fun germanPhone() = menuShot("editor_de_phone_insert_menu_scan", dark = true)

    @Test
    fun stickerSheetWithEmoji() {
        val container = testContainer()
        screenshot("sheet_stickers_emoji", container) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.32f)), Alignment.BottomCenter) {
                Box(
                    Modifier
                        .widthIn(max = 640.dp)
                        .fillMaxWidth()
                        .fillMaxHeight(0.86f)
                        .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                        .background(BnTheme.pane)
                        .padding(top = 20.dp),
                ) { StickerSheetContent({}, initialCategory = EmojiTab, onEmoji = {}) }
            }
        }
    }
}
