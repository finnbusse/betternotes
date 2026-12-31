package de.finnbusse.betternotes.feature.welcome.tour

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.SystemClock
import android.view.accessibility.AccessibilityManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PenStyle
import de.finnbusse.betternotes.core.model.ScrollMode
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.editor.EditorController
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.PageSlot
import de.finnbusse.betternotes.feature.editor.chrome.ChromeHaptics
import de.finnbusse.betternotes.feature.editor.chrome.EditorChromeState
import de.finnbusse.betternotes.feature.editor.chrome.rememberChromeHaptics
import de.finnbusse.betternotes.feature.news.stage.StageColors
import de.finnbusse.betternotes.feature.news.stage.Writing
import de.finnbusse.betternotes.feature.welcome.ink.inkOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The tour in one editor: it goes along with [WelcomeTour] while the document that has it is seen alone, and is nothing the rest of
 * the time. What is read of it while composing changes only from one move to the next.
 */
@Stable
internal class TourHost(private val app: AppContainer, private val chrome: EditorChromeState, private var stored: TourPlace? = null) {
    /** Where the tour is; null while there is none here. */
    var run by mutableStateOf<TourRun?>(null)
        private set

    /** The document is seen alone and its page is there. */
    private var isInSight by mutableStateOf(false)

    val ghost = Ghost()

    /** The colours of the app, for the ghost. */
    var colors: StageColors? = null

    /** Where the card lies in the root while it is below the page. */
    var card = Rect.Zero

    /** Where the canvas begins in the root. */
    var origin: () -> Offset = { Offset.Zero }

    private val touches = MutableStateFlow(0)
    private var isTried = false
    private var watch: TourWatch? = null
    private var controller: CanvasEditorController? = null

    /** The app would have said on its own what a scribble is, and may do so again when this ends before. */
    private var hushed = false

    /** The pen was a pencil, with which nothing can be scribbled away. */
    private var wasPencil = false

    /** The card can be seen. */
    val isShown: Boolean get() = run?.isBegun == true && isInSight && !chrome.readMode && !chrome.focusMode

    /** While fingers draw they do not pull the page: a new one comes with the button. */
    val pageByButton: Boolean
        get() = app.settings.settings.value.fingersDraw || controller?.viewport?.layout?.mode != ScrollMode.VERTICAL

    val isDrawing: Boolean get() = controller?.isDrawing?.value == true

    /** Something touches the editor, with [type]: the page is its own, and the ghost goes at once. */
    fun touched(type: PointerType) {
        if (run == null) return
        ghost.leave()
        isTried = false
        if (type == PointerType.Stylus || controller?.input?.isBusy != true) watch?.count()
        touches.value++
    }

    /** The move is left out. */
    fun pass() {
        watch?.tell(TourEvent.PASSED)
    }

    // ------------------------------------------------------------------ the way through

    /** Leads through the tour on the document [docId] that [c] shows, for as long as it is seen alone. */
    suspend fun lead(c: CanvasEditorController, docId: String, haptics: ChromeHaptics) = coroutineScope {
        controller = c
        try {
            while (!(c.isOpened && c.tourPage != null && c.isRenderIdle)) delay(POLL_MS)
            val run = run?.takeIf { it.docId == docId } ?: begin(c, docId).also { run = it }
            // Its own hint would lie over the card.
            chrome.stylusHintShown = true
            chrome.stylusHint = false
            if (!run.isBegun) delay(LOOK_MS)
            isInSight = true
            run.isBegun = true
            val watch = TourWatch(c).also { watch = it }
            val beside = listOf(
                launch { newPages(c, watch) },
                launch { c.selection.map { it != null }.distinctUntilChanged().collect { run.holds = it } },
                launch { haunt(run, c) },
                launch { snapshotFlow { run.move == TourMove.PAGE && isShown && pageByButton }.collect { if (it) showInsert() } },
            )
            try {
                while (run.says != TourRun.Says.END) {
                    if (run.says == TourRun.Says.MOVE) {
                        val move = run.move
                        c.input.loopsHold = move == TourMove.LOOP
                        watch.forget()
                        if (!awaitMove(run, c, watch)) {
                            run.next()
                            continue
                        }
                        run.good()
                        // The page that was pulled has said so already.
                        if (move != TourMove.PAGE) haptics.confirm()
                    }
                    delay(GOOD_MS)
                    // What was moved is let go: its bar would lie over the card, and the pen shall write again.
                    if (run.move == TourMove.LOOP) c.clearSelection()
                    run.next()
                }
            } finally {
                beside.forEach { it.cancel() }
                this@TourHost.watch = null
                watch.close()
            }
            // Whoever goes on writing has closed it.
            if (!run.isAgain) {
                delay(END_STAYS_MS)
                val before = touches.value
                touches.first { it != before }
                end()
            }
        } finally {
            c.input.loopsHold = false
            isInSight = false
            ghost.leave()
        }
    }

