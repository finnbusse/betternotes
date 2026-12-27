package de.finnbusse.betternotes.feature.editor

import android.os.SystemClock
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SnackbarVisuals
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toIntRect
import androidx.compose.ui.unit.toRect
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.core.ui.components.offer
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.MakeRoom
import de.finnbusse.betternotes.feature.editor.canvas.StylusPresence
import de.finnbusse.betternotes.feature.editor.chrome.ChromeDefaults
import de.finnbusse.betternotes.feature.editor.chrome.ChromePopover
import de.finnbusse.betternotes.feature.editor.chrome.CompactWidth
import de.finnbusse.betternotes.feature.editor.chrome.EditorChromeState
import de.finnbusse.betternotes.feature.editor.chrome.LowWindow
import de.finnbusse.betternotes.feature.editor.chrome.PagePanelLayout
import de.finnbusse.betternotes.feature.editor.chrome.rememberLastNonNull
import de.finnbusse.betternotes.feature.editor.graph.FormulaKeyboard
import de.finnbusse.betternotes.feature.editor.graph.FormulaKeyboardState
import de.finnbusse.betternotes.feature.editor.graph.GraphOnCanvas
import de.finnbusse.betternotes.feature.editor.graph.GraphRoom
import de.finnbusse.betternotes.feature.editor.graph.GraphShelf
import de.finnbusse.betternotes.feature.editor.graph.OpenGraph
import de.finnbusse.betternotes.feature.editor.graph.PenNear
import de.finnbusse.betternotes.feature.editor.graph.SystemKeyboard
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * The set square, the graph and making room, as [EditorScaffold] knows them: what its menus offer of
 * them on the active canvas, and which canvas has the formula keyboard. What it offers is null where
 * there is nothing to offer: beside a stand-in for the canvas, or because nothing lies below that could
 * make room.
 */
