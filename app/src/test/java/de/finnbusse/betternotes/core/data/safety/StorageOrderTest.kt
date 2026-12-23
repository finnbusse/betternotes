package de.finnbusse.betternotes.core.data.safety

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/** Caches, then earlier states, then older versions, and never the only copy of anything. */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class StorageOrderTest {
    private val library = SafeLibrary()

    @After
    fun close() = library.close()

    @Test
    fun nothingGoesThatWouldNotHaveHadTo() {
        val went = ArrayList<String>()
        var free = 0L
        fun step(name: String) = StorageOrder.Step(name) { went += name; free += 10 }
        val order = StorageOrder({ free }, listOf(step("a"), StorageOrder.Step("broken") { error("cannot") }, step("b"), step("c")))
        assertTrue(order.makeRoom(0))
        assertEquals(emptyList<String>(), went)
        assertTrue(order.makeRoom(5))
        assertEquals(listOf("a"), went)
        assertTrue(order.makeRoom(20))
        assertEquals("one that fails does not end it", listOf("a", "a"), went)
        assertFalse(order.makeRoom(1000))
        assertEquals(listOf("a", "a", "a", "b", "c"), went)
    }

    private val parts: Map<String, File>
        get() = mapOf(
            "pictures" to File(library.context.cacheDir, "thumbs"),
            "earlier" to library.app.files.earlierRoot,
            "copies" to File(library.context.noBackupFilesDir, "db-safety"),
        )

    private fun sizes() = parts.mapValues { (_, root) -> root.walkTopDown().filter { it.isFile && it.name != StorageReserve.FILE_NAME }.sumOf { it.length() } }

    /** The parts of the real library in their order, on a tablet where only what they free counts. */
    @Test
    fun thePartsOfTheLibraryGiveWayInTheirOrder() = runBlocking {
        library.start()
        val filled = library.fill()
        val app = library.app
        val page = library.pageIds(filled.notes)[0]
        // Two days of use: two copies of the database, and two earlier states of a page.
        repeat(2) { day ->
            library.leave()
            app.earlierStates.keepPresent(filled.notes, page)
            library.ink(filled.notes, page, 400f + 60f * day)
            app.pageStore.flushAll()
            library.changeState { it.copy(day = "", checked = "") }
        }
        library.leave()
        assertEquals(2, app.earlierStates.of(filled.notes, page).size)
        assertTrue(app.librarySafety.copies.list().size >= 2)
        // A page in the trash, and a library that a restore replaced: each is the only copy there is.
        app.pages.deletePages(filled.notes, listOf(library.pageIds(filled.notes)[3]))
        val replaced = File(library.context.filesDir, "replaced/t/files/docs/x/pages/p.bnp").apply { parentFile!!.mkdirs(); writeText("ink") }
        app.files.thumbFile(filled.notes, "x", 1, 100).writeBytes(ByteArray(500))
        val trash = app.files.trashRoot.walkTopDown().filter { it.isFile }.associate { it.path to it.length() }
        assertTrue(trash.keys.any { it.endsWith(".bnp") })
        val rows = library.rows()
        val notes = library.pageFiles()

        val start = sizes()
        fun freed() = start.values.sum() - sizes().values.sum()
        fun makeRoom(bytes: Long) = StorageOrder(::freed, app.librarySafety.order).makeRoom(bytes)

        assertTrue(makeRoom(1))
        assertEquals("pictures first, and they are enough", start + ("pictures" to 0L), sizes())
        assertTrue(makeRoom(start.getValue("pictures") + 1))
        assertEquals("the older state is enough", 1, app.earlierStates.of(filled.notes, page).size)
        assertEquals(start["copies"], sizes()["copies"])
        assertTrue(makeRoom(start.getValue("pictures") + start.getValue("earlier") + 1))
        assertEquals(0L, sizes()["earlier"])
        assertFalse("there is no more to be had", makeRoom(Long.MAX_VALUE))
        assertEquals("the newest copy stays", 1, app.librarySafety.copies.list().size)

        library.assertRows(rows)
        assertEquals(notes, library.pageFiles())
        assertEquals(trash, app.files.trashRoot.walkTopDown().filter { it.isFile }.associate { it.path to it.length() })
        assertEquals("ink", replaced.readText())
    }

    /** A page that cannot be read: its earlier states may be all there is of it. */
    @Test
    fun statesOfADamagedPageStayHoweverFullTheTabletIs() = runBlocking {
        library.start()
        val filled = library.fill()
        val page = library.pageIds(filled.notes)[0]
        library.app.earlierStates.keepPresent(filled.notes, page)
        library.app.pageStore.invalidateAll()
        library.pageFile(filled.notes, page).writeBytes(ByteArray(300) { 7 })
        val before = library.app.earlierStates.sizeBytes()
        assertTrue(before > 0)
        library.app.librarySafety.makeRoom(Long.MAX_VALUE)
        assertEquals(before, library.app.earlierStates.sizeBytes())
    }

    /** A photo that was just taken for a page lies among the shared files until it is on the page. */
    @Test
    fun whatIsOnItsWayToAPageIsNoOldPicture() {
        library.start()
        val files = library.app.files
        val old = File(files.exportsDir, "Physik.pdf").apply { writeText("pdf"); setLastModified(System.currentTimeMillis() - 2 * 60 * 60 * 1000) }
        val photo = File(files.exportsDir, "camera_1.jpg").apply { writeText("photo") }
        library.app.librarySafety.makeRoom(Long.MAX_VALUE)
        assertFalse(old.exists())
        assertTrue(photo.isFile)
    }
}