    private fun begin(c: CanvasEditorController, docId: String): TourRun {
        val tools = c.tools
        wasPencil = tools.penStyle == PenStyle.PENCIL
        if (tools.active != Tool.PEN || wasPencil) {
            c.updateTools { it.copy(active = Tool.PEN, penStyle = if (wasPencil) PenStyle.BALLPOINT else it.penStyle) }
        }
        if (!app.settings.settings.value.scratchExplained) {
            hushed = true
            app.scope.launch { app.settings.update { it.copy(scratchExplained = true) } }
        }
        val before = stored?.takeIf { it.docId == docId }
        stored = null
        if (before != null) {
            hushed = before.hushed
            wasPencil = before.wasPencil
        }
        return TourRun(docId, app.tour.isAgain, TourMove.of(tools, c.viewport.layout.infinite), before?.at ?: 0)
    }

    /** Waits until the move is done. False when nobody wants to do it. */
    private suspend fun awaitMove(run: TourRun, c: CanvasEditorController, watch: TourWatch): Boolean {
        val move = run.move ?: return false
        if (move == TourMove.WRITE) return awaitWord(c, watch)
        while (true) {
            // Only when all that has happened is known it counts what there is: the word that was scribbled away is gone by then.
            var event = watch.now()
            if (event == null) {
                run.needsWord = isMissing(move, c)
                if (run.needsWord) {
                    if (!awaitWord(c, watch)) return false
                    run.needsWord = false
                    continue
                }
                event = watch.next()
            }
            when (event) {
                TourEvent.PASSED -> return false
                TourEvent.SCRIBBLED -> if (move == TourMove.SCRIBBLE) {
                    delay(SEEN_MS)
                    return true
                }
                TourEvent.FIGURE -> if (move == TourMove.SHAPE) return true else tried()
                TourEvent.MOVED -> if (move == TourMove.LOOP) return true
                TourEvent.PAGE -> if (move == TourMove.PAGE) {
                    delay(SEEN_MS)
                    return true
                }
                TourEvent.INK -> tried()
                TourEvent.OTHER -> Unit
            }
        }
    }

    /** There is nothing on the page that [move] could be done with. */
    private fun isMissing(move: TourMove, c: CanvasEditorController): Boolean {
        val ps = c.tourPage ?: return false
        return when (move) {
            TourMove.SCRIBBLE -> c.wordsOn(ps).isEmpty()
            TourMove.LOOP -> c.wordsOn(ps).isEmpty() && c.figuresOn(ps).isEmpty()
            else -> false
        }
    }

    /** Something came of it that was not meant, perhaps: the ghost shows it again soon. */
    private fun tried() {
        isTried = true
        touches.value++
    }

    /** Waits until something is written and the pen has rested for a moment. */
    private suspend fun awaitWord(c: CanvasEditorController, watch: TourWatch): Boolean {
        while (true) {
            when (watch.next()) {
                TourEvent.PASSED -> return false
                TourEvent.INK, TourEvent.FIGURE, TourEvent.PAGE, TourEvent.MOVED -> Unit
                else -> continue
            }
            do {
                c.isDrawing.first { !it }
                val more = watch.next(RESTS_MS)
                if (more == TourEvent.PASSED) return false
            } while (more != null || c.isDrawing.value)
            val ps = c.tourPage ?: continue
            // what is written with something else than a pen is no line of handwriting, and written all the same
            if (c.wordsOn(ps).isNotEmpty() || c.figuresOn(ps).isNotEmpty() || c.tools.active != Tool.PEN) return true
        }
    }

    /** The button that is asked for has to be seen. */
    private suspend fun showInsert() {
        chrome.toolbarCollapsed = false
        delay(SEEN_MS)
        chrome.insertInView.bringIntoView()
    }

    private suspend fun newPages(c: CanvasEditorController, watch: TourWatch) {
        var n = c.pages.value.size
        c.pages.collect {
            if (it.size > n) watch.tell(TourEvent.PAGE)
            n = it.size
        }
    }

    // ------------------------------------------------------------------ the ghost