@Stable
internal class PageTools(
    private val canvas: CanvasEditorController?,
    private val panes: List<SplitPane>,
    private val chrome: EditorChromeState,
    private val scope: CoroutineScope,
    /** Where a graph is being built; its keyboard stays while somebody writes in the other pane. */
    val graphing: CanvasEditorController?,
) {
    /** What the switch in the [menu] says: a set square that is out of sight when that opens is not there, and the switch brings it. */
    @Composable
    fun isSetSquareOn(menu: Any): Boolean {
        val squares = canvas?.setSquare ?: return false
        val isElsewhere = remember(menu, squares.square) { squares.isElsewhere }
        return squares.isOn && !isElsewhere
    }

    /**
     * Lays the set square on the page or takes it away. [dock] is where the toolbar lies, in px of the canvas; the bar
     * of a recording is [depth] further down than it would be without one at the top.
     */
    fun setSquare(room: GraphRoom, depth: Dp, dock: () -> Rect): ((Boolean) -> Unit)? {
        val c = canvas ?: return null
        return { on ->
            if (on) chrome.onPageTool(c::selectTool)
            c.setSquare.set(on, listOf(room.pills.run { copy(bottom = bottom + depth.value * c.density) }, dock()))
        }
    }

    /**
     * Begins a graph. There is one keyboard: another pane loses its own graph. Whatever else asks for
     * something, a search, a text, a picture that is cropped, a selection, is over before it comes.
     */
    fun axes(room: GraphRoom): (() -> Unit)? {
        val c = canvas ?: return null
        return {
            chrome.popover = null
            chrome.findOpen = false
            for (pane in panes) {
                val other = pane.controller as? CanvasEditorController ?: continue
                if (other !== c) other.graphs.cancel()
                // what is pulled lies on the page before the keyboard comes over it
                other.knobs.drop()
                other.endEditing()
            }
            scope.launch {
                c.graphDesk.start(room.barBottom, room.isNarrow)
                // the toolbar goes for the keyboard: before that it does not change as well
                chrome.giveBackTool(c::selectTool)
            }
        }
    }

    /** The keyboard has come, also with a graph that was tapped or brought back: a search beside it is over. */
    fun opened() {
        chrome.findOpen = false
    }

    /** What the row for a graph in the selection does: all of it can be changed when the app still knows it, others only get further functions. */
    class GraphRow(val isKnown: Boolean, val onClick: () -> Unit)

    /** The row for the axes in the selection, as long as the [menu] that offers it [isOpen]; null when there are none. */
    @Composable
    fun rememberGraphRow(menu: Any, isOpen: Boolean, room: GraphRoom): GraphRow? {
        // some milliseconds, once for each menu that opens
        return remember(menu) {
            val desk = canvas?.takeIf { isOpen }?.graphDesk ?: return@remember null
            val graph = desk.finished.selected()
            val axes = if (graph == null) desk.drawnAxes() ?: return@remember null else null
            GraphRow(isKnown = graph != null) {
                chrome.popover = null
                if (graph != null) {
                    desk.finished.change(graph)
                } else {
                    for (pane in panes) (pane.controller as? CanvasEditorController)?.takeIf { it !== canvas }?.graphs?.cancel()
                    desk.add(axes!!, room.isNarrow)
                }
            }
        }
    }

    /** Makes room where [MakeRoom.look] has looked. */
    fun makeRoom(): (() -> Unit)? {
        val room = canvas?.makeRoom?.takeIf { it.canOpen } ?: return null
        return {
            chrome.popover = null
            room.open()
        }
    }

    /**
     * A [tool] in the toolbar was tapped. The options of the lasso have a row for making room too:
     * whoever draws with the finger has no menu of a long press. They open when it is known whether
     * the row is there, and where the toolbar has everything else only if it is.
     */
    fun onToolTap(tool: Tool, active: Tool, select: (Tool) -> Unit) {
        val room = canvas?.makeRoom
        if (tool != Tool.LASSO || active != tool || room == null || chrome.popover is ChromePopover.ToolOptions) return chrome.onToolTapped(tool, active, select)
        room.look()
        scope.launch {
            val hasRow = room.looked()
            if (chrome.popover == null && canvas.tools.active == tool) chrome.onToolTapped(tool, active, select, hasMore = hasRow)
        }
    }

    /**
     * What a graph leaves of the canvas it is on, or would be on.
     *
     * @param window its whole size in px, with the [insets] of the system bars
     * @param margin around the pills at the top
     * @param bar what the bar of a recording takes below them, with the gap above it; 0 without one
     */
    @Composable
    fun rememberRoom(window: IntSize, insets: PaddingValues, panel: PagePanelLayout, margin: Dp, bar: Dp, keyboard: FormulaKeyboardState): GraphRoom {
        val density = LocalDensity.current
        val direction = LocalLayoutDirection.current
        val low by rememberUpdatedState(bar)
        val on = graphing ?: canvas
        val pane = panes.firstOrNull { it.controller === on } ?: panes[0]
        return remember(window, insets, panel, margin, density, direction, on, pane, keyboard) {
            with(density) {
                GraphRoom(
                    isNarrow = window.width.toDp() < CompactWidth || window.height.toDp() < LowWindow, density,
                    window = { window },
                    canvas = { pane.bounds?.toRect() ?: window.toIntRect().toRect() },
                    sides = {
                        val space = panel.targetSpace
                        val left = insets.calculateLeftPadding(direction) + if (direction == LayoutDirection.Rtl) space else 0.dp
                        val right = insets.calculateRightPadding(direction) + if (direction == LayoutDirection.Ltr) space else 0.dp
                        left.toPx() to right.toPx()
                    },
                    low = { insets.calculateBottomPadding().toPx() },
                    bars = {
                        val top = insets.calculateTopPadding() + margin
                        top.toPx()..(top + ChromeDefaults.PillHeight + low).toPx()
                    },
                    tabs = { listOf(chrome.tabsBounds, chrome.actionsBounds) },
                    bar = { if (low > 0.dp) IntSize(chrome.audioWidth, (low - ChromeDefaults.Gap).roundToPx()) else IntSize.Zero },
                    keyboard = { IntSize(keyboard.covers.getRight(density, direction), keyboard.covers.getBottom(density)) },
                    isUp = { keyboard.isUp },
                    pageWidth = { on?.graphs?.pageId?.let(on::slot)?.takeIf { !it.infinite }?.clipW ?: 0f },
                )
            }
        }
    }
}

