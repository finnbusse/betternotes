package de.finnbusse.betternotes.feature.editor.canvas

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.IntegrityEvent
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.engine.PageHealth
import de.finnbusse.betternotes.feature.settings.backup.BackupFiles
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * A page whose file cannot be read, through the real editor: it opens read-only with its notice,
 * refuses ink without touching the file, says why when written on, and "start over" makes it an
 * ordinary page while the damaged file is kept. Also: what backups take of such a page.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class DamagedPageE2ETest {
    private lateinit var app: AppContainer
    private lateinit var h: CanvasHarness

    @Before
    fun setUp() {
        app = testContainer()
        resetSettings(app)
    }

    @After
    fun tearDown() {
        if (::h.isInitialized) h.close()
        app.db.close()
    }

    private val garbage = "this is not a page file".toByteArray()

    private fun openDamaged(): Pair<String, File> {
        val doc = newNotebook(app)
        val pageId = runBlocking { app.pages.getPages(doc.id).single().id }
        val file = app.files.pageFile(doc.id, pageId)
        file.parentFile!!.mkdirs()
        file.writeBytes(garbage)
        h = CanvasHarness(app, doc.id)
        waitUntil(message = "page open") {
            h.idle()
            h.controller.slots.firstOrNull()?.engine != null
        }
        return pageId to file
    }

    @Test
    fun aDamagedPageOpensReadOnlyAndRefusesInkWithoutTouchingItsFile() {
        val (pageId, file) = openDamaged()
        val ep = h.slot().engine!!
        assertEquals(PageHealth.DAMAGED, ep.health)
        assertTrue(ep.readOnly)
        app.integrity.acknowledge(IntegrityEvent.PageDamaged(h.docId, pageId))

        h.stroke(trace(100f, 100f, 300f, 160f))
        assertEquals("no ink lands on a damaged page", 0, h.count(NativeEngine.KIND_ALL))
        assertTrue("writing on it says why", IntegrityEvent.PageDamaged(h.docId, pageId) in app.integrity.pending.value)

        // The notice sits on the page (some dark pixels in the middle of the empty paper).
        val bmp = h.renderPages()
        saveForInspection(bmp, "damaged_page")
        val e = h.slot().entity
        val text = h.countPixels(bmp, 0f, 0f, e.width, e.height) { isVisible(it) && android.graphics.Color.red(it) < 200 }
        assertTrue("the notice is drawn", text > 50)

        runBlocking { app.pageStore.flushAll() }
        assertArrayEquals("the damaged file is never written", garbage, file.readBytes())
    }

    @Test
    fun startingOverMakesAnOrdinaryPageAndKeepsTheDamagedFile() {
        val (pageId, file) = openDamaged()
        assertTrue(runBlocking { h.controller.startOverOnDamagedPage(pageId) })
        h.idle()
        val ep = h.slot().engine!!
        assertFalse(ep.readOnly)
        assertTrue(app.files.pageFiles(h.docId, pageId).any { it.name.contains(".damaged-") && it.readBytes().contentEquals(garbage) })

        h.stroke(trace(100f, 100f, 300f, 160f))
        assertEquals(1, h.count(NativeEngine.KIND_STROKE))
        runBlocking { assertTrue(app.pageStore.flushAll()) }
        assertEquals(NativeEngine.FILE_VALID, NativeEngine.pageFileCheck(file.path, true))
    }

    @Test
    fun backupsCarryTheDamagedFileAsItIsAndNeverItsLeftovers() {
        val doc = newNotebook(app)
        val pageId = runBlocking { app.pages.getPages(doc.id).single().id }
        val dir = app.files.pageFile(doc.id, pageId).parentFile!!.apply { mkdirs() }
        val page = File(dir, "$pageId.bnp").apply { writeBytes(garbage) }
        val prev = File(dir, "$pageId.bnp.prev").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val damaged = File(dir, "$pageId.bnp.damaged-1700000000000").apply { writeBytes(garbage) }
        val temp = File(dir, "$pageId.bnp.tmp-12-1").apply { writeBytes(garbage) }
        val part = File(dir, ".$pageId.bnp.part").apply { writeBytes(garbage) }

        assertTrue(BackupFiles.isDamagedPage(page))
        val selected = BackupFiles.select(dir).toSet()
        assertTrue("the damaged page file itself, unchanged", page in selected)
        assertTrue("with its previous generation: the best copy there is", prev in selected)
        assertFalse(damaged in selected)
        assertFalse(temp in selected)
        assertFalse(part in selected)
    }
}
