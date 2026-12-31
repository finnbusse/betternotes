package de.finnbusse.betternotes.app

import android.content.Context
import android.util.Log
import androidx.compose.runtime.staticCompositionLocalOf
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.data.DocumentFiles
import de.finnbusse.betternotes.core.data.EarlierStates
import de.finnbusse.betternotes.core.data.IntegrityEvents
import de.finnbusse.betternotes.core.data.LibraryCheck
import de.finnbusse.betternotes.core.data.LibraryRepository
import de.finnbusse.betternotes.core.data.PageHistory
import de.finnbusse.betternotes.core.data.PageRepository
import de.finnbusse.betternotes.core.data.RetentionClock
import de.finnbusse.betternotes.core.data.SearchRepository
import de.finnbusse.betternotes.core.data.SettingsRepository
import de.finnbusse.betternotes.core.data.TrashStore
import de.finnbusse.betternotes.core.data.db.AppDatabase
import de.finnbusse.betternotes.core.data.safety.DatabaseCopies
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.engine.PageStore
import de.finnbusse.betternotes.core.ui.ThumbnailStore
import de.finnbusse.betternotes.feature.audio.AudioController
import de.finnbusse.betternotes.feature.audio.DefaultAudioController
import de.finnbusse.betternotes.feature.editor.chrome.MlKitWorksheetScanner
import de.finnbusse.betternotes.feature.editor.render.BackdropSource
import de.finnbusse.betternotes.feature.editor.render.CanvasPageRasterizer
import de.finnbusse.betternotes.feature.editor.render.PageRasterizer
import de.finnbusse.betternotes.feature.handwriting.ContentIndexer
import de.finnbusse.betternotes.feature.handwriting.HandwritingRecognizer
import de.finnbusse.betternotes.feature.measure.Measuring
import de.finnbusse.betternotes.feature.news.UpdateNews
import de.finnbusse.betternotes.feature.welcome.WelcomeDoor
import de.finnbusse.betternotes.feature.welcome.tour.WelcomeTour
import de.finnbusse.betternotes.feature.pdf.DefaultDocumentExporter
import de.finnbusse.betternotes.feature.pdf.DefaultPdfImporter
import de.finnbusse.betternotes.feature.pdf.DocumentExporter
import de.finnbusse.betternotes.feature.pdf.OwnPapers
import de.finnbusse.betternotes.feature.pdf.PaperCollection
import de.finnbusse.betternotes.feature.pdf.PdfImporter
import de.finnbusse.betternotes.feature.pdf.PdfPageSource
import de.finnbusse.betternotes.feature.pdf.PdfRendererPageSource
import de.finnbusse.betternotes.feature.settings.backup.AutoBackup
import de.finnbusse.betternotes.feature.settings.backup.BackupManager
import de.finnbusse.betternotes.feature.settings.backup.LibraryRecords
import de.finnbusse.betternotes.feature.settings.backup.LibraryVerifier
import de.finnbusse.betternotes.feature.settings.backup.ServerBackup
import de.finnbusse.betternotes.feature.settings.backup.TabletCopy
import de.finnbusse.betternotes.feature.widget.Widgets
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.sync.Mutex
import java.io.File

/** Whether the library may be opened, see [AppContainer.libraryState]. */
enum class LibraryState {
    READY,

    /** A restore that was cut short is being finished or taken back, or the database completed ([LibrarySafety]). */
    RECOVERING,

    /** It could be neither: the previous files are kept, and it is tried again. */
    BLOCKED,
}

/**
 * Process-wide object graph (manual dependency injection). Everything is created lazily; feature
 * implementations receive the container itself and pull what they need.
 *
 * Access from Compose with `LocalAppContainer.current`, elsewhere with `context.appContainer`.
 */
class AppContainer(context: Context, database: AppDatabase? = null) {
    val context: Context = context.applicationContext

