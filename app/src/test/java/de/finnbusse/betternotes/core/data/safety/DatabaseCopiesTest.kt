package de.finnbusse.betternotes.core.data.safety

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.LibraryState
import de.finnbusse.betternotes.core.data.IntegrityEvent
import de.finnbusse.betternotes.core.data.db.AppDatabase
import de.finnbusse.betternotes.core.data.db.DatabaseSafety
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.feature.settings.backup.BackupManager
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

/** Copies of the healthy database, and starting when none can be made (`docs/DATA-SAFETY.md`). */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class DatabaseCopiesTest {
    private val library = SafeLibrary()
    private val copies get() = library.app.librarySafety.copies
    private val safety: File get() = DatabaseSafety.directory(library.context)

    @After
    fun tearDown() = library.close()

    private fun titlesIn(database: File): Set<String> = SQLiteDatabase.openDatabase(database.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
        db.rawQuery("SELECT title FROM documents", null).use { c -> buildSet { while (c.moveToNext()) add(c.getString(0)) } }
    }

    private fun nextDay() = library.changeState { it.copy(day = "", checked = "") }

    @Test
    fun onceADayOfUseTheDatabaseIsCopiedAndThreeCopiesStay() = runBlocking {
        library.start()
        library.fill()
        library.leave()
        library.leave()
        assertEquals("once is enough", 1, copies.list().size)
        assertEquals("with what is only in the log yet", setOf("Analysis II", "Ideen", "Alt"), titlesIn(copies.list().single().database))
        for (day in 2..5) {
            library.app.library.createDocument(DocumentType.NOTEBOOK, "Tag $day")
            nextDay()
            library.leave()
        }
        val kept = copies.list()
        assertEquals(DatabaseCopies.KEEP_DAILY, kept.size)
        assertTrue("the newest is first", "Tag 5" in titlesIn(kept.first().database))
        assertEquals(listOf(5, 4, 3), kept.map { copy -> titlesIn(copy.database).count { it.startsWith("Tag") } + 1 })
        assertTrue("nothing is left of the making", safety.list()!!.none { it.endsWith(".part") })
        assertTrue("they count as used storage", BackupManager(library.app).storageUsed() > kept.sumOf { it.database.length() })
    }

    @Test
    fun aNewVersionOfTheAppCopiesTheDatabaseBeforeItOpensIt() {
        library.start()
        library.fill()
        library.stop()
        // The version before this one, which knew no copies: the last changes are in the log.
        library.deleteCopies()
        library.restart(background = false) { library.changeState { it.copy(appVersion = 1) } }
        assertEquals(listOf("update"), copies.list().map { it.folder.name.substringBefore('-') })
        assertEquals(setOf("Analysis II", "Ideen", "Alt"), titlesIn(copies.list().single().database))
        library.restart(background = false)
        assertEquals("only once per version", 1, copies.list().size)
    }

    @Test
    fun anEmptyLibraryPushesOutNoCopy() = runBlocking {
        library.start()
        library.fill()
        library.leave()
        val before = copies.list().single().folder
        library.sql("DELETE FROM documents")
        repeat(4) { assertFalse(copies.take(DatabaseCopies.Kind.DAILY) { 0 }) }
        assertEquals(listOf(before), copies.list().map { it.folder })
    }

    @Test
    fun whereNoCopyCanBeMadeTheDatabaseIsStillReadOnlyOnceADay() {
        library.start()
        library.leave()
        val state = library.app.librarySafety.state()
        assertEquals("nothing worth a copy yet", "", state.day)
        assertEquals(java.time.LocalDate.now().toString(), state.checked)
    }

    @Test
    fun aDamagedDatabaseIsNoCopy() = runBlocking {
        library.start()
        library.fill()
        library.leave()
        val copy = copies.list().single().database
        assertEquals(true, copies.isIntact(copy))
        val bytes = copy.readBytes()
        for (i in bytes.size / 2 until bytes.size / 2 + 5000) bytes[i] = 0x5a
        copy.writeBytes(bytes)
        assertEquals(false, copies.isIntact(copy))
        val used = copies.withNewest(library.app.files.notes.read().library) { db, _ -> db != null }
        assertFalse("a damaged copy is not used", used)
        assertEquals("nor touched", bytes.toList(), copy.readBytes().toList())
    }

    @Test
    fun theWayForOlderTabletsMakesTheSameCopy() = runBlocking {
        library.start()
        library.fill()
        assertTrue("changes are in the log", File(library.database.path + "-wal").length() > 0)
        val copy = File(library.context.cacheDir, "copy.db")
        copies.copyFiles(library.database, copy)
        assertEquals(true, copies.isIntact(copy))
        assertEquals(setOf("Analysis II", "Ideen", "Alt"), titlesIn(copy))
        assertEquals(listOf("copy.db"), library.context.cacheDir.list()!!.filter { it.startsWith("copy.db") })
        assertEquals("the library goes on", 3, library.app.db.safetyDao().getDocumentIds().size)
    }

    @Test
    fun withLittleStorageNoCopyIsMadeAndOnlyTheNewestStays() = runBlocking {
        library.start()
        library.fill()
        library.leave()
        nextDay()
        library.leave()
        assertEquals(2, copies.list().size)
        val newest = copies.list().first().folder
        val full = DatabaseCopies(library.context, library.app.files, freeBytes = { DatabaseCopies.RESERVE_BYTES })
        assertFalse(full.take(DatabaseCopies.Kind.DAILY) { 0 })
        assertEquals("never the only one", listOf(newest), copies.list().map { it.folder })
        assertFalse(full.take(DatabaseCopies.Kind.DAILY) { 0 })
        assertEquals(listOf(newest), copies.list().map { it.folder })
    }

    @Test
    fun aFullTabletMakesRoomAndTouchesNoNote() = runBlocking {
        library.start()
        val filled = library.fill()
        repeat(2) { nextDay(); library.leave() }
        val reserve = File(safety, StorageReserve.FILE_NAME)
        assertEquals("put aside while there is enough", StorageReserve.BYTES, reserve.length())
        val thumb = library.app.files.thumbFile(filled.notes, "x", 1, 100).apply { writeText("picture") }
        val rows = library.rows()
        val notes = library.docs.walkTopDown().filter { it.isFile }.associate { it.path to it.length() }

        library.app.librarySafety.makeRoom(below = Long.MAX_VALUE)
        assertFalse(reserve.exists())
        assertFalse(thumb.exists())
        assertEquals(1, copies.list().size)
        library.assertRows(rows)
        assertEquals(notes, library.docs.walkTopDown().filter { it.isFile }.associate { it.path to it.length() })
        // And with enough storage nothing gives way.
        nextDay()
        library.leave()
        library.app.librarySafety.makeRoom(below = 0)
        assertEquals(StorageReserve.BYTES, reserve.length())
    }

    @Test
    fun theLibraryOpensAlthoughNoCopyCanBeMade() {
        library.start()
        library.fill()
        library.leave()
        val rows = library.rows()
        library.restart {
            // Nothing can be written into the folder of the copies, and the app was updated.
            safety.deleteRecursively()
            safety.writeText("in the way")
        }
        library.assertRows(rows)
        assertEquals(LibraryState.READY, library.app.libraryState.value)
        library.leave()
        library.assertRows(rows)
        assertTrue(library.app.integrity.pending.value.none { it is IntegrityEvent.DatabaseReplaced })
    }

    @Test
    fun onlyAMigrationWaitsForItsCopy() {
        library.start()
        library.fill()
        // The version number is only in the log, as after the first minutes of a new library.
        library.sql("PRAGMA user_version = ${AppDatabase.VERSION}")
        val name = "young.db"
        val young = library.context.getDatabasePath(name)
        File(library.database.path + "-wal").copyTo(File(young.path + "-wal"))
        library.database.copyTo(young)
        java.io.RandomAccessFile(young, "rw").use { it.seek(60); it.writeInt(0) }
        library.deleteCopies()
        safety.deleteRecursively()
        safety.parentFile!!.mkdirs()
        safety.writeText("in the way")

        assertNull("this schema is the current one", DatabaseSafety.copyBeforeUpgrade(library.context, name, AppDatabase.VERSION))
        assertThrows("no migration without a copy", IOException::class.java) {
            DatabaseSafety.copyBeforeUpgrade(library.context, name, AppDatabase.VERSION + 1)
        }
    }

    @Test
    fun theCopyIsReadWhereItIsWhenTheTabletIsTooFullForAnother() = runBlocking {
        library.start()
        library.fill()
        library.leave()
        val copy = copies.list().single().database
        val bytes = copy.readBytes().toList()
        // Nothing can take the place of the scratch copy.
        File(safety, "reading.part").writeText("in the way")
        File(safety, "reading.part").setReadOnly()
        val titles = copies.withNewest(library.app.files.notes.read().library) { db, _ -> db?.safetyDao()?.getDocuments()?.map { it.title }?.toSet() }
        assertEquals(setOf("Analysis II", "Ideen", "Alt"), titles)
        assertEquals("only read", bytes, copy.readBytes().toList())
    }
}
