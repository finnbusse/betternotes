package de.finnbusse.betternotes.feature.share

import android.content.res.Resources
import android.net.Uri
import android.os.SystemClock
import androidx.annotation.VisibleForTesting
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.ui.components.makeWay
import de.finnbusse.betternotes.feature.editor.EditorController
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.FreeArea
import de.finnbusse.betternotes.feature.editor.canvas.FreePlace
import de.finnbusse.betternotes.feature.editor.canvas.PageSlot
import de.finnbusse.betternotes.feature.editor.canvas.inkInView
import de.finnbusse.betternotes.feature.editor.canvas.printedLines
import de.finnbusse.betternotes.feature.pdf.ImportFailure
import java.io.File
import java.util.WeakHashMap
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * What shares have brought into notebooks, from there to the editor that shows the notebook.
 * One for the process; main thread only.
 */
@Stable
internal class ShareArrivals private constructor(app: AppContainer) {
    /** When a share arrived. Each arrives once, whoever tells it. */
    private val since = HashMap<String, Long>()

    /** Not taken up by an editor yet, in the order they came. */
    var waiting: List<Arrival> by mutableStateOf(emptyList())
        private set

    init {
        app.scope.launch(Dispatchers.Main.immediate) {
            val left = withContext(Dispatchers.IO) { IncomingShare.folder(app).listFiles().orEmpty().filter(PictureNote::isWaiting).mapNotNull(PictureNote::read) }
            // One that is under way tells it itself.
            left.filterNot { IncomingShare.isLive(it.share) }.forEach(::announce)
        }
    }

    fun announce(arrival: Arrival) {
        if (since.putIfAbsent(arrival.share, SystemClock.elapsedRealtime()) == null) waiting += arrival
    }

    /**
     * Hands [arrival] to an editor that shows its notebook; only one gets it. What nobody was there
     * for is no news any more, unless something is still to be done or missing.
     */
    fun take(arrival: Arrival): Arrival? {
        if (arrival !in waiting) return null
        waiting -= arrival
        val isNews = SystemClock.elapsedRealtime() - since.getValue(arrival.share) < NEWS_MS
        return arrival.takeIf { isNews || it.pictures.isNotEmpty() || it.leftOut.isNotEmpty() }
    }

    /** The editor that took [arrival] was closed before all of it was done; the next one goes on with it. */
    fun giveBack(arrival: Arrival) {
        waiting = listOf(arrival) + waiting
    }

    companion object {
        private const val NEWS_MS = 60_000L
        private val instances = WeakHashMap<AppContainer, ShareArrivals>()

        fun of(app: AppContainer): ShareArrivals = synchronized(instances) { instances.getOrPut(app) { ShareArrivals(app) } }

        /** As if the process had ended. */
        @VisibleForTesting
        internal fun forgetAll() = synchronized(instances) { instances.clear() }
    }
}

/**
 * Says in the editor what has arrived in a notebook it shows, and takes it back when asked;
 * pictures that go on a page are laid there. [showing] is the canvas that shows a notebook, if one
 * does. [onArrival] makes room for it.
 */