    /** Lives as long as the process; default dispatcher. */
    val scope: CoroutineScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, t ->
            // Background work (saving, indexing, thumbnails) must never take the process down.
            Log.e("AppContainer", "background task failed", t)
        },
    )

    /**
     * Held for the whole of a library restore. Restore recovery skips while it is held, and
     * background writers (the content indexer) wait for it, so nothing races the swap.
     */
    val restoreLock: Mutex = Mutex()

    /**
     * Not [LibraryState.READY] from the start of the process until a restore that a process death
     * or a power cut interrupted has come to its end: files and database may belong to two
     * libraries until then, and whoever opened a page would write the wrong one back. Nothing of
     * the library is shown meanwhile (`MainActivity`). Costs one look for the journal per process.
     */
    val libraryState: MutableStateFlow<LibraryState> by lazy {
        MutableStateFlow(if (BackupManager.restorePending(this.context.filesDir)) LibraryState.RECOVERING else LibraryState.READY)
    }

    /** Returns once the library may be opened. */
    suspend fun awaitLibrary() {
        libraryState.first { it == LibraryState.READY }
    }

    /**
     * What the user should be told about the safety of the notes (a restored or unreadable page,
     * a save that keeps failing, findings of the library check). Collect `integrity.events` for
     * live notices and read `integrity.pending` for what was reported before the screen existed.
     */
    val integrity: IntegrityEvents = IntegrityEvents()

    /** Whether the app is in front, what is open and when it was last touched (for the content indexer). */
    val presence: UserPresence = UserPresence()

    val db: AppDatabase by lazy {
        database ?: AppDatabase.create(this.context, librarySafety::beforeDatabaseIsReplaced) { librarySafety.onDatabaseReplaced() }
    }

    /** Descriptions and copies the library can be rebuilt from, and the rebuilding. */
    val librarySafety: LibrarySafety by lazy { LibrarySafety(this, hasFile = database == null) }

    val files: DocumentFiles by lazy { DocumentFiles(this.context) }
    val settings: SettingsRepository by lazy { SettingsRepository(this.context, scope) }

    /** How long something has really been in the trash, or an earlier state. */
    private val retentionClock by lazy { RetentionClock(files.trashClock, this.context) }

    /** What pages looked like before, for as long as there is room for it. */
    val earlierStates: EarlierStates by lazy { EarlierStates(files, retentionClock) }
    val pageStore: PageStore by lazy {
        PageStore(
            files, db.pageDao(), db.documentDao(), scope,
            integrity = integrity,
            libraryReady = { libraryState.value == LibraryState.READY },
            earlier = earlierStates,
            makeRoom = { librarySafety.makeRoom(DatabaseCopies.RESERVE_BYTES) },
        )
    }
    val pageHistory: PageHistory by lazy { PageHistory(earlierStates, pageStore) }

    /** Compares database and files; `libraryCheck.report` holds the result. Run by [libraryVerifier], which knows what need not be read again. */
    val libraryCheck: LibraryCheck by lazy { LibraryCheck(db, files, integrity, suspects = { libraryVerifier.suspects(it) }) }

    /** Deleted pages and recordings, for as long as they can be put back. */
    val trash: TrashStore by lazy { TrashStore(db, files, pageStore, clock = retentionClock, earlier = earlierStates) { context.getString(R.string.safety_found_title) } }
    val library: LibraryRepository by lazy { LibraryRepository(db, files, pageStore, trash = trash) }
    val pages: PageRepository by lazy { PageRepository(db, files, pageStore, integrity = integrity, trash = trash, history = pageHistory) }
    val search: SearchRepository by lazy { SearchRepository(db) }

    val pdfSource: PdfPageSource by lazy { PdfRendererPageSource(this) }
    val pdfImporter: PdfImporter by lazy { DefaultPdfImporter(this) }

    /** The PDFs the user keeps as paper. */
    val ownPapers: OwnPapers by lazy { PaperCollection(this) }

    /**
     * The first page of every document: one query for all the small pictures of the library, and it
     * still knows them when the library comes back. If it fails, it starts again with the next visit.
     */
    val firstPages: StateFlow<Map<String, PageEntity>> by lazy {
        pages.observeFirstPages()
            .catch { Log.w("AppContainer", "reading the first pages failed: ${it.javaClass.simpleName}") }
            .stateIn(scope, SharingStarted.WhileSubscribed(5_000), emptyMap())
    }

    /**
     * Whether Google Play services can provide the document scanner. Asked once per process and
     * off the main thread (the answer takes a binder call), the first time the editor wants it.
     */
    val documentScannerAvailable: Deferred<Boolean> by lazy {
        scope.async(Dispatchers.IO) { MlKitWorksheetScanner.isAvailable(this@AppContainer.context) }
    }
    val exporter: DocumentExporter by lazy { DefaultDocumentExporter(this) }

    /** What lies under the ink of the pages (images, notes, PDF): for the canvas, thumbnails and exports. */
    val backdrops: BackdropSource by lazy { BackdropSource(this) }
    val rasterizer: PageRasterizer by lazy { CanvasPageRasterizer(this) }
    val thumbnails: ThumbnailStore by lazy { ThumbnailStore(files, rasterizer).also(this.context::registerComponentCallbacks) }
    val audio: AudioController by lazy { DefaultAudioController(this) }
    val handwriting: HandwritingRecognizer by lazy { HandwritingRecognizer(this) }
    val indexer: ContentIndexer by lazy { ContentIndexer(this) }

    /** The widgets on the home screen. */
    val widgets: Widgets by lazy { Widgets(this) }

    /** Automatic backups into a user-chosen folder (Settings › Data). */
    val autoBackup: AutoBackup by lazy { AutoBackup(this) }

    /** Incremental backups to a WebDAV server (Settings › Data). */
    val serverBackup: ServerBackup by lazy { ServerBackup(this) }

    /** What was seen of the files of the library, for everybody who reads them completely. */
    internal val libraryRecords: LibraryRecords by lazy {
        val dir = this.context.noBackupFilesDir
        LibraryRecords(File(dir, LibraryRecords.FILE), LibraryRecords.EARLIER.map { File(dir, it) })
    }
    internal val libraryVerifier: LibraryVerifier by lazy { LibraryVerifier(this) }

    /** The copy of the library in the tablet's shared storage, on by default (Settings › Data). */
    val tabletCopy: TabletCopy by lazy { TabletCopy(this) }

    /** Owns everything heavy the app does by itself: one thing after the other. */
    val upkeep: Upkeep by lazy { Upkeep(this) }

    /** What the hidden page behind the version switches on (Settings › About). */
    val measuring: Measuring by lazy { Measuring(this) }

    /** What is shown once after an update. */
    val news: UpdateNews by lazy { UpdateNews(this.context) }

    /** The welcome once more, over the running app. */
    val welcome: WelcomeDoor by lazy { WelcomeDoor() }

    /** The short tour through the first page of a notebook. */
    val tour: WelcomeTour by lazy { WelcomeTour() }
}

val LocalAppContainer = staticCompositionLocalOf<AppContainer> { error("AppContainer not provided") }
