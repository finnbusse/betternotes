package de.finnbusse.betternotes.day

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.os.BatteryManager
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.RemoteViews
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import de.finnbusse.betternotes.BetterNotesApp
import de.finnbusse.betternotes.MainActivity
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.app.LibrarySafety
import de.finnbusse.betternotes.app.LibraryState
import de.finnbusse.betternotes.app.Network
import de.finnbusse.betternotes.app.SystemRig
import de.finnbusse.betternotes.app.Upkeep
import de.finnbusse.betternotes.app.UpkeepWork
import de.finnbusse.betternotes.core.Count
import de.finnbusse.betternotes.core.Meter
import de.finnbusse.betternotes.core.data.DocumentFiles
import de.finnbusse.betternotes.core.data.DurableFiles
import de.finnbusse.betternotes.core.data.NewPage
import de.finnbusse.betternotes.core.data.PdfBackground
import de.finnbusse.betternotes.core.data.db.AppDatabase
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.engine.PageStore
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.ToolState
import de.finnbusse.betternotes.feature.editor.canvas.CanvasHostView
import de.finnbusse.betternotes.feature.editor.canvas.SelectionState
import de.finnbusse.betternotes.feature.editor.canvas.warmUpNativeGraphics
import de.finnbusse.betternotes.feature.editor.render.GpuUploads
import de.finnbusse.betternotes.feature.handwriting.FakeBackend
import de.finnbusse.betternotes.feature.handwriting.HandwritingRecognizer
import de.finnbusse.betternotes.feature.settings.FakeCipher
import de.finnbusse.betternotes.feature.settings.FakeSharedFolder
import de.finnbusse.betternotes.feature.settings.FakeWebDav
import de.finnbusse.betternotes.feature.settings.backup.ServerBackup
import de.finnbusse.betternotes.feature.settings.backup.TabletCopy
import de.finnbusse.betternotes.feature.settings.backup.UpkeepQueue
import de.finnbusse.betternotes.feature.widget.Launcher
import de.finnbusse.betternotes.feature.widget.RecentWidget
import de.finnbusse.betternotes.feature.widget.WidgetKind
import de.finnbusse.betternotes.testing.Backdrops
import de.finnbusse.betternotes.testing.RealInk
import de.finnbusse.betternotes.testing.followTheApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import org.junit.Assert.assertEquals
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.shadows.ShadowChoreographer
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import kotlin.random.Random

/**
 * The tablet of a school day: the whole app as it is installed, its process, its window, its files
 * and its database, in the time of [VirtualDay]. Around it is what a test cannot have: a server, the
 * shared storage, a home screen, a model that reads handwriting, a microphone, and the system, which
 * draws the window ([Screen]) and starts work when its time has come.
 */
internal class Tablet(start: Long) : SystemRig(now = { System.currentTimeMillis() }, before = null), World, AutoCloseable {
    private val process: BetterNotesApp = ApplicationProvider.getApplicationContext()
    val app: AppContainer get() = process.container
    val screen = Screen()
    val tally = Tally()
    private val ownFiles = OwnFiles()
    val server = FakeWebDav()
    val sharedStorage = FakeSharedFolder()
    private val homeScreen = Launcher(process)
    val microphone = Microphone()
    val pen = Pen(this)
    private var window: ActivityController<MainActivity>? = null
    private var covered = false
    val activity: MainActivity get() = window!!.get()

    /** The processes that the system starts for work. */
    private val workers = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val jobs = HashMap<UpkeepWork, Job>()

    /** An archive of the notebook [doc] that was begun: for the server, or for the copy on the tablet. */
    class Archive(val forServer: Boolean, val doc: String, val at: Long)

    private val begun = ArrayList<Archive>()
    val archives: List<Archive> get() = synchronized(begun) { begun.toList() }

    /** Up to which revision the disk has been forced to have the open pages in their logs, by handle. */
    val logged = ConcurrentHashMap<Long, Long>()

    /** Page files that were read to see whether they are whole, by path, size and time: how often. */
    val looks = HashMap<String, Int>()

    /** Work that takes the processor while somebody writes, or outside of its turn. */
    var besideThePen = 0
        private set
    var outOfTurn = 0
        private set
    var requestsWithoutNetwork = 0
        private set

    /** Backups to the server. */
    var syncs = 0
        private set

    /** What the widgets on the home screen show, and how often they were given something else to show. */
    private val shown = HashMap<Int, RemoteViews?>()
    var widgetUpdates = 0
        private set

