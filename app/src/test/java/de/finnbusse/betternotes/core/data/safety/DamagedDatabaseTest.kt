package de.finnbusse.betternotes.core.data.safety

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.LibraryState
import de.finnbusse.betternotes.core.data.IntegrityEvent
import de.finnbusse.betternotes.core.data.db.DatabaseSafety
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.io.RandomAccessFile
import kotlin.random.Random

/**
 * Whatever a part of the database file is overwritten with, the next start shows the whole
 * library: also where SQLite notices nothing, or only later (`docs/DATA-SAFETY.md`, "The library
 * can be rebuilt").
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class DamagedDatabaseTest {
    private val library = SafeLibrary()
    private lateinit var filled: SafeLibrary.Filled
    private lateinit var image: DiskImage
    private var pageSize = 0
    private val roots = LinkedHashMap<String, Int>()
    private lateinit var rows: Map<String, List<String>>

    @After
    fun tearDown() = library.close()

    /** A library that was in use, as it lies on the disk after the app was left and stopped. */
    private fun prepare() {
        library.start()
        filled = library.fill()
        library.leave()
        rows = library.rows("open_tabs")
        library.stop()
        library.offline { db ->
            db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
            pageSize = db.pageSize.toInt()
            db.rawQuery("SELECT name, rootpage FROM sqlite_master WHERE rootpage > 0", null).use { while (it.moveToNext()) roots[it.getString(0)] = it.getInt(1) }
        }
        image = DiskImage(library.context, File(library.context.cacheDir, "image")).take()
    }

    private fun damaged(damage: (RandomAccessFile) -> Unit) = library.restart(background = false) {
        image.put()
        RandomAccessFile(library.database, "rw").use(damage)
    }

    private fun RandomAccessFile.fill(page: Int, from: Int = 0, bytes: ByteArray) {
        seek((page - 1L) * pageSize + from)
        write(bytes)
    }

    /** What `BetterNotesApp` does after the library was opened, the indexer included. */
    private fun background() = runBlocking {
        library.app.librarySafety.settleLeftovers()
        library.app.librarySafety.afterStart(settle = 0)
        for (id in listOf(filled.notes, filled.board, filled.trashed)) {
            runCatching { library.app.db.searchDao().getIndexStatesForDocument(id) }
            runCatching { library.app.db.safetyDao().getSearchRows(id) }
        }
        withTimeout(20_000) { library.app.libraryState.first { it == LibraryState.READY } }
    }

    /** What the library, its trash and the editor read. */
    private fun readEverything() = runBlocking {
        val db = library.app.db
        db.folderDao().getAll()
        db.tabDao().getAll()
        db.safetyDao().getTags()
        db.safetyDao().getDocumentTags()
        db.safetyDao().getRecordings()
        db.safetyDao().getDocuments().associate { it.id to db.pageDao().getForDocument(it.id).map { page -> page.id } }
    }

    private fun assertWhole(what: String) {
        val pages = readEverything()
        for (id in listOf(filled.notes, filled.board, filled.trashed)) assertTrue("$what: $id is missing in ${pages.keys}", id in pages)
        for (file in library.docs.walkTopDown().filter { it.name.endsWith(".bnp") }) {
            assertTrue("$what: nobody has page ${file.name}", pages.values.any { file.nameWithoutExtension in it })
        }
    }

    @Test
    fun aTableThatWasOverwrittenIsNoReasonToStayClosedOrEmpty() {
        prepare()
        for ((table, root) in roots) {
            for ((kind, bytes) in listOf("whole" to ByteArray(pageSize), "end" to ByteArray(512))) {
                damaged { it.fill(root, pageSize - bytes.size, bytes) }
                assertEquals("$table, $kind", LibraryState.READY, library.app.libraryState.value)
                background()
                assertWhole("$table, $kind")
            }
        }
    }

    @Test
    fun rowsThatNoLongerMakeSenseAreRebuilt() {
        prepare()
        for ((what, statement) in listOf(
            "folder without a name" to "UPDATE folders SET name = NULL",
            "notebook without a title" to "UPDATE documents SET title = NULL WHERE id = '${filled.notes}'",
            "unknown paper" to "UPDATE pages SET template = 'QXLED' WHERE docId = '${filled.notes}'",
            "unknown kind of notebook" to "UPDATE documents SET type = 'NOTEBOOJ'",
            "page of nobody" to "UPDATE pages SET docId = NULL WHERE position = 1",
            "tag without a name" to "UPDATE tags SET name = NULL",
            "not recognised by Room" to "DELETE FROM room_master_table",
            "not the same for Room" to "UPDATE room_master_table SET identity_hash = '301587d30d7293a2d156faee02f19d2b'",
            "a table that is gone" to "DROP TABLE recordings",
            "a version that never was" to "PRAGMA user_version = 1509949441",
        )) {
            library.stop()
            image.put()
            withoutRules { it.execSQL(statement) }
            library.restart(background = false)
            assertEquals(what, LibraryState.READY, library.app.libraryState.value)
            background()
            assertWhole(what)
            library.assertRows(rows, "open_tabs")
            assertTrue("$what: it was told", library.app.integrity.pending.value.any { it is IntegrityEvent.LibraryRebuilt && it.wholeLibrary })
            assertTrue("$what: the database is kept", DatabaseSafety.copies(library.context).any { it.name.startsWith("damaged-") })
        }
    }

    /** Changes rows as if the columns had no rules: bytes on a disk have none. */
    private fun withoutRules(change: (SQLiteDatabase) -> Unit) {
        val definitions = LinkedHashMap<String, String>()
        library.offline { db ->
            db.rawQuery("SELECT name, sql FROM sqlite_master WHERE type = 'table' AND sql LIKE '%NOT NULL%'", null).use { while (it.moveToNext()) definitions[it.getString(0)] = it.getString(1) }
            db.execSQL("PRAGMA writable_schema = ON")
            for ((name, sql) in definitions) db.execSQL("UPDATE sqlite_master SET sql = ? WHERE name = ?", arrayOf(sql.replace(" NOT NULL", ""), name))
        }
        library.offline(change)
        library.offline { db ->
            db.execSQL("PRAGMA writable_schema = ON")
            for ((name, sql) in definitions) db.execSQL("UPDATE sqlite_master SET sql = ? WHERE name = ?", arrayOf(sql, name))
        }
    }

    /** Between the moment the library is shown and the first look of the background. */
    @Test
    fun damageThatIsFoundRightAfterTheStartIsMendedAtOnce() {
        prepare()
        damaged { }
        library.app.db.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
        RandomAccessFile(library.database, "rw").use { it.fill(roots.getValue("pages"), 0, ByteArray(pageSize)) }
        val end = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < end && library.app.integrity.pending.value.isEmpty()) {
            runCatching { runBlocking { library.app.db.pageDao().getForDocument(filled.notes) } }
            Thread.sleep(20)
        }
        runBlocking { withTimeout(20_000) { library.app.libraryState.first { it == LibraryState.READY } } }
        library.assertRows(rows, "open_tabs")
        background()
        assertWhole("after the background")
    }

    @Test
    fun aDatabaseOfALaterVersionIsNeverReplaced() {
        prepare()
        library.offline {
            it.execSQL("UPDATE room_master_table SET identity_hash = 'of a later version'")
            it.version = 2
        }
        fun content() = library.offlineRows("SELECT id, title FROM documents ORDER BY id") + library.offlineRows("PRAGMA user_version")
        val before = content()
        runBlocking {
            val app = de.finnbusse.betternotes.app.AppContainer(library.context)
            app.libraryState.value = LibraryState.RECOVERING
            de.finnbusse.betternotes.feature.settings.backup.BackupManager(app).recoverInterruptedRestore()
            assertEquals("closed, and it can be tried again", LibraryState.BLOCKED, app.libraryState.value)
            runCatching { app.db.close() }
        }
        assertEquals(before, content())
        assertTrue(DatabaseSafety.copies(library.context).none { it.name.startsWith("damaged-") })
    }

    @Test
    fun noPageOfTheDatabaseIsNeededToFindEveryNotebook() {
        prepare()
        val random = Random(42)
        val count = (library.database.length() / pageSize).toInt()
        for (page in 1..count) {
            for ((kind, change) in listOf<Pair<String, (RandomAccessFile) -> Unit>>(
                "zeros" to { it.fill(page, 0, ByteArray(pageSize)) },
                "end of zeros" to { it.fill(page, pageSize - 512, ByteArray(512)) },
                "noise" to { it.fill(page, 0, random.nextBytes(pageSize)) },
                "some bits" to { file -> repeat(12) { file.fill(page, random.nextInt(pageSize), random.nextBytes(1)) } },
            )) {
                val what = "page $page of $count, $kind"
                damaged(change)
                assertEquals(what, LibraryState.READY, library.app.libraryState.value)
                background()
                assertWhole(what)
            }
        }
    }
}
