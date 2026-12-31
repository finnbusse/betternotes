package de.finnbusse.betternotes.feature.editor.canvas

import de.finnbusse.betternotes.core.data.IntegrityEvent
import de.finnbusse.betternotes.core.engine.PageHealth
import de.finnbusse.betternotes.core.ui.FlightPage
import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import de.finnbusse.betternotes.feature.editor.render.EnginePixels
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.data.PageReplaced
import de.finnbusse.betternotes.core.engine.EnginePage
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.ElementJson
import de.finnbusse.betternotes.core.model.ImagePayload
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.ScrollMode
import de.finnbusse.betternotes.core.model.StylusButtonAction
import de.finnbusse.betternotes.core.model.TextPayload
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.core.model.ToolState
import de.finnbusse.betternotes.feature.editor.EditorController
import de.finnbusse.betternotes.feature.editor.EditorEvent
import de.finnbusse.betternotes.feature.editor.InkAdaption
import de.finnbusse.betternotes.feature.editor.ReplayRange
import de.finnbusse.betternotes.feature.editor.TextFormat
import de.finnbusse.betternotes.feature.editor.chrome.ChromeDefaults
import de.finnbusse.betternotes.feature.editor.chrome.MeasurePillState
import de.finnbusse.betternotes.feature.editor.graph.GraphBuilder
import de.finnbusse.betternotes.feature.editor.graph.GraphDesk
import de.finnbusse.betternotes.feature.editor.graph.GraphSession
import de.finnbusse.betternotes.feature.editor.graph.KnobGuest
import de.finnbusse.betternotes.feature.editor.graph.Turn
import de.finnbusse.betternotes.feature.editor.render.BoxItem
import de.finnbusse.betternotes.feature.editor.render.BoxPainter
import de.finnbusse.betternotes.feature.editor.render.ImageCache
import de.finnbusse.betternotes.feature.editor.render.InkGround
import de.finnbusse.betternotes.feature.editor.render.RichText
import de.finnbusse.betternotes.feature.editor.render.TextFonts
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Persisted view state (`DocumentEntity.viewState`): page, page-local centre (pt), zoom.
 *
 * @property m [y] lies in the middle of the canvas, the height at which a page stays where it is while
 *   the room beside it changes ([RoomPlace]); without it, in the middle of what the chrome left free.
 * @property t how far (dp) the beginning of the first page was from its place at the top, while that was in sight
 */
@Serializable
internal data class ViewStateJson(val p: Int, val x: Float, val y: Float, val z: Float, val m: Boolean = false, val t: Float? = null)

/** Theme colours used by the canvas (never hard-coded: passed in from the Compose theme). */
data class CanvasColors(
    val backdrop: Int,
    val pageShadow: Int,
    /** What is not on a page: the pull for a new one, the eraser beside it (theme `primary`). */
    val ink: Int,
    /** Fill of selection handles on dark paper. */
    val handleOnDark: Int,
    /** Search flash highlight. */
    val flash: Int,
    /** Placeholder for images that are still loading. */
    val placeholder: Int,
    /** "Pull for a new page" indicator: disc (floating chrome surface), its hairline, plus/ring, shadow, plus on ink. */
    val pullSurface: Int = 0xFFFFFFFF.toInt(),
    val pullOutline: Int = 0x8CD9D5CD.toInt(),
    val pullContent: Int = 0xFF1C1B19.toInt(),
    val pullShadow: Int = 0x38000000,
    val onInk: Int = 0xFFFFFFFF.toInt(),
    /** Outline of black paper on a dark backdrop, where no shadow shows its edge; 0 = none. */
    val pageEdge: Int = 0,
    /** Ink of what lies on the page and belongs to it for a moment: frame and handles of a selection, lasso, cursors ([inkOn]). */
    val inkOnLight: Int = ink,
    val inkOnDark: Int = ink,
    val handleOnLight: Int = PaperColors.WHITE,
) {
    /** The ink that is seen on [paper], whatever the theme. */
    fun inkOn(paper: Int): Int = if (PaperColors.isDark(paper)) inkOnDark else inkOnLight

    fun handleOn(paper: Int): Int = if (PaperColors.isDark(paper)) handleOnDark else handleOnLight
}

/**
 * The real [EditorController]: owns the engine pages of one document, the viewport, tile cache,
 * selection, text editing and history. Created by [rememberEditorController]; the
 * [CanvasHostView] renders it and feeds it input. Main thread only.
 */
