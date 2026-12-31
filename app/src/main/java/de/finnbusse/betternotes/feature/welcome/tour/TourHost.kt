package de.finnbusse.betternotes.feature.welcome.tour

import android.animation.ValueAnimator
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
import de.finnbusse.betternotes.core.data.isImported
import de.finnbusse.betternotes.core.data.paper
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperPattern
import de.finnbusse.betternotes.core.model.PenStyle
import de.finnbusse.betternotes.core.model.ScrollMode
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.core.model.ToolState
import de.finnbusse.betternotes.core.model.pattern
import de.finnbusse.betternotes.feature.editor.EditorController
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.PageSlot
import de.finnbusse.betternotes.feature.editor.chrome.ChromeHaptics
import de.finnbusse.betternotes.feature.editor.chrome.EditorChromeState
import de.finnbusse.betternotes.feature.editor.chrome.rememberChromeHaptics
import de.finnbusse.betternotes.feature.editor.graph.PageGlide
import de.finnbusse.betternotes.feature.editor.graph.PlotScene
import de.finnbusse.betternotes.feature.news.stage.StageColors
import de.finnbusse.betternotes.feature.news.stage.Writing
import de.finnbusse.betternotes.feature.welcome.ink.inkOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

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

    /** Where the card lies in the root while it is below the page, and while it is above it; empty while it is not there. */
    var card by mutableStateOf(Rect.Zero)
    var topCard by mutableStateOf(Rect.Zero)

    /** The one that is there: nothing else lies over it. */
    val covers: Rect get() = if (card.isEmpty) topCard else card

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

    /** What somebody who only sees the tour again had in the hand before; null when that was the pen. */
    private var hadTool: Tool? = null

    /** Nothing up to this id was written for the tour: the signature lies on this page as well. */
    private var older = 0L

    /** The paper the notebook had when its first page was squared for the tour; null when that was squared already. */
    private var chosen: PageSpec? = null

    /** Something is on the page now that belongs on squares. */
    private var isOnSquares = false

    /** A text is being typed. */
    private var isTyping by mutableStateOf(false)

    /** The slider was pulled while its graph was still being typed. */
    private var hasPulled = false
    private var example: Job? = null

    /** The page was taken to where something is seen, and goes back from there. */
    private var glide: PageGlide? = null

    /** The card can be seen. It steps aside for whatever is open in its place: a keyboard, a menu, a sheet. */
    val isShown: Boolean
        get() = run?.isBegun == true && isInSight && !chrome.readMode && !chrome.focusMode && !isTyping && controller?.graphs?.session == null &&
            chrome.sheet == null && !chrome.findOpen && (chrome.popover == null || run?.move == TourMove.PAGE && !isBelowBar)

    /** The card is at the top. */
    val isOnTop: Boolean get() = isShown && run?.move == TourMove.PAGE

    /** What comes out of the toolbar lies where the card is at the top. */
    private val isBelowBar: Boolean get() = chrome.dockBounds.let { !it.isEmpty && it.bottom < (controller?.viewport?.height ?: 0) / 2f }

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

    /** Puts a function with a slider on the page for whoever does not want to type one. */
    fun drawExample() {
        val c = controller ?: return
        val run = run?.takeIf { it.asked == TourMove.GRAPH && it.says == TourRun.Says.MOVE } ?: return
        if (example?.isActive == true) return
        val ps = c.tourPage ?: return
        ghost.leave()
        example = c.scope.launch {
            // the page is still on its way from what was done before
            while (c.input.needsStillPage || c.animator.isRunning) delay(POLL_MS)
            if (run === this@TourHost.run) c.drawExample(ps, free(c)) { see(c, ps, it) }
        }
    }

    // ------------------------------------------------------------------ the way through

    /** Leads through the tour on the document [docId] that [c] shows, for as long as it is seen alone. */
    suspend fun lead(c: CanvasEditorController, docId: String, haptics: ChromeHaptics) = coroutineScope {
        controller = c
        try {
            if (run?.docId != docId && stored?.docId != docId) square(docId)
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
                launch { newPages(c, docId, watch) },
                launch { c.textEdit.collect { isTyping = it != null } },
                launch { snapshotFlow { c.graphs.session?.sliders?.any { it.value; it.isChosen } == true }.collect { if (it) hasPulled = true } },
                launch { haunt(run, c) },
                launch { snapshotFlow { run.move == TourMove.PAGE && isShown && pageByButton }.collect { if (it) showInsert() } },
            )
            try {
                lead(run, c, watch, haptics)
            } finally {
                beside.forEach { it.cancel() }
                this@TourHost.watch = null
                watch.close()
            }
            // Whoever only sees it again closes the last card himself: that leads back out of the notebook.
            if (run.isAgain) awaitCancellation()
            // Whoever goes on writing has closed it.
            delay(END_STAYS_MS)
            val before = touches.value
            touches.first { it != before }
            end()
        } finally {
            isInSight = false
            isTyping = false
            ghost.leave()
        }
    }

    /** From move to move. A step may be two of them; the card answers when both are done. */
    private suspend fun lead(run: TourRun, c: CanvasEditorController, watch: TourWatch, haptics: ChromeHaptics) {
        // Who does not want to do the first move of a step is not asked for it again by the second.
        val passed = HashSet<TourMove>()
        while (run.says != TourRun.Says.END) {
            val move = run.move
            if (run.says == TourRun.Says.MOVE && move != null) {
                watch.forget()
                if (move.first in passed && isMissing(move, c)) {
                    run.next()
                    continue
                }
                givePen(move, c)
                show(move, c)
                if (!awaitMove(run, move, c, watch)) {
                    passed += move
                    run.next()
                    continue
                }
                if (!run.isLastOfStep && !(move == TourMove.GRAPH && (hasPulled || isMissing(TourMove.PULL, c)))) {
                    run.next()
                    continue
                }
                run.good()
                // The page that was pulled has said so already.
                if (move != TourMove.PAGE) haptics.confirm()
            }
            when (move) {
                TourMove.CHANGE -> letGo(c)
                TourMove.SCRIBBLE, TourMove.PULL, TourMove.GRAPH -> goBack(c, GOOD_MS)
                else -> delay(GOOD_MS)
            }
            run.next()
        }
    }

    private suspend fun begin(c: CanvasEditorController, docId: String): TourRun {
        val tools = c.tools
        if (app.tour.isAgain) hadTool = tools.active.takeIf { it != Tool.PEN }
        givePen(TourMove.WRITE, c)
        if (!app.settings.settings.value.scratchExplained) {
            hushed = true
            app.scope.launch { app.settings.update { it.copy(scratchExplained = true) } }
        }
        older = c.tourPage?.engine?.let { page -> c.engineCall { NativeEngine.elementIds(page.handle) }?.maxOrNull() } ?: 0L
        val before = stored?.takeIf { it.docId == docId }
        stored = null
        if (before != null) {
            hushed = before.hushed
            wasPencil = before.wasPencil
            hadTool = before.tool
            older = before.older
            // what is on the page already may well be a shape
            isOnSquares = true
            chosen = app.library.getDocument(docId)?.paper()
        }
        return TourRun(docId, app.tour.isAgain, TourMove.of(tools, c.viewport.layout.infinite), before?.at ?: 0)
    }

    /** The hand has a pen for what is written and drawn with one, whatever it has tried before: a pencil scribbles nothing away. */
    private suspend fun givePen(move: TourMove, c: CanvasEditorController) {
        if (!move.isByPen) return
        while (c.isDrawing.value || c.textEdit.value != null) delay(POLL_MS)
        val tools = c.tools
        val isPencil = tools.penStyle == PenStyle.PENCIL
        if (tools.active == Tool.PEN && !isPencil) return
        if (isPencil) wasPencil = true
        c.updateTools { it.copy(active = Tool.PEN, penStyle = if (isPencil) PenStyle.BALLPOINT else it.penStyle) }
    }

    /** What the hand had before is there again, unless it has taken something else meanwhile. */
    private fun giveBackTool() {
        val tool = hadTool
        val isPencil = wasPencil
        hadTool = null
        wasPencil = false
        if (tool == null && !isPencil) return
        fun back(now: ToolState) = now.copy(
            active = if (tool != null && now.active == Tool.PEN) tool else now.active,
            penStyle = if (isPencil && now.penStyle == PenStyle.BALLPOINT) PenStyle.PENCIL else now.penStyle,
        )
        controller?.takeIf { it.scope.isActive }?.updateTools(::back)
        // the editor may be gone already, or go at once
        app.scope.launch { app.settings.updateToolState(::back) }
    }

    // ------------------------------------------------------------------ the paper

    /** Shapes and graphs lie on squares: the only page of the notebook gets some, whatever paper was chosen for it. */
    private suspend fun square(docId: String) {
        val page = app.pages.getPages(docId).singleOrNull() ?: return
        val paper = page.paper()
        if (page.isImported || page.isInfinite || paper.own == null && paper.template.pattern == PaperPattern.SQUARED) return
        chosen = paper
        app.pages.updatePaper(listOf(page.id), docId) { it.paper().onSquares() }
    }

    private fun PageSpec.onSquares() = with(PaperPattern.SQUARED, margin = false)

    /** The paper that was chosen comes back, on the page [id]: a new one has that of the page before it. */
    private suspend fun giveBackPaper(docId: String, id: String) {
        val paper = chosen ?: return
        app.pages.updatePaper(listOf(id), docId) { if (it.paper() == paper) it.paper() else paper }
    }

    // ------------------------------------------------------------------ waiting for what is done

    /** Waits until [move] is done. False when nobody wants to do it. True as well when [isThere] says that it is not needed any more. */
    private suspend fun awaitMove(run: TourRun, move: TourMove, c: CanvasEditorController, watch: TourWatch, isThere: () -> Boolean = { false }): Boolean {
        if (move == TourMove.WRITE) return awaitWord(c, watch, isThere)
        while (true) {
            // Only when all that has happened is known it counts what there is: the word that was scribbled away is gone by then.
            var event = watch.now()
            if (event == null) {
                val first = move.first
                if (first != null && isMissing(move, c)) {
                    givePen(first, c)
                    run.needed = first
                    if (!awaitMove(run, first, c, watch) { !isMissing(move, c) }) return false
                    givePen(move, c)
                    run.needed = null
                    show(move, c)
                    continue
                }
                event = watch.next()
            }
            when (event) {
                TourEvent.PASSED -> {
                    example?.cancel()
                    return false
                }
                TourEvent.OTHER -> if (isThere()) return true
                move.event -> {
                    if (event == TourEvent.FIGURE || event == TourEvent.GRAPH) isOnSquares = true
                    // What was taken away, and the page that has come, are seen before the card says something.
                    if (event == TourEvent.SCRIBBLED || event == TourEvent.PAGE) delay(SEEN_MS)
                    return true
                }
                TourEvent.FIGURE, TourEvent.GRAPH, TourEvent.INK -> {
                    if (event != TourEvent.INK) isOnSquares = true
                    tried()
                }
                else -> Unit
            }
        }
    }

    private val TourMove.event: TourEvent
        get() = when (this) {
            TourMove.WRITE -> TourEvent.INK
            TourMove.SCRIBBLE -> TourEvent.SCRIBBLED
            TourMove.SHAPE -> TourEvent.FIGURE
            TourMove.CHANGE -> TourEvent.CHANGED
            TourMove.GRAPH -> TourEvent.GRAPH
            TourMove.PULL -> TourEvent.PULLED
            TourMove.PAGE -> TourEvent.PAGE
        }

    /** There is nothing on the page that [move] could be done with. */
    private fun isMissing(move: TourMove, c: CanvasEditorController): Boolean {
        val ps = c.tourPage ?: return false
        return when (move) {
            TourMove.SCRIBBLE -> c.wordsOn(ps, older).isEmpty()
            TourMove.CHANGE -> c.corneredOn(ps).isEmpty()
            TourMove.PULL -> c.sliderOn(ps) == null
            else -> false
        }
    }

    /** Something came of it that was not meant, perhaps: the ghost shows it again soon. */
    private fun tried() {
        isTried = true
        touches.value++
    }

    /** Waits until something is written and the pen has rested for a moment. */
    private suspend fun awaitWord(c: CanvasEditorController, watch: TourWatch, isThere: () -> Boolean): Boolean {
        while (true) {
            when (watch.next()) {
                TourEvent.PASSED -> return false
                TourEvent.INK, TourEvent.FIGURE, TourEvent.PAGE -> Unit
                TourEvent.OTHER -> if (isThere()) return true else continue
                else -> continue
            }
            do {
                c.isDrawing.first { !it }
                val more = watch.next(RESTS_MS)
                if (more == TourEvent.PASSED) return false
            } while (more != null || c.isDrawing.value)
            val ps = c.tourPage ?: continue
            // what is written with something else than a pen is no line of handwriting, and written all the same
            if (c.wordsOn(ps, older).isNotEmpty() || c.figuresOn(ps).isNotEmpty() || c.tools.active != Tool.PEN) return true
        }
    }

    /** The answer of the card is there; a shape that a finger has taken is let go when its measures have been read, and its bar never comes. */
    private suspend fun letGo(c: CanvasEditorController) {
        val before = touches.value
        withTimeoutOrNull(GOOD_MS) { snapshotFlow { c.isSelectionMeasured }.first { !it } }
        if (touches.value == before) c.clearSelection()
        goBack(c, GOOD_MS - SAID_MS)
    }

    // ------------------------------------------------------------------ what is needed is in sight

    /** What is seen of the canvas between the bars and the card. */
    private fun free(c: CanvasEditorController): Rect {
        val free = FloatArray(4).also(c.viewport::freeArea)
        val bottom = if (card.isEmpty) free[3] else minOf(free[3], card.top - origin().y - GAP_DP * c.density)
        return Rect(free[0], free[1], free[2], bottom.coerceAtLeast(free[1] + 1f))
    }

    private fun see(c: CanvasEditorController, ps: PageSlot, scene: PlotScene) {
        c.goTo(ps, scene, free(c), glide?.takeIf { it.pageId == ps.id } ?: PageGlide(c, ps.id).also { glide = it })
    }

    /** What [move] is done with can be reached, also when it lies where the card has just come: the page makes way for it. */
    private suspend fun show(move: TourMove, c: CanvasEditorController) {
        if (move.first == null || isMissing(move, c)) return
        withTimeoutOrNull(COMES_MS) { while (!isShown || card.isEmpty || c.animator.isRunning || c.input.needsStillPage) delay(POLL_MS) } ?: return
        delay(CARD_MS)
        val ps = c.tourPage ?: return
        val bounds = when (move) {
            TourMove.PULL -> return c.sliderOn(ps)?.let { c.sceneOf(ps, it) }?.let { see(c, ps, it) } ?: Unit
            TourMove.CHANGE -> c.corneredOn(ps).firstOrNull()?.bounds
            else -> c.wordsOn(ps, older).firstOrNull()?.bounds
        }
        if (bounds != null && !bounds.isIn(free(c)) && !c.input.needsStillPage) see(c, ps, c.sceneOf(ps, bounds))
    }

    /** The answer has been there [after] ms, and the page goes back to where it was. */
    private suspend fun goBack(c: CanvasEditorController, after: Long) {
        delay(after)
        val was = glide ?: return
        glide = null
        if (!c.input.needsStillPage) was.back(ValueAnimator.areAnimatorsEnabled())
    }

    /** The button that is asked for has to be seen. */
    private suspend fun showInsert() {
        chrome.toolbarCollapsed = false
        delay(SEEN_MS)
        chrome.insertInView.bringIntoView()
    }

    private suspend fun newPages(c: CanvasEditorController, docId: String, watch: TourWatch) {
        var known = c.pages.value.mapTo(HashSet()) { it.id }
        c.pages.collect { pages ->
            val new = pages.lastOrNull { it.id !in known }
            if (pages.size > known.size) watch.tell(TourEvent.PAGE)
            known = pages.mapTo(HashSet()) { it.id }
            if (new != null) giveBackPaper(docId, new.id)
        }
    }

    // ------------------------------------------------------------------ the ghost

    /** Lets the ghost show each move: soon at first, and again only when nobody has done anything for a while. */
    private suspend fun haunt(run: TourRun, c: CanvasEditorController) {
        if (isRead(c.context)) return
        snapshotFlow { (run.at to run.needed).takeIf { run.says == TourRun.Says.MOVE && isShown } }.distinctUntilChanged().collectLatest { move ->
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
        !c.animator.isRunning && !c.knobs.isHeld && example?.isActive != true && !c.stylus.isNear(SystemClock.uptimeMillis()) && c.textEdit.value == null &&
        chrome.popover == null && chrome.sheet == null && !chrome.findOpen && isShown

    private var pens: Pair<Any, GhostPen>? = null

    private suspend fun pen(c: CanvasEditorController, run: TourRun): GhostPen? {
        val colors = colors ?: return null
        val paper = c.tourPage?.entity?.paperColor ?: return null
        val isFinger = run.asked?.isByFinger == true || app.settings.settings.value.fingersDraw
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
        val area = c.pageInSight(ps, bottom = free(c).bottom)
        if (area.width < 120f * d || area.height < 80f * d) return null
        return when (run.asked) {
            TourMove.WRITE -> write(c, ps, area)
            TourMove.SCRIBBLE -> c.wordsOn(ps, older).firstOrNull { it.bounds.isIn(area) }?.let { ScribbleScene(it, c.tools.pen.width * c.viewport.scale, room = 12f * d) }
            TourMove.SHAPE -> ShapeScene(c.placeTriangle(ps, area))
            TourMove.CHANGE -> c.corneredOn(ps).firstOrNull { it.bounds.isIn(area) }?.let { figure ->
                figure.wayOut(area, WAY_DP * d)?.let { (corner, to) -> CornerScene(figure, corner, to) }
            }
            TourMove.PULL -> c.sliderOn(ps)?.let { slider ->
                val (knob, tick, isRight) = c.knobAt(ps, slider)
                KnobScene(knob, if (isRight) 1.5f * tick else -1.5f * tick).takeIf { knob in area }
            }
            TourMove.PAGE -> when {
                !pageByButton -> PullScene(c, c.pageInSight(ps))
                chrome.insertBounds.isEmpty -> null
                else -> chrome.insertBounds.intersect(chrome.dockBounds).center.let { TapScene(it.x - at.x, it.y - at.y) }
            }
            // the card has it
            TourMove.GRAPH, null -> null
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
        example?.cancel()
        glide = null
        run = null
        stored = null
        val docId = app.tour.docId
        val again = docId?.takeIf { app.tour.isAgain }
        app.tour.end()
        giveBackTool()
        if (hushed && was != null && was.at <= was.moves.indexOf(TourMove.SCRIBBLE)) {
            app.scope.launch { app.settings.update { it.copy(scratchExplained = false) } }
        }
        hushed = false
        // The notebook has the paper that was chosen for it. Only what was drawn on the squares keeps them, when a page with that paper has come
        // behind it: a new page has the paper of the one before.
        val paper = chosen
        val needsSquares = isOnSquares
        if (again == null && docId != null && paper != null) app.scope.launch {
            val pages = app.pages.getPages(docId)
            val first = pages.firstOrNull()?.takeIf { !needsSquares || pages.size == 1 } ?: return@launch
            // whoever has chosen another one meanwhile keeps that
            app.pages.updatePaper(listOf(first.id), docId) { if (it.paper() == paper.onSquares()) paper else it.paper() }
        }
        chosen = null
        isOnSquares = false
        hasPulled = false
        if (again == null) return
        app.scope.launch { app.library.trashDocuments(listOf(again)) }
        onGone()
    }

    /** What has to be known when the system has ended the app meanwhile. */
    fun place(): TourPlace? = run?.let { TourPlace(it.docId, it.isAgain, it.at, hushed, wasPencil, older, hadTool) } ?: stored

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

        /** The card is waited for no longer than this, and when it changes its size it has it after so long. */
        const val COMES_MS = 2_500L
        const val CARD_MS = 350L

        /** Of the time in which the card answers, so much has gone by when the measures of a shape have been read. */
        const val SAID_MS = 900L
        const val GAP_DP = 12f

        /** So far the ghost pulls a corner. */
        const val WAY_DP = 58f
    }
}

/** Where a tour was. */
internal class TourPlace(val docId: String, val isAgain: Boolean, val at: Int, val hushed: Boolean, val wasPencil: Boolean, val older: Long, val tool: Tool?)

/**
 * The tour of the editor that shows [docId] with [controller]; [documents] are all that are in sight. It waits while there are two
 * ([isSplit]). When the editor is left, or the document is, it is over.
 */
@Composable
internal fun rememberTour(controller: EditorController, docId: String, documents: Set<String>, isSplit: Boolean, chrome: EditorChromeState, origin: () -> Offset): TourHost {
    val app = LocalAppContainer.current
    val saver = Saver<TourHost, ArrayList<Any>>(
        save = { host -> host.place()?.let { arrayListOf(it.docId, it.isAgain, it.at, it.hushed, it.wasPencil, it.older, it.tool?.name.orEmpty()) } ?: arrayListOf() },
        restore = { TourHost(app, chrome, if (it.size == 7) TourPlace(it[0] as String, it[1] as Boolean, it[2] as Int, it[3] as Boolean, it[4] as Boolean, it[5] as Long, toolOf(it[6])) else null) },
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

private fun toolOf(name: Any): Tool? = Tool.entries.firstOrNull { it.name == name }

private const val LEFT_MS = 400L

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}
