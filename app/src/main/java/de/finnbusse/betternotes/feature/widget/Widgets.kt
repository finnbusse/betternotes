package de.finnbusse.betternotes.feature.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.Display
import android.widget.RemoteViews
import androidx.annotation.LayoutRes
import androidx.annotation.RequiresApi
import androidx.annotation.StringRes
import de.finnbusse.betternotes.BuildConfig
import de.finnbusse.betternotes.MainActivity
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.db.FolderEntity
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.feature.library.LibraryData
import de.finnbusse.betternotes.feature.library.components.nameOrder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * The kinds of widgets.
 *
 * @param title its name in the launcher's list and in the app
 * @param usualSize the size one has at first on most devices
 * @param sample how one looks with sample notebooks, for someone who has none
 * @param source what one shows until the user chose something else; null: it has to be chosen (or, for [QUICK], there is nothing to choose)
 */
enum class WidgetKind(
    internal val provider: Class<out WidgetProvider>,
    @StringRes internal val title: Int,
    internal val usualSize: WidgetSize,
    @LayoutRes internal val sample: Int,
    internal val source: WidgetSource? = null,
) {
    NOTEBOOK(NotebookWidget::class.java, R.string.widget_notebook, WidgetSize(176, 196), R.layout.widget_sample_notebook),
    FOLDER(FolderWidget::class.java, R.string.widget_folder, WidgetSize(372, 196), R.layout.widget_sample_folder),
    RECENT(RecentWidget::class.java, R.string.widget_recent, WidgetSize(372, 196), R.layout.widget_sample_recent, WidgetSource.Recent),
    PINNED(PinnedWidget::class.java, R.string.widget_pinned, WidgetSize(372, 196), R.layout.widget_sample_pinned, WidgetSource.Pinned),
    QUICK(QuickWidget::class.java, R.string.widget_quick, WidgetSize(372, 90), R.layout.widget_sample_quick),
    ;

    companion object {
        /** The kind to place for [source]. */
        internal fun of(source: WidgetSource): WidgetKind = when (source) {
            is WidgetSource.Notebook -> NOTEBOOK
            WidgetSource.Recent -> RECENT
            WidgetSource.Pinned -> PINNED
            is WidgetSource.Folder -> FOLDER
        }
    }
}

/**
 * The widgets on the home screen (`docs/ARCHITECTURE.md`, "Widgets"). They only read the library.
 * Drawn when the app has left the screen, when the launcher asks and when the user has chosen
 * what one shows; never while the app is in front, and not at all when nothing would look
 * different. Without widgets nothing happens here.
 */
class Widgets(private val app: AppContainer, private val clock: () -> Long = System::currentTimeMillis) {
    private val context: Context get() = app.context
    private val manager: AppWidgetManager? by lazy {
        if (context.packageManager.hasSystemFeature(PackageManager.FEATURE_APP_WIDGETS)) context.getSystemService(AppWidgetManager::class.java) else null
    }
    private val store by lazy { WidgetStore(File(context.noBackupFilesDir, "widgets.json")) }
    private val pictures by lazy { WidgetPictures(app.thumbnails) }

    /** One update at a time: two at once would draw the same twice. */
    private val mutex = Mutex()
    private var asked = false

    /** The app has left the screen and its pages are saved. Stops when the user is back. */
    suspend fun onAppLeft() = update(placed()) { !app.presence.inFront }

