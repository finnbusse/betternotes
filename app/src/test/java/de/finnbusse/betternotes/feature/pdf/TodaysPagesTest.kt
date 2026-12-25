package de.finnbusse.betternotes.feature.pdf

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.NewPage
import de.finnbusse.betternotes.core.data.PdfBackground
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.ElementJson
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.TextPayload
import de.finnbusse.betternotes.testing.testContainer
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

/** The pages of today: written on since midnight, where the device is. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TodaysPagesTest {
    private lateinit var app: AppContainer
    private lateinit var docId: String
    private val spec = PageSpec(595f, 842f, PaperTemplate.GRID, -1)

    @Before
    fun setUp() {
        app = testContainer()
        docId = runBlocking { app.library.createDocument(DocumentType.NOTEBOOK, "Analysis II", spec = spec).id }
    }

    @After
    fun tearDown() = app.db.close()

    private fun at(text: String): Long = Instant.parse(text).toEpochMilli()

    private fun clock(text: String, zone: String): Clock = Clock.fixed(Instant.parse(text), ZoneId.of(zone))

    /** Writes on page [index] at the time [at], and has it saved at the time [saved]. */
    private fun write(index: Int, at: Long, saved: Long = at) = runBlocking {
        val id = app.pages.getPages(docId)[index].id
        val page = app.pageStore.acquire(docId, id)
        val text = ElementJson.encodeToString(TextPayload.serializer(), TextPayload(text = "x", fontSize = 12f))
        NativeEngine.elementAdd(page.handle, NativeEngine.KIND_TEXT, floatArrayOf(1f, 0f, 0f, 1f, 50f, 50f), 100f, 20f, text, at)
        app.pageStore.markChanged(page, 0)
        app.pageStore.release(page)
        app.pageStore.flushAll()
        app.files.pageFiles(docId, id).forEach { it.setLastModified(saved) }
    }

    private fun today(clock: Clock): List<Int> = runBlocking {
        val order = app.pages.getPages(docId).map { it.id }
        TodaysPages.of(app, docId, clock).map { order.indexOf(it) }
    }

    private fun addPages(count: Int) = runBlocking { repeat(count) { app.pages.addPage(docId) } }

    @Test
    fun midnightIsThatOfThePlace() {
        addPages(4)
        // Berlin is an hour ahead of the clock of the world in December.
        write(0, at("2026-12-22T22:59:59.999Z"))
        write(3, at("2026-12-23T08:30:00Z"))
        write(1, at("2026-12-22T23:00:00Z"))
        val lesson = "2026-12-23T09:00:00Z"
        assertEquals(listOf(1, 3), today(clock(lesson, "Europe/Berlin")))
        assertEquals(listOf(3), today(clock(lesson, "UTC")))
        // On the other side of the world this day began before all of it, or has not begun.
        assertEquals(listOf(0, 1, 3), today(clock("2026-12-23T07:00:00Z", "Pacific/Honolulu")))
        assertEquals(emptyList<Int>(), today(clock("2026-12-23T11:30:00Z", "Pacific/Auckland")))
        assertEquals("the day after there is nothing", emptyList<Int>(), today(clock("2026-12-23T23:00:00Z", "Europe/Berlin")))
    }

    @Test
    fun aDayMayBeginAtOne() {
        // In Brazil the clocks went from 0:00 to 1:00 at the beginning of the summer.
        assertEquals(at("2017-10-15T03:00:00Z"), TodaysPages.midnight(clock("2017-10-15T15:00:00Z", "America/Sao_Paulo")))
        assertEquals(at("2026-10-24T22:00:00Z"), TodaysPages.midnight(clock("2026-10-25T20:00:00Z", "Europe/Berlin")))
    }

    @Test
    fun importedAndOpenedPagesAreNotOfToday() {
        val now = System.currentTimeMillis()
        runBlocking { app.pages.addPages(docId, 1, List(3) { NewPage(spec, PdfBackground("blatt.pdf", it)) }) }
        // Looked at, and saved for another reason than ink.
        runBlocking {
            val page = app.pageStore.acquire(docId, app.pages.getPages(docId)[1].id)
            app.pageStore.markChanged(page, 0)
            app.pageStore.release(page)
        }
        assertEquals(emptyList<Int>(), today(Clock.systemDefaultZone()))
        write(2, now)
        assertEquals(listOf(2), today(Clock.systemDefaultZone()))
    }

    @Test
    fun inkThatIsNotSavedYetCounts() {
        addPages(1)
        val id = runBlocking { app.pages.getPages(docId)[1].id }
        val page = runBlocking { app.pageStore.acquire(docId, id) }
        val text = ElementJson.encodeToString(TextPayload.serializer(), TextPayload(text = "x", fontSize = 12f))
        NativeEngine.elementAdd(page.handle, NativeEngine.KIND_TEXT, floatArrayOf(1f, 0f, 0f, 1f, 50f, 50f), 100f, 20f, text, System.currentTimeMillis())
        app.pageStore.markChanged(page, 0)
        assertEquals(listOf(1), today(Clock.systemDefaultZone()))
        app.pageStore.release(page)
    }

    /** Of a thick notebook only the pages whose files are of today are opened: the others could not be read. */
    @Test
    fun aThickNotebookIsNotReadThrough() {
        addPages(199)
        val now = System.currentTimeMillis()
        val yesterday = TodaysPages.midnight(Clock.systemDefaultZone()) - 1_000
        // Written in ink of today, so that opening it would show.
        write(17, now, saved = yesterday)
        write(120, now)
        write(8, now)
        assertEquals(listOf(8, 120), today(Clock.systemDefaultZone()))
    }

    @Test
    fun theNameIsOneThatPeopleWouldWrite() {
        val clock = clock("2026-12-23T09:00:00Z", "Europe/Berlin")
        assertEquals("Analysis II 23.12.", TodaysPages.name("Analysis II", Locale.GERMANY, clock))
        assertEquals("Analysis II Dec 23", TodaysPages.name("Analysis II", Locale.US, clock))
        assertEquals("Analysis II 23 Dec", TodaysPages.name("Analysis II", Locale.UK, clock))
        assertEquals("Analysis II 02.01.", TodaysPages.name("Analysis II", Locale.GERMANY, clock("2027-01-01T23:30:00Z", "Europe/Berlin")))
        // No file can be called that.
        for (locale in Locale.getAvailableLocales()) assertFalse("$locale", '/' in TodaysPages.name("x", locale, clock))
        assertEquals("Analysis II 23.12.pdf", ExportSupport.fileName("Analysis II 23.12.", "pdf"))
    }
}
