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

/** The pages of today, where the device is. */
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

    private fun json(text: String) = ElementJson.encodeToString(TextPayload.serializer(), TextPayload(text = text, fontSize = 12f))

    /** Types [text] on page [index] at the time [at], and has it saved at the time [saved]. Returns the id of the box. */
    private fun type(index: Int, at: Long, saved: Long = at, text: String = "x"): Long =
        change(index, saved) { NativeEngine.elementAdd(it, NativeEngine.KIND_TEXT, floatArrayOf(1f, 0f, 0f, 1f, 50f, 50f), 100f, 20f, json(text), at) }

    /** A stroke of the pen instead. */
    private fun write(index: Int, at: Long, saved: Long = at) = change(index, saved) { page ->
        val stroke = NativeEngine.strokeBegin(page, NativeEngine.BRUSH_FOUNTAIN, -0x1000000, 1.5f, 0f, 0, at)
        NativeEngine.strokeAdd(stroke, FloatArray(50) { i -> if (i % 5 == 2) 0.5f else 50f + i }, 10, null, 0)
        NativeEngine.strokeEnd(stroke, FloatArray(4))
    }

    private fun <T> change(index: Int, saved: Long, how: (page: Long) -> T): T = runBlocking {
        val id = app.pages.getPages(docId)[index].id
        val page = app.pageStore.acquire(docId, id)
        val result = how(page.handle)
        app.pageStore.markChanged(page, 0)
        app.pageStore.release(page)
        app.pageStore.flushAll()
        app.files.pageFiles(docId, id).forEach { it.setLastModified(saved) }
        result
    }

    private fun today(clock: Clock): List<Int> = runBlocking {
        val order = app.pages.getPages(docId).map { it.id }
        TodaysPages.of(app, docId, clock).map { order.indexOf(it) }
    }

    private fun addPages(count: Int) = runBlocking { repeat(count) { app.pages.addPage(docId) } }

    @Test
    fun aDayIsThatOfThePlace() {
        addPages(4)
        // Berlin is an hour ahead of the clock of the world in December.
        write(0, at("2026-12-23T02:59:59.999Z"))
        write(3, at("2026-12-23T08:30:00Z"))
        write(1, at("2026-12-23T03:00:00Z"))
        val lesson = "2026-12-23T09:00:00Z"
        assertEquals(listOf(1, 3), today(clock(lesson, "Europe/Berlin")))
        assertEquals(listOf(3), today(clock(lesson, "UTC")))
        // On the other side of the world this day began before all of it, or has not begun.
        assertEquals(listOf(0, 1, 3), today(clock(lesson, "Pacific/Auckland")))
        assertEquals(emptyList<Int>(), today(clock("2026-12-23T16:00:00Z", "Pacific/Auckland")))
    }

    /** Homework that takes until after midnight is handed in whole, and under the date of the day it was begun. */
    @Test
    fun aDayIsOverWhenOneSleeps() {
        addPages(2)
        write(0, at("2026-12-23T21:00:00Z"))
        write(1, at("2026-12-23T23:05:00Z"))
        val night = clock("2026-12-23T23:10:00Z", "Europe/Berlin")
        assertEquals(listOf(0, 1), today(night))
        assertEquals("Analysis II 23.12.", TodaysPages.name("Analysis II", Locale.GERMANY, night))
        assertEquals(emptyList<Int>(), today(clock("2026-12-24T07:00:00Z", "Europe/Berlin")))
        // In the nights in which the clocks are changed as well.
        assertEquals(at("2026-03-29T02:00:00Z"), TodaysPages.beginning(clock("2026-03-29T10:00:00Z", "Europe/Berlin")))
        assertEquals(at("2026-10-25T03:00:00Z"), TodaysPages.beginning(clock("2026-10-25T20:00:00Z", "Europe/Berlin")))
        assertEquals(at("2026-10-24T02:00:00Z"), TodaysPages.beginning(clock("2026-10-25T02:30:00Z", "Europe/Berlin")))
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

    /** A box keeps the time it was made at, whoever goes on typing in it. */
    @Test
    fun aTextThatWasGoneOnWithCounts() {
        addPages(3)
        val now = System.currentTimeMillis()
        val yesterday = now - 26 * 3_600_000L
        write(0, now)
        type(1, yesterday, text = "Aufgabe 1:")
        val box = type(2, yesterday, text = "Aufgabe 1:")
        // Only looked at.
        runBlocking { app.pageStore.withPage(docId, app.pages.getPages(docId)[1].id) {} }
        assertEquals(listOf(0), today(Clock.systemDefaultZone()))
        change(2, now) { NativeEngine.elementSetPayload(it, box, json("Aufgabe 1: das alles habe ich heute getippt")) }
        assertEquals(listOf(0, 2), today(Clock.systemDefaultZone()))
    }

    /** What cannot be read is no reason to hand in less without a word: the export says what is the matter. */
    @Test
    fun aDamagedPageOfTodayCounts() {
        addPages(2)
        val now = System.currentTimeMillis()
        write(0, now)
        write(1, now)
        val id = runBlocking { app.pages.getPages(docId)[1].id }
        app.files.pageFiles(docId, id).forEach { it.writeBytes(ByteArray(300) { 7 }) }
        assertEquals(listOf(0, 1), today(Clock.systemDefaultZone()))
    }

    @Test
    fun inkThatIsNotSavedYetCounts() {
        addPages(1)
        val id = runBlocking { app.pages.getPages(docId)[1].id }
        val page = runBlocking { app.pageStore.acquire(docId, id) }
        NativeEngine.elementAdd(page.handle, NativeEngine.KIND_TEXT, floatArrayOf(1f, 0f, 0f, 1f, 50f, 50f), 100f, 20f, json("x"), System.currentTimeMillis())
        app.pageStore.markChanged(page, 0)
        assertEquals(listOf(1), today(Clock.systemDefaultZone()))
        app.pageStore.release(page)
    }

    /** Of a thick notebook only the pages whose files are of today are opened: the others could not be read. */
    @Test
    fun aThickNotebookIsNotReadThrough() {
        addPages(199)
        val now = System.currentTimeMillis()
        val yesterday = TodaysPages.beginning(Clock.systemDefaultZone()) - 1_000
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
        assertEquals("Analysis II 02.01.", TodaysPages.name("Analysis II", Locale.GERMANY, clock("2027-01-02T03:30:00Z", "Europe/Berlin")))
        assertEquals("the night belongs to the day before", "Analysis II 01.01.", TodaysPages.name("Analysis II", Locale.GERMANY, clock("2027-01-01T23:30:00Z", "Europe/Berlin")))
        // No file can be called that.
        for (locale in Locale.getAvailableLocales()) assertFalse("$locale", '/' in TodaysPages.name("x", locale, clock))
        assertEquals("Analysis II 23.12.pdf", ExportSupport.fileName("Analysis II 23.12.", "pdf"))
        // Of a long title less is left, the date stays.
        val long = "Erdkunde Plattentektonik und Vulkanismus am Beispiel von Island und Hawaii, Kursheft Q2"
        assertEquals("Erdkunde Plattentektonik und Vulkanismus am Beispiel von Island und Hawai 23.12.pdf", ExportSupport.fileName(TodaysPages.name(long, Locale.GERMANY, clock), "pdf"))
    }
}