@Composable
internal fun rememberPageTools(controller: EditorController, panes: List<SplitPane>, chrome: EditorChromeState, scope: CoroutineScope): PageTools {
    val graphing by remember(panes) {
        derivedStateOf { panes.firstNotNullOfOrNull { pane -> (pane.controller as? CanvasEditorController)?.takeIf { it.graphs.session != null } } }
    }
    return remember(controller, panes, chrome, scope, graphing) {
        PageTools(controller as? CanvasEditorController, panes, chrome, scope, graphing)
    }
}

/** Where the long press of [event] was, making room looks what lies below; null when it was on the selection. */
internal fun EditorController.roomBelow(event: EditorEvent.ContextMenu): MakeRoom? =
    (this as? CanvasEditorController)?.makeRoom?.takeIf { !event.onSelection }?.also { it.look(event.position.x, event.position.y) }

/** The line of making room that lies on this pane, if there is one. */
internal val SplitPane.openRoom: MakeRoom? get() = (controller as? CanvasEditorController)?.makeRoom?.takeIf { it.isOpen }

/**
 * The formula keyboard of the editor with what follows from it on the canvases of [panes]. While it is
 * there no slider of a finished graph can be pulled, and while a key is held nothing on the page.
 *
 * @param activate the notebook on that side is the one somebody works on: they type there
 * @param isCovered something was opened above it, and Back belongs to that
 */
@Composable
internal fun FormulasOf(
    tools: PageTools, panes: List<SplitPane>, keyboard: FormulaKeyboardState, room: GraphRoom,
    activate: (SplitSide) -> Unit, rejectsPalms: () -> Boolean, isCovered: Boolean,
) {
    val open = tools.graphing
    SideEffect {
        for (pane in panes) {
            val canvas = pane.controller as? CanvasEditorController ?: continue
            canvas.knobs.isBlocked = { keyboard.isPressed || open != null }
            canvas.graphs.isBlocked = { keyboard.isPressed }
        }
    }
    if (open != null) key(open) {
        GraphOnCanvas(open.graphDesk, open.graphs.session, room)
        LaunchedEffect(Unit) { tools.opened() }
    }
    val last = rememberLastNonNull(open) ?: return
    FormulaKeyboard(
        session = open?.graphs?.session,
        onDone = { last.graphs.insert() },
        onCancel = { last.graphs.cancel() },
        state = keyboard,
        curve = SystemKeyboard.curve,
        pen = { penAt(last.stylus) },
        rejectsPalms = rejectsPalms,
        takesBack = !isCovered,
    )
    val activateNow by rememberUpdatedState(activate)
    LaunchedEffect(open, panes) {
        val side = panes.firstOrNull { it.controller === open }?.side ?: return@LaunchedEffect
        snapshotFlow { keyboard.isPressed }.collect { if (it) activateNow(side) }
    }
}

private fun penAt(stylus: StylusPresence): PenNear {
    val now = SystemClock.uptimeMillis()
    return if (stylus.isOnGlass(now)) PenNear.WRITES else if (stylus.isHovering(now)) PenNear.HOVERS else PenNear.AWAY
}

/** What is said about a graph that is not on its page any more; looked up while composing. */
internal class GraphWords(private val discarded: String, private val changeDiscarded: String, val undo: String) {
    /** [isChange]: only what was done to a finished graph is gone. */
    fun of(isChange: Boolean): String = if (isChange) changeDiscarded else discarded
}

/** The graphs that were thrown away on [controller] and can still be had again. Main thread. */
internal class DiscardedGraphs(private val controller: EditorController) {
    private val offered = ArrayList<OpenGraph>()