class CanvasEditorController internal constructor(
    internal val app: AppContainer,
    internal val docId: String,
    private val initialPageId: String?,
    /** Where the pen is, shared with the other canvas of a split view. */
    internal val stylus: StylusPresence = StylusPresence(),
) : EditorController(), TileSource {
    internal val context = app.context
    internal val density = context.resources.displayMetrics.density
    internal val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, t ->
            // A refused write (storage full, database busy or closing) must never take the app down
            // with ink on the page: the strokes are in the engine and saved by the page store.
            Log.e("CanvasEditorController", "background task failed", t)
        },
    )
    internal val viewport = Viewport(density)

    /** Asked when a movement begins: false (animations are switched off) shows its end at once. */
    @androidx.annotation.VisibleForTesting
    internal var motionAllowed: () -> Boolean = { ValueAnimator.areAnimatorsEnabled() }
    internal val animator = ViewportAnimator(viewport) { motionAllowed() }
    internal val tiles = TileCache(this, SharedPages.TILE_BUDGET)
    internal val images = ImageCache(context, app.files, imageBudget())
    /** Shared with other controllers of the same document (see [SharedPages]). */
    internal val history: History = SharedPages.attach(this)
    private var latestStep = history.latest
    private val mutableNextUndo = MutableStateFlow(0)

    /**
     * The number of the step undo comes to next, also when something was only selected since; 0 when it is none
     * of the pages. What is typed in a box just now is no step yet, and would be the one.
     */
    internal val nextUndo: StateFlow<Int> get() = mutableNextUndo
    private val historyListener: () -> Unit = {
        if (history.latest != latestStep) {
            latestStep = history.latest
            // ink that is written beside an open graph is taken back in its turn
            graphs.session?.inkWritten()
        }
        pagesStale = true // a page that was kept open for undo may go
        onStepsChanged()
    }
    internal val selectionState = SelectionState(this)
    internal val travel = SelectionTravel(this)
    internal val textEditor = TextEditor(this)
    internal val pageText = PageText(this)

    /** What lies on the pages and can be touched, and the one pill that says its measures. */
    internal val guests = PageGuests({ readOnly }) { pages -> if (pages) invalidate() else host?.invalidateOverlay() }
    internal val pill = MeasurePillState()
    internal val marks = FigureMarks(this)

    /** What the engine is to do with a figure in the hand, `NativeEngine.SNAP_*`. */
    internal val snapOptions: Int get() = if (tools.snapFigures) NativeEngine.SNAP_CATCHES else 0

    /** The figure whose line is within [reachDp] of the place ([x], [y]) (px) on [ps]; 0 when there is none. */
    internal fun figureAt(ps: PageSlot, x: Float, y: Float, reachDp: Float): Long {
        val ep = ps.engine ?: return 0L
        return engineCall { NativeEngine.figureAt(ep.handle, toPageX(ps, x), toPageY(ps, y), reachDp * density / viewport.scale) } ?: 0L
    }
    internal val setSquare = SetSquares(SetSquareOnController(this), guests, pill)
    internal val print = PrintRows(this)
    internal val gestures = PenGestures(this)
    internal val assists = StrokeAssists(setSquare.assist, print.assist, gestures)

    /** What fades or closes above the pages. */
    internal val effects = OverlayEffects(::requestFrame) { pages -> if (pages) invalidate() else host?.invalidateOverlay() }
    internal val graphs = GraphBuilder(
        scope, guests, pill,
        onDiscarded = { graph -> emit(EditorEvent.GraphDiscarded(graph)) },
        onRefused = { isChange -> message(if (isChange) R.string.graph_not_changed else R.string.graph_not_inserted) },
        onSteps = { SharedPages.stepsChanged(docId) },
    )
    internal val graphDesk = GraphDesk(this, graphs)
    internal val makeRoom = MakeRoom(
        this, guests, pill,
        object : RoomHost {
            override fun record(step: RoomStep) = history.pushRoom(step)
            override fun tell(text: String, show: (() -> Unit)?) = emit(EditorEvent.Message(text, show))
            override fun feel(tick: Tick) = this@CanvasEditorController.feel(tick)
        },
    )
    internal val knobs = KnobGuest(this).also { it.onType = { value -> graphDesk.finished.open(value) } }
    internal val input = CanvasInput(this)
    internal val requests = PageRequests(this)
    internal val renderer = CanvasRenderer(this)
    internal val renderLevel: Int get() = renderer.renderLevel

    internal val slots = ArrayList<PageSlot>()
    private val slotsById = HashMap<String, PageSlot>()

    /** Tells background work what is open and in view, so it leaves that alone. */
    private val presence = app.presence.open(docId)
    private val pageIdAt: (Int) -> String = { slots[it].id }

    /** The engine page of [pageId] while this controller holds it (see [SharedPages.loadedPage]). */
    internal fun loadedEngine(pageId: String): EnginePage? = if (disposed) null else slotsById[pageId]?.takeUnless { it.closing }?.engine
    private val handleBySlot = ConcurrentHashMap<Int, Long>()
    private val flagsBySlot = ConcurrentHashMap<Int, Int>()

    /** What the ink of each page is seen on (paper, PDF, images, notes): decides how neutral ink is shown. */
    internal val grounds = PageGrounds(this)
    private val pdfBySlot = ConcurrentHashMap<Int, PageEntity>()
    private var nextSlot = 1

    internal var colors = CanvasColors(0xFFF4F1EA.toInt(), 0x33000000, 0xFF1C1B19.toInt(), 0xFFFFFFFF.toInt(), 0x66FFC94D, 0x14000000)
    internal var host: CanvasHostView? = null

    /** Another notebook is where this one was, which is still seen as it fades or goes out at the side, and nobody asks it for anything any more. */
    internal var isLeaving = false
    internal var replay: ReplayRange? = null
    internal val flashes = ArrayList<Flash>()
    internal val laser = LaserTrail()
    internal val boxPainter = BoxPainter(images)

    internal val settings: AppSettings get() = app.settings.settings.value
    internal val tools: ToolState get() = mutableToolState.value

    private var restored = false

    /** True once the pages are laid out and the view shows the place the notebook was opened at. */
    internal val isOpened: Boolean get() = restored

    /** The page asked for ([scrollToPage]) before the view was restored: shown instead of the stored place. */
    private var jump: Int? = null

    /** Done once the pages are laid out: an answer from a picker may arrive while the notebook still opens. */
    private val opened = CompletableDeferred<Unit>()
    private var disposed = false
    internal val isDisposed: Boolean get() = disposed
    private var persistJob: Job? = null

    /** When the view last changed (uptime ms), and whether that is still to be stored. */
    private var viewChangedAt = 0L
    private var viewUnsaved = false

    /** The pages in view and the one in the middle when [ensurePages] last looked for pages to open and to close. */
    private var ensuredFirst = -1
    private var ensuredLast = -1
    private var ensuredCentre = -1

    /** The answer of [ensurePages] may be another one for the same pages in view. */
    private var pagesStale = true

    private val dirty = FloatArray(4)
    private val visible = FloatArray(4)
    private val range = IntArray(2)
    internal var overrideTool: Tool? = null
        private set

    /** Tool changes of this controller not yet written to the settings store. */
    private var toolWrites = 0

    init {
        TextFonts.install(context)
        history.listeners += historyListener
        images.onLoaded = { asset -> grounds.onImageLoaded(asset); invalidate() }
        tiles.onTileReady = {
            input.onTileReady()
            selectionState.onTileReady()
            makeRoom.onTileReady()
            knobs.onTileReady()
            if (effects.isRunning) host?.invalidateOverlay()
            host?.invalidatePages()
        }
        mutableCanPaste.value = engineCall { NativeEngine.clipboardCount() > 0 } ?: false
        scope.launch {
            app.settings.toolState.collect {
                // While this controller's own changes are being written, the stored value lags
                // behind the local one: applying it would switch back to an older tool for a moment.
                // And once they are written it says what has been true for a while, maybe while the pen writes.
                if (toolWrites > 0 || it == mutableToolState.value) return@collect
                mutableToolState.value = it
                mutableEffectiveTool.value = overrideTool ?: it.active
                input.onToolsChanged()
            }
        }
        scope.launch {
            app.settings.settings.collect {
                host?.applySettings(it)
                grounds.onAdaptChanged()
            }
        }
        scope.launch {
            app.library.observeDocument(docId).collect { doc ->
                val old = mutableDocument.value
                mutableDocument.value = doc
                // The pages may have been laid out before the document was known (vertical default)
                if (doc != null && slots.isNotEmpty() && (old == null || old.scrollMode != doc.scrollMode || old.type != doc.type)) relayout(keepAnchor = true)
                tryRestore()
            }
        }
        scope.launch {
            app.pages.observePages(docId).collect { onPagesChanged(it) }
        }
        scope.launch {
            opened.await()
            print.follow()
        }
        scope.launch {
            app.pageHistory.replaced.collect { if (it.docId == docId && SharedPages.holder(docId, it.pageId) === this@CanvasEditorController) onPageReplaced(it) }
        }
    }

    // ------------------------------------------------------------------ engine helpers

    /** Runs an engine call, turning engine failures into null (the user sees nothing break). */
    internal inline fun <T> engineCall(block: () -> T): T? = try {
        block()
    } catch (e: IllegalStateException) {
        null
    } catch (e: LinkageError) {
        null
    }

    internal fun slot(pageId: String): PageSlot? = slotsById[pageId]

    /** True when nothing is being rendered or prepared: the next frame shows the pages complete. */
    internal val isRenderIdle: Boolean get() = tiles.isIdle && grounds.isIdle && selectionState.isIdle && knobs.isIdle && gestures.isIdle

    internal fun isDirty(d: FloatArray): Boolean = !d[0].isNaN()

    /**
     * Bookkeeping after an engine mutation of [ps]: invalidates tiles in [d], refreshes box
     * elements, records [steps] undo steps and schedules the save. [layer] is given for a stroke
     * that has just been finished: the only layer of tiles it can have changed. Undo takes the steps back all at
     * once, or [apart] one by one.
     */
    internal fun applied(ps: PageSlot, d: FloatArray, steps: Int, groupWithLast: Boolean = false, record: Boolean = true, layer: Int? = null, apart: Boolean = false) {
        // the engine has it behind what an eraser has done by now, and gives what that does next a step of its own
        if (steps > 0) SharedPages.partErase(docId, ps.id)
        if (isDirty(d)) invalidateInk(ps, d, layer)
        refreshBoxes(ps)
        if (steps > 0) {
            // page text records its steps itself (one undo step for all pages of an editing session)
            if (record) {
                when {
                    groupWithLast -> history.extendLast(ps.id, steps)
                    apart -> repeat(steps) { history.push(ps.id, 1) }
                    else -> history.push(ps.id, steps)
                }
            }
            ps.engine?.let { app.pageStore.markChanged(it) }
        }
        if (ps.index == viewport.centerPage()) updatePageTextFlag()
        // a stroke that has just been written changes no other
        if (layer == null) graphs.look()
        if (steps > 0 || isDirty(d)) SharedPages.publish(SharedPages.Change(ps.id, if (isDirty(d)) d.copyOf() else EVERYWHERE.copyOf(), this, layer))
        updateHistoryFlags()
        // Whoever has finished the stroke knows where it was shown: in the overlay, or beside it ([InkStage]).
        if (layer == null) invalidate() else host?.invalidatePages()
    }

    /** The ink in the area [d] of [ps] is out of date, in one [layer] of the tiles or (null) in both. */
    private fun invalidateInk(ps: PageSlot, d: FloatArray, layer: Int?) {
        if (layer == null) {
            effects.end(ps)
            tiles.invalidate(ps.slot, d[0] - 1f, d[1] - 1f, d[2] + 1f, d[3] + 1f)
        } else {
            tiles.invalidateLayer(ps.slot, layer, d[0] - 1f, d[1] - 1f, d[2] + 1f, d[3] + 1f)
        }
    }

    /** Another controller changed a page this controller may show (same document in another window). */
    internal fun onSharedChange(change: SharedPages.Change) {
        if (disposed) return
        val ps = slotsById[change.pageId] ?: return
        if (ps.engine == null) return
        if (change.dirty != null && knobs.holds(ps)) knobs.drop()
        change.dirty?.let { d -> invalidateInk(ps, d, change.layer) }
        refreshBoxes(ps)
        if (selectionState.slot === ps) selectionState.verify(ps)
        if (textEditor.editingSlot === ps && ps.boxes.none { it.id == textEditor.editingId }) textEditor.cancel()
        if (change.dirty != null) graphs.look()
        invalidate()
    }

    internal fun finishTyping(pageIds: Collection<String>) {
        if (disposed) return
        knobs.drop()
        if (textEditor.editingSlot?.id in pageIds) textEditor.finish()
    }

    /** The page went back to an earlier state: a change like any other, and one step for undo. */
    private fun onPageReplaced(change: PageReplaced) {
        val ps = slotsById[change.pageId]?.takeIf { it.engine != null } ?: return
        SharedPages.dropPulls(docId)
        if (textEditor.editingSlot === ps) textEditor.cancel()
        if (selectionState.slot === ps) selectionState.reset()
        applied(ps, change.dirty, 1)
    }

    /** What the pages can take back, or do again. */
    private fun hasPageStep(undo: Boolean) =
        if (undo) history.canUndo || pageText.canUndoInSession || makeRoom.isWriting || SharedPages.holdsLoop(docId) else history.canRedo || pageText.canRedoInSession

    /** A step was done, taken back or brought back, on a page of the document or in an open graph, in whichever window. */
    internal fun onStepsChanged() {
        input.dropLoop()
        updateHistoryFlags()
    }

    /** The steps of an open graph and the ink that was written meanwhile are one row. */
    internal fun updateHistoryFlags() {
        val graph = openGraph()
        mutableCanUndo.value = hasPageStep(undo = true).let { graph?.canUndo(it) ?: it }
        mutableCanRedo.value = hasPageStep(undo = false).let { graph?.canRedo(it) ?: it }
        mutableNextUndo.value = history.next(undo = true)?.number?.takeIf { graph?.isLatest != true && !makeRoom.isWriting } ?: 0
    }

    /** The graph whose steps undo and redo go here: that of this canvas, or of the other half when it shows the same notebook. */
    private fun openGraph(): GraphSession? = SharedPages.inWindow(this).firstOrNull { it.docId == docId && it.graphs.session != null }?.graphs?.session

    /** Another number after every step of the graph that is open, 0 without one. */
    internal val graphSteps: Int get() = openGraph()?.steps ?: 0

    internal fun refreshBoxes(ps: PageSlot, force: Boolean = false) {
        val ep = ps.engine ?: return
        knobs.look(ps)
        val rev = engineCall { NativeEngine.pageBoxesRevision(ep.handle) } ?: return
        if (!force && rev == ps.boxesRevision) return
        ps.boxesRevision = rev
        val count = engineCall { NativeEngine.pageElementCount(ep.handle, NativeEngine.KIND_IMAGE or NativeEngine.KIND_TEXT) } ?: 0
        if (count == 0) {
            if (ps.boxesJson != null) {
                ps.boxes = emptyList()
                ps.boxesJson = null
            }
            grounds.update(ps)
            return
        }
        val json = engineCall { NativeEngine.elementsJson(ep.handle, NativeEngine.KIND_IMAGE or NativeEngine.KIND_TEXT) } ?: return
        // Selecting ink counts as a change as well: skip parsing, keep laid-out items.
        if (json == ps.boxesJson) return
        ps.boxesJson = json
        ps.boxes = BoxItem.update(ps.boxes, json)
        grounds.update(ps)
    }

    /** The tiles of [ps] are drawn without the selected ink from now on, or (not [skipped]) with it. */
    internal fun skipSelected(ps: PageSlot, skipped: Boolean) = skip(ps, NativeEngine.RENDER_SKIP_SELECTED, skipped)

    /** The same for the graph that is open on the page (`NativeEngine.plotLift`). */
    internal fun skipLifted(ps: PageSlot, skipped: Boolean) = skip(ps, NativeEngine.RENDER_SKIP_LIFTED, skipped)

    private fun skip(ps: PageSlot, what: Int, skipped: Boolean) {
        val now = flagsBySlot[ps.slot] ?: 0
        flagsBySlot[ps.slot] = if (skipped) now or what else now and what.inv()
    }

    internal fun invalidate() {
        host?.invalidatePages()
        host?.invalidateOverlay()
    }

    internal fun emit(event: EditorEvent) {
        mutableEvents.tryEmit(event)
    }

    internal fun message(res: Int) = emit(EditorEvent.Message(context.getString(res)))

    /** The hand feels [tick], unless that is switched off in the settings. */
    internal fun feel(tick: Tick) {
        if (settings.hapticFeedback) host?.performHapticFeedback(tick.constant())
    }

    internal fun setDrawing(drawing: Boolean) {
        pill.still = drawing
        mutableIsDrawing.value = drawing
    }

    override var drawnPageId: String? = null
        internal set

    internal fun setOverrideTool(tool: Tool?) {
        overrideTool = tool
        mutableEffectiveTool.value = tool ?: mutableToolState.value.active
    }

    /** Tool for a pointer: the eraser end and the stylus button override the active tool. */
    override var readOnly: Boolean = false
        set(value) {
            if (field == value) return
            if (value) {
                // while they are still guests that are drawn
                graphs.cancel()
                makeRoom.close(atOnce = true)
                knobs.drop()
            }
            field = value
            if (value) {
                textEditor.finish()
                if (selectionState.slot != null) selectionState.clear()
                input.dropLoop()
            }
            guests.onReadOnlyChanged()
            print.look()
        }

    internal fun toolFor(kind: PointerKind, stylusButton: Boolean): Tool = when {
        readOnly -> Tool.PAN
        kind == PointerKind.ERASER -> Tool.ERASER
        stylusButton && kind == PointerKind.STYLUS -> when (settings.stylusButtonAction) {
            StylusButtonAction.ERASER -> Tool.ERASER
            StylusButtonAction.LASSO -> Tool.LASSO
            StylusButtonAction.NONE -> tools.active
        }
        else -> tools.active
    }

    // ------------------------------------------------------------------ TileSource (worker threads)

    override fun engineHandle(slot: Int): Long = handleBySlot[slot] ?: 0L

    override fun renderFlags(slot: Int): Int = flagsBySlot[slot] ?: 0

    override fun ground(slot: Int): InkGround = grounds.of(slot)

    override fun renderPdf(slot: Int, region: RectF, dst: Bitmap): Boolean {
        val page = pdfBySlot[slot] ?: return false
        val asset = page.pdfAsset ?: return false
        return try {
            runBlocking { app.pdfSource.render(docId, asset, page.pdfPageIndex, region, dst) }
        } catch (e: Exception) {
            false
        }
    }

    // ------------------------------------------------------------------ pages & layout

    private fun onPagesChanged(list: List<PageEntity>) {
        mutablePages.value = list
        // A save changes only the version of a page: the same pages lie at the same places.
        if (slots.isNotEmpty() && slots.size == list.size && list.indices.all { slots[it].id == list[it].id && slots[it].entity.looksLike(list[it]) }) {
            list.forEachIndexed { i, entity -> slots[i].entity = entity }
            openWantedPages()
            // a page that was still opening when the view had already moved on goes now
            if (viewport.hasSize) ensurePages()
            return
        }
        val keep = HashSet<String>()
        for (entity in list) {
            keep += entity.id
            val existing = slotsById[entity.id]
            if (existing == null) {
                val ps = PageSlot(entity, nextSlot)
                nextSlot = if (nextSlot >= 0xFFFE) 1 else nextSlot + 1
                slotsById[entity.id] = ps
                grounds.update(ps)
            } else if (existing.entity != entity) {
                val old = existing.entity
                existing.entity = entity
                // before the tiles are invalidated: their re-render reads the new paper
                grounds.update(existing)
                if (!old.looksLike(entity)) {
                    tiles.invalidate(existing.slot, -Float.MAX_VALUE, -Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE, includePdf = true)
                    existing.pdfPreview = null
                    existing.links = null
                }
            }
        }
        // removed pages
        val removed = slotsById.values.filter { it.id !in keep }
        for (ps in removed) {
            slotsById.remove(ps.id)
            history.dropPage(ps.id)
            if (selectionState.slot === ps) selectionState.reset()
            if (textEditor.editingSlot === ps) textEditor.cancel()
            requests.onPageGone(ps, failed = false)
            input.onPageGone(ps, failed = false)
            travel.onPageGone(ps)
            guests.onPageGone(ps.id)
            releasePage(ps)
            grounds.remove(ps)
        }
        slots.clear()
        list.forEachIndexed { i, e -> slotsById[e.id]?.let { it.index = i; slots += it } }
        for (ps in slots) {
            if (ps.entity.pdfAsset != null) pdfBySlot[ps.slot] = ps.entity else pdfBySlot.remove(ps.slot)
        }
        openWantedPages()
        updateHistoryFlags()
        relayout(keepAnchor = true)
        tryRestore()
        graphDesk.finished.pagesAreOthers()
    }

    /** Page text may wait for a page far from what is in view; one that could not be opened is tried again. */
    private fun openWantedPages() {
        for (ps in slots) if (ps.engine == null && !ps.loading && pageText.wants(ps.id)) acquirePage(ps)
    }

    /** Same size, same paper: neither the layout nor anything drawn under the ink can tell the two apart. */
    private fun PageEntity.looksLike(other: PageEntity): Boolean =
        template == other.template && paperColor == other.paperColor && spacing == other.spacing && width == other.width &&
            height == other.height && pdfAsset == other.pdfAsset && pdfPageIndex == other.pdfPageIndex

    private var anchorPageId: String? = null
    private var anchorX = 0f
    private var anchorY = 0f

    private fun relayout(keepAnchor: Boolean) {
        val vp = viewport
        val hadLayout = vp.layout.count > 0 && restored
        if (keepAnchor && hadLayout) {
            val i = vp.centerPage().coerceIn(0, vp.layout.count - 1)
            val ps = slots.firstOrNull { it.index == i } ?: slotsAtOldIndex(i)
            anchorPageId = ps?.id
            anchorX = vp.docX(vp.focusX) - vp.layout.left(i)
            anchorY = vp.docY(vp.focusY) - vp.layout.top(i)
        }
        val wasX = vp.docX(vp.focusX)
        val wasY = vp.docY(vp.focusY)
        val zoom = if (hadLayout) vp.zoom else 1f
        val isWhiteboard = mutableDocument.value?.type == DocumentType.WHITEBOARD || (slots.size == 1 && slots[0].infinite)
        val layout = if (isWhiteboard) {
            PageLayout.infinite()
        } else {
            val w = FloatArray(slots.size) { slots[it].entity.width.coerceAtLeast(1f) }
            val h = FloatArray(slots.size) { slots[it].entity.height.coerceAtLeast(1f) }
            PageLayout.build(w, h, mutableDocument.value?.scrollMode ?: ScrollMode.VERTICAL)
        }
        vp.setLayout(layout)
        pagesStale = true
        animator.snapPages = layout.mode == ScrollMode.HORIZONTAL && !layout.infinite
        if (hadLayout) {
            val anchor = anchorPageId?.let { slotsById[it] }
            if (anchor != null && anchor.index < layout.count) {
                vp.place(vp.baseScale * zoom, layout.left(anchor.index) + anchorX, layout.top(anchor.index) + anchorY, vp.focusX, vp.focusY)
            }
            val movedX = vp.docX(vp.focusX) - wasX
            val movedY = vp.docY(vp.focusY) - wasY
            vp.clampNow()
            animator.onPlaced(movedX, movedY)
        }
        onViewportChanged()
    }

    private fun slotsAtOldIndex(i: Int): PageSlot? = slotsById.values.firstOrNull { it.index == i }

    /** Restores the persisted view once document, pages and view size are known. */
    private fun tryRestore() {
        if (restored) return
        val doc = mutableDocument.value ?: return
        if (slots.isEmpty() || !viewport.hasSize) return
        val vp = viewport
        val l = vp.layout
        val target = FloatArray(3)
        val initial = jump?.let { slots[it.coerceIn(0, slots.lastIndex)] } ?: initialPageId?.let { id -> slots.firstOrNull { it.id == id } }
        val state = doc.viewState?.let { runCatching { ElementJson.decodeFromString<ViewStateJson>(it) }.getOrNull() }
        jump = null
        animator.stop()
        when {
            initial != null -> {
                vp.pageTarget(initial.index, target)
                vp.place(target[0], target[1], target[2], vp.focusX, vp.focusY)
            }
            state != null && state.p in 0 until l.count -> {
                val s = (vp.baseScale * state.z).coerceIn(vp.minScale, vp.maxScale)
                vp.place(s, l.left(state.p) + state.x, l.top(state.p) + state.y, vp.focusX, if (state.m) vp.height / 2f else vp.focusY)
                vp.stayWithin(state.t?.times(density))
            }
            l.infinite -> vp.place(vp.baseScale, 0f, 0f, vp.focusX, vp.height / 3f)
            else -> {
                vp.pageTarget(doc.lastPageIndex.coerceIn(0, l.count - 1), target)
                vp.place(target[0], target[1], target[2], vp.focusX, vp.focusY)
            }
        }
        vp.clampNow()
        restored = true
        onViewportChanged()
        opened.complete(Unit)
        requests.onOpened()
    }

    internal fun onSizeChanged(w: Int, h: Int) {
        if (!restored) {
            viewport.setSize(w, h)
            return tryRestore()
        }
        // without any size nothing is seen of the page, and it is where it was when it has one again
        if (w > 0 && h > 0) changeRoom { it.setSize(w, h) }
    }

    /** The room (px) chrome covers at each edge; [keyboard] is the part of [b] the on-screen keyboard takes. */
    internal fun setContentPadding(l: Float, t: Float, r: Float, b: Float, keyboard: Float = 0f) {
        val vp = viewport
        if (vp.padLeft == l && vp.padTop == t && vp.padRight == r && vp.padBottom == b && vp.padKeyboard == keyboard) return
        changeRoom {
            it.padLeft = l; it.padTop = t; it.padRight = r; it.padBottom = b; it.padKeyboard = keyboard
        }
    }

    /** Where the page stood in its room when that began to change. */
    private val placeInRoom = PlaceInRoom()

    /**
     * The room of the page changes: the size of the canvas (the divider of the split view, the
     * window) or what chrome covers of it (a side panel). That often happens on every frame, so
     * only the page moves now; opening pages, saving the view and a new tile level wait until it
     * settles. What was in the middle of the free area stays there, at the same zoom relative to
     * the fit width, and a room that gets its old size back has the page exactly where it was.
     */
    private inline fun changeRoom(change: (Viewport) -> Unit) {
        val vp = viewport
        if (!restored || !vp.hasSize) return change(vp)
        knobs.drop()
        val rested = !input.isGesturing && !input.needsStillPage && !animator.isRunning && !input.pull.holdsView && !vp.isOutOfBounds()
        if (!placeInRoom.isStill(vp)) placeInRoom.take(vp)
        val x = vp.focusX
        val top = vp.padTop
        val middle = vp.height / 2f
        graphDesk.placing()
        change(vp)
        // A page that rested goes on resting: not under a bar at the top, not off its edge.
        placeInRoom.put(vp, rested)
        animator.onPlaced()
        if (placeInRoom.keepsTop) graphDesk.placed(x, top, vp.focusX, vp.padTop) else graphDesk.placed(x, middle, vp.focusX, vp.height / 2f)
        paddingMoving = true
        paddingSettlesAt = SystemClock.uptimeMillis() + PADDING_SETTLE_MS
        selectionState.publish()
        textEditor.reposition()
        makeRoom.reposition()
        invalidate()
        if (!paddingSettlePosted) {
            paddingSettlePosted = true
            handler.postDelayed(paddingSettle, PADDING_SETTLE_MS)
        }
    }

    /** The room of the page is changing (see [changeRoom]): tiles keep their level meanwhile. */
    internal var paddingMoving = false
        private set
    private var paddingSettlesAt = 0L
    private var paddingSettlePosted = false
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val paddingSettle: Runnable = object : Runnable {
        override fun run() {
            val wait = paddingSettlesAt - SystemClock.uptimeMillis()
            if (wait > 0 && !disposed) {
                handler.postDelayed(this, wait)
                return
            }
            paddingSettlePosted = false
            paddingMoving = false
            if (disposed) return
            onViewportChanged()
            onViewportSettled()
        }
    }

    /** Called whenever scale/translation changed. */
    internal fun onViewportChanged() {
        if (!viewport.hasSize) return
        mutableZoom.value = viewport.zoom
        if (viewport.layout.count > 0) {
            val page = viewport.centerPage().coerceIn(0, viewport.layout.count - 1)
            if (page != mutableCurrentPage.value) {
                mutableCurrentPage.value = page
                updatePageTextFlag()
            }
        }
        ensurePages()
        selectionState.publish()
        textEditor.reposition()
        makeRoom.reposition()
        invalidate()
        if (restored) schedulePersist()
    }

    /** Acquires pages near the viewport and releases far ones. Looks for them only when that can have changed: a scroll comes here on every frame. */
    private fun ensurePages() {
        val vp = viewport
        if (slots.isEmpty()) return
        vp.visibleDocRect(visible)
        vp.layout.visibleRange(visible[0], visible[1], visible[2], visible[3], range)
        val middle = vp.centerPage()
        var first = range[0]
        var last = range[1]
        if (first > last) { first = middle; last = first }
        if (!pagesStale && first == ensuredFirst && last == ensuredLast && middle == ensuredCentre) return
        pagesStale = false
        ensuredFirst = first
        ensuredLast = last
        ensuredCentre = middle
        if (first in slots.indices && last in slots.indices) presence.show(first, last, pageIdAt)
        val loadFrom = (first - LOAD_AHEAD).coerceAtLeast(0)
        val loadTo = (last + LOAD_AHEAD).coerceAtMost(slots.size - 1)
        // visible pages first, then outwards: the page the user looks at (and writes on) opens first
        val centre = middle.coerceIn(loadFrom, loadTo)
        for (i in (loadFrom..loadTo).sortedBy { kotlin.math.abs(it - centre) + if (it in first..last) 0 else slots.size }) {
            val ps = slots[i]
            if (ps.engine == null && !ps.loading) acquirePage(ps)
        }
        val pinned by lazy(LazyThreadSafetyMode.NONE) { history.pages() }
        for (ps in slots) {
            if (ps.engine == null) continue
            if (ps.index >= first - KEEP_AROUND && ps.index <= last + KEEP_AROUND) continue
            if (ps.id in pinned) continue
            if (selectionState.slot === ps || travel.holds(ps) || textEditor.editingSlot === ps || input.holdsPage(ps) || pageText.holds(ps) || graphs.holds(ps.id) || knobs.holds(ps)) {
                pagesStale = true // in use for the moment, and nobody says when that ends
                continue
            }
            releasePage(ps)
        }
    }

    /** Input arrived on [ps] before its engine page is open: makes sure it is being opened. */
    internal fun requestPage(ps: PageSlot) {
        if (disposed || ps.engine != null || ps.loading || slotsById[ps.id] !== ps) return
        acquirePage(ps)
    }

    /** Test hook: runs on the loading thread before a page is opened (to simulate slow storage). */
    @androidx.annotation.VisibleForTesting
    internal var beforeAcquire: ((pageId: String) -> Unit)? = null

    private fun acquirePage(ps: PageSlot) {
        ps.loading = true
        ps.closing = false
        val hook = beforeAcquire
        // In the app scope: a page opened after this controller was disposed must still be released.
        app.scope.launch(Dispatchers.Main) {
            val ep = withContext(Dispatchers.IO) {
                try {
                    hook?.invoke(ps.id)
                    // A damaged page opens read-only: shown with a notice, refusing every change.
                    app.pageStore.acquire(docId, ps.id, allowReadOnly = true)
                } catch (e: IllegalStateException) {
                    null
                } catch (e: LinkageError) {
                    null
                }
            }
            ps.loading = false
            pagesStale = true // it may have failed, or come too late
            // It was opened synchronously meanwhile (loadNow): that is the page everything has waited for.
            if (!disposed && ps.engine != null && slotsById[ps.id] === ps) {
                ep?.let(app.pageStore::release)
                onPageReady(ps)
                return@launch
            }
            if (ep == null) {
                if (!disposed) {
                    requests.onPageGone(ps, failed = true)
                    input.onPageGone(ps, failed = true)
                }
                return@launch
            }
            if (disposed || ps.closing || slotsById[ps.id] !== ps) {
                app.pageStore.release(ep)
                return@launch
            }
            ps.engine = ep
            handleBySlot[ps.slot] = ep.handle
            replay?.let { r -> engineCall { NativeEngine.replaySet(ep.handle, r.startMs, r.endMs, r.cursorMs, dirty) } }
            refreshBoxes(ps, force = true)
            invalidate()
            onPageReady(ps)
            if (ps.index == viewport.centerPage()) updatePageTextFlag()
        }
    }

    /** The engine page of [ps] is open: what has waited for it goes on, ink first. */
    private fun onPageReady(ps: PageSlot) {
        input.onPageReady(ps)
        pageText.onPageReady(ps)
        requests.onPageReady(ps)
    }

    /**
     * The engine page of [ps], opening it synchronously when it is not loaded yet (page text
     * flowing into pages outside the loaded range). Main thread; null when it cannot be opened.
     */
    internal fun loadNow(ps: PageSlot): EnginePage? {
        ps.engine?.let { return it }
        if (disposed || slotsById[ps.id] !== ps) return null
        val ep = try {
            app.pageStore.acquire(docId, ps.id, allowReadOnly = true)
        } catch (e: IllegalStateException) {
            null
        } catch (e: LinkageError) {
            null
        } ?: return null
        ps.closing = false
        ps.engine = ep
        pagesStale = true
        handleBySlot[ps.slot] = ep.handle
        replay?.let { r -> engineCall { NativeEngine.replaySet(ep.handle, r.startMs, r.endMs, r.cursorMs, dirty) } }
        refreshBoxes(ps, force = true)
        invalidate()
        return ep
    }

    private fun releasePage(ps: PageSlot) {
        knobs.onClosing(ps)
        input.dropLoop(ps)
        pagesStale = true
        ps.closing = true
        val ep = ps.engine
        ps.engine = null
        ps.boxes = emptyList()
        ps.boxesRevision = Long.MIN_VALUE
        ps.boxesJson = null
        ps.pdfPreview = null
        handleBySlot.remove(ps.slot)
        flagsBySlot.remove(ps.slot)
        grounds.release(ps)
        tiles.dropPage(ps.slot) {
            if (ep != null) {
                engineCall { NativeEngine.replayClear(ep.handle, dirty) }
                app.pageStore.release(ep)
            }
        }
    }

    /** Page slot at doc point (nearest along the scroll axis when in a gap). */
    internal fun slotNear(docX: Float, docY: Float): PageSlot? {
        if (slots.isEmpty()) return null
        val i = viewport.layout.nearest(docX, docY)
        return slots.getOrNull(i)
    }

    /** Slot whose page contains the doc point, or null. */
    internal fun slotAt(docX: Float, docY: Float): PageSlot? {
        val i = viewport.layout.pageAt(docX, makeRoom.inLayout(docY))
        return if (i >= 0) slots.getOrNull(i)?.takeUnless(makeRoom::isClosed) else null
    }

    /** The pen is on the page [pageId], what it wrote there waits for the page to open, or a text is being typed there. */
    internal fun isWrittenOn(pageId: String): Boolean {
        val ps = slotsById[pageId] ?: return false
        return input.isOn(ps) || textEditor.editingSlot === ps
    }

    internal fun pageLeft(ps: PageSlot): Float = viewport.layout.left(ps.index)
    internal fun pageTop(ps: PageSlot): Float = viewport.layout.top(ps.index) + makeRoom.shiftOf(ps)

    /** What floats above the canvas (px): the padding ends a gap beyond it. */
    internal fun pillObstacles(): List<Rect> {
        graphDesk.taken?.let { return it }
        val gap = ChromeDefaults.Gap.value * density
        val w = viewport.width.toFloat()
        return listOf(Rect(0f, 0f, w, viewport.padTop - gap), Rect(0f, viewport.height - viewport.padBottom + gap, w, viewport.height.toFloat()))
    }

    /** The same for the numbers at a figure, for every frame. */
    internal fun clearOfChrome(l: MeasureLayout) {
        val gap = ChromeDefaults.Gap.value * density
        val taken = graphDesk.taken
        val w = viewport.width.toFloat()
        val h = viewport.height.toFloat()
        if (taken == null) return l.window(0f, viewport.padTop - gap, w, h - viewport.padBottom + gap)
        l.window(0f, 0f, w, h)
        for (i in taken.indices) taken[i].let { l.take(it.left, it.top, it.right, it.bottom) }
    }

    /** Screen px → page-local pt. */
    internal fun toPageX(ps: PageSlot, sx: Float): Float = viewport.docX(sx) - pageLeft(ps)
    internal fun toPageY(ps: PageSlot, sy: Float): Float = viewport.docY(sy) - pageTop(ps)
    internal fun toScreenX(ps: PageSlot, px: Float): Float = viewport.screenX(pageLeft(ps) + px)
    internal fun toScreenY(ps: PageSlot, py: Float): Float = viewport.screenY(pageTop(ps) + py)

    internal fun isPageVisible(ps: PageSlot): Boolean {
        val vp = viewport
        val l = vp.layout
        if (l.infinite) return true
        val sl = vp.screenX(l.left(ps.index))
        val st = vp.screenY(l.top(ps.index))
        val sr = vp.screenX(l.right(ps.index))
        val sb = vp.screenY(l.bottom(ps.index))
        return sr > 0 && sl < vp.width && sb > 0 && st < vp.height
    }

    /** The way of this notebook out of its card and back; null when it is shown some other way. */
    internal var flight: FlightPage? = null

    /**
     * Where the page in the middle lies (px of the canvas, on and beyond it); of a whiteboard the part
     * its thumbnail shows. When that begins far out of sight it is the free area instead: what is seen
     * comes and goes for the whole page then. Null before the pages are laid out.
     */
    internal fun pageInView(): FlightPage.Place? {
        val vp = viewport
        if (!restored || !vp.hasSize) return null
        val free = Rect(vp.padLeft, vp.padTop, vp.width - vp.padRight, vp.height - vp.padBottom)
        fun near(at: Rect) = at.left in -vp.width / 2f..vp.width.toFloat() && at.top in -vp.height / 2f..vp.height.toFloat() && at.right > 0f && at.bottom > 0f
        val l = vp.layout
        if (l.infinite) {
            val b = boardContent() ?: return FlightPage.Place(free, isPictured = true)
            val board = Rect(vp.screenX(b[0]), vp.screenY(b[1]), vp.screenX(b[2]), vp.screenY(b[3]))
            return if (near(board)) FlightPage.Place(board, isPictured = true) else FlightPage.Place(free, isPictured = false)
        }
        if (l.count == 0) return FlightPage.Place(free, isPictured = false)
        val i = vp.centerPage().coerceIn(0, l.count - 1)
        val page = Rect(vp.screenX(l.left(i)), vp.screenY(l.top(i)), vp.screenX(l.right(i)), vp.screenY(l.bottom(i)))
        if (near(page)) return FlightPage.Place(page, isPictured = i == 0)
        return FlightPage.Place(Rect(max(page.left, free.left), free.top, min(page.right, free.right), free.bottom), isPictured = false)
    }

    // ------------------------------------------------------------------ frame loop

    private var frameScheduled = false
    private var lastFrameNanos = 0L
    private val frameCallback = Choreographer.FrameCallback { onFrame(it) }

    internal fun requestFrame() {
        if (frameScheduled || disposed) return
        frameScheduled = true
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    private fun onFrame(nanos: Long) {
        frameScheduled = false
        val dt = if (lastFrameNanos == 0L) 1f / 120f else ((nanos - lastFrameNanos) / 1e9f).coerceIn(0f, 0.05f)
        lastFrameNanos = nanos
        var again = false
        if (animator.isRunning) {
            animator.step(dt)
            onViewportChanged()
            again = animator.isRunning
            if (!again) onViewportSettled()
        }
        if (guests.step(dt)) again = true
        if (travel.step(dt)) again = true
        if (selectionState.step(dt)) again = true
        if (input.pull.step(dt)) again = true
        if (input.overlayAnimating()) {
            // What fades ends by the time of the frame, drawn or not; the last frame is the one without it.
            input.animate(nanos / 1_000_000)
            if (input.overlayAnimating() && host?.isOnScreen == true) again = true
        }
        if (effects.isRunning) {
            effects.animate(nanos / 1_000_000)
            if (effects.isRunning && host?.isOnScreen == true) again = true
        }
        if (again) requestFrame() else lastFrameNanos = 0L
    }

    /** The canvas can be seen (again): what changes with time goes on. */
    internal fun onShown() {
        if (input.overlayAnimating() || effects.isRunning) requestFrame()
    }

    /** Gesture or animation ended: render at the final resolution. */
    internal fun onViewportSettled() {
        if (!input.isGesturing && !input.needsStillPage && !animator.isRunning && !input.pull.holdsView && viewport.isOutOfBounds()) {
            animator.springBack(viewport.focusX, viewport.focusY)
            if (animator.isRunning) {
                requestFrame()
                return
            }
            onViewportChanged()
        }
        selectionState.onViewportSettled()
        guests.onViewSettled()
        print.look()
        host?.invalidatePages()
    }

    /** The animator has been told where to go: frames take the page there, or (without motion) it is there already. */
    internal fun onMoveBegun() {
        if (animator.isRunning) {
            requestFrame()
        } else {
            onViewportChanged()
            onViewportSettled()
        }
    }

    // ------------------------------------------------------------------ the pen comes first

    /** The pen stopped the page on its way. */
    private var stopped = false
    private val goHome = Runnable {
        // a gesture that began meanwhile finds its own end; a page that only springs back is not home yet
        if (disposed || input.needsStillPage || input.isGesturing) return@Runnable
        if (animator.isRunning) return@Runnable letGo()
        stopped = false
        if (animator.isBetweenPages()) {
            animator.fling(0f, 0f)
            onMoveBegun()
        } else {
            onViewportSettled()
        }
    }

    /** Something is written or dragged on the page from now on: the page stands still, whatever moved it. */
    internal fun holdStill() {
        makeRoom.hold(true)
        handler.removeCallbacks(goHome)
        input.pull.land()
        if (flashes.isNotEmpty()) {
            // whoever writes has found the place, and nothing runs beside the pen
            flashes.clear()
            host?.invalidateOverlay()
        }
        effects.end()
        if (!animator.isRunning) return
        animator.stop()
        stopped = true
        host?.invalidatePages() // sharp at the scale it stopped at
    }

    /** It is done: a page that was stopped beyond its end or between two goes home when the pen stays away for a while. */
    internal fun letGo() {
        makeRoom.hold(false)
        if (!stopped && !viewport.isOutOfBounds()) return
        handler.removeCallbacks(goHome)
        handler.postDelayed(goHome, REST_AFTER_PEN_MS)
    }

    /** The pages went on under something that is held: they come to rest when it is let go. */
    internal fun onMovedUnderHold() {
        stopped = true
    }

    /** The page is taken somewhere else: it has no way home to go. */
    internal fun stayHere() {
        stopped = false
        handler.removeCallbacks(goHome)
    }

    // ------------------------------------------------------------------ view state

    /** What is seen is stored, or it has not changed. */
    internal val isPlaceNoted: Boolean get() = persistJob?.isActive != true

    /** Stores the view once it has been left alone for a while: one job waits for that, however often the view changes. */
    private fun schedulePersist() {
        viewChangedAt = SystemClock.uptimeMillis()
        viewUnsaved = true
        if (persistJob?.isActive == true) return
        persistJob = scope.launch {
            while (viewUnsaved) {
                val wait = viewChangedAt + VIEW_QUIET_MS - SystemClock.uptimeMillis()
                if (wait > 0) {
                    delay(wait)
                } else {
                    viewUnsaved = false
                    persistNow()
                }
            }
        }
    }

    private fun currentViewState(): Pair<Int, String>? {
        val vp = viewport
        if (!restored || vp.layout.count == 0) return null
        // beside the formula keyboard a page is only for as long as that is open
        for (ps in slots) graphDesk.viewBefore(ps)?.let { at ->
            // and so is what it covers: without it the middle of what is seen lies there
            val x = if (graphDesk.isBeside) vp.width / 2f else vp.focusX
            val y = vp.focusY + vp.padKeyboard / 2
            val state = ViewStateJson(ps.index, (x - at.left) / at.scale, (y - at.top) / at.scale, at.scale / vp.baseScale)
            return ps.index to ElementJson.encodeToString(ViewStateJson.serializer(), state)
        }
        val i = vp.centerPage().coerceIn(0, vp.layout.count - 1)
        val state = ViewStateJson(
            p = i,
            x = vp.docX(vp.focusX) - vp.layout.left(i),
            y = vp.docY(vp.height / 2f) - vp.layout.top(i),
            z = vp.zoom,
            m = true,
            t = if (!vp.layout.infinite && vp.isAtTop()) vp.fromTop() / density else null,
        )
        return i to ElementJson.encodeToString(ViewStateJson.serializer(), state)
    }

    /** The place this controller wrote last. */
    private var persisted: Pair<Int, String>? = null

    private suspend fun persistNow() {
        val state = currentViewState() ?: return
        // Not written again where it is already; another window may have left its own place meanwhile.
        if (state == persisted && mutableDocument.value?.let { it.lastPageIndex to it.viewState } == state) return
        app.library.setViewState(docId, state.first, state.second)
        persisted = state
    }

    // ------------------------------------------------------------------ navigation API

    override fun scrollToPage(index: Int, animate: Boolean) {
        val vp = viewport
        // Pages, document and view size arrive in any order; the place is restored with the last
        // of them, and what was asked for meanwhile goes before the stored place.
        if (!restored) jump = index
        if (vp.layout.count == 0 || !vp.hasSize) {
            mutableCurrentPage.value = index
            return
        }
        val i = index.coerceIn(0, vp.layout.count - 1)
        val t = FloatArray(3)
        vp.pageTarget(i, t)
        // keep the current zoom when zoomed in on paged documents
        val s = if (vp.zoom > 1.01f && !vp.layout.infinite) vp.scale else t[0]
        if (animate) travelTo(s, t[1], t[2]) else moveTo(s, t[1], t[2], animate = false)
    }

    /** Takes doc point ([docX], [docY]) to screen ([fx], [fy]) with [scale], but never while something is written: the page stands still under the pen. */
    internal fun glideTo(scale: Float, docX: Float, docY: Float, fx: Float = viewport.focusX, fy: Float = viewport.focusY) {
        if (input.needsStillPage) return
        stayHere()
        animator.animateTo(scale, docX, docY, fx, fy)
        onMoveBegun()
    }

    /** Takes the page to fit width around screen ([fx], [fy]). */
    internal fun glideToFit(fx: Float, fy: Float) {
        val vp = viewport
        if (vp.layout.mode == ScrollMode.HORIZONTAL) {
            val t = FloatArray(3)
            vp.pageTarget(vp.centerPage(), t)
            glideTo(t[0], t[1], t[2])
        } else {
            glideTo(vp.baseScale, vp.docX(fx), vp.docY(fy), fx, fy)
        }
    }

    private fun moveTo(scale: Float, docX: Float, docY: Float, animate: Boolean) {
        val vp = viewport
        if (animate) {
            glideTo(scale, docX, docY)
        } else {
            stayHere()
            animator.stop()
            vp.place(scale, docX, docY, vp.focusX, vp.focusY)
            vp.clampNow()
            onViewportChanged()
            onViewportSettled()
        }
    }

    override fun setZoom(zoom: Float, animate: Boolean) {
        val vp = viewport
        if (!vp.hasSize) return
        val s = vp.clampScale(vp.baseScale * zoom)
        val cx = vp.docX(vp.focusX)
        val cy = vp.docY(vp.focusY)
        moveTo(s, cx, cy, animate)
    }

    override fun zoomToFit(animate: Boolean) {
        val vp = viewport
        if (!vp.hasSize || vp.layout.count == 0) return
        if (vp.layout.infinite) {
            val b = boardContent()
            if (b != null) {
                val w = b[2] - b[0]
                val h = b[3] - b[1]
                val s = vp.clampScale(min((vp.width - vp.padLeft - vp.padRight) / w, (vp.height - vp.padTop - vp.padBottom) / h))
                moveTo(s, (b[0] + b[2]) / 2f, (b[1] + b[3]) / 2f, animate)
            } else {
                moveTo(vp.baseScale, 0f, 0f, animate)
            }
            return
        }
        val i = vp.centerPage()
        val l = vp.layout
        val s = vp.baseScale
        val cx = if (l.mode == ScrollMode.VERTICAL) l.centerX(i) else l.centerX(i)
        val cy = if (l.mode == ScrollMode.VERTICAL) vp.docY(vp.focusY) else l.centerY(i)
        moveTo(s, cx, cy, animate)
    }

    /** What is on a whiteboard with a margin around it (left, top, right, bottom in pt), as its thumbnail shows it; null when that is empty. */
    private fun boardContent(): FloatArray? {
        val ep = slots.firstOrNull()?.engine ?: return null
        val b = FloatArray(4)
        if (engineCall { NativeEngine.pageContentBounds(ep.handle, b) } != true) return null
        b[0] -= BOARD_MARGIN
        b[1] -= BOARD_MARGIN
        b[2] += BOARD_MARGIN
        b[3] += BOARD_MARGIN
        return b
    }

    override suspend fun startOverOnDamagedPage(pageId: String): Boolean {
        val reset = app.pageStore.resetDamagedPage(docId, pageId)
        if (reset && !disposed) {
            slotsById[pageId]?.let { ps -> tiles.dropPage(ps.slot) {} }
            invalidate()
        }
        return reset
    }

    /** A drawing tool touched [ps], whose page cannot be changed (damaged or from a newer app version). */
    internal fun readOnlyPageTouched(ps: PageSlot) {
        val ep = ps.engine ?: return
        val event = when (ep.health) {
            PageHealth.DAMAGED -> IntegrityEvent.PageDamaged(docId, ps.id)
            PageHealth.NEWER_VERSION -> IntegrityEvent.PageFromNewerVersion(docId, ps.id)
            else -> return
        }
        // Shown by the editor's integrity notices (again, when the first notice was dismissed).
        app.integrity.report(event)
    }

    override fun flashRegions(pageId: String, regions: List<RectF>) {
        val ps = slotsById[pageId] ?: return
        if (regions.isEmpty()) return
        val all = RectF(regions[0])
        for (r in regions) all.union(r)
        // when they are too far apart to be seen together, the first one is
        val free = FloatArray(4).also { viewport.freeArea(it) }
        val shown = if (all.height() * viewport.scale <= free[3] - free[1]) all else regions.minBy { it.top }
        if (restored) reveal(ps, shown) else scrollToPage(ps.index, animate = false)
        light(Flash(pageId, regions.map { RectF(it) }))
    }

    /** Lights [flash] up, now or when the page has come there. */
    private fun light(flash: Flash) {
        flashes += flash
        input.animate(SystemClock.uptimeMillis())
        requestFrame()
        invalidate()
    }

    // ------------------------------------------------------------------ tools

    override fun updateTools(transform: (ToolState) -> ToolState) {
        val before = mutableToolState.value
        mutableToolState.update(transform)
        val after = mutableToolState.value
        mutableEffectiveTool.value = overrideTool ?: after.active
        if (before.active != after.active && after.active != Tool.TEXT) textEditor.finish()
        if (before.active != after.active) makeRoom.close(atOnce = true)
        input.onToolsChanged()
        toolWrites++
        scope.launch {
            try {
                app.settings.updateToolState(transform)
            } finally {
                toolWrites--
            }
        }
    }

    // ------------------------------------------------------------------ history

    override fun undo() = step(undo = true)
    override fun onPressTaken(timeMs: Long) = input.onPressTaken(timeMs)

    override fun redo() = step(undo = false)

    /** Takes back the step [number] of the pages, and nothing at all when undo does not come to it next ([nextUndo]). */
    internal fun takeBack(number: Int) {
        if (nextUndo.value != number) return
        // the line around what was selected since is not what is wanted back
        SharedPages.dropLoops(docId)
        undo()
    }

    /** [looked]: the step is this one or none; the page its lines went to was looked for. */
    private fun step(undo: Boolean, looked: RoomStep? = null) {
        if (disposed) return
        if (SharedPages.movesLines(docId)?.defer(undo) { step(undo) } == true) return
        SharedPages.dropPulls(docId)
        // What the pen is writing right now is the latest there is: this step takes it back, and redo returns it.
        if (undo && input.takeBack()) return
        if (input.isBusy) input.cancelActive()
        // what the pen erases just now in another window is a step like any other
        SharedPages.partErase(docId, pageId = null)
        if (undo && requests.takeBack()) return
        if (undo && SharedPages.holdsLoop(docId) && !pageText.canUndoInSession) {
            // what was typed since is a step, and a later one
            textEditor.finish()
            if (SharedPages.returnLoop(docId)) return
        }
        if (looked == null) when (openGraph()?.let { if (undo) it.undo(hasPageStep(true)) else it.redo(hasPageStep(false)) }) {
            null, Turn.PAGE -> Unit
            Turn.GRAPH, Turn.NOTHING -> return updateHistoryFlags()
        }
        stepPages(undo, looked)
        // its own ink may have been what was taken back
        SharedPages.lookAtGraphs(docId)
    }

    /** The line that has selected something was the last thing the pen did: it is ink again, and nothing older is taken back. */
    internal fun returnLoop(): Boolean {
        val line = input.returnLoop() ?: return false
        show(line.slot, line.dirty)
        return true
    }

    /** The last step of the pages, or of what is typed on them. */
    private fun stepPages(undo: Boolean, looked: RoomStep?) {
        // while page text is edited, undo/redo step through its typing
        if (pageText.stepInSession(undo)) return
        textEditor.finish()
        val next = history.next(undo)?.room
        if (looked != null && next !== looked) return
        if (next != null && looked == null && makeRoom.looksFor(next, undo) { step(undo, next) }) return
        val entry = (if (undo) history.popUndo() else history.popRedo()) ?: return
        entry.room?.let { room ->
            selectionState.clear()
            makeRoom.step(room, undo) { result ->
                when {
                    result == RoomResult.DONE -> Unit
                    !undo && result == RoomResult.NOT_WRITTEN -> history.notRedone(entry)
                    SharedPages.loadedPage(docId, room.source) != null -> history.blocked(entry, undone = undo)
                    else -> history.dropPage(room.source)
                }
                updateHistoryFlags()
                SharedPages.lookAtGraphs(docId)
            }
            return
        }
        entry.group?.let { group ->
            selectionState.clear()
            pageText.step(group, undo)
            updateHistoryFlags()
            invalidate()
            return
        }
        val ps = slotsById[entry.pageId]
        if (ps == null) {
            updateHistoryFlags()
            return
        }
        // The page may only be loaded by another window of this document: use its engine page
        // (held by that window for the duration of this call; never opened from disk here).
        val ep = ps.engine ?: SharedPages.loadedPage(docId, ps.id)
        if (ep == null) {
            // no window holds the page, so its engine undo stack is gone: forget it and take the next step
            history.dropPage(entry.pageId)
            updateHistoryFlags()
            if (if (undo) history.canUndo else history.canRedo) stepPages(undo, null)
            return
        }
        selectionState.clear()
        val union = floatArrayOf(Float.NaN, Float.NaN, Float.NaN, Float.NaN)
        repeat(entry.steps) {
            val ok = engineCall { if (undo) NativeEngine.undo(ep.handle, dirty) else NativeEngine.redo(ep.handle, dirty) } ?: false
            if (ok && isDirty(dirty)) unionInto(union, dirty)
        }
        if (isDirty(union)) invalidateInk(ps, union, layer = null)
        refreshBoxes(ps, force = true)
        app.pageStore.markChanged(ep)
        SharedPages.publish(SharedPages.Change(ps.id, if (isDirty(union)) union else EVERYWHERE.copyOf(), this))
        updateHistoryFlags()
        invalidate()
        if (isDirty(union)) {
            show(ps, union)
        } else if (!input.isGesturing && !isPageVisible(ps)) {
            scrollToPage(ps.index, animate = true)
        }
    }

    /** What undo or redo has changed on [ps] in the area [d] comes into view, unless one sees it anyway. */
    private fun show(ps: PageSlot, d: FloatArray) {
        val changed = RectF(d[0] - 1f, d[1] - 1f, d[2] + 1f, d[3] + 1f)
        // a hand on the page keeps it where it is
        if (input.isGesturing || isNoticed(ps, changed)) return
        reveal(ps, changed)
        flashes.removeAll { it.quiet }
        light(Flash(ps.id, listOf(changed), quiet = true))
    }

    /** Runs [steps] engine undo (or redo) steps on [ps] with all bookkeeping (page text undo). */
    internal fun engineSteps(ps: PageSlot, undo: Boolean, steps: Int) {
        val ep = ps.engine ?: return
        val union = floatArrayOf(Float.NaN, Float.NaN, Float.NaN, Float.NaN)
        repeat(steps) {
            val ok = engineCall { if (undo) NativeEngine.undo(ep.handle, dirty) else NativeEngine.redo(ep.handle, dirty) } ?: false
            if (ok && isDirty(dirty)) unionInto(union, dirty)
        }
        if (isDirty(union)) invalidateInk(ps, union, layer = null)
        refreshBoxes(ps, force = true)
        app.pageStore.markChanged(ep)
        SharedPages.publish(SharedPages.Change(ps.id, if (isDirty(union)) union else EVERYWHERE.copyOf(), this))
        if (ps.index == viewport.centerPage()) updatePageTextFlag()
    }

    internal fun unionInto(acc: FloatArray, d: FloatArray) {
        if (acc[0].isNaN()) { d.copyInto(acc); return }
        acc[0] = min(acc[0], d[0]); acc[1] = min(acc[1], d[1]); acc[2] = max(acc[2], d[2]); acc[3] = max(acc[3], d[3])
    }

    // ------------------------------------------------------------------ selection API

    override val isSelectionMeasured: Boolean get() = marks.isSaid

    override fun clearSelection() {
        selectionState.clear()
    }

    override fun deleteSelection() {
        val ps = selectionState.slot ?: return
        val ep = ps.engine ?: return
        val ok = engineCall { NativeEngine.selectionDelete(ep.handle, dirty) } ?: false
        selectionState.reset(deleted = ok)
        if (ok) applied(ps, dirty, 1)
    }

    override fun duplicateSelection() {
        val ps = selectionState.slot ?: return
        val ep = ps.engine ?: return
        val n = engineCall { NativeEngine.selectionDuplicate(ep.handle, DUPLICATE_OFFSET, DUPLICATE_OFFSET, dirty) } ?: 0
        if (n > 0) {
            applied(ps, dirty, 1)
            selectionState.refresh(ps, new = true)
        }
    }

    override fun copySelection() {
        val ps = selectionState.slot ?: return
        val ep = ps.engine ?: return
        engineCall { NativeEngine.selectionCopy(ep.handle) }
        ClipboardImages.set(docId, ps.boxes)
        mutableCanPaste.value = (engineCall { NativeEngine.clipboardCount() } ?: 0) > 0
    }

    override fun cutSelection() {
        copySelection()
        deleteSelection()
    }

    override suspend fun cutSelectionWithPicture(maxSizePx: Int): Bitmap? {
        val ps = selectionState.slot ?: return null
        val ep = ps.engine ?: return null
        // What the user asked to cut: on the clipboard now, its ids kept for the removal.
        val ids = engineCall { NativeEngine.selectionIds(ep.handle) } ?: return null
        if (ids.isEmpty()) return null
        copySelection()
        val picture = runCatching { selectionBitmap(maxSizePx) }.getOrNull()
        if (disposed || ps.engine !== ep) return picture
        val same = selectionState.slot === ps && selectedIds(ep).contentEquals(ids.sortedArray())
        // The selection changed while the picture was made: only what was cut goes, a new selection stays.
        if (same) deleteSelection() else withSelected(ps, ep, ids, changes = true) {
            if (engineCall { NativeEngine.selectionDelete(ep.handle, dirty) } == true) applied(ps, dirty, 1)
        }
        return picture
    }

    /** Ids selected on [ep], ascending. */
    private fun selectedIds(ep: EnginePage): LongArray = (engineCall { NativeEngine.selectionIds(ep.handle) } ?: LongArray(0)).apply { sort() }

    /**
     * Runs [block] while exactly [ids] (those that still exist) are selected on [ps] and then puts
     * back what was selected before, so an answer that took a while reaches the elements it was
     * asked for and the user keeps a selection made meanwhile. [changes]: the block changes the
     * page. False when none of [ids] is left.
     */
    private inline fun withSelected(ps: PageSlot, ep: EnginePage, ids: LongArray, changes: Boolean, block: () -> Unit): Boolean {
        val before = selectedIds(ep)
        val d = FloatArray(4)
        val n = engineCall { NativeEngine.selectIds(ep.handle, ids, d) } ?: 0
        if (isDirty(d)) tiles.invalidate(ps.slot, d[0], d[1], d[2], d[3])
        if (n > 0) block()
        // A change is announced to the other pane or window of this notebook, which then gives up a
        // selection of its own on this page: nothing to put back.
        if (before.isEmpty() || (changes && selectionState.slot !== ps)) {
            engineCall { NativeEngine.selectionClear(ep.handle, d) }
        } else {
            engineCall { NativeEngine.selectIds(ep.handle, before, d) }
        }
        if (isDirty(d)) tiles.invalidate(ps.slot, d[0], d[1], d[2], d[3])
        refreshBoxes(ps, force = true)
        if (selectionState.slot === ps) selectionState.verify(ps)
        SharedPages.publish(SharedPages.Change(ps.id, null, this))
        invalidate()
        return n > 0
    }

    override fun paste(position: Offset?) {
        val images = ClipboardImages.toBring(docId)
        if (images.isEmpty()) {
            pasteNow(position)
            return
        }
        // The files first: an image never lies on a page of this notebook without its file.
        scope.launch {
            val source = ClipboardImages.docId
            val complete = withContext(Dispatchers.IO) { images.all { app.files.ensureAsset(docId, it, source) } }
            if (complete) pasteNow(position) else message(R.string.canvas_image_import_failed)
        }
    }

    private fun pasteNow(position: Offset?) {
        if (disposed) return
        requests.at(position) { ps, ep, x, y ->
            selectionState.clear()
            SharedPages.dropPulls(docId)
            val n = engineCall { NativeEngine.clipboardPaste(ep.handle, x, y, System.currentTimeMillis(), dirty) } ?: 0
            if (n > 0) {
                applied(ps, dirty, 1)
                selectionState.refresh(ps, new = true)
            }
        }
    }

    override fun recolorSelection(argb: Int) {
        val ps = selectionState.slot ?: return
        val ep = ps.engine ?: return
        var steps = 0
        val d = floatArrayOf(Float.NaN, Float.NaN, Float.NaN, Float.NaN)
        val exact = selectionState.adaption == InkAdaption.EXACT
        if (exact) {
            // what is coloured among the exact black never was marked; now it matters for it too
            if (engineCall { NativeEngine.selectionSetExact(ep.handle, true, dirty) } == true) { steps++; dirty.copyInto(d) }
        }
        if (engineCall { NativeEngine.selectionSetColor(ep.handle, argb, dirty) } == true) { steps++; unionInto(d, dirty) }
        // Recolouring only text boxes recolours their text completely; in a mixed selection the
        // boxes take the colour as their base colour and keep colours set on single characters.
        val textOnly = selectionState.kinds == NativeEngine.KIND_TEXT
        for (item in ps.boxes) {
            val t = item.text ?: continue
            if (!item.element.sel) continue
            val spans = if (textOnly) t.spans.map { it.copy(color = null) } else t.spans
            val changed = t.copy(color = argb, spans = spans, exactColor = t.exactColor || exact)
            if (changed == t) continue
            val payload = ElementJson.encodeToString(TextPayload.serializer(), changed)
            if (engineCall { NativeEngine.elementSetPayload(ep.handle, item.id, payload) } == true) {
                steps++
                unionInto(d, item.bounds)
            }
        }
        if (steps > 0) {
            applied(ps, d, steps)
            selectionState.refresh(ps)
        }
    }

    override fun setSelectionAdapts(adapts: Boolean) {
        val ps = selectionState.slot ?: return
        val ep = ps.engine ?: return
        var steps = 0
        val d = floatArrayOf(Float.NaN, Float.NaN, Float.NaN, Float.NaN)
        if (engineCall { NativeEngine.selectionSetExact(ep.handle, !adapts, dirty) } == true) { steps++; dirty.copyInto(d) }
        for (item in ps.boxes) {
            val t = item.text ?: continue
            if (!item.element.sel || t.exactColor == !adapts) continue
            val payload = ElementJson.encodeToString(TextPayload.serializer(), t.copy(exactColor = !adapts))
            if (engineCall { NativeEngine.elementSetPayload(ep.handle, item.id, payload) } == true) {
                steps++
                unionInto(d, item.bounds)
            }
        }
        if (steps > 0) {
            applied(ps, d, steps)
            selectionState.refresh(ps)
        }
    }

    override fun groundColor(page: PageEntity): Int = slotsById[page.id]?.ground?.overall ?: super.groundColor(page)

    override fun scaleSelectionStrokeWidth(factor: Float): Boolean {
        val ps = selectionState.slot ?: return false
        val ep = ps.engine ?: return false
        // It ends where the sliders do: thinner ink is hardly seen any more, and thicker ink has no pen.
        val next = (selection.value?.strokeWidth ?: 0f) * factor
        if (if (factor < 1f) next < THINNEST_INK else next > THICKEST_INK) return false
        if (engineCall { NativeEngine.selectionScaleWidth(ep.handle, factor, dirty) } != true) return false
        applied(ps, dirty, 1)
        selectionState.refresh(ps)
        return true
    }

    override fun reorderSelection(toFront: Boolean) {
        val ps = selectionState.slot ?: return
        val ep = ps.engine ?: return
        if (engineCall { NativeEngine.selectionReorder(ep.handle, toFront, dirty) } == true) {
            applied(ps, dirty, 1)
            selectionState.refresh(ps)
        }
    }

    override fun selectAllOnCurrentPage() {
        requests.at(null) { ps, ep, _, _ ->
            selectionState.clear()
            SharedPages.dropPulls(docId)
            SharedPages.graphOn(docId, ps.id)?.makeWay()
            val n = engineCall { NativeEngine.selectAll(ep.handle, NativeEngine.KIND_ALL, dirty) } ?: 0
            if (n > 0) selectionState.refresh(ps, changed = false)
        }
    }

    override suspend fun selectionBitmap(maxSizePx: Int): Bitmap? {
        val ps = selectionState.slot ?: return null
        val ep = ps.engine ?: return null
        val ids = selectedIds(ep)
        val asked = selectionState.revision
        val boxes = ps.boxes.filter { it.element.sel }
        val ground = ps.ground
        val picture = withContext(Dispatchers.Default) { renderSelected(ep, boxes, ground, maxSizePx) }
        if (disposed || ps.engine !== ep || selectionState.revision == asked) return picture
        // The engine renders what is selected, and that changed before or while the picture was
        // made: once more for exactly the elements it was asked for, before anything else runs.
        picture?.recycle()
        var again: Bitmap? = null
        withSelected(ps, ep, ids, changes = false) {
            refreshBoxes(ps, force = true)
            again = renderSelected(ep, ps.boxes.filter { it.element.sel }, ground, maxSizePx)
        }
        return again
    }

    /** Draws the current selection of [ep] with its [boxes] as it looks on its page; null when nothing is selected. */
    private fun renderSelected(ep: EnginePage, boxes: List<BoxItem>, ground: InkGround, maxSizePx: Int): Bitmap? {
        val b = FloatArray(4)
        val kinds = engineCall { NativeEngine.selectionBounds(ep.handle, b) } ?: 0
        if (kinds == 0) return null
        val wPt = max(b[2] - b[0], 1f)
        val hPt = max(b[3] - b[1], 1f)
        val scale = min(maxSizePx / max(wPt, hPt), 4f)
        val w = ceil(wPt * scale).toInt().coerceIn(1, maxSizePx)
        val h = ceil(hPt * scale).toInt().coerceIn(1, maxSizePx)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.scale(scale, scale)
        canvas.translate(-b[0], -b[1])
        val painter = BoxPainter(images)
        for (item in boxes) painter.draw(canvas, docId, item, scale, 1f, blocking = true, placeholderColor = 0, ground = ground)
        val buf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        val drawn = engineCall { NativeEngine.renderSelectionOver(ep.handle, b[0], b[1], scale, w, h, buf, ground.flags, ground.native) } ?: 0
        if (drawn != 0) {
            val ink = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            EnginePixels.copy(buf, ink)
            canvas.setMatrix(null)
            canvas.drawBitmap(ink, 0f, 0f, null)
            ink.recycle()
        }
        return bitmap
    }

    override suspend fun convertSelectionToText(recognize: suspend (EnginePage) -> String?): Boolean {
        val ps = selectionState.slot ?: return false
        val ep = ps.engine ?: return false
        val ids = selectedIds(ep)
        val text = recognize(ep)
        if (text.isNullOrBlank() || disposed || ps.engine !== ep) return false
        if (selectionState.slot === ps && selectedIds(ep).contentEquals(ids)) {
            replaceSelectionWithText(text)
        } else {
            // The selection changed meanwhile: the text takes the place of the ink it was read from.
            withSelected(ps, ep, ids, changes = true) { replaceSelected(ps, ep, text) }
        }
        return true
    }

    override fun selectionPage(): EnginePage? = selectionState.slot?.engine

    override fun replaceSelectionWithText(text: String) {
        val ps = selectionState.slot ?: return
        val ep = ps.engine ?: return
        val id = replaceSelected(ps, ep, text) { deleted -> selectionState.reset(deleted) }
        if (id != 0L) selectById(ps, id)
    }

    /** Replaces what is selected on [ps] by a text box with [text]; returns the id of the box (0 = none). */
    private inline fun replaceSelected(ps: PageSlot, ep: EnginePage, text: String, onDeleted: (deleted: Boolean) -> Unit = {}): Long {
        val b = FloatArray(4)
        if ((engineCall { NativeEngine.selectionBounds(ep.handle, b) } ?: 0) == 0) return 0L
        // the text looks like the ink it was read from: its colour if it has one, and whether it adapts
        val color = (engineCall { NativeEngine.selectionStrokeStyle(ep.handle, FloatArray(1)) } ?: 0).takeIf { it != 0 } ?: tools.pen.color
        val adaption = engineCall { NativeEngine.selectionInk(ep.handle) } ?: 0
        val exact = if (adaption == 0) !tools.adaptInk else adaption and NativeEngine.INK_ADAPTS == 0
        val deleted = engineCall { NativeEngine.selectionDelete(ep.handle, dirty) } ?: false
        onDeleted(deleted)
        val lines = max(1, text.lines().size)
        val fontSize = ((b[3] - b[1]) / lines / 1.35f).coerceIn(10f, 48f)
        val width = max(b[2] - b[0] + 12f, 120f)
        val payload = TextPayload(text = text, fontSize = fontSize, color = color, exactColor = exact)
        val layout = RichText.layout(RichText.toSpannable(payload), payload, width)
        val h = RichText.measuredHeight(layout, payload)
        val id = engineCall {
            NativeEngine.elementAdd(
                ep.handle, NativeEngine.KIND_TEXT, floatArrayOf(1f, 0f, 0f, 1f, b[0] - payload.padding, b[1] - payload.padding),
                width, h, ElementJson.encodeToString(TextPayload.serializer(), payload), System.currentTimeMillis(),
            )
        } ?: 0L
        val steps = (if (deleted) 1 else 0) + (if (id != 0L) 1 else 0)
        unionInto(dirty, floatArrayOf(b[0] - 8f, b[1] - 8f, b[0] + width + 8f, b[1] + h + 8f))
        applied(ps, dirty, steps)
        return id
    }

    internal fun selectById(ps: PageSlot, vararg ids: Long) {
        val ep = ps.engine ?: return
        selectionState.clear()
        SharedPages.dropPulls(docId)
        val n = engineCall { NativeEngine.selectIds(ep.handle, ids, dirty) } ?: 0
        if (n > 0) selectionState.refresh(ps)
    }

    // ------------------------------------------------------------------ insert API

    override fun insertImage(uri: Uri, position: Offset?) {
        scope.launch { if (!layPicture(uri) { _, _ -> position }) message(R.string.canvas_image_import_failed) }
    }

    /** What [insertImage] does, no larger than [maxSide]; false when the picture could not be read or placed. [at] is asked once its width and height are known. */
    internal suspend fun layPicture(uri: Uri, maxSide: Float = 0f, at: suspend (width: Int, height: Int) -> Offset?): Boolean {
        val imported = withContext(Dispatchers.IO) { ImageImport.importUri(context, uri, app.files.assetsDir(docId)) } ?: return false
        // The system may have closed the editor while the picker or the camera was open.
        if (!awaitOpened()) return false
        val place = at(imported.width, imported.height)
        return !disposed && placePicture(ImagePayload(asset = imported.name), imported.width.toFloat(), imported.height.toFloat(), place, maxSide)
    }

    /** Waits until [isOpened]; false when that takes too long, or the editor is closed. */
    internal suspend fun awaitOpened(): Boolean = withTimeoutOrNull(OPEN_TIMEOUT_MS) { opened.await() } != null && !disposed

    override fun insertSticker(assetOrPath: String) {
        if (assetOrPath.startsWith(ImagePayload.STICKER_PREFIX)) {
            val d = images.sticker(assetOrPath.removePrefix(ImagePayload.STICKER_PREFIX))
            val w = d?.intrinsicWidth?.takeIf { it > 0 }?.toFloat() ?: 1f
            val h = d?.intrinsicHeight?.takeIf { it > 0 }?.toFloat() ?: 1f
            placeSticker(ImagePayload(asset = assetOrPath), w, h)
            return
        }
        scope.launch {
            val imported = withContext(Dispatchers.IO) { ImageImport.importFile(java.io.File(assetOrPath), app.files.assetsDir(docId)) }
            if (imported == null) {
                message(R.string.canvas_image_import_failed)
                return@launch
            }
            placeSticker(ImagePayload(asset = imported.name), imported.width.toFloat(), imported.height.toFloat())
        }
    }

    private fun placeSticker(payload: ImagePayload, w: Float, h: Float) = requests.at(null) { ps, ep, x, y ->
        placeImage(ps, ep, payload, w, h, x, y, maxSide = STICKER_SIZE)
    }

    /** A picture that was picked or taken for this place is never dropped: its page is opened at once. */
    private fun placePicture(payload: ImagePayload, w: Float, h: Float, at: Offset?, maxSide: Float = 0f): Boolean {
        val vp = viewport
        val sx = at?.x ?: vp.focusX
        val sy = at?.y ?: vp.focusY
        val ps = slotNear(vp.docX(sx), vp.docY(sy)) ?: return false
        val ep = loadNow(ps) ?: return false
        return placeImage(ps, ep, payload, w, h, toPageX(ps, sx), toPageY(ps, sy), maxSide)
    }

    /** Adds an image element of source size [w] x [h] centred on ([x], [y]) of [ps] and selects it; false when it could not be placed. */
    private fun placeImage(ps: PageSlot, ep: EnginePage, payload: ImagePayload, w: Float, h: Float, x: Float, y: Float, maxSide: Float = 0f): Boolean {
        val vp = viewport
        val viewW = (vp.width - vp.padLeft - vp.padRight) / vp.scale
        val viewH = (vp.height - vp.padTop - vp.padBottom) / vp.scale
        var limit = min(viewW, viewH) * 0.6f
        if (!ps.infinite) limit = min(limit, min(ps.entity.width, ps.entity.height) * 0.8f)
        if (maxSide > 0f) limit = min(limit, maxSide)
        val f = limit / max(w, h)
        val bw = max(1f, w * f)
        val bh = max(1f, h * f)
        var cx = x
        var cy = y
        if (!ps.infinite) {
            cx = cx.coerceIn(bw / 2f, max(bw / 2f, ps.entity.width - bw / 2f))
            cy = cy.coerceIn(bh / 2f, max(bh / 2f, ps.entity.height - bh / 2f))
        }
        textEditor.finish()
        val id = engineCall {
            NativeEngine.elementAdd(
                ep.handle, NativeEngine.KIND_IMAGE, floatArrayOf(1f, 0f, 0f, 1f, cx - bw / 2f, cy - bh / 2f), bw, bh,
                ElementJson.encodeToString(ImagePayload.serializer(), payload), System.currentTimeMillis(),
            )
        } ?: 0L
        if (id == 0L) return false
        dirty[0] = cx - bw / 2f; dirty[1] = cy - bh / 2f; dirty[2] = cx + bw / 2f; dirty[3] = cy + bh / 2f
        applied(ps, dirty, 1)
        selectById(ps, id)
        return true
    }

    override fun insertText(payload: TextPayload, position: Offset?) {
        selectionState.clear()
        textEditor.finish()
        requests.at(position, text = true) { ps, ep, x, y ->
            val text = if (tools.adaptInk) payload else payload.copy(exactColor = true)
            textEditor.createAt(ps, ep, x, y, text, centred = position == null)
        }
    }

    // ------------------------------------------------------------------ text editing API

    override fun applyTextFormat(format: TextFormat) = textEditor.apply(format)

    // ------------------------------------------------------------------ page text API

    override fun startPageText() = pageText.start()

    override fun removePageText() = pageText.remove()

    private fun updatePageTextFlag() {
        val ps = slots.getOrNull(viewport.centerPage())
        mutableHasPageText.value = ps?.engine != null && ps.boxes.any { it.text?.flow != null }
    }

    override fun finishTextEditing() = textEditor.finish()

    internal fun publishTextEdit(info: de.finnbusse.betternotes.feature.editor.TextEditInfo?) {
        mutableTextEdit.value = info
    }

    internal fun publishSelection(info: de.finnbusse.betternotes.feature.editor.SelectionInfo?) {
        mutableSelection.value = info
        if (info == null && mutableCropping.value) mutableCropping.value = false
    }

    // ------------------------------------------------------------------ crop API

    override fun startCrop() {
        if (selectionState.startCrop()) mutableCropping.value = true
    }

    override fun finishCrop(apply: Boolean) {
        selectionState.finishCrop(apply)
        mutableCropping.value = false
    }

    // ------------------------------------------------------------------ replay

    override fun setReplay(range: ReplayRange?) {
        if (range == replay) return
        if (range != null) knobs.drop()
        replay = range
        var seen = false
        for (ps in slots) {
            val ep = ps.engine ?: continue
            val changed = engineCall {
                if (range != null) NativeEngine.replaySet(ep.handle, range.startMs, range.endMs, range.cursorMs, dirty)
                else NativeEngine.replayClear(ep.handle, dirty)
            } ?: false
            if (changed) {
                if (isDirty(dirty)) tiles.invalidate(ps.slot, dirty[0] - 1f, dirty[1] - 1f, dirty[2] + 1f, dirty[3] + 1f)
                refreshBoxes(ps, force = true)
                seen = seen || isPageVisible(ps)
            }
        }
        // Many ticks a second, and most of them change no ink.
        if (seen) invalidate()
    }

    // ------------------------------------------------------------------ lifecycle

    override suspend fun flush() {
        knobs.drop()
        textEditor.finish()
        // Ink that waits for its page is nowhere yet, and the process may end any time after this.
        input.writeWaiting { ps -> loadNow(ps) }
        for (ps in slots) if (ps.engine != null) app.pageStore.flush(ps.id)
        makeRoom.settle()
        persistNow()
    }

    /** Drops caches (system memory pressure). */
    internal fun trimMemory(critical: Boolean) {
        tiles.trim(all = critical)
        if (critical) images.clear() else images.trim()
        for (ps in slots) if (!isPageVisible(ps)) ps.pdfPreview = null
        invalidate()
    }

    internal fun attach(view: CanvasHostView) {
        host = view
        view.applySettings(settings)
        invalidate()
    }

    internal fun detach(view: CanvasHostView) {
        if (host !== view) return
        makeRoom.takeBack()
        knobs.drop()
        input.cancelActive()
        textEditor.finish()
        host = null
    }

    /** Called when the document leaves composition: saves and releases everything. */
    internal fun dispose() {
        if (disposed) return
        makeRoom.takeBack()
        knobs.drop()
        input.cancelActive()
        input.classifier.release()
        input.flushPending { ps ->
            val ep = try {
                app.pageStore.acquire(docId, ps.id)
            } catch (t: Throwable) {
                null
            }
            if (ep != null) {
                ps.engine = ep
                handleBySlot[ps.slot] = ep.handle
            } else {
                message(R.string.canvas_page_load_failed)
            }
        }
        textEditor.finish()
        val viewState = currentViewState()
        graphs.dispose()
        makeRoom.dispose()
        disposed = true
        presence.close()
        Choreographer.getInstance().removeFrameCallback(frameCallback)
        handler.removeCallbacks(paddingSettle)
        handler.removeCallbacks(goHome)
        persistJob?.cancel()
        for (ps in slots.toList()) releasePage(ps)
        app.scope.launch {
            viewState?.let { (i, json) -> app.library.setViewState(docId, i, json) }
        }
        tiles.shutdown()
        selectionState.shutdown()
        history.listeners -= historyListener
        SharedPages.detach(this)
        images.clear()
        app.pdfSource.release(docId)
        scope.cancel()
    }

    private fun imageBudget(): Int = (Runtime.getRuntime().maxMemory() / 10).coerceIn(16L shl 20, 96L shl 20).toInt()

    internal companion object {
        /** How long an imported picture waits for the notebook to open. */
        const val OPEN_TIMEOUT_MS = 10_000L
        const val LOAD_AHEAD = 2
        const val KEEP_AROUND = 5

        /** The view is stored when it has not changed for this long. */
        const val VIEW_QUIET_MS = 800L

        /** Quiet time after the last content padding change before the view counts as settled. */
        const val PADDING_SETTLE_MS = 96L

        /** The pen is not coming back at once: what waited for it moves, as the chrome does. */
        const val REST_AFTER_PEN_MS = 500L
        const val DUPLICATE_OFFSET = 16f

        /** Where the slider of the pen begins and that of the highlighter ends, in pt. */
        const val THINNEST_INK = 0.3f
        const val THICKEST_INK = 30f

        /** The space (pt) a whiteboard's thumbnail leaves around what is on it. */
        const val BOARD_MARGIN = 24f
        const val STICKER_SIZE = 140f

        /** Dirty rect covering a whole page. */
        val EVERYWHERE = floatArrayOf(-Float.MAX_VALUE / 4, -Float.MAX_VALUE / 4, Float.MAX_VALUE / 4, Float.MAX_VALUE / 4)
    }
}
