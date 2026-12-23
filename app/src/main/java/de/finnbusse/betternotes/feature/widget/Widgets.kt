package de.finnbusse.betternotes.feature.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.Display
import android.widget.RemoteViews
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.core.model.DocumentType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/** The kinds of widgets, each with its entry in the launcher's list and the size it has at first on most devices. */
enum class WidgetKind(internal val provider: Class<out WidgetProvider>, internal val usualSize: WidgetSize) {
    NOTEBOOK(NotebookWidget::class.java, WidgetSize(176, 196)),
}

/**
 * The widgets on the home screen (`docs/ARCHITECTURE.md`, "Widgets"). They only read the library.
 * Drawn when the app has left the screen, when the launcher asks and when the user has chosen
 * what one shows; never while the app is in front, and not at all when nothing would look
 * different. Without widgets nothing happens here.
 */
class Widgets(private val app: AppContainer) {
    private val context: Context get() = app.context
    private val manager: AppWidgetManager? by lazy {
        if (context.packageManager.hasSystemFeature(PackageManager.FEATURE_APP_WIDGETS)) context.getSystemService(AppWidgetManager::class.java) else null
    }
    private val store by lazy { WidgetStore(File(context.noBackupFilesDir, "widgets.json")) }
    private val pictures by lazy { WidgetPictures(app.thumbnails) }

    /** One update at a time: two at once would draw the same twice. */
    private val mutex = Mutex()
    private var asked = false

    /**
     * The app has left the screen and its pages are saved. The editor notes the page it was left
     * at in a step of its own that may end after this one, hence the second look: it reads a few
     * rows and draws only if they say something else by then.
     */
    suspend fun onAppLeft() {
        val placed = placed()
        if (placed.isEmpty()) return
        update(placed)
        delay(SECOND_LOOK_MS)
        if (!app.presence.inFront) update(placed)
    }

    /** What the launcher asks for: these widgets are [ids] of [kind], and they have to be drawn. */
    internal suspend fun redraw(kind: WidgetKind, ids: IntArray) = update(ids.associateWith { kind }, always = true)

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

    /**
     * Asks the launcher to place a widget with [source], showing the user what it will look like.
     * It learns what it shows when the launcher says that it is there ([WidgetProvider]).
     */
    suspend fun pin(source: WidgetSource) {
        val kind = WidgetKind.NOTEBOOK
        val manager = manager ?: return
        val extras = Bundle()
        preview(kind, source, kind.usualSize)?.let { extras.putParcelable(AppWidgetManager.EXTRA_APPWIDGET_PREVIEW, it) }
        try {
            manager.requestPinAppWidget(ComponentName(context, kind.provider), extras, WidgetIntents.placed(context, kind, source))
        } catch (e: IllegalStateException) {
            // The app left the screen in the meantime.
            Log.w(TAG, "widget not offered: ${e.javaClass.simpleName}")
        }
    }

    /** How a widget of [kind] with [source] looks at [size], with the user's own pages; null when it cannot be drawn. */
    internal suspend fun preview(kind: WidgetKind, source: WidgetSource?, size: WidgetSize): RemoteViews? = try {
        app.awaitLibrary()
        look(null, kind, source, listOf(size), WidgetPainter(context, WidgetInk.of(context, settings()))).draw(false)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Log.w(TAG, "preview not drawn: ${e.javaClass.simpleName}")
        null
    }

    internal fun sourceOf(id: Int): WidgetSource? = store.source(id)

    internal fun removed(ids: IntArray) = store.remove(ids.toList())

