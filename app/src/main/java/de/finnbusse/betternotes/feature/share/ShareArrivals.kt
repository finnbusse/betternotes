package de.finnbusse.betternotes.feature.share

import android.net.Uri
import android.os.SystemClock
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
import de.finnbusse.betternotes.feature.editor.EditorController
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.FreeArea
import de.finnbusse.betternotes.feature.editor.canvas.FreePlace
import de.finnbusse.betternotes.feature.editor.canvas.PageSlot
import de.finnbusse.betternotes.feature.editor.canvas.inkInView
import de.finnbusse.betternotes.feature.editor.canvas.printedLines
import de.finnbusse.betternotes.feature.editor.chrome.importFailureText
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
import kotlinx.coroutines.withContext

/**
 * What a share has brought into a notebook, from there to the editor that shows the notebook.
 * One for the process; main thread only.
 */
@Stable
internal class ShareArrivals private constructor() {
    private var since = 0L

    /** Not taken up by an editor yet. */
    var waiting: Arrival? by mutableStateOf(null)
        private set

    fun announce(arrival: Arrival) {
        since = SystemClock.elapsedRealtime()
        waiting = arrival
    }

    /** What is waiting; only one editor gets it. What nobody was there for is no news any more. */
    fun take(): Arrival? = waiting?.also { waiting = null }?.takeIf { SystemClock.elapsedRealtime() - since < NEWS_MS }

    companion object {
        private const val NEWS_MS = 60_000L
        private val instances = WeakHashMap<AppContainer, ShareArrivals>()

        fun of(app: AppContainer): ShareArrivals = synchronized(instances) { instances.getOrPut(app) { ShareArrivals() } }
    }
}

/**
 * Says in the editor what has arrived in a notebook it shows, and takes it back when asked;
 * pictures that go on a page are laid there. [showing] is the canvas that shows a notebook, if one does.
 */
@Composable
internal fun ShareArrivalNotices(snackbar: SnackbarHostState, showing: (docId: String) -> EditorController?) {
    val app = LocalAppContainer.current
    val arrivals = remember(app) { ShareArrivals.of(app) }
    val resources = LocalResources.current
    val undo = stringResource(R.string.action_undo)
    // Outlives a change of the notebook that is active.
    val scope = rememberCoroutineScope()
    val waiting = arrivals.waiting ?: return
    val controller = showing(waiting.docId) ?: return
    LaunchedEffect(waiting, controller) {
        val arrival = arrivals.take() ?: return@LaunchedEffect
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            if (arrival.pictures.isNotEmpty()) {
                val left = ArrayDeque(arrival.pictures)
                val placed = try {
                    (controller as CanvasEditorController).lay(arrival.pageIds.single(), left)
                } catch (e: CancellationException) {
                    // The editor was closed right away: the others are laid down when it is opened again.
                    if (left.isNotEmpty()) arrivals.announce(arrival.copy(pictures = left.toList()))
                    throw e
                }
                app.scope.launch(Dispatchers.IO) { arrival.pictures.first().parentFile?.deleteRecursively() }
                if (!placed) snackbar.showSnackbar(resources.getString(R.string.canvas_image_import_failed))
            }
            arrival.leftOut.distinctBy { it.reason to it.isPicture }.forEach {
                snackbar.showSnackbar(resources.getString(if (it.isPicture) R.string.canvas_image_import_failed else importFailureText(it.reason)))
            }
            // A new notebook is taken back by deleting it, a picture with the undo of the page.
            if (arrival.isNew || arrival.pictures.isNotEmpty()) return@launch
            val count = arrival.pageIds.size
            val added = resources.getQuantityString(R.plurals.share_pages_added, count, count)
            if (snackbar.showSnackbar(added, undo, duration = SnackbarDuration.Long) != SnackbarResult.ActionPerformed) return@launch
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
            val message = when {
                back == null -> resources.getString(R.string.editor_action_failed)
                back.stuck -> resources.getString(R.string.undo_not_deleted)
                back.written > 0 -> resources.getQuantityString(R.plurals.share_pages_written_on, back.written, back.written)
                else -> return@launch
            }
            snackbar.showSnackbar(message)
        }
    }
}

/**
 * Lays [pictures] on the page [pageId] and takes each out of the list once it lies there: in rows
 * where nothing is in view yet, else each of them where it covers the least. False when one could
 * not be read or placed.
 */
private suspend fun CanvasEditorController.lay(pageId: String, pictures: ArrayDeque<File>): Boolean {
    if (!awaitOpened()) return false
    val index = pages.value.indexOfFirst { it.id == pageId }
    if (index >= 0 && index != currentPageIndex.value) scrollToPage(index, animate = false)
    val page = slots.getOrNull(index) ?: return false
    loadNow(page) ?: return false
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
    var all = true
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
        pictures.removeFirst()
        all = all && placed
    }
    return all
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