    init {
        warmUpNativeGraphics()
        VirtualDay.startAt(start)
        forgetWindows()
        followTheApp(process)
        VirtualDay.world = this
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(FRAME_MS))
        power(percent = 90, charging = false)
        server.onRequest = { request ->
            if (network == Network.NONE) requestsWithoutNetwork++
            if (request.startsWith("PUT ")) archived(request, forServer = true)
        }
        sharedStorage.onBegin = { archived(it, forServer = false) }
        tally.onCount = ::watchWork
        equip()
        Meter.sink = tally
        DurableFiles.watcher = ownFiles
        // The store of the settings belongs to the process of the tests: it has what the tablet before this one left.
        VirtualDay.doing {
            app.settings.update { AppSettings(stylusSeen = true, onboardingDone = true) }
            app.settings.updateToolState { ToolState() }
        }
        app.serverBackup.saveAccount(server.url, "anna", "BetterNotes-Backup", server.password)
    }

    /** Puts what a test cannot have into the process, before anything in it runs. */
    private fun equip() {
        val app = app
        fun put(part: String, value: Any) = AppContainer::class.java.getDeclaredField("$part\$delegate").apply { isAccessible = true }.set(app, lazyOf(value))
        put("librarySafety", LibrarySafety(app, today = { Instant.ofEpochMilli(System.currentTimeMillis()).atZone(ZoneId.systemDefault()).toLocalDate() }))
        put("handwriting", HandwritingRecognizer(app.scope, MutableStateFlow("de-DE"), FakeBackend(downloaded = setOf("de-DE"))))
        put("serverBackup", ServerBackup(app, FakeCipher(), server.client).apply { onFileRead = ::read })
        put("tabletCopy", TabletCopy(app, sharedStorage).apply { onFileRead = ::read })
        put("upkeep", Upkeep(app, queue = this, sleep = Turns::sleep))
        put("audio", microphone.controller(app))
        watchPages()
        Backdrops.fakePdf(app, Backdrops.FakePdf { _, _, canvas -> Backdrops.printedPage(canvas) })
        app.libraryVerifier.onFileRead = ::read
        // Pictures go to the GPU over several frames, for which the threads wait: here each has a frame of its own.
        var frame = 0L
        GpuUploads::class.java.getDeclaredField("nanoTime").apply { isAccessible = true }.set(GpuUploads.shared, { frame += GpuUploads.FRAME_NANOS; frame })
    }

    private fun watchPages() {
        val store = app.pageStore
        val logs = PageStore::class.java.getDeclaredField("logs").apply { isAccessible = true }.get(store)
        for (user in listOf(store, logs)) {
            val field = user.javaClass.getDeclaredField("engine").apply { isAccessible = true }
            val engine = field.get(user) as PageStore.Engine
            val watched = object : PageStore.Engine by engine {
                override fun save(handle: Long): Boolean = inTheTimeOfTheDay { engine.save(handle) }
                override fun saveErased(handle: Long, until: Long): Boolean = inTheTimeOfTheDay { engine.saveErased(handle, until) }
                override fun log(handle: Long, sync: Boolean) {
                    val revision = NativeEngine.pageRevision(handle)
                    engine.log(handle, sync)
                    if (sync) logged.merge(handle, revision, ::maxOf)
                }
            }
            field.set(user, watched)
        }
    }

    /**
     * The storage gives files the time of the machine. A page that was saved in another year has not
     * been written on for long: each save would keep an earlier state of it.
     */
    private fun inTheTimeOfTheDay(save: () -> Boolean): Boolean {
        val began = Instant.now().toEpochMilli() - CLOCK_OF_FILES_MS
        return save().also {
            val pages = app.files.docsRoot.walk().filter { it.name.endsWith(DocumentFiles.PAGE_EXTENSION) && it.lastModified() >= began }
            pages.forEach { it.setLastModified(VirtualDay.now) }
        }
    }

    /** A library file is read: by its path when it is looked at, by its name when it goes into an archive. */
    private fun read(file: String) {
        watchHeavy()
        if (file.startsWith("/") && ".bnp" in file) File(file).let { looks.merge("$file ${it.length()} ${it.lastModified()}", 1, Int::plus) }
    }

    private fun archived(name: String, forServer: Boolean) {
        val doc = NOTEBOOK_ARCHIVE.find(name)?.groupValues?.get(1) ?: return
        synchronized(begun) { begun += Archive(forServer, doc, VirtualDay.now) }
    }

    private fun watchWork(what: Count) {
        when (what) {
            Count.ARCHIVE_BYTES -> watchHeavy()
            Count.LINE, Count.PAGE_READ -> if (pen.isBusy) besideThePen++
            Count.PRINT_READ -> if (pen.isDown) besideThePen++
            else -> Unit
        }
    }

    private fun watchHeavy() {
        if (pen.isBusy) besideThePen++
        if (!turn.get(app.upkeep).let { it as Mutex }.isLocked) outOfTurn++
    }

    // -------------------------------------------------------------- the system

    /** A thread that has been told of new work is not `WAITING` any more, whether it runs already or not. */
    override val isAtRest: Boolean
        get() {
            val threads = arrayOfNulls<Thread>(THREADS)
            val count = generateSequence(Thread.currentThread().threadGroup) { it.parent }.last().enumerate(threads)
            for (i in 0 until count) if (threads[i]!!.run { name.startsWith("bn-tiles") || name == "bn-images" } && threads[i]!!.state != Thread.State.WAITING) return false
            for (canvas in canvases) {
                if (!canvas.controller.images.isIdle) return false
                val selection = canvas.controller.selectionState
                if (!selection.isIdle) (sprites.get(selection) as ExecutorService).submit {}.get()
            }
            return true
        }
    override val nextAt: Long? get() = nextWorkAt()

    override fun moment() {
        while (begin(::start)) VirtualDay.settle()
        screen.draw()
        pen.look()
        for ((id, before) in shown) {
            val now = homeScreen.sent(id)
            if (now === before) continue
            shown[id] = now
            widgetUpdates++
        }
    }

    private fun start(work: UpkeepWork, request: UpkeepQueue.Request, attempt: Int) {
        if (work == UpkeepWork.SERVER) syncs++
        jobs[work] = workers.launch {
            var done = false
            try {
                done = app.upkeep.carryOut(work, request.network, request.asked, attempt)
            } finally {
                ended(work, done)
            }
        }
    }

    /** The Wi-Fi comes and goes; what needs it is stopped. */
    fun wifi(there: Boolean) {
        network = if (there) Network.UNMETERED else Network.NONE
        if (!there) jobs[UpkeepWork.SERVER]?.cancel()
        VirtualDay.advance(0)
    }

    fun power(percent: Int, charging: Boolean) {
        this.charging = charging
        low = percent <= 15 && !charging
        @Suppress("DEPRECATION")
        process.sendStickyBroadcast(Intent(Intent.ACTION_BATTERY_CHANGED).putExtra(BatteryManager.EXTRA_LEVEL, percent).putExtra(BatteryManager.EXTRA_SCALE, 100))
        shadowOf(process.getSystemService(BatteryManager::class.java)).apply {
            setIsCharging(charging)
            setIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY, percent)
        }
        if (!charging) jobs[UpkeepWork.CHARGING]?.cancel()
    }

    // ----------------------------------------------------------------- the user

    /** Taps the app on the home screen. */
    fun launch() {
        window = Robolectric.buildActivity(MainActivity::class.java).setup()
        wait("the library") { app.libraryState.value == LibraryState.READY }
        VirtualDay.advance(2_000)
    }

    fun open(docId: String): CanvasHostView {
        window!!.newIntent(Intent(process, MainActivity::class.java).setAction(MainActivity.ACTION_OPEN).putExtra(MainActivity.EXTRA_DOC_ID, docId))
        wait("the notebook") { canvases.any { it.isOpen(docId) } }
        VirtualDay.advance(2_000)
        return canvases.first { it.isOpen(docId) }
    }

    /** The notebook [docId] is on this canvas, and the pen can write on it. */
    fun CanvasHostView.isOpen(docId: String) =
        controller.docId == docId && controller.isOpened && controller.run { slots[viewport.centerPage()].engine != null }

    fun back() {
        activity.onBackPressedDispatcher.onBackPressed()
        wait("the library") { canvases.isEmpty() }
        VirtualDay.advance(2_000)
    }

    /** Closes what lies above the notebook. */
    fun dismiss() {
        val top = WindowInspector.getGlobalWindowViews().last()
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) top.dispatchKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_BACK))
        VirtualDay.advance(2_000)
    }

    /** The display goes dark, or another app comes to the front. */
    fun cover() {
        window!!.pause().stop()
        covered = true
        activity.window.decorView.visibility = View.INVISIBLE
        VirtualDay.advance(0)
    }

    fun uncover() {
        activity.window.decorView.visibility = View.VISIBLE
        window!!.restart().resume()
        covered = false
        VirtualDay.advance(500)
    }

    val hasWidget: Boolean get() = shown.isNotEmpty()

    /** Puts the widget with the latest notebooks on the home screen. */
    fun placeWidget() {
        val id = homeScreen.place(WidgetKind.RECENT)
        RecentWidget().onUpdate(process, homeScreen.manager, intArrayOf(id))
        VirtualDay.advance(1_000)
        shown[id] = homeScreen.sent(id)!!
    }

    /** Presses the button or the row that is called [name], wherever it is on the screen, and looks at it for [forMs]. */
    fun press(name: String, forMs: Long = 1_000) {
        wait("\"$name\"") { screen.find(name) != null }
        screen.find(name)!!.config[SemanticsActions.OnClick].action!!.invoke()
        VirtualDay.advance(forMs)
    }

    /** The canvas views on the screen, from left to right. */
    val canvases: List<CanvasHostView> get() = window?.let { screen.views(it.get()).filterIsInstance<CanvasHostView>() }.orEmpty()

    fun wait(message: String, forMs: Long = 20_000, condition: () -> Boolean) {
        val end = VirtualDay.now + forMs
        VirtualDay.advance(0)
        while (!condition()) {
            check(VirtualDay.now < end) { "waited in vain for $message" }
            VirtualDay.advance(FRAME_MS)
        }
    }

    // ------------------------------------------------------------------ the end

    /**
     * The system kills the process without a word and the app is started again: what is there is what
     * the files and the database had at this moment.
     */
    fun kill() {
        VirtualDay.settle()
        val home = process.dataDir.toPath()
        val left = home.resolveSibling("left-by-the-process")
        Files.walk(home).use { all -> all.forEach { Files.copy(it, left.resolve(home.relativize(it)), StandardCopyOption.COPY_ATTRIBUTES) } }
        Meter.sink = null
        val queued = HashMap(waiting)
        end()
        waiting.clear()
        waiting += queued
        home.toFile().deleteRecursively()
        Files.move(left, home)
        forgetWindows()
        process.onCreate()
        equip()
        Meter.sink = tally
        launch()
    }

    /** The owner of the process's lifecycle outlives the process here; a new one knows of no window, and nobody listens to it yet. */
    private fun forgetWindows() {
        val owner = ProcessLifecycleOwner.get()
        val fresh = mapOf("startedCounter" to 0, "resumedCounter" to 0, "pauseSent" to true, "stopSent" to true, "registry" to LifecycleRegistry(owner))
        for ((name, value) in fresh) ProcessLifecycleOwner::class.java.getDeclaredField(name).apply { isAccessible = true }.set(owner, value)
    }

    private fun end() {
        if (!covered) window?.pause()?.stop()
        window?.destroy()
        window = null
        covered = false
        VirtualDay.advance(5_000)
        app.scope.cancel()
        VirtualDay.settle()
        app.db.close()
    }

    fun costs(): Costs = Costs.now(tally, ownFiles, process.getDatabasePath(AppDatabase.NAME), screen.frames)

    /** How many strokes the files of a page have, as another process would find them. */
    fun strokesOnDisk(docId: String, pageId: String): Int {
        val copy = File(process.cacheDir, "look").apply { deleteRecursively(); mkdirs() }
        app.files.pageFiles(docId, pageId).forEach { it.copyTo(File(copy, it.name)) }
        val page = NativeEngine.pageOpen(File(copy, app.files.pageFile(docId, pageId).name).path)
        try {
            return NativeEngine.pageElementCount(page, NativeEngine.KIND_STROKE)
        } finally {
            NativeEngine.pageClose(page)
            copy.deleteRecursively()
        }
    }

    /** Every stroke is in the files of its page. */
    fun checkInk() {
        for ((page, strokes) in pen.expected) assertEquals("strokes on the disk", strokes, strokesOnDisk(pen.notebooks.getValue(page), page))
    }

    // --------------------------------------------------------------- the counts

    /** What was before does not count. */
    fun forget() {
        looks.clear()
        synchronized(begun) { begun.clear() }
        syncs = 0
    }

    override fun close() {
        Meter.sink = null
        DurableFiles.watcher = null
        end()
        workers.cancel()
        VirtualDay.settle()
        VirtualDay.world = null
        server.close()
    }

    // --------------------------------------------------------------- the library

    /** A notebook with [pages] pages that somebody has already written on. */
    fun notebook(title: String, pages: Int = 0, type: DocumentType = DocumentType.NOTEBOOK): String = VirtualDay.doing {
        val doc = app.library.createDocument(type, title)
        repeat(pages) { i ->
            val page = app.pageStore.acquire(doc.id, if (i == 0) app.pages.getFirstPage(doc.id)!!.id else app.pages.addPage(doc.id).id)
            RealInk.lectureNotes(page.handle)
            app.pageStore.markChanged(page, 0)
            app.pageStore.flush(page.pageId)
            app.pageStore.release(page)
        }
        doc.id
    }

    /** Pages of a PDF: of [file], or of one that nothing can be read from. */
    fun worksheet(title: String, pages: Int, file: ByteArray = Random(5).nextBytes(400_000)): String = VirtualDay.doing {
        val paper = PageSpec(595f, 842f, PaperTemplate.BLANK, PaperColors.WHITE)
        val doc = app.library.createDocument(DocumentType.PDF, title, spec = paper)
        File(app.files.assetsDir(doc.id).apply { mkdirs() }, PDF).writeBytes(file)
        app.pages.addPages(doc.id, 0, List(pages) { NewPage(paper, PdfBackground(PDF, it)) })
        doc.id
    }

    fun photo(number: Int): File = File(process.cacheDir, "photo-$number.png").apply {
        outputStream().use { Backdrops.busyPhoto(number.toLong(), 400, 300).compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    companion object {
        private const val PDF = "worksheet.pdf"

        /** 120 Hz. */
        const val FRAME_MS = 8L

        /** So coarse is the time of a file. */
        private const val CLOCK_OF_FILES_MS = 20

        private const val THREADS = 500
        private val NOTEBOOK_ARCHIVE = Regex("([0-9a-f-]{36})-[0-9a-f]{24}")
        private val sprites = SelectionState::class.java.getDeclaredField("executor").apply { isAccessible = true }
        private val turn = Upkeep::class.java.getDeclaredField("turn").apply { isAccessible = true }
    }
}

/**
 * Draws the windows of the app as the system does, up to the lists of what is to be painted: the
 * views that have changed, once for each time the system has gone through a window. What it all
 * looks like is for other tests.
 */
internal class Screen {
    var frames = 0L
        private set

    fun views(activity: Activity): List<View> = ArrayList<View>().also { add(activity.window.decorView, it) }

    private fun add(view: View, to: MutableList<View>) {
        to += view
        if (view is ViewGroup) for (i in 0 until view.childCount) add(view.getChildAt(i), to)
    }

    /** What can be pressed, that of the window that came last first. */
    private fun buttons(): List<SemanticsNode> = WindowInspector.getGlobalWindowViews().reversed()
        .flatMap { window -> ArrayList<View>().also { add(window, it) } }
        .filterIsInstance<ViewRootForTest>()
        .flatMap { it.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true) }
        .filter { SemanticsActions.OnClick in it.config }

    private fun namesOf(node: SemanticsNode): List<String> =
        node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() + node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }

    /** What can be pressed and is called [name], in the window that came last. */
    fun find(name: String): SemanticsNode? = buttons().firstOrNull { name in namesOf(it) }

    /** All that can be pressed, by its names. */
    fun names(): List<String> = buttons().map { namesOf(it).joinToString(", ") }.sorted()

    fun draw() {
        for (window in WindowInspector.getGlobalWindowViews()) {
            // Whatever changes in it tells the window.
            if (window.visibility != View.VISIBLE || isScheduled(window) || !window.isDirty) continue
            frames++
            invalidated.setBoolean(window, flags.getInt(window) and PFLAG_INVALIDATED != 0)
            flags.setInt(window, flags.getInt(window) and PFLAG_INVALIDATED.inv())
            update.invoke(window)
            invalidated.setBoolean(window, false)
        }
    }

    /** The system is still to measure and lay out the window: it draws after that. */
    private fun isScheduled(window: View): Boolean {
        val root = window.parent ?: return true
        return root.javaClass.getField("mTraversalScheduled").getBoolean(root)
    }

    /** What `ThreadedRenderer.updateViewTreeDisplayList` does. */
    private companion object {
        const val PFLAG_INVALIDATED = 0x80000000.toInt()
        val flags = View::class.java.getDeclaredField("mPrivateFlags").apply { isAccessible = true }
        val invalidated = View::class.java.getDeclaredField("mRecreateDisplayList").apply { isAccessible = true }
        val update = View::class.java.getDeclaredMethod("updateDisplayListIfDirty").apply { isAccessible = true }
    }
}