    /** Says that [graph] was thrown away and brings it back when asked to: this one, whatever was begun and thrown away since. */
    suspend fun offer(graph: OpenGraph, chrome: EditorChromeState, snackbar: SnackbarHostState, words: GraphWords) {
        val canvas = controller as? CanvasEditorController ?: return
        offered += graph
        val isWanted = snackbar.offer(words.of(isChange = graph.ink != null), words.undo)
        // not when the notebook goes meanwhile: then it is still to be had
        offered -= graph
        if (!isWanted) return
        canvas.stopReading(chrome)
        canvas.graphDesk.finished.bringBack(graph)
    }

    /** The notebook goes. Whatever had not its time yet is offered from the [shelf]. */
    fun leave(shelf: GraphShelf) {
        val canvas = controller as? CanvasEditorController ?: return
        for (graph in offered) shelf.leave(canvas.graphDesk, graph)
    }
}

/**
 * What is said the first time a scribble has erased something. It can be taken back from here as long as it
 * is the latest step there is; whoever writes on may still read the rest.
 */
private class ScratchedMessage(override val message: String, private val undo: String) : SnackbarVisuals {
    var isLatest by mutableStateOf(true)
    override val actionLabel: String? get() = undo.takeIf { isLatest }
    override val withDismissAction get() = false
    override val duration get() = SnackbarDuration.Long
}

/** Says that ink on [controller] was scribbled through and erased, and takes that back when asked to. It was the step [step]. */
internal suspend fun offerScratchedBack(controller: EditorController, snackbar: SnackbarHostState, words: String, undo: String, step: Int) {
    val history = (controller as? CanvasEditorController)?.history ?: return
    val message = ScratchedMessage(words, undo)
    val look = { message.isLatest = history.next(undo = true)?.number == step }
    look()
    history.listeners += look
    try {
        if (snackbar.showSnackbar(message) == SnackbarResult.ActionPerformed && message.isLatest) controller.undo()
    } finally {
        history.listeners -= look
    }
}

/** A graph is wanted back, perhaps one that was thrown away for reading: that is over then. */
private fun CanvasEditorController.stopReading(chrome: EditorChromeState) {
    chrome.toolBeforeReading?.let { previous ->
        chrome.toolBeforeReading = null
        selectTool(previous)
    }
    readOnly = false
}

/**
 * A graph whose notebook was left, while it was built or just after it was thrown away, is offered there where one is now, and
 * comes back with it when it is wanted. One that was open when the system ended the app is there again without a word.
 *
 * @param show opens the notebook of it
 */
@Composable
internal fun BringBackGraphs(
    tools: PageTools, panes: List<SplitPane>, chrome: EditorChromeState, shelf: GraphShelf, snackbar: SnackbarHostState, words: GraphWords, show: (docId: String) -> Unit,
) {
    val graphing by rememberUpdatedState(tools.graphing)
    val showNow by rememberUpdatedState(show)
    DisposableEffect(shelf) {
        shelf.open = { graphing?.graphDesk?.kept() }
        onDispose { shelf.open = { null } }
    }
    val wanted = shelf.wanted
    LaunchedEffect(wanted, panes) {
        if (wanted == null) return@LaunchedEffect
        val canvas = panes.firstNotNullOfOrNull { pane -> (pane.controller as? CanvasEditorController)?.takeIf { pane.docId == wanted.docId } } ?: return@LaunchedEffect
        canvas.stopReading(chrome)
        val isBack = canvas.graphDesk.finished.resume(wanted.text)
        if (!isBack) canvas.message(R.string.editor_action_failed)
        shelf.settle(isBack)
    }
    val left = shelf.offer(panes.map { it.docId })
    LaunchedEffect(left) {
        if (left == null) return@LaunchedEffect
        if (!shelf.whileOffered(left) { snackbar.offer(words.of(left.isChange), words.undo) }) return@LaunchedEffect shelf.forget(left)
        shelf.want(left)
        showNow(left.docId)
    }
}