    /** Lets the ghost show each move: soon at first, and again only when nobody has done anything for a while. */
    private suspend fun haunt(run: TourRun, c: CanvasEditorController) {
        if (isRead(c.context)) return
        snapshotFlow { (run.at to run.needsWord).takeIf { run.says == TourRun.Says.MOVE && isShown } }.distinctUntilChanged().collectLatest { move ->
            if (move == null) return@collectLatest
            val untouched = touches.value
            isTried = false
            touches.collectLatest { n ->
                delay(if (n == untouched) FIRST_MS else if (isTried) TRIED_MS else TOUCHED_MS)
                repeat(TIMES) {
                    while (!isFree(c)) delay(FREE_MS)
                    val pen = pen(c, run)
                    val scene = scene(run, c)
                    if (pen != null && scene != null && isFree(c)) ghost.show(scene, pen) { isFree(c) }
                    delay(REST_MS)
                }
            }
        }
    }

    /** Nobody writes, moves the page, holds the pen over it or has something open. */
    private fun isFree(c: CanvasEditorController): Boolean = !c.isDrawing.value && !c.input.isGesturing && !c.input.needsStillPage &&
        !c.animator.isRunning && !c.stylus.isNear(SystemClock.uptimeMillis()) && c.textEdit.value == null &&
        chrome.popover == null && chrome.sheet == null && !chrome.findOpen && isShown

    private var pens: Pair<Any, GhostPen>? = null

    private suspend fun pen(c: CanvasEditorController, run: TourRun): GhostPen? {
        val colors = colors ?: return null
        val paper = c.tourPage?.entity?.paperColor ?: return null
        val isFinger = run.move == TourMove.PAGE || app.settings.settings.value.fingersDraw
        val size = (minOf(c.viewport.width, c.viewport.height) / c.density / 800f).coerceIn(.74f, 1.1f)
        val key = listOf(colors.accent, colors.dark, paper, isFinger, size)
        pens?.let { (made, pen) -> if (made == key) return pen }
        val isDark = PaperColors.isDark(paper)
        val ink = inkOf(Color(colors.accent), isDark).second.let { if (isDark) lerp(it, Color.White, .55f) else it }
        return withContext(Dispatchers.Default) { GhostPen(c.context, colors, c.density, isFinger, size, ink.toArgb(), paper) }.also { pens = key to it }
    }

    private suspend fun scene(run: TourRun, c: CanvasEditorController): GhostScene? {
        val ps = c.tourPage ?: return null
        val d = c.density
        val at = origin()
        val area = c.pageInSight(ps, bottom = if (card.isEmpty) Float.MAX_VALUE else card.top - at.y - 12f * d)
        if (area.width < 120f * d || area.height < 80f * d) return null
        val pen = c.tools.pen.width * c.viewport.scale
        if (run.needsWord) return write(c, ps, area)
        return when (run.move) {
            TourMove.WRITE -> write(c, ps, area)
            TourMove.SCRIBBLE -> c.wordsOn(ps).firstOrNull { it.bounds.isIn(area) }?.let { ScribbleScene(it, pen, room = 12f * d) }
            TourMove.SHAPE -> {
                val r = (minOf(area.width, area.height) * .15f).coerceIn(34f * d, 84f * d)
                val place = c.freePlace(ps, 2f * r + 40f * d, 2f * r + 40f * d, area)
                ShapeScene(place.center.x, place.center.y, r)
            }
            TourMove.LOOP -> (c.wordsOn(ps) + c.figuresOn(ps)).firstOrNull { it.bounds.isIn(area) }?.let {
                val right = if (it.bounds.center.x < area.center.x) 1f else -1f
                val down = if (it.bounds.center.y < area.center.y) 1f else -1f
                LoopScene(it, pen, room = 14f * d, dx = 96f * d * right, dy = 44f * d * down)
            }
            TourMove.PAGE -> when {
                !pageByButton -> PullScene(c, c.pageInSight(ps))
                chrome.insertBounds.isEmpty -> null
                else -> chrome.insertBounds.intersect(chrome.dockBounds).center.let { TapScene(it.x - at.x, it.y - at.y) }
            }
            null -> null
        }
    }

    /** A word in a free place, on a line where the paper has some. */
    private suspend fun write(c: CanvasEditorController, ps: PageSlot, area: Rect): GhostScene {
        val word = c.context.getString(R.string.tour_ghost_write)
        val d = c.density
        val most = minOf(area.width * .22f, area.height * .3f, 112f * d)
        val apart = c.lineNear(ps, area.center.y)?.second
        val size = if (apart != null && apart * 1.3f in 44f * d..most) apart * 1.3f else most.coerceAtLeast(40f * d)
        val width = Writing(word, 0f, 0f, size).end
        val place = c.freePlace(ps, width, size, area)
        val base = place.bottom - size * .25f
        val line = c.lineNear(ps, base)?.takeIf { (y, apart) -> apart > size * .4f && y in area.top + size * .8f..area.bottom }
        return WriteScene(word, place.left, line?.first ?: base, size)
    }