@Composable
internal fun ShareArrivalNotices(snackbar: SnackbarHostState, onArrival: () -> Unit, showing: (docId: String) -> EditorController?) {
    val app = LocalAppContainer.current
    val arrivals = remember(app) { ShareArrivals.of(app) }
    val resources = LocalResources.current
    val undo = stringResource(R.string.action_undo)
    // Outlives a change of the notebook that is active.
    val scope = rememberCoroutineScope()
    val laying = remember { Mutex() }
    val (next, controller) = arrivals.waiting.firstNotNullOfOrNull { arrival -> showing(arrival.docId)?.let { arrival to it } } ?: return
    LaunchedEffect(next, controller) {
        val arrival = arrivals.take(next) ?: return@LaunchedEffect
        onArrival()
        scope.launch {
            snackbar.makeWay()
            if (arrival.onPage != null) {
                // One after the other: what comes later sees what lies there already.
                val placed = laying.withLock { layDown(app, arrivals, arrival, controller as CanvasEditorController) } ?: return@launch
                picturesFailedText(resources, placed, arrival.pictures.size + arrival.leftOut.size)?.let { snackbar.showSnackbar(it) }
                return@launch
            }
            // A new notebook is taken back by deleting it.
            val count = arrival.pageIds.size
            val added = if (arrival.isNew) null else resources.getQuantityString(R.plurals.share_pages_added, count, count)
            val message = listOfNotNull(added, leftOutText(resources, arrival.leftOut)).joinToString(" · ").ifEmpty { return@launch }
            val answer = snackbar.showSnackbar(message, undo.takeIf { added != null }, duration = SnackbarDuration.Long)
            if (answer == SnackbarResult.ActionPerformed) takeBack(app, resources, arrival, controller)?.let { snackbar.showSnackbar(it) }
        }
    }
}

/** What is missing of what was shared, in a few words; null when nothing is. */
internal fun leftOutText(resources: Resources, leftOut: List<SharedFile.LeftOut>): String? {
    val name = leftOut.singleOrNull()?.name.orEmpty()
    return when {
        leftOut.isEmpty() -> null
        name.isEmpty() -> resources.getQuantityString(R.plurals.share_files_missing, leftOut.size, leftOut.size)
        else -> resources.getString(if (leftOut.single().reason == ImportFailure.PASSWORD_PROTECTED) R.string.share_file_locked else R.string.share_file_missing, shortName(name))
    }
}

/** A long [name] without its middle: it begins with what it is and ends with what kind it is of. */
private fun shortName(name: String): String =
    if (name.length <= MAX_NAME) name else name.take(MAX_NAME / 2).trimEnd { it.isWhitespace() || it.isHighSurrogate() } + "…" + name.takeLast(MAX_NAME / 3).trimStart { it.isWhitespace() || it.isLowSurrogate() }

private const val MAX_NAME = 30

/** What to say when [placed] of [all] pictures lie on their page; null when all of them do. */
private fun picturesFailedText(resources: Resources, placed: Int, all: Int): String? = when {
    placed == all -> null
    all == 1 -> resources.getString(R.string.canvas_image_import_failed)
    else -> resources.getQuantityString(R.plurals.share_pictures_failed, all - placed, all - placed, all)
}

