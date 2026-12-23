package de.finnbusse.betternotes.feature.settings

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.feature.settings.backup.DocumentsFolder
import de.finnbusse.betternotes.feature.settings.backup.MediaStoreFolder
import de.finnbusse.betternotes.feature.settings.backup.SharedFolder
import de.finnbusse.betternotes.feature.settings.backup.SharedFolderException
import de.finnbusse.betternotes.feature.settings.backup.SharedFolderException.Reason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException

/** The real ways into the shared storage: MediaStore (a stand-in of the system's provider) and plain files. */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class MediaStoreFolderTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var media: FakeMediaProvider
    private lateinit var folder: SharedFolder

    @Before
    fun setUp() {
        media = Robolectric.setupContentProvider(FakeMediaProvider::class.java, MediaStore.AUTHORITY)
        folder = MediaStoreFolder(context)
    }

    private fun SharedFolder.write(dir: String, name: String, text: String) = create(dir, name) { it.write(text.toByteArray()) }

    private fun failure(block: () -> Unit): Reason? = (runCatching(block).exceptionOrNull() as? SharedFolderException)?.reason

    @Test
    fun aFileIsMadeBelowDocumentsAndReadBack() {
        val made = folder.write("2026-12-23-abc123/docs", "a-0123.zip", "Inhalt")
        assertEquals(6L, made.size)
        assertEquals("Documents/BetterNotes/2026-12-23-abc123/docs/", media.value(made.key, "relative_path"))
        assertEquals("0", media.value(made.key, "is_pending"))
        val listed = folder.list().single()
        assertEquals("2026-12-23-abc123/docs" to "a-0123.zip", listed.dir to listed.name)
        assertEquals(6L, listed.size)
        assertEquals("Inhalt", folder.open(listed).use { it.readBytes().decodeToString() })
        folder.delete(listed)
        assertTrue(folder.list().isEmpty())
    }

    @Test
    fun onlyTheOwnFolderIsLookedAt() {
        media.add("Documents/BetterNotesX/", "index.json", "fremd")
        media.add("Documents/", "Brief.txt", "fremd")
        folder.write("", "Lies mich.txt", "Hallo")
        assertEquals(listOf("" to "Lies mich.txt"), folder.list().map { it.dir to it.name })
    }

    @Test
    fun aFileThatIsNotCompleteIsNotThere() {
        val during = ArrayList<Int>()
        assertEquals(Reason.FAILED, failure {
            folder.create("x", "a.zip") {
                it.write(ByteArray(10))
                during += folder.list().size
                throw IOException("broken")
            }
        })
        assertEquals(listOf(0), during)
        assertEquals("nothing stays of it", 0, media.count())

        // The process was killed: the row stays pending until the next run clears it.
        media.add("Documents/BetterNotes/x/docs/", "b.zip", "halb", pending = true)
        media.add("Documents/BetterNotes/y/", "c.zip", "andere", pending = true)
        assertTrue(folder.list().isEmpty())
        folder.clearUnfinished("x")
        assertEquals(1, media.count())
    }

    @Test
    fun aNameThatIsTakenByAFileTheAppCannotSeeIsNoticed() {
        media.add("Documents/BetterNotes/x/", "index.json", "alt", mine = false)
        assertTrue(folder.list().isEmpty())
        assertEquals(Reason.NAME_TAKEN, failure { folder.write("x", "index.json", "neu") })
        assertEquals("only the old one is left", 1, media.count())
    }

    @Test
    fun whatTheSystemSaysIsToldApart() {
        media.fail = IllegalArgumentException("Volume external_primary not found")
        assertEquals(Reason.UNAVAILABLE, failure { folder.list() })
        assertEquals(Reason.UNAVAILABLE, failure { folder.write("x", "a", "b") })
        media.fail = null
        assertEquals(Reason.FULL, failure { folder.create("x", "a") { throw IOException("write failed: ENOSPC (No space left on device)") } })
        assertTrue(runCatching { folder.create("x", "a") { throw CancellationException() } }.exceptionOrNull() is CancellationException)
        assertEquals(0, media.count())
    }

    @Test
    fun onOlderAndroidTheFolderIsUsedOnceTheUserAllowedIt() {
        val root = File(context.cacheDir, "Documents/BetterNotes")
        val files = DocumentsFolder(context, root)
        assertFalse(files.allowed)
        assertEquals(Reason.UNAVAILABLE, failure { files.write("x", "a", "b") })
        assertFalse(root.exists())

        shadowOf(context as Application).grantPermissions(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        assertTrue(files.allowed)
        files.write("x/docs", "a.zip", "Inhalt")
        files.write("x", "index.json.part", "vollständig")
        assertEquals(Reason.NAME_TAKEN, failure { files.write("x/docs", "a.zip", "anders") })
        assertEquals(setOf("x/docs/a.zip", "x/index.json.part"), files.list().map { "${it.dir}/${it.name}" }.toSet())
        runCatching { files.create("x/docs", "b.zip") { it.write(1); assertEquals(2, files.list().size); throw IOException() } }
        File(root, "x/docs/c.zip.unfinished").writeText("halb")
        assertEquals(2, files.list().size)
        files.clearUnfinished("x")
        assertEquals(listOf("a.zip"), File(root, "x/docs").list()!!.toList())
        files.list().forEach(files::delete)
        assertFalse("empty folders go", File(root, "x").exists())
    }
}