    /**
     * After [onAppLeft]. The editor notes the page it was left at in a step of its own that may end
     * later than the saving, hence this second look: it reads a few rows and draws only if they say
     * something else by now. The pictures in the launcher's list are not urgent at all.
     */
    suspend fun lookAgain() {
        delay(SECOND_LOOK_MS)
        onAppLeft()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM && !app.presence.inFront) updateGallery()
    }

    /** What the launcher asks for: these widgets are [ids] of [kind], and they have to be drawn. */
    internal suspend fun redraw(kind: WidgetKind, ids: IntArray) {
        store.add(ids.toList())
        update(ids.associateWith { kind }, always = true)
    }

    /** The size of a widget changed. */
    internal suspend fun resized(kind: WidgetKind, id: Int) = update(mapOf(id to kind))

    /** Something that all of them show may be different (the language). */
    internal suspend fun refresh() = update(placed())

    /** [id] shows [source] from now on. */
    internal suspend fun choose(id: Int, source: WidgetSource) {
        val kind = kindOf(id) ?: return
        store.setSource(id, source)
        update(mapOf(id to kind), always = true)
    }

    // ------------------------------------------------------------- placing from the app

    /** Whether the launcher can be asked to place a widget. */
    fun canPin(): Boolean = manager?.isRequestPinAppWidgetSupported == true

    /** Asks the launcher to place the widget for [source]. */
    suspend fun pin(source: WidgetSource) = pin(WidgetKind.of(source), source)

    /**
     * Asks the launcher to place a widget of [kind], showing the user what it will look like. It
     * learns what it shows when the launcher says that it is there ([WidgetProvider]).
     */
    internal suspend fun pin(kind: WidgetKind, source: WidgetSource?) {
        val manager = manager ?: return
        val extras = Bundle()
        preview(kind, source, kind.usualSize)?.let { extras.putParcelable(AppWidgetManager.EXTRA_APPWIDGET_PREVIEW, it) }
        try {
            manager.requestPinAppWidget(ComponentName(context, kind.provider), extras, source?.let { WidgetIntents.placed(context, kind, it) })
        } catch (e: IllegalStateException) {
            // The app left the screen in the meantime.
            Log.w(TAG, "widget not offered: ${e.javaClass.simpleName}")
        }
    }

    /** What a widget of each kind could show ([WidgetContent.examples]). */
    internal suspend fun examples(): Map<WidgetKind, WidgetSource?> {
        app.awaitLibrary()
        return WidgetContent.examples(library())
    }

    /** How a widget of [kind] with [source] looks at [size], with the user's own pages; null when it cannot be drawn. */
    internal suspend fun preview(kind: WidgetKind, source: WidgetSource?, size: WidgetSize): RemoteViews? = try {
        app.awaitLibrary()
        look(null, kind, source ?: kind.source, listOf(size), WidgetPainter(context, WidgetInk.of(context, settings()))).draw().views
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Log.w(TAG, "preview not drawn: ${e.javaClass.simpleName}")
        null
    }

    /**
     * From Android 15 on the launcher's own list of widgets shows them with the user's notebooks
     * instead of samples. Looked at once a day at most, and sent only when a picture changed. A
     * kind that has no notebook to show has its sample.
     */
    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    private suspend fun updateGallery() {
        val manager = manager ?: return
        val before = store.gallery
        val now = clock()
        val by = "${BuildConfig.VERSION_CODE} ${context.resources.configuration.locales[0]}"
        if (before != null && before.by == by && now - before.at in 0 until GALLERY_EVERY_MS) return
        val examples = examples()
        mutex.withLock {
            val settings = settings()
            val painter = WidgetPainter(context, WidgetInk.of(context, settings))
            val shown = HashMap(before?.shown.orEmpty())
            for (kind in WidgetKind.entries) {
                try {
                    val provider = ComponentName(context, kind.provider)
                    val sizes = listOf(kind.usualSize)
                    val view = if (kind in examples) look(null, kind, examples[kind], sizes, painter) else null
                    if (view == null || !view.real) {
                        if (shown.remove(kind.name) != null) manager.removeWidgetPreview(provider, AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN)
                        continue
                    }
                    val signature = "$by|" + signature(view.content, sizes, settings)
                    if (signature == shown[kind.name]) continue
                    val drawn = view.draw()
                    // The system takes only a few in an hour; what it refuses has its turn the next time.
                    if (drawn.whole && manager.setWidgetPreview(provider, AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN, drawn.views)) shown[kind.name] = signature
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Log.w(TAG, "gallery picture not drawn: ${e.javaClass.simpleName}")
                }
            }
            store.gallery = WidgetStore.Gallery(now, by, shown)
        }
    }

    /** What the widget [id] of [kind] shows; null when that has to be chosen first. */
    internal fun sourceOf(id: Int, kind: WidgetKind): WidgetSource? = store.source(id) ?: kind.source

    internal fun removed(ids: IntArray) = store.remove(ids.toList())

    /** The launcher was restored, on this device or on a new one: [from] are now [to]. */
    internal fun moved(kind: WidgetKind, from: IntArray, to: IntArray) {
        store.move(from, to)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        // Those that know what they show need not be set up again.
        for (id in to) if (kind == WidgetKind.QUICK || sourceOf(id, kind) != null) {
            manager?.updateAppWidgetOptions(id, Bundle().apply { putBoolean(AppWidgetManager.OPTION_APPWIDGET_RESTORE_COMPLETED, true) })
        }
    }

    /** The kind of the widget [id]; null when it is none of ours. */
    internal fun kindOf(id: Int): WidgetKind? {
        val provider = manager?.getAppWidgetInfo(id)?.provider ?: return null
        return WidgetKind.entries.firstOrNull { ComponentName(context, it.provider) == provider }
    }

    /**
     * The widgets on the home screen. The own file knows them; only when it names none the system
     * is asked, once in the life of the process.
     */
    private fun placed(): Map<Int, WidgetKind> {
        val manager = manager ?: return emptyMap()
        if (store.ids.isEmpty() && asked) return emptyMap()
        asked = true
        return store.settle {
            WidgetKind.entries.flatMap { kind -> manager.getAppWidgetIds(ComponentName(context, kind.provider)).map { it to kind } }.toMap()
        }
    }

    /**
     * Brings [widgets] up to date while [wanted]. Each is drawn only when something about it looks
     * different from what it showed last, or [always]. Whatever goes wrong leaves it as it is.
     */
    private suspend fun update(widgets: Map<Int, WidgetKind>, always: Boolean = false, wanted: () -> Boolean = { true }) {
        val manager = manager ?: return
        if (widgets.isEmpty() || !wanted()) return
        app.awaitLibrary()
        mutex.withLock {
            val settings = settings()
            val painter = WidgetPainter(context, WidgetInk.of(context, settings))
            val shown = HashMap<Int, String>()
            for ((id, kind) in widgets) {
                if (!wanted()) break
                try {
                    val sizes = WidgetSizes.of(manager.getAppWidgetOptions(id), fallback = kind.usualSize)
                    val view = look(id, kind, sourceOf(id, kind), sizes, painter)
                    val signature = signature(view.content, sizes, settings)
                    val before = if (always) null else store.shown(id)
                    if (signature == before) continue
                    val drawn = view.draw()
                    if (drawn.whole) {
                        manager.updateAppWidget(id, drawn.views)
                        shown[id] = signature
                        continue
                    }
                    // A page could not be drawn. A good picture that is still there stays until the
                    // next look; then the page is paper, and it is tried again each time.
                    val stays = before != null && !before.startsWith(LATER) && !before.startsWith(PAPER)
                    if (!stays && before != PAPER + signature) manager.updateAppWidget(id, drawn.views)
                    shown[id] = (if (stays) LATER else PAPER) + signature
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    // Out of memory included: the launcher goes on showing what it has.
                    Log.w(TAG, "widget not drawn: ${e.javaClass.simpleName}")
                }
            }
            if (shown.isNotEmpty()) store.setShown(shown)
        }
    }

    /**
     * What a widget is about to show, and how to draw it.
     *
     * @param real false for a widget that says why it has no notebook to show
     */
    private class View(val content: Any, val real: Boolean = true, val draw: suspend () -> Drawing)

    /** @param whole false when a page could not be drawn and is only paper */
    private class Drawing(val views: RemoteViews, val whole: Boolean = true)

    /** What a widget of [kind] with [source] shows in each of [sizes]. Without an [id] it is a picture of one: nothing in it can be tapped. */
    private suspend fun look(id: Int?, kind: WidgetKind, source: WidgetSource?, sizes: List<WidgetSize>, painter: WidgetPainter): View = when (kind) {
        WidgetKind.NOTEBOOK -> notebook(id, source, sizes, painter)
        WidgetKind.RECENT, WidgetKind.PINNED, WidgetKind.FOLDER -> shelf(id, source, sizes, painter)
        WidgetKind.QUICK -> View(kind) { Drawing(painter.sized(sizes.associateWith { size -> painter.quick(size) { action -> id?.let { WidgetIntents.action(context, it, action.intent) } } })) }
    }

    // ----------------------------------------------------------------- one notebook

    private suspend fun notebook(id: Int?, source: WidgetSource?, sizes: List<WidgetSize>, painter: WidgetPainter): View {
        val document = (source as? WidgetSource.Notebook)?.let { app.library.getDocument(it.docId) }
        val page = document?.let { app.pages.getPageAt(it.id, WidgetContent.lastPage(it)) ?: app.pages.getFirstPage(it.id) }
        val content = WidgetContent.notebook(source, document, page)
        return View(content, real = content is NotebookContent.Shown) {
            when (content) {
                is NotebookContent.Shown -> drawNotebook(id, content.face, page, sizes, painter)
                NotebookContent.Unset -> withoutNotebook(id, R.string.widget_none, R.string.widget_choose, sizes, painter)
                NotebookContent.InTrash -> withoutNotebook(id, R.string.widget_in_trash, R.string.widget_choose_other, sizes, painter)
                NotebookContent.Deleted -> withoutNotebook(id, R.string.widget_deleted, R.string.widget_choose_other, sizes, painter)
            }
        }
    }

    private suspend fun drawNotebook(id: Int?, face: NotebookFace, page: PageEntity?, sizes: List<WidgetSize>, painter: WidgetPainter): Drawing {
        val fontScale = context.resources.configuration.fontScale
        val aspect = if (page == null || page.height <= 0f) 0.7f else page.width / page.height
        val plans = sizes.associateWith { WidgetSizes.notebookPlan(it, fontScale, canAdd = face.cover.type != DocumentType.WHITEBOARD) }
        val areas = plans.mapValues { (size, plan) -> painter.pageArea(face.cover, plan, size, aspect) }
        val scale = scaleFor(areas.values.distinct().sumOf { painter.px(it.size.width).toLong() * painter.px(it.size.height) })
        val drawn = HashMap<PageArea, Bitmap>()
        var whole = true
        for (area in areas.values.distinct()) {
            val width = (painter.px(area.size.width) * scale).toInt().coerceAtLeast(1)
            val height = (painter.px(area.size.height) * scale).toInt().coerceAtLeast(1)
            val corners = area.corners.scaled(scale)
            drawn[area] = page?.let { pictures.page(it, width, height, (painter.px(area.foot) * scale).toInt(), (painter.px(area.head) * scale).toInt(), corners) }
                ?: pictures.paper(face.cover.paperColor, width, height, corners).also { if (page != null) whole = false }
        }
        val views = painter.sized(
            plans.mapValues { (size, plan) ->
                val area = areas.getValue(size)
                painter.notebook(face, plan, size, area, drawn.getValue(area), id?.let { WidgetIntents.open(context, it, face.cover.docId) }, id?.let { WidgetIntents.newPage(context, it, face.cover.docId) })
            },
        )
        return Drawing(views, whole)
    }

    private fun withoutNotebook(id: Int?, title: Int, detail: Int, sizes: List<WidgetSize>, painter: WidgetPainter, shelf: Boolean = false) =
        Drawing(painter.sized(sizes.associateWith { painter.withoutNotebook(it, context.getString(title), context.getString(detail), shelf, id?.let { id -> WidgetIntents.choose(context, id) }) }))

    // ----------------------------------------------------------------- several notebooks

    private suspend fun shelf(id: Int?, source: WidgetSource?, sizes: List<WidgetSize>, painter: WidgetPainter): View {
        val library = library()
        val settings = settings()
        val fontScale = context.resources.configuration.fontScale
        val plans = sizes.associateWith { WidgetSizes.shelfPlan(it, fontScale) }
        val documents = WidgetContent.shelf(source, library, settings.startSort, settings.librarySort, nameOrder(context.resources.configuration.locales[0])).take(plans.values.maxOf { it.count })
        if (documents.isEmpty()) {
            val why = WidgetContent.whyEmpty(source, library)
            val folder = (source as? WidgetSource.Folder)?.let { library.foldersById[it.folderId] }
            return View(listOf(why, folder?.id, folder?.name), real = false) { emptyShelf(id, why, folder, sizes, painter) }
        }
        val pages = documents.associate { it.id to app.pages.getFirstPage(it.id) }
        val covers = documents.map { WidgetContent.cover(it, pages[it.id]) }
        return View(covers) { drawShelf(id, covers, pages, plans, painter) }
    }

    private suspend fun drawShelf(id: Int?, covers: List<Cover>, pages: Map<String, PageEntity?>, plans: Map<WidgetSize, ShelfPlan>, painter: WidgetPainter): Drawing {
        var whole = true
        val scale = scaleFor(plans.values.distinct().sumOf { plan -> painter.px(plan.cover.width).toLong() * painter.px(plan.cover.height) * minOf(plan.count, covers.size) })
        val drawn = plans.values.distinct().associateWith { plan ->
            val width = (painter.px(plan.cover.width) * scale).toInt().coerceAtLeast(1)
            val height = (painter.px(plan.cover.height) * scale).toInt().coerceAtLeast(1)
            val (corners, edge) = painter.coverShape(plan, scale)
            covers.take(plan.count).associateWith { cover ->
                val page = pages[cover.docId]
                page?.let { pictures.page(it, width, height, corners = corners, edge = edge) }
                    ?: pictures.paper(cover.paperColor, width, height, corners, edge).also { if (page != null) whole = false }
            }
        }
        val views = painter.sized(
            plans.mapValues { (_, plan) ->
                painter.shelf(covers.take(plan.count), plan, drawn.getValue(plan)) { cover -> id?.let { WidgetIntents.open(context, it, cover.docId) } }
            },
        )
        return Drawing(views, whole)
    }

    private fun emptyShelf(id: Int?, why: EmptyShelf, folder: FolderEntity?, sizes: List<WidgetSize>, painter: WidgetPainter): Drawing = when (why) {
        EmptyShelf.NEW_USER -> Drawing(
            painter.sized(
                sizes.associateWith { size ->
                    painter.firstNotebook(size, id?.let { WidgetIntents.action(context, it, MainActivity.ACTION_NEW_NOTEBOOK) }, id?.let { WidgetIntents.notes(context, it, null) })
                },
            ),
        )
        EmptyShelf.UNSET -> withoutNotebook(id, R.string.widget_nothing_chosen, R.string.widget_choose_source, sizes, painter, shelf = true)
        EmptyShelf.FOLDER_GONE -> withoutNotebook(id, R.string.widget_folder_gone, R.string.widget_choose_other_source, sizes, painter, shelf = true)
        else -> {
            val line = when (why) {
                EmptyShelf.NOTHING_PINNED -> context.getString(R.string.widget_nothing_pinned)
                EmptyShelf.EMPTY_FOLDER -> context.getString(R.string.widget_empty_folder, folder?.name.orEmpty())
                else -> context.getString(R.string.widget_nothing_opened)
            }
            Drawing(painter.sized(sizes.associateWith { size -> painter.emptyShelf(size, line, id?.let { WidgetIntents.notes(context, it, folder?.id) }) }))
        }
    }

    // --------------------------------------------------------------------- the rest

    private suspend fun library() = LibraryData(loaded = true, folders = app.library.getFolders(), documents = app.library.observeDocuments().first())

    /** The stored settings, known to the rest of the app too (how pages are drawn depends on them). */
    private suspend fun settings(): AppSettings {
        val stored = app.settings.loaded()
        withTimeoutOrNull(500) { app.settings.settings.first { it == stored } }
        return stored
    }

    /** How much smaller pictures with [pixels] have to be so that an update stays small. */
    private fun scaleFor(pixels: Long): Float {
        // The system reckons with this size, not with that of the panel, which can have more pixels.
        val screen = Point()
        @Suppress("DEPRECATION")
        context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).getRealSize(screen)
        return WidgetPictures.scaleFor(pixels, WidgetPictures.budget(screen.x, screen.y))
    }

    /** Names everything that can be seen of a widget. */
    private fun signature(content: Any, sizes: List<WidgetSize>, settings: AppSettings): String {
        val configuration = context.resources.configuration
        val look = listOf(content, sizes, app.thumbnails.look, WidgetInk.of(context, settings), configuration.locales[0], configuration.fontScale, configuration.densityDpi)
        val night = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) WidgetPainter.isNight(context) else null
        return (look + night).joinToString("|")
    }

    companion object {
        private const val TAG = "Widgets"

        /** In front of what a widget was to show when a page of it could not be drawn: not sent yet, or sent with paper in its place. */
        private const val LATER = "later|"
        private const val PAPER = "paper|"

        private const val SECOND_LOOK_MS = 1_000L

        private const val GALLERY_EVERY_MS = 24 * 60 * 60 * 1_000L
    }
}