    internal fun moved(from: IntArray, to: IntArray) = store.move(from, to)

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
        return WidgetKind.entries
            .flatMap { kind -> manager.getAppWidgetIds(ComponentName(context, kind.provider)).map { it to kind } }
            .toMap()
    }

    /**
     * Brings [widgets] up to date. Each is drawn only when something about it looks different
     * from what it showed last, or [always]. Whatever goes wrong leaves it as it is.
     */
    private suspend fun update(widgets: Map<Int, WidgetKind>, always: Boolean = false) {
        val manager = manager ?: return
        if (widgets.isEmpty()) return
        store.add(widgets.keys)
        app.awaitLibrary()
        mutex.withLock {
            val settings = settings()
            val painter = WidgetPainter(context, WidgetInk.of(context, settings))
            val shown = HashMap<Int, String>()
            for ((id, kind) in widgets) {
                try {
                    val sizes = WidgetSizes.of(manager.getAppWidgetOptions(id), fallback = kind.usualSize)
                    val view = look(id, kind, store.source(id), sizes, painter)
                    val signature = signature(view.content, sizes, settings)
                    if (!always && signature == store.shown(id)) continue
                    val views = view.draw(!always && store.shown(id) != null) ?: continue
                    manager.updateAppWidget(id, views)
                    shown[id] = signature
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
     * What a widget is about to show, and how to draw it. When a page cannot be drawn and the
     * launcher still shows the widget as it was (`keep`), null leaves the last good picture there.
     */
    private class View(val content: Any, val draw: suspend (keep: Boolean) -> RemoteViews?)

    /** What a widget of [kind] with [source] shows in each of [sizes]. Without an [id] it is a picture of one: nothing in it can be tapped. */
    private suspend fun look(id: Int?, kind: WidgetKind, source: WidgetSource?, sizes: List<WidgetSize>, painter: WidgetPainter): View = when (kind) {
        WidgetKind.NOTEBOOK -> notebook(id, source, sizes, painter)
    }

    // ----------------------------------------------------------------- one notebook

    private suspend fun notebook(id: Int?, source: WidgetSource?, sizes: List<WidgetSize>, painter: WidgetPainter): View {
        val document = (source as? WidgetSource.Notebook)?.let { app.library.getDocument(it.docId) }
        val page = document?.let { app.pages.getPageAt(it.id, WidgetContent.lastPage(it)) ?: app.pages.getFirstPage(it.id) }
        val content = WidgetContent.notebook(source, document, page)
        return View(content) { keep ->
            when (content) {
                is NotebookContent.Shown -> drawNotebook(id, content.face, page, sizes, painter, keep && id != null && store.shown(id).orEmpty().contains(content.face.docId))
                NotebookContent.Unset -> withoutNotebook(id, R.string.widget_none, R.string.widget_choose, sizes, painter)
                NotebookContent.InTrash -> withoutNotebook(id, R.string.widget_in_trash, R.string.widget_choose_other, sizes, painter)
                NotebookContent.Deleted -> withoutNotebook(id, R.string.widget_deleted, R.string.widget_choose_other, sizes, painter)
            }
        }
    }

    private suspend fun drawNotebook(id: Int?, face: NotebookFace, page: PageEntity?, sizes: List<WidgetSize>, painter: WidgetPainter, keep: Boolean): RemoteViews? {
        val fontScale = context.resources.configuration.fontScale
        val aspect = if (page == null || page.height <= 0f) 0.7f else page.width / page.height
        val plans = sizes.associateWith { WidgetSizes.notebookPlan(it, fontScale, canAdd = face.type != DocumentType.WHITEBOARD) }
        val areas = plans.mapValues { (size, plan) -> painter.pageArea(face, plan, size, aspect) }
        val scale = scaleFor(areas.values.distinct().sumOf { painter.px(it.size.width).toLong() * painter.px(it.size.height) })
        val drawn = HashMap<PageArea, Bitmap>()
        for (area in areas.values.distinct()) {
            val width = (painter.px(area.size.width) * scale).toInt().coerceAtLeast(1)
            val height = (painter.px(area.size.height) * scale).toInt().coerceAtLeast(1)
            val corners = area.corners.scaled(scale)
            drawn[area] = page?.let { pictures.page(it, width, height, (painter.px(area.foot) * scale).toInt(), corners) }
                ?: if (keep && page != null) return null else pictures.paper(face.paperColor, width, height, corners)
        }
        return painter.sized(
            plans.mapValues { (size, plan) ->
                val area = areas.getValue(size)
                painter.notebook(face, plan, size, area, drawn.getValue(area), id?.let { WidgetIntents.open(context, it, face.docId) }, id?.let { WidgetIntents.newPage(context, it, face.docId) })
            },
        )
    }

    private fun withoutNotebook(id: Int?, title: Int, detail: Int, sizes: List<WidgetSize>, painter: WidgetPainter): RemoteViews =
        painter.sized(sizes.associateWith { painter.withoutNotebook(it, context.getString(title), context.getString(detail), id?.let { id -> WidgetIntents.choose(context, id) }) })

    // --------------------------------------------------------------------- the rest

    /** The stored settings, known to the rest of the app too (how pages are drawn depends on them). */
    private suspend fun settings(): AppSettings {
        val stored = app.settings.loaded()
        withTimeoutOrNull(500) { app.settings.settings.first { it == stored } }
        return stored
    }

    /** How much smaller pictures with [pixels] have to be so that an update stays small. */
    private fun scaleFor(pixels: Long): Float {
        val screen = context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).mode
        return WidgetPictures.scaleFor(pixels, WidgetPictures.budget(screen.physicalWidth, screen.physicalHeight))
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

        private const val SECOND_LOOK_MS = 1_000L
    }
}
