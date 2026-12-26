package de.finnbusse.betternotes.feature.editor

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.core.model.ToolbarAnchor
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.MakeRoom
import de.finnbusse.betternotes.feature.editor.chrome.ChromeDefaults
import de.finnbusse.betternotes.feature.editor.chrome.ChromePopover
import de.finnbusse.betternotes.feature.editor.chrome.EditorChromeState
import de.finnbusse.betternotes.feature.editor.chrome.rememberLastNonNull
import de.finnbusse.betternotes.feature.editor.graph.GraphCardPlace
import de.finnbusse.betternotes.feature.editor.graph.GraphCardState
import de.finnbusse.betternotes.feature.editor.graph.GraphOnCanvas
import de.finnbusse.betternotes.feature.editor.graph.GraphRoom
import de.finnbusse.betternotes.feature.editor.graph.rememberGraphCard
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * The set square, the graph and making room, as [EditorScaffold] knows them: what its menus offer of
 * them on the active canvas, and the card of a graph. What it offers is null where there is nothing
 * to offer: beside a stand-in for the canvas, or because nothing lies below that could make room.
 */
@Stable
internal class PageTools(
    private val canvas: CanvasEditorController?,
    private val panes: List<SplitPane>,
    private val chrome: EditorChromeState,
    private val scope: CoroutineScope,
    /** Where a graph is being built; its card stays while somebody writes in the other pane. */
    val graphing: CanvasEditorController?,
    val card: GraphCardState?,
) {
    /** What the switch in the [menu] says: a set square that is out of sight when that opens is not there, and the switch brings it. */
    @Composable
    fun isSetSquareOn(menu: Any): Boolean {
        val squares = canvas?.setSquare ?: return false
        val isElsewhere = remember(menu, squares.square) { squares.isElsewhere }
        return squares.isOn && !isElsewhere
    }

    /** Lays the set square on the page or takes it away. */
    fun setSquare(layout: GraphLayout): ((Boolean) -> Unit)? {
        val c = canvas ?: return null
        return { on ->
            if (on) chrome.onPageTool(c::selectTool)
            c.setSquare.set(on, layout.taken())
        }
    }

    /** Begins a graph. There is one card at a time: another pane loses its own. */
    fun axes(layout: GraphLayout): (() -> Unit)? {
        val c = canvas ?: return null
        return {
            chrome.onPageTool(c::selectTool)
            for (pane in panes) (pane.controller as? CanvasEditorController)?.takeIf { it !== c }?.graphs?.cancel()
            scope.launch { c.graphDesk.start(layout.room.taken(1), layout.room.isPhone) }
        }
    }

    /** What the row for a graph in the selection does: all of it can be changed when the app still knows it, others only get further functions. */
    class GraphRow(val isKnown: Boolean, val onClick: () -> Unit)

    /** The row for the axes in the selection, as long as the [menu] that offers it [isOpen]; null when there are none. */
    @Composable
    fun rememberGraphRow(menu: Any, isOpen: Boolean, layout: GraphLayout): GraphRow? {
        // some milliseconds, once for each menu that opens
        return remember(menu) {
            val desk = canvas?.takeIf { isOpen }?.graphDesk ?: return@remember null
            val graph = desk.finished.selected()
            val axes = if (graph == null) desk.drawnAxes() ?: return@remember null else null
            GraphRow(isKnown = graph != null) {
                chrome.popover = null
                if (graph != null) desk.finished.change(graph) else desk.add(axes!!, layout.room.isPhone)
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

    /** A key of a keyboard, before the shortcuts are asked; true when the card has used it. */
    fun onKey(event: KeyEvent): Boolean {
        val graphs = graphing?.graphs ?: return false
        return card?.onKey(event, onInsert = { graphs.insert() }, onCancel = graphs::cancel) ?: false
    }

    /**
     * @param window its whole size, with the [insets] of the system bars
     * @param panel the room of the panel with the pages, once it is there
     * @param bars height of the pills at the top, with the gaps around them and with a toolbar there
     * @param dock room a toolbar at the bottom takes, with its gap; 0 without one
     * @param origin of the window in the root, in px
     * @param startOf where the canvas of a pane begins in the root, in px
     */
    @Composable
    fun rememberLayout(
        window: DpSize, insets: PaddingValues, panel: Dp, compact: Boolean, anchor: ToolbarAnchor, bars: Dp, dock: Dp,
        origin: Offset, startOf: (SplitPane) -> Offset,
    ): GraphLayout {
        val density = LocalDensity.current
        val direction = LocalLayoutDirection.current
        val top = insets.calculateTopPadding()
        val area = DpSize(
            window.width - insets.calculateStartPadding(direction) - insets.calculateEndPadding(direction) - panel,
            window.height - top - insets.calculateBottomPadding(),
        )
        val low = window.height < GraphCardPlace.LowWindow
        val place = GraphCardPlace.of(area, compact, low, anchor, top = bars, dock = dock)
        val left = insets.calculateLeftPadding(direction) + if (direction == LayoutDirection.Rtl) panel else 0.dp
        // The canvas of the pane the graph is in, or would be. Where it begins is not read here: the divider
        // of two notebooks moves it with every step, and nothing is to be composed for that.
        val pane = panes.firstOrNull { it.controller === (graphing ?: canvas) } ?: panes[0]
        val whereIs by rememberUpdatedState(startOf)
        val room = remember(place, area, left, top, bars, compact, low, density, origin, pane) {
            with(density) {
                val free = Rect(Offset(left.toPx(), top.toPx()), area.toSize()).translate(origin)
                GraphRoom(place, free, isPhone = compact, density, start = { whereIs(pane) }) {
                    val pills = Rect(free.left, 0f, free.right, free.top + (bars - ChromeDefaults.Gap).toPx())
                    if (compact || low) listOf(pills) else listOf(pills, chrome.dockBounds)
                }
            }
        }
        val lines by remember(card) { derivedStateOf { card?.session?.lines?.size ?: 0 } }
        return remember(room, lines, card != null, low) { GraphLayout(room, lines, card != null, low) }
    }
}

@Composable
internal fun rememberPageTools(controller: EditorController, panes: List<SplitPane>, chrome: EditorChromeState, scope: CoroutineScope): PageTools {
    val graphing by remember(panes) {
        derivedStateOf { panes.firstNotNullOfOrNull { pane -> (pane.controller as? CanvasEditorController)?.takeIf { it.graphs.session != null } } }
    }
    val card = rememberGraphCard(graphing?.graphs)
    return remember(controller, panes, chrome, scope, graphing, card) {
        PageTools(controller as? CanvasEditorController, panes, chrome, scope, graphing, card)
    }
}

/** Where the card of a graph lies in the window, and what makes way for it while it is there. */
@Stable
internal class GraphLayout(val room: GraphRoom, private val lines: Int, isShown: Boolean, isLow: Boolean) {
    /** It lies where the toolbar and the number of the page are at the bottom. */
    val coversDock: Boolean = isShown && (room.isPhone || isLow)

    /** The window is so low that it reaches up to the actions in the corner. */
    val coversActions: Boolean = isShown && isLow

    /** On a phone the page ends above it: this is the way from the bottom edge up to there. */
    val pageEnd: Dp? = if (isShown && room.isPhone && !isLow) room.place.bottom + room.place.heightOf(lines) + ChromeDefaults.Gap else null

    /** What covers the canvas now. */
    fun taken(): List<Rect> = room.taken(lines)
}

/**
 * The card of a graph, above the toolbar or in its place; for the box that holds the chrome. It is to
 * be asked before what lies below it when Back is pressed.
 */
@Composable
internal fun BoxScope.GraphCardOf(tools: PageTools, layout: GraphLayout) {
    val canvas = rememberLastNonNull(tools.graphing) ?: return
    key(canvas) { GraphOnCanvas(canvas.graphDesk, tools.card, layout.room) }
}

/** Where the long press of [event] was, making room looks what lies below; null when it was on the selection. */
internal fun EditorController.roomBelow(event: EditorEvent.ContextMenu): MakeRoom? =
    (this as? CanvasEditorController)?.makeRoom?.takeIf { !event.onSelection }?.also { it.look(event.position.x, event.position.y) }

/** Says that the graph on [controller] was thrown away and brings it back when asked to. */
internal suspend fun offerDiscardedGraph(controller: EditorController, chrome: EditorChromeState, snackbar: SnackbarHostState, text: String, undo: String) {
    val graphs = (controller as? CanvasEditorController)?.graphs ?: return
    if (snackbar.showSnackbar(text, undo, duration = SnackbarDuration.Short) != SnackbarResult.ActionPerformed) return graphs.forget()
    // thrown away by reading, perhaps: that is over then
    chrome.toolBeforeReading?.let { previous ->
        chrome.toolBeforeReading = null
        controller.selectTool(previous)
        controller.readOnly = false
    }
    graphs.bringBack()
}
