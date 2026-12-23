package de.finnbusse.betternotes.core.data.safety

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.data.TransferStep
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.DocumentType
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

/**
 * Pages that are moved to another notebook: the file they leave behind is the last good copy until
 * the page has arrived (`docs/DATA-SAFETY.md`, "Moving pages between notebooks").
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class MoveArrivalTest {
    private val library = SafeLibrary()
    private val app get() = library.app
    private lateinit var from: String
    private lateinit var to: String
    private lateinit var page: String

    @After
    fun tearDown() = library.close()

    /** Two notebooks; one page of the first has four strokes, three of them in its previous generation. */
    private fun prepare() = runBlocking {
        library.start()
        from = app.library.createDocument(DocumentType.NOTEBOOK, "Mathe").id
        app.pages.addPage(from)
        to = app.library.createDocument(DocumentType.NOTEBOOK, "Physik").id
        page = library.pageIds(from)[1]
        repeat(3) { library.ink(from, page, 100f + 40 * it) }
        app.pageStore.flushAll()
        library.ink(from, page, 300f)
        library.leave()
    }

    private fun strokes(docId: String): List<Int> = runBlocking {
        library.pageIds(docId).map { id -> app.pageStore.withPage(docId, id) { NativeEngine.pageElementCount(it.handle, NativeEngine.KIND_STROKE) } }
    }

    private fun filesOf(docId: String, pageId: String) = File(library.docs, "$docId/pages").list().orEmpty().filter { it.startsWith(pageId) }.sorted()

    /** Moves the page and ends the app right after the commit; returns the new id of the page. */
    private fun moveAndDie(): String {
        app.pages.transferFault = { if (it == TransferStep.COMMITTED) throw IOException("killed") }
        runBlocking { runCatching { app.pages.transferPages(from, listOf(page), to, move = true) } }
        return library.pageIds(to).last().also { assertEquals("the move was committed", 2, library.pageIds(to).size) }
    }

    private fun flip(file: File) = file.writeBytes(file.readBytes().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 0x20).toByte() })

    @Test
    fun aPageThatWasLostOnItsWayGetsItsContentFromWhereItCame() {
        prepare()
        val image = DiskImage(library.context, File(library.context.cacheDir, "moved")).let {
            val moved = moveAndDie()
            library.stop()
            it.take() to moved
        }
        val (disk, moved) = image
        for ((what, damage) in listOf<Pair<String, (File) -> Unit>>(
            "whole" to { },
            "gone" to { it.delete() },
            "gone with everything" to { it.delete(); File(it.path + ".prev").delete() },
            "one bit" to ::flip,
            "one bit, nothing before" to { flip(it); File(it.path + ".prev").delete() },
            "empty" to { it.writeBytes(ByteArray(0)); File(it.path + ".prev").delete() },
            "zeros" to { it.writeBytes(ByteArray(it.length().toInt())); File(it.path + ".prev").delete() },
        )) {
            library.stop()
            disk.put()
            damage(library.pageFile(to, moved))
            library.restart()
            assertEquals("$what: the page has everything", listOf(0, 4), strokes(to))
            assertEquals("$what: and is nowhere else", listOf(0), strokes(from))
            assertEquals("$what: nothing is left behind", emptyList<String>(), filesOf(from, page))
        }
    }

    /** The reader may have found the good state before already, and saved it as the page. */
    @Test
    fun aPageThatWasOpenedDamagedFirstIsKeptTwice() {
        prepare()
        val moved = moveAndDie()
        library.restart(background = false) { flip(library.pageFile(to, moved)) }
        library.ink(to, moved, 400f)
        runBlocking { app.pageStore.flushAll() }
        library.restart()
        assertEquals("what was found with the new stroke, and what was moved", listOf(0, 4, 4), strokes(to))
    }

    @Test
    fun aMovedPageInTheTrashGetsItsContentThere() {
        prepare()
        val moved = moveAndDie()
        library.restart(background = false)
        runBlocking { app.pages.deletePages(to, listOf(moved)) }
        library.restart { flip(File(app.files.trashDir(to), "$moved/$moved.bnp")); File(app.files.trashDir(to), "$moved/$moved.bnp.prev").delete() }
        assertEquals("not asked about twice", listOf(0), strokes(from))
        runBlocking {
            app.trash.refresh()
            assertEquals(0, app.trash.restore(app.trash.items.value).failed)
        }
        assertEquals(listOf(0, 4), strokes(to))
    }

    /**
     * The sync of the commit fails: it is taken back for this process, but it stands in the log, and
     * the next start may read it.
     */
    @Test
    fun aCommitThatFailedAndComesBackHasItsPages() = failedCommit(notesFail = false)

    /** With a storage that fails altogether nothing else can be written either. */
    @Test
    fun theSameWhenNothingElseCanBeWritten() = failedCommit(notesFail = true)

    private fun failedCommit(notesFail: Boolean) {
        prepare()
        library.sql("CREATE TABLE before AS SELECT * FROM pages")
        val committed = DiskImage(library.context, File(library.context.cacheDir, "committed"))
        val blocker = File(library.docs, "..deleted.json.part")
        var failing: SQLiteDatabase? = null
        app.pages.transferFault = {
            if (it == TransferStep.COMMITTED) {
                committed.take()
                library.sql("DELETE FROM pages")
                library.sql("INSERT INTO pages SELECT * FROM before")
                if (notesFail) blocker.mkdirs()
                failing = SQLiteDatabase.openDatabase(library.database.path, null, SQLiteDatabase.OPEN_READWRITE).apply { beginTransactionNonExclusive() }
                throw IOException("sync failed")
            }
        }
        assertTrue(runBlocking { runCatching { app.pages.transferPages(from, listOf(page), to, move = true) } }.isFailure)
        failing!!.run { endTransaction(); close() }
        assertEquals("the page is where it was", listOf(0, 4), strokes(from))
        library.stop()
        val asItWas = DiskImage(library.context, File(library.context.cacheDir, "as-it-was")).take()

        library.restart { File(library.context.cacheDir, "committed/databases").copyRecursively(library.database.parentFile!!, overwrite = true); blocker.delete() }
        assertEquals("the commit came back", listOf(0, 4), strokes(to))
        assertEquals(listOf(0), strokes(from))

        library.stop()
        asItWas.put()
        library.restart { blocker.delete() }
        assertEquals("the commit did not come back", listOf(0, 4), strokes(from))
        assertEquals(listOf(0), strokes(to))
        assertEquals("the copies in the other notebook are gone", 0, File(library.docs, "$to/pages").listFiles().orEmpty().count { it.name.endsWith(".bnp") && it.length() > 32 })
    }

    @Test
    fun aMoveThatWasCutShortWhileItCopiedLeavesNoPage() {
        prepare()
        val rows = library.rows()
        val source = library.pageFile(from, page)
        for ((id, files) in mapOf("first" to listOf(""), "second" to listOf(".prev"), "third" to listOf("", ".prev"))) {
            library.restart { for (suffix in files) File(source.path + suffix).copyTo(File(library.docs, "$to/pages/$id.bnp$suffix")) }
            library.assertRows(rows)
            assertEquals("$files", emptyList<String>(), filesOf(to, id))
        }
    }
}
