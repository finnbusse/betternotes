package de.finnbusse.betternotes.core.data.db

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.data.SettingsRepository
import de.finnbusse.betternotes.core.data.settingsCorruptionHandler
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.ThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/**
 * The database is never changed, replaced or dropped without a copy
 * (`docs/ARCHITECTURE.md`, "Database schema changes").
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class DatabaseSafetyTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val dbFile: File get() = context.getDatabasePath(AppDatabase.NAME)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After
    fun tearDown() {
        scope.cancel()
    }

    /** A database file as an app with schema [version] left it, holding one row. */
    private fun databaseOfVersion(version: Int, title: String = "Analysis II") {
        dbFile.parentFile!!.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { db ->
            db.execSQL("CREATE TABLE IF NOT EXISTS notes (title TEXT NOT NULL)")
            db.execSQL("INSERT INTO notes (title) VALUES (?)", arrayOf(title))
            db.version = version
        }
    }

    private fun titlesIn(file: File): List<String> =
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT title FROM notes", null).use { c -> generateSequence { if (c.moveToNext()) c.getString(0) else null }.toList() }
        }

    /**
     * Android 8 to 11 have a SQLite that refuses to go through an index that neither narrows down
     * nor gives the order: the library would not open there at all.
     */
    @Test
    fun everyIndexIsGoneThroughInItsOwnOrder() {
        val db = AppDatabase.inMemory(context)
        try {
            val asked = db.openHelper.readableDatabase
            val indexes = asked.query("SELECT name, tbl_name FROM sqlite_master WHERE type = 'index' AND tbl_name NOT LIKE 'search%'")
                .use { c -> generateSequence { if (c.moveToNext()) c.getString(0) to c.getString(1) else null }.toList() }
            assertTrue(indexes.toString(), indexes.size > 8)
            for ((index, table) in indexes) {
                val columns = asked.query("PRAGMA index_info(`$index`)").use { c -> generateSequence { if (c.moveToNext()) c.getString(2) else null }.toList() }
                val plan = asked.query("EXPLAIN QUERY PLAN " + LibraryReading.throughAll(table, index, columns))
                    .use { c -> generateSequence { if (c.moveToNext()) c.getString(3) else null }.toList() }
                assertTrue("$plan", plan.size == 1 && "INDEX $index" in plan.single())
            }
        } finally {
            db.close()
        }
    }

    @Test
    fun aDatabaseOfAnOlderSchemaIsCopiedBeforeItIsOpened() {
        databaseOfVersion(3)
        assertEquals(3, DatabaseSafety.storedVersion(dbFile))

        val copy = DatabaseSafety.copyBeforeUpgrade(context, AppDatabase.NAME, currentVersion = 4, now = 1_760_000_000_000)
        assertNotNull(copy)
        assertTrue(copy!!.name.startsWith("v3-"))
        assertEquals(listOf("Analysis II"), titlesIn(File(copy, AppDatabase.NAME)))
        assertTrue("outside what cloud backup and device transfer carry", copy.path.startsWith(context.noBackupFilesDir.path))
    }

    @Test
    fun onlyTheLastTwoCopiesAreKept() {
        databaseOfVersion(3)
        val copies = (1..4).map { DatabaseSafety.copyBeforeUpgrade(context, AppDatabase.NAME, currentVersion = 4, now = 1_760_000_000_000 + it * 86_400_000L)!! }
        assertEquals(copies.takeLast(DatabaseSafety.KEEP).map { it.name }, DatabaseSafety.copies(context).map { it.name })
        // The same second twice (two starts in a row) does not overwrite a copy.
        val again = DatabaseSafety.copyBeforeUpgrade(context, AppDatabase.NAME, currentVersion = 4, now = 1_760_000_000_000 + 4 * 86_400_000L)!!
        assertFalse(again.name == copies.last().name)
    }

    @Test
    fun aDatabaseOfTheCurrentSchemaOrNoDatabaseNeedsNoCopy() {
        assertNull(DatabaseSafety.storedVersion(dbFile))
        assertNull(DatabaseSafety.copyBeforeUpgrade(context, AppDatabase.NAME, currentVersion = 4))
        databaseOfVersion(4)
        assertNull(DatabaseSafety.copyBeforeUpgrade(context, AppDatabase.NAME, currentVersion = 4))
        assertTrue(DatabaseSafety.copies(context).isEmpty())
    }

    @Test
    fun openingTheLibraryDatabaseOfTheCurrentSchemaMakesNoCopy() {
        // The hook in AppDatabase.create with the schema version the app really has: nothing to copy.
        val db = AppDatabase.create(context)
        runBlocking { db.safetyDao().getDocumentIds() }
        db.close()
        assertEquals(AppDatabase.VERSION, DatabaseSafety.storedVersion(dbFile))
        assertTrue(DatabaseSafety.copies(context).isEmpty())
        AppDatabase.create(context).close()
        assertTrue(DatabaseSafety.copies(context).isEmpty())
    }

    @Test
    fun aDatabaseWhoseVersionIsOnlyInTheWriteAheadLogIsStillCopied() {
        // Room writes the library and the process dies before anything is checkpointed.
        val db = AppDatabase.create(context)
        runBlocking { db.folderDao().upsert(FolderEntity("f1", null, "Schule", 0, 1L, 1L)) }
        val wal = File(dbFile.path + "-wal")
        val walBefore = wal.readBytes()
        assertTrue("the log holds the changes", walBefore.isNotEmpty())
        val stored = DatabaseSafety.storedVersion(dbFile)!!
        assertTrue("the header is either still empty or already current", stored == 0 || stored == AppDatabase.VERSION)

        // A later version starts: the copy is made, with the version SQLite really has.
        val copy = DatabaseSafety.copyBeforeUpgrade(context, AppDatabase.NAME, currentVersion = AppDatabase.VERSION + 1)
        assertNotNull(copy)
        assertTrue(copy!!.name.startsWith("v${AppDatabase.VERSION}-"))
        assertEquals(AppDatabase.VERSION, DatabaseSafety.versionThroughSqlite(context, File(copy, AppDatabase.NAME)))
        // Finding the version changed nothing Room uses, and Room goes on working.
        assertArrayEquals(walBefore, wal.readBytes())
        assertFalse(File(DatabaseSafety.directory(context), "probe.part").exists())
        assertEquals("Schule", runBlocking { db.folderDao().get("f1") }!!.name)
        db.close()
    }

    @Test
    fun aDatabaseWithOnlyItsLogInTheHeaderIsFoundThroughSqlite() {
        // Same as above without Room: an explicit write-ahead log, never checkpointed.
        val source = File(dbFile.parentFile, "source.db")
        dbFile.parentFile!!.mkdirs()
        val open = SQLiteDatabase.openOrCreateDatabase(source, null)
        open.enableWriteAheadLogging()
        open.rawQuery("PRAGMA wal_autocheckpoint=0", null).use { it.moveToFirst() }
        open.execSQL("CREATE TABLE notes (title TEXT NOT NULL)")
        open.execSQL("INSERT INTO notes (title) VALUES ('Analysis II')")
        open.version = 3
        File(source.path).copyTo(dbFile, overwrite = true)
        File(source.path + "-wal").copyTo(File(dbFile.path + "-wal"), overwrite = true)
        open.close()
        assertEquals("the header does not know the version yet", 0, DatabaseSafety.storedVersion(dbFile))

        val copy = DatabaseSafety.copyBeforeUpgrade(context, AppDatabase.NAME, currentVersion = 4)
        assertNotNull(copy)
        assertTrue(copy!!.name.startsWith("v3-"))
        assertEquals(listOf("Analysis II"), titlesIn(File(copy, AppDatabase.NAME)))
        assertTrue("the originals are untouched", File(dbFile.path + "-wal").length() > 0)
        assertEquals(0, DatabaseSafety.storedVersion(dbFile))
        assertNull("the current version needs no copy", DatabaseSafety.copyBeforeUpgrade(context, AppDatabase.NAME, currentVersion = 3))
    }

    @Test
    fun startsAfterAMigrationNeverPushTheCopyFromBeforeItOut() {
        // Schema 3 is copied, then migrated to 4. The new version number is still in the log only.
        databaseOfVersion(3)
        val real = DatabaseSafety.copyBeforeUpgrade(context, AppDatabase.NAME, currentVersion = 4, now = 1_760_000_000_000)!!
        val open = SQLiteDatabase.openDatabase(dbFile.path, null, SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING)
        open.rawQuery("PRAGMA wal_autocheckpoint=0", null).use { it.moveToFirst() }
        open.execSQL("ALTER TABLE notes ADD COLUMN colour INTEGER")
        open.version = 4
        assertEquals("the file itself does not know yet", 3, DatabaseSafety.storedVersion(dbFile))

        for (start in 1..4) {
            assertNull(
                "nothing is left to migrate at start $start",
                DatabaseSafety.copyBeforeUpgrade(context, AppDatabase.NAME, currentVersion = 4, now = 1_760_000_000_000 + start * 60_000L),
            )
        }
        assertEquals(listOf(real.name), DatabaseSafety.copies(context).map { it.name })
        assertEquals(listOf("Analysis II"), titlesIn(File(real, AppDatabase.NAME)))
        open.close()
    }

    @Test
    fun aMigrationThatFailsAtEveryStartKeepsTheCopiesOfTheUpgradeBefore() {
        databaseOfVersion(3)
        val before = DatabaseSafety.copyBeforeUpgrade(context, AppDatabase.NAME, currentVersion = 4, now = 1_760_000_000_000)!!
        // The step to 4 went well; the one to 5 fails, and the app is started again and again.
        SQLiteDatabase.openDatabase(dbFile.path, null, SQLiteDatabase.OPEN_READWRITE).use { it.version = 4 }
        val later = (1..5).map { DatabaseSafety.copyBeforeUpgrade(context, AppDatabase.NAME, currentVersion = 5, now = 1_770_000_000_000 + it * 60_000L)!! }
        assertEquals(listOf(before.name) + later.takeLast(DatabaseSafety.KEEP).map { it.name }, DatabaseSafety.copies(context).map { it.name })
    }

    @Test
    fun aDatabaseOfANewerSchemaIsNotOpenedAndStaysUntouched() {
        val newer = AppDatabase.VERSION + 98
        databaseOfVersion(newer)

        val db = AppDatabase.create(context)
        assertThrows(IllegalStateException::class.java) { runBlocking { db.safetyDao().getDocumentIds() } }
        runCatching { db.close() }

        // No destructive fallback: the newer database is still there, with its version and its rows.
        assertEquals(newer, DatabaseSafety.storedVersion(dbFile))
        assertEquals(listOf("Analysis II"), titlesIn(dbFile))
        assertTrue("and nothing was copied or replaced", DatabaseSafety.copies(context).isEmpty())
    }

    @Test
    fun aCorruptDatabaseIsCopiedBeforeTheFrameworkReplacesIt() {
        dbFile.parentFile!!.mkdirs()
        val garbage = ByteArray(8192) { (it * 31 % 251).toByte() }
        dbFile.writeBytes(garbage)
        assertEquals(-1, DatabaseSafety.storedVersion(dbFile))

        var reported: File? = null
        var calls = 0
        val db = AppDatabase.create(context) { copy ->
            reported = copy
            calls++
        }
        // SQLite's handler removes the unreadable file; whether this first use then fails or starts
        // with an empty database depends on the platform. Either way the old bytes must still exist.
        runCatching { runBlocking { db.safetyDao().getDocumentIds() } }
        runCatching { db.close() }

        assertTrue("the app is told", calls >= 1)
        assertNotNull(reported)
        assertTrue(reported!!.name.startsWith("damaged-"))
        assertArrayEquals(garbage, File(reported, AppDatabase.NAME).readBytes())
    }

    @Test
    fun thereIsNoDestructiveFallbackInTheSources() {
        val sources = File("src/main/java")
        assertTrue("run from the app module", sources.isDirectory)
        val offenders = sources.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter { file -> file.readLines().any { line -> "fallbackToDestructive" in line && !line.trim().startsWith("*") && !line.trim().startsWith("//") } }
            .map { it.path }
            .toList()
        assertEquals("a destructive migration fallback deletes the user's library; write a Migration instead", emptyList<String>(), offenders)
    }

    @Test
    fun theSchemaOfEveryDatabaseVersionIsExported() {
        // Room writes one file per version; migrations are tested against them.
        val dir = File("schemas/${AppDatabase::class.java.name}")
        for (version in 1..AppDatabase.VERSION) assertTrue("schema $version is missing", File(dir, "$version.json").isFile)
    }

    @Test
    fun theSystemAsksBeforeItDeletesTheNotesOnUninstall() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue(Regex("""android:hasFragileUserData\s*=\s*"true"""").containsMatchIn(manifest))
    }

    @Test
    fun aSettingsFileThatCannotBeParsedFallsBackToTheDefaults() = runBlocking {
        val file = File(context.filesDir, "datastore/broken.preferences_pb")
        file.parentFile!!.mkdirs()
        file.writeBytes(ByteArray(64) { 0xFF.toByte() })
        val store = PreferenceDataStoreFactory.create(corruptionHandler = settingsCorruptionHandler, scope = scope) { file }
        val settings = SettingsRepository(store, scope)

        assertEquals(AppSettings(), settings.loaded())
        settings.update { it.copy(themeMode = ThemeMode.DARK) }
        assertEquals("and can be written again", ThemeMode.DARK, settings.loaded().themeMode)
    }

    /** Only a chosen paper is written into the fields of earlier versions; without one nothing may change by itself. */
    @Test
    fun whatIsStoredIsWhatWasAsked() = runBlocking {
        val store = PreferenceDataStoreFactory.create(scope = scope) { File(context.filesDir, "datastore/asked.preferences_pb") }
        val settings = SettingsRepository(store, scope)

        settings.update { it.copy(themeMode = ThemeMode.DARK) }
        assertEquals(AppSettings(themeMode = ThemeMode.DARK), settings.loaded())

        settings.update { it.copy(storedPaper = it.paper.with(PageSpec(595f, 842f, PaperTemplate.GRID, PaperColors.IVORY))) }
        val chosen = settings.loaded()
        assertEquals(PaperTemplate.GRID to PaperColors.IVORY, chosen.defaultTemplate to chosen.defaultPaperColor)
        settings.update { it.copy(themeMode = ThemeMode.LIGHT) }
        assertEquals(chosen.copy(themeMode = ThemeMode.LIGHT), settings.loaded())
    }
}
