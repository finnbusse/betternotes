package de.finnbusse.betternotes.feature.share

import android.content.ClipData
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.media.ExifInterface
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import de.finnbusse.betternotes.BetterNotesApp
import de.finnbusse.betternotes.MainActivity
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.appContainer
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.feature.editor.canvas.CanvasHostView
import de.finnbusse.betternotes.feature.editor.canvas.resetSettings
import de.finnbusse.betternotes.feature.editor.canvas.waitUntil
import de.finnbusse.betternotes.feature.editor.canvas.warmUpNativeGraphics
import de.finnbusse.betternotes.feature.pdf.PdfFixtures
import de.finnbusse.betternotes.feature.widget.WidgetTestLibrary
import de.finnbusse.betternotes.testing.waitFor
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowLooper

/** Another app that shares files, and this one with a library to put them into. */
abstract class ShareTestBase {
    @get:Rule
    val compose = createEmptyComposeRule()

    protected val context: Context = ApplicationProvider.getApplicationContext()
    protected lateinit var app: AppContainer
    internal lateinit var library: WidgetTestLibrary

    @Before
    fun openLibrary() {
        warmUpNativeGraphics()
        app = context.appContainer
        // The start of the app opens the library; a test that closes it does that afterwards.
        runBlocking { (context as BetterNotesApp).startUp.join() }
        resetSettings(app)
        library = WidgetTestLibrary(app)
        Robolectric.setupContentProvider(OtherApp::class.java, OtherApp.AUTHORITY)
        OtherApp.reset()
        IncomingShare.forgetAll()
    }

    @After
    fun forgetShares() {
        OtherApp.hold = null
        IncomingShare.forgetAll()
    }

    // ----------------------------------------------------------- the other app

    protected fun pdf(name: String, fixture: String = "fixture.pdf") = OtherApp.offer(name, PdfFixtures.copy(fixture).readBytes())