/** What the app uses of the system's MediaStore: rows in SQLite, files on disk, names made unique, other apps' files hidden. */
class FakeMediaProvider : ContentProvider() {
    private lateinit var db: SQLiteDatabase
    var fail: RuntimeException? = null

    override fun onCreate(): Boolean {
        db = SQLiteDatabase.create(null)
        db.execSQL("CREATE TABLE files (_id INTEGER PRIMARY KEY AUTOINCREMENT, _display_name TEXT, relative_path TEXT, mime_type TEXT, _size INTEGER, date_modified INTEGER, is_pending INTEGER DEFAULT 0, mine INTEGER DEFAULT 1)")
        return true
    }

    private fun file(id: String) = File(context!!.cacheDir, "media-$id")

    fun value(id: String, column: String): String? = db.rawQuery("SELECT $column FROM files WHERE _id = ?", arrayOf(id)).use { if (it.moveToFirst()) it.getString(0) else null }

    fun count(): Int = db.rawQuery("SELECT COUNT(*) FROM files", null).use { it.moveToFirst(); it.getInt(0) }

    fun add(path: String, name: String, text: String, pending: Boolean = false, mine: Boolean = true) {
        val id = db.insert("files", null, ContentValues().apply {
            put("relative_path", path); put("_display_name", name); put("is_pending", if (pending) 1 else 0); put("mine", if (mine) 1 else 0); put("_size", text.length)
        })
        file(id.toString()).writeText(text)
    }

    private fun idOf(uri: Uri): String? = uri.lastPathSegment?.takeIf { it.toLongOrNull() != null }

    override fun query(uri: Uri, projection: Array<out String>?, queryArgs: Bundle?, cancellationSignal: CancellationSignal?): Cursor {
        fail?.let { throw it }
        val selection = queryArgs?.getString(ContentResolver.QUERY_ARG_SQL_SELECTION)
        val args = queryArgs?.getStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS).orEmpty()
        val pending = queryArgs?.getInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_EXCLUDE)
        val where = listOfNotNull(
            "mine = 1",
            idOf(uri)?.let { "_id = $it" },
            selection?.let { "($it)" },
            if (idOf(uri) != null) null else if (pending == MediaStore.MATCH_ONLY) "is_pending = 1" else "is_pending = 0",
        ).joinToString(" AND ")
        return db.query("files", projection, where, args, null, null, null)
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor =
        query(uri, projection, Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, selectionArgs?.map { it }?.toTypedArray())
        }, null)

    override fun insert(uri: Uri, values: ContentValues?): Uri {
        fail?.let { throw it }
        assertEquals("application/octet-stream", values!!.getAsString("mime_type"))
        val id = db.insert("files", null, values)
        file(id.toString()).createNewFile()
        return ContentUris.withAppendedId(uri, id)
    }

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int {
        val id = idOf(uri)!!
        // The file gets its name now; one that exists, whoever it belongs to, keeps it.
        val taken = db.rawQuery(
            "SELECT 1 FROM files a JOIN files b ON a._display_name = b._display_name AND a.relative_path = b.relative_path WHERE a._id = ? AND b._id != a._id AND b.is_pending = 0",
            arrayOf(id),
        ).use { it.moveToFirst() }
        if (taken) values!!.put("_display_name", value(id, "_display_name") + " (1)")
        values!!.put("_size", file(id).length())
        return db.update("files", values, "_id = ?", arrayOf(id))
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
        file(idOf(uri)!!).delete()
        return db.delete("files", "_id = ? AND mine = 1", arrayOf(idOf(uri)))
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor = ParcelFileDescriptor.open(file(idOf(uri)!!), ParcelFileDescriptor.parseMode(mode))

    override fun getType(uri: Uri): String? = null
}