/** Takes [arrival] back and goes to where the notebook was left; returns what there is to say about it. */
private suspend fun takeBack(app: AppContainer, resources: Resources, arrival: Arrival, controller: EditorController): String? {
    val seen = controller.pages.value.getOrNull(controller.currentPageIndex.value)?.id
    // To its end, also when the editor is closed meanwhile.
    val back = app.scope.async(Dispatchers.Main.immediate) {
        try {
            ShareImport.takeBack(app, arrival)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }.await()
    if (arrival.before != null && seen != null && seen in arrival.pageIds && app.pages.getPage(seen) == null) controller.scrollToPageId(arrival.before, animate = false)
    return when {
        back == null -> resources.getString(R.string.editor_action_failed)
        back.stuck -> resources.getString(R.string.undo_not_deleted)
        back.written > 0 -> resources.getQuantityString(R.plurals.share_pages_written_on, back.written, back.written)
        else -> null
    }
}

/** Lays the pictures of [arrival] on their page. Returns how many lie there, or null when the editor was closed before all were tried. */
private suspend fun layDown(app: AppContainer, arrivals: ShareArrivals, arrival: Arrival, controller: CanvasEditorController): Int? {
    val left = ArrayDeque(arrival.pictures)
    try {
        return controller.lay(arrival.onPage.orEmpty(), left).takeIf { left.isEmpty() }
    } finally {
        if (left.isNotEmpty()) arrivals.giveBack(arrival.copy(pictures = left.toList()))
        IncomingShare.laid(app, arrival, arrival.pictures - left.toSet())
    }
}

/**
 * Lays [pictures] on the page [pageId], in rows where nothing is in view yet, else each of them
 * where it covers the least, and selects them all, unless somebody only reads. Returns how many lie there. Each is taken out
 * of the list once it was tried; the editor was closed when some are left.
 */
private suspend fun CanvasEditorController.lay(pageId: String, pictures: ArrayDeque<File>): Int {
    if (!awaitOpened()) return 0
    val index = pages.value.indexOfFirst { it.id == pageId }
    if (index >= 0 && index != currentPageIndex.value) scrollToPage(index, animate = false)
    val page = slots.getOrNull(index)
    val engine = page?.let(::loadNow)
    if (page == null || engine == null) {
        pictures.clear()
        return 0
    }
    val view = viewport
    val count = pictures.size
    val columns = ceil(sqrt(count.toFloat())).toInt()
    val rows = (count + columns - 1) / columns
    val width = (view.width - view.padLeft - view.padRight) / view.scale
    val height = (view.height - view.padTop - view.padBottom) / view.scale
    // Large enough to be read; several ones as large as all of them are still in sight.
    val step = min(width / columns, height / rows) * if (count == 1) 0.6f else 0.96f
    val side = min(step, if (page.infinite) Float.MAX_VALUE else min(page.clipW, page.clipH) * 0.8f)
    val gap = FreeArea.GAP_DP * density / view.scale
    val middle = Offset(toPageX(page, view.focusX), toPageY(page, view.focusY))
    val isBlank = inkInView(page).ink.all { it == 0.toByte() }
    val laid = ArrayList<Long>()
    repeat(count) { i ->
        val placed = layPicture(Uri.fromFile(pictures.first()), if (count == 1) side else side - gap) { w, h ->
            val at = if (isBlank) {
                middle + Offset((i % columns - (columns - 1) / 2f) * step, (i / columns - (rows - 1) / 2f) * step)
            } else {
                freeMiddle(page, side * w / max(w, h) + gap, side * h / max(w, h) + gap)
            }
            // The view may have moved meanwhile.
            Offset(toScreenX(page, at.x), toScreenY(page, at.y))
        }
        if (!placed && !awaitOpened()) return laid.size
        pictures.removeFirst()
        // The new one is what is selected.
        if (placed) laid += engineCall { NativeEngine.selectionIds(engine.handle) }?.singleOrNull() ?: 0L
        // whoever reads has nothing in the hand: what is selected can be changed and deleted
        if (readOnly) selectionState.clear()
    }
    if (laid.size > 1 && !readOnly) selectById(page, *laid.toLongArray())
    return laid.size
}

/** The middle of the place on the part of [page] in view where something of [width] x [height] pt covers the least; page pt. */
private suspend fun CanvasEditorController.freeMiddle(page: PageSlot, width: Float, height: Float): Offset {
    val view = viewport
    val scale = view.scale
    val left = toScreenX(page, 0f)
    val top = toScreenY(page, 0f)
    val window = Rect(view.padLeft, view.padTop, view.width - view.padRight, view.height - view.padBottom)
    val seen = if (page.infinite) window else window.intersect(Rect(left, top, left + page.clipW * scale, top + page.clipH * scale))
    // Somebody has turned the page meanwhile.
    if (seen.isEmpty) return Offset(page.clipW / 2, page.clipH / 2)
    val ink = inkInView(page)
    val places = page.printedLines.crossings(left, top, scale, seen, FreePlace.CLOSEST_CELLS * ink.cell)
    val x = width / 2 * scale
    val y = height / 2 * scale
    val spot = withContext(Dispatchers.Default) { FreePlace(ink, FreeArea(seen, emptyList(), 0f)).forRect(places, x, y, x, y) }
    return Offset((spot.x - left) / scale, (spot.y - top) / scale)
}