    protected fun picture(name: String, width: Int, height: Int, turned: Int = ExifInterface.ORIENTATION_NORMAL, format: Bitmap.CompressFormat = Bitmap.CompressFormat.JPEG): Uri {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(200, 30, 30)) }
        val uri = OtherApp.offer(name, ByteArray(0))
        val file = OtherApp.files.getValue(name)
        file.outputStream().use { bitmap.compress(format, 90, it) }
        if (turned != ExifInterface.ORIENTATION_NORMAL) {
            ExifInterface(file).apply { setAttribute(ExifInterface.TAG_ORIENTATION, "$turned") }.saveAttributes()
        }
        return uri
    }

    protected fun intent(uris: List<Uri>, type: String): Intent = Intent(context, ShareActivity::class.java).setType(type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply {
        if (uris.size == 1) {
            setAction(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris.single())
        } else {
            setAction(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        }
        if (uris.isNotEmpty()) clipData = ClipData.newRawUri(null, uris.first()).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
    }

    internal fun share(vararg uris: Uri, type: String = "application/pdf"): ActivityScenario<ShareActivity> = ActivityScenario.launch(intent(uris.toList(), type))

    // ----------------------------------------------------------------- the app

    protected fun settle(rounds: Int = 15) = repeat(rounds) {
        compose.waitForIdle()
        Thread.sleep(30)
        ShadowLooper.idleMainLooper(30, TimeUnit.MILLISECONDS)
    }

    protected fun isShown(text: String): Boolean = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    protected fun waitForText(text: String) = compose.waitFor(text) { isShown(text) }

    protected fun tap(text: String) {
        waitForText(text)
        // What lies on top is found last.
        compose.onAllNodesWithText(text).onLast().performClick()
    }

    /** Lets the time of the composition go by, as a user would who waits. */
    protected fun letPass(millis: Long) {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(millis)
        settle(2)
    }

    /** What the share leads to: the app is opened with this. */
    protected fun opened(): Intent {
        var intent: Intent? = null
        compose.waitFor("the app") { shadowOf(context as android.app.Application).nextStartedActivity?.also { intent = it } != null }
        assertEquals(MainActivity::class.java.name, intent!!.component!!.className)
        return intent!!
    }

    protected fun noneOpened() = assertEquals(null, shadowOf(context as android.app.Application).nextStartedActivity)

    /** Brings [intent] to the app that is open already. */
    protected fun ActivityScenario<MainActivity>.hand(intent: Intent) =
        onActivity { InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(it, intent) }

    /** The canvases on the screen from left to right. */
    internal fun ActivityScenario<MainActivity>.canvases(): List<CanvasHostView> {
        val found = ArrayList<CanvasHostView>()
        fun find(v: View) {
            if (v is CanvasHostView && v.isAttachedToWindow) found += v
            if (v is ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i))
        }
        onActivity { find(it.window.decorView) }
        return found.sortedBy { IntArray(2).also(it::getLocationInWindow)[0] }
    }

    internal fun ActivityScenario<MainActivity>.waitForEditor(docId: String, page: Int? = null) = compose.waitFor("page $page of the notebook") {
        canvases().any { it.controller.docId == docId && it.controller.slots.any { slot -> slot.engine != null } && (page == null || it.controller.currentPageIndex.value == page) }
    }

    /** Lets the canvases draw until all of it is there: tiles and pictures are asked for while drawing. */
    protected fun ActivityScenario<MainActivity>.drawPages() = repeat(12) {
        canvases().forEach { host ->
            val view = host.controller.viewport
            compose.runOnUiThread {
                val canvas = Canvas(Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888))
                host.controller.renderer.drawPages(canvas)
                host.controller.renderer.drawOverlay(canvas)
            }
            compose.waitFor("what the pages show") { host.controller.isRenderIdle && host.controller.images.isIdle }
        }
        settle(2)
    }

    protected fun documents(): List<DocumentEntity> = runBlocking { app.library.observeDocuments().first() }

    protected fun pages(docId: String): List<PageEntity> = runBlocking { app.pages.getPages(docId) }

    /** How many elements of [kinds] lie on page [index] of [docId]. */
    protected fun elements(docId: String, index: Int, kinds: Int = NativeEngine.KIND_ALL): Int = runBlocking {
        app.pageStore.withPage(docId, pages(docId)[index].id) { NativeEngine.pageElementCount(it.handle, kinds) }
    }

    protected fun images(docId: String, index: Int = 0): Int = elements(docId, index, NativeEngine.KIND_IMAGE)

    /** Everything the library consists of: each row of the database and each file of a document. */
    protected fun wholeLibrary(): Map<String, Any> {
        val db = app.db.openHelper.readableDatabase
        val all = LinkedHashMap<String, Any>()
        val tables = db.query("SELECT name FROM sqlite_master WHERE type = 'table' ORDER BY name").use { c -> List(c.count) { c.moveToPosition(it); c.getString(0) } }
        // The search index keeps blobs of its own besides the table that is asked.
        for (table in tables.filter { !it.contains("_fts_") && !it.startsWith("room_") && it != "android_metadata" && it != "sqlite_sequence" }) {
            all[table] = db.query("SELECT * FROM `$table`").use { c ->
                List(c.count) { row -> c.moveToPosition(row); List(c.columnCount) { if (c.getType(it) == Cursor.FIELD_TYPE_BLOB) c.getBlob(it).contentHashCode() else c.getString(it) } }.sortedBy { it.toString() }
            }
        }
        // What the library writes about itself follows its changes some seconds later.
        app.files.docsRoot.walk().filter { it.isFile && it.extension != "json" }.forEach { all[it.relativeTo(app.files.docsRoot).path] = it.readBytes().contentHashCode() }
        return all
    }

    /** What still lies in the cache of the shares. */
    protected fun staged(): List<String> = IncomingShare.folder(app).walk().filter(File::isFile).map { it.name }.toList()

    // Without the composition: waiting for one that has ended takes its time.
    protected fun waitUntilNothingIsStaged() = waitUntil(20_000, "an empty cache") { IncomingShare.folder(app).list().orEmpty().isEmpty() }

    /** Lets everything go by that could still come after the sheet is gone or out of sight, where waiting for the composition takes seconds. */
    protected fun letEnd(rounds: Int = 15) = repeat(rounds) {
        Thread.sleep(30)
        ShadowLooper.idleMainLooper(30, TimeUnit.MILLISECONDS)
    }

    protected companion object {
        const val LYING = "de-w1280dp-h800dp-land-mdpi"

        /** The pages of the PDF that is shared here, as wide and high as in the file. */
        val WORKSHEET = listOf(600f to 800f, 600f to 500f, 300f to 400f, 800f to 600f)
        const val A4 = 842f
    }
}

/** The files of another app, which may take its permission back or let one wait. */
class OtherApp : ContentProvider() {
    override fun onCreate() = true

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        if (isDenied) throw SecurityException("no permission")
        return MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply { addRow(arrayOf<Any?>(names[uri.lastPathSegment!!] ?: uri.lastPathSegment, 1L)) }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (opens.incrementAndGet() > free) hold?.await(20, TimeUnit.SECONDS)
        if (isDenied) throw SecurityException("no permission")
        val file = files[uri.lastPathSegment!!]?.takeIf { it.exists() } ?: throw FileNotFoundException()
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri): String? = "application/x-something-else"
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0

    companion object {
        const val AUTHORITY = "some.other.app.files"
        val files = ConcurrentHashMap<String, File>()

        /** What a file is said to be called, if not as it is. */
        val names = ConcurrentHashMap<String, String>()
        val opens = AtomicInteger()

        @Volatile
        var isDenied = false

        /** While this is closed, nothing can be read to its end. */
        @Volatile
        var hold: CountDownLatch? = null

        /** So many files can be opened before [hold] holds anything. */
        @Volatile
        var free = 0

        fun reset() {
            files.values.forEach { it.delete() }
            files.clear()
            names.clear()
            opens.set(0)
            isDenied = false
            hold = null
            free = 0
        }

        fun offer(name: String, bytes: ByteArray): Uri {
            files[name] = File.createTempFile("other", ".bin").apply { writeBytes(bytes) }
            return uri(name)
        }

        fun uri(name: String): Uri = Uri.Builder().scheme("content").authority(AUTHORITY).appendPath(name).build()
    }
}