    // ------------------------------------------------------------------ the end

    /** The tour is over for good. A notebook that was made only for it goes, and then [onGone] leaves it. */
    fun end(onGone: () -> Unit = {}) {
        val was = run
        ghost.leave()
        run = null
        stored = null
        val again = app.tour.docId?.takeIf { app.tour.isAgain }
        app.tour.end()
        val c = controller
        if (c != null && wasPencil && c.tools.penStyle == PenStyle.BALLPOINT) c.updateTools { it.copy(penStyle = PenStyle.PENCIL) }
        if (hushed && was != null && was.at <= was.moves.indexOf(TourMove.SCRIBBLE)) {
            app.scope.launch { app.settings.update { it.copy(scratchExplained = false) } }
        }
        hushed = false
        wasPencil = false
        if (again == null) return
        app.scope.launch { app.library.trashDocuments(listOf(again)) }
        onGone()
    }

    /** What has to be known when the system has ended the app meanwhile. */
    fun place(): TourPlace? = run?.let { TourPlace(it.docId, it.isAgain, it.at, hushed, wasPencil) } ?: stored

    /** Goes on where it was before the system ended the app. */
    fun resume(docId: String) {
        val before = stored ?: return
        if (app.tour.docId == null && before.docId == docId) app.tour.begin(docId, before.isAgain)
    }

    private fun isRead(context: Context) = context.getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled == true

    private companion object {
        const val POLL_MS = 60L

        /** One looks at the page before somebody speaks. */
        const val LOOK_MS = 900L

        /** The answer of the card can be read. */
        const val GOOD_MS = 1_500L

        /** What has happened on the page is seen before the card says something. */
        const val SEEN_MS = 350L

        /** The word is written when the pen rests so long. */
        const val RESTS_MS = 1_100L
        const val END_STAYS_MS = 1_200L

        /** The ghost comes so long after the card, … */
        const val FIRST_MS = 900L

        /** … after somebody has touched the page, … */
        const val TOUCHED_MS = 9_000L

        /** … after something else came of the move, … */
        const val TRIED_MS = 3_200L

        /** … and after it has been there: at most so many times in a row. */
        const val REST_MS = 7_000L
        const val TIMES = 5
        const val FREE_MS = 300L
    }
}

/** Where a tour was. */
internal class TourPlace(val docId: String, val isAgain: Boolean, val at: Int, val hushed: Boolean, val wasPencil: Boolean)

/**
 * The tour of the editor that shows [docId] with [controller]; [documents] are all that are in sight. It waits while there are two
 * ([isSplit]). When the editor is left, or the document is, it is over.
 */
@Composable
internal fun rememberTour(controller: EditorController, docId: String, documents: Set<String>, isSplit: Boolean, chrome: EditorChromeState, origin: () -> Offset): TourHost {
    val app = LocalAppContainer.current
    val saver = Saver<TourHost, ArrayList<Any>>(
        save = { host -> host.place()?.let { arrayListOf(it.docId, it.isAgain, it.at, it.hushed, it.wasPencil) } ?: arrayListOf() },
        restore = { TourHost(app, chrome, if (it.size == 5) TourPlace(it[0] as String, it[1] as Boolean, it[2] as Int, it[3] as Boolean, it[4] as Boolean) else null) },
    )
    val host = rememberSaveable(saver = saver) { TourHost(app, chrome) }
    SideEffect { host.origin = origin }
    val haptics = rememberChromeHaptics()
    val on = app.tour.docId
    LaunchedEffect(docId) { host.resume(docId) }
    LaunchedEffect(host, controller, docId, isSplit, on) {
        if (on == docId && !isSplit && controller is CanvasEditorController) host.lead(controller, docId, haptics)
    }
    val isSeen = on != null && on in documents
    if (isSeen) {
        val owner = LocalLifecycleOwner.current
        val activity = LocalContext.current.activity()
        DisposableEffect(on) {
            app.tour.editors++
            onDispose {
                app.tour.editors--
                if (app.tour.docId != on || activity?.isChangingConfigurations == true) return@onDispose
                app.scope.launch(Dispatchers.Main) {
                    // A screen that is left has come to its end only a moment later; one that is only covered has not.
                    delay(LEFT_MS)
                    val state = owner.lifecycle.currentState
                    val isLeft = state == Lifecycle.State.DESTROYED && activity?.let { !it.isDestroyed || it.isFinishing } != false || state.isAtLeast(Lifecycle.State.STARTED)
                    if (isLeft && app.tour.docId == on && app.tour.editors == 0) host.end()
                }
            }
        }
    }
    return host
}

private const val LEFT_MS = 400L

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}
