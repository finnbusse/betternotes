package de.finnbusse.betternotes.core.data.safety

import android.app.Application
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.data.db.FolderEntity
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.data.db.SearchKind
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PaperTemplate
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.FileTime

/**
 * What the second leg of the library costs with 300 documents and 6,000 pages. The times go to the
 * output of the test (`docs/DATA-SAFETY.md` quotes them); the limits here are far above them and
 * only catch work that grows with the wrong thing.
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class LibrarySafetyScaleTest {
    private val library = SafeLibrary()
    private val times = LinkedHashMap<String, Long>()

    @After
    fun tearDown() = library.close()

    private fun <T> timed(what: String, block: suspend () -> T): T {
        val start = System.nanoTime()
        return runBlocking { block() }.also { times[what] = (System.nanoTime() - start) / 1_000_000 }
    }

    private fun fill() = runBlocking {
        val app = library.app
        val first = app.library.createDocument(DocumentType.NOTEBOOK, "Vorlage")
        val page = library.pageIds(first.id).single()
        repeat(12) { library.ink(first.id, page, 60f * (it + 1)) }
        app.pageStore.flushAll()
        val ink = library.pageFile(first.id, page).readBytes()
        val words = "Grenzwert Stetigkeit Ableitung Integral Matrix Vektor Reihe Folge Beweis Lemma Satz Korollar".split(" ")
        val folders = List(30) { FolderEntity("f$it", if (it % 3 == 0) null else "f${it / 3 * 3}", "Fach $it", it % 8, 1, 1) }
        app.db.withTransaction {
            app.db.safetyDao().addFolders(folders)
            for (d in 0 until DOCUMENTS - 1) {
                val id = "doc-$d"
                app.db.documentDao().insert(
                    DocumentEntity(id, "f${d % 30}", DocumentType.NOTEBOOK, "Heft $d", d % 8, 1_000L + d, 2_000L + d, null, defaultTemplate = PaperTemplate.GRID, defaultSpacing = 20f, defaultWidth = 595f, defaultHeight = 842f, pageCount = PAGES),
                )
                app.db.searchDao().replace(id, "", SearchKind.TITLE, "Heft $d", null)
                app.db.pageDao().insert(List(PAGES) { PageEntity("$id-$it", id, it, 595f, 842f, PaperTemplate.GRID, -1, 20f, createdAt = 1, modifiedAt = 2, thumbVersion = 1) })
                for (p in 0 until PAGES) app.db.searchDao().insert(id, "$id-$p", SearchKind.HANDWRITING, List(60) { words[(it * 7 + p + d) % words.size] + (it * p % 97) }.joinToString(" "), null)
            }
        }
        for (d in 0 until DOCUMENTS - 1) for (p in 0 until PAGES) library.pageFile("doc-$d", "doc-$d-$p").apply { parentFile!!.mkdirs() }.writeBytes(ink)
    }

    private fun pageFiles(): List<File> = library.docs.walkTopDown().filter { it.name.endsWith(".bnp") }.toList()

    /** Long ago, so that the file system notes the next time somebody reads one. */
    private fun forgetReading(files: List<File>) = files.forEach {
        val view = Files.getFileAttributeView(it.toPath(), BasicFileAttributeView::class.java)
        view.setTimes(null, FileTime.fromMillis(1_000_000_000_000), null)
    }

    private fun readSince(files: List<File>): Int =
        files.count { Files.readAttributes(it.toPath(), BasicFileAttributes::class.java).lastAccessTime().toMillis() > 1_100_000_000_000 }

    @Test
    fun aLargeLibraryStartsAsFastAsBefore() {
        library.start(background = false)
        fill()
        val files = pageFiles()
        assertEquals((DOCUMENTS - 1) * PAGES + 1, files.size)

        // The first start of this version: every document gets its description, in the background.
        library.restart(background = false) { forgetReading(files) }
        timed("first descriptions of all documents") { library.app.librarySafety.describer.also { it.trusted = true }.flush() }
        assertEquals(DOCUMENTS, library.app.librarySafety.describer.writes)
        timed("check and copy of the database") { library.app.librarySafety.upkeep() }
        println("scale: database ${library.database.length() / 1024} KB, copies ${library.app.librarySafety.copies.size() / 1024} KB, descriptions ${library.docs.walkTopDown().filter { it.name == "notebook.json" }.sumOf { it.length() } / 1024} KB")

        // Every start after that.
        library.restart(background = false)
        library.stop()
        val app = de.finnbusse.betternotes.app.AppContainer(library.context)
        try {
            timed("opening the database (as before)") { app.db.documentDao().get("doc-1") }
            timed("start: before the database is opened") { app.librarySafety.beforeOpen() }
            timed("start: comparing the library with its files") { app.librarySafety.ensureComplete() }
        } finally {
            app.db.close()
        }
        library.restart(background = false)
        timed("background: looking for lost pages, once a day") { library.app.librarySafety.lookForPages(thorough = true) }
        timed("background: looking for lost pages, else") { library.app.librarySafety.lookForPages(thorough = false) }
        val describer = library.app.librarySafety.describer.also { it.trusted = true }
        timed("background: first look at the descriptions") { describer.look() }
        assertEquals("nothing changed, so nothing is written", 0, describer.writes)
        timed("background: a look after a save") { describer.look() }
        timed("leaving the app") { library.leave() }
        assertEquals(0, describer.writes)

        // Nobody has read a page file for any of it.
        val read = readSince(files)
        files.first().readBytes()
        assumeTrue("the file system does not note reading", readSince(files.take(1)) == 1)
        assertEquals("page files that were read", 0, read)

        library.stop()
        library.deleteDatabase()
        timed("rebuilding the whole library") { library.restart(background = false) }
        assertEquals(DOCUMENTS, runBlocking { library.app.db.safetyDao().getDocumentIds().size })

        for ((what, ms) in times) println("scale: $what: $ms ms")
        assertTrue(times.toString(), times.getValue("start: comparing the library with its files") < 1_000)
        assertTrue(times.toString(), times.getValue("background: a look after a save") < 1_000)
    }

    private companion object {
        const val DOCUMENTS = 300
        const val PAGES = 20
    }
}
