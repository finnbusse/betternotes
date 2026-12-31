package de.finnbusse.betternotes.feature.editor.chrome

import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.editor.SplitSide
import de.finnbusse.betternotes.feature.editor.graph.GraphShelf

/** Anchored popovers of the editor; at most one is open. */
internal sealed interface ChromePopover {
    /** Options of the active tool; [editColor] opens straight into the colour picker for that palette index. */
    data class ToolOptions(val tool: Tool, val editColor: Int? = null) : ChromePopover

    /** The "+" menu. */
    data object Insert : ChromePopover

    /** Long-press menu on the canvas at [position] (root px); [canvasPosition] is canvas relative. */
    data class Context(val position: Offset, val canvasPosition: Offset, val onSelection: Boolean) : ChromePopover

    /** The overflow menu of the top-right pill. */
    data class Overflow(val anchor: Rect) : ChromePopover

    /** Long-press menu of a tab; [side] when its notebook lies in one of the two halves. */
    data class TabMenu(val docId: String, val anchor: Rect, val side: SplitSide? = null) : ChromePopover

    /** What can be done with the two halves, at the handle between them. [byKey]: the focus goes there. */
    data class Divider(val byKey: Boolean) : ChromePopover

    /** Remaining selection actions. */
    data class SelectionMore(val anchor: Rect) : ChromePopover

    /** A sub menu of the text format bar. */
    data class TextMenu(val kind: TextMenuKind, val anchor: Rect) : ChromePopover
}

internal enum class TextMenuKind { COLOR, HIGHLIGHT, LIST, FONT, NOTE }

/** Bottom sheets of the editor; at most one is open. */
internal sealed interface ChromeSheet {
    data object Pages : ChromeSheet
    data class Paper(val allPages: Boolean) : ChromeSheet
    data object Stickers : ChromeSheet

    /** [pageIds] = selection made in the page overview, null = let the user choose all/current. */
    data class Export(val pageIds: List<String>? = null) : ChromeSheet
    data object Recordings : ChromeSheet
    data object Documents : ChromeSheet

    /** Of the whiteboard; pages of a notebook have theirs in the page overview. */
    data object EarlierStates : ChromeSheet
}

/**
 * Hoisted UI state of the editor chrome: what is open, how the chrome is arranged, and where the
 * anchors of popovers currently are. Pure state, no document logic.
 */
@Stable
internal class EditorChromeState(private val layout: EditorLayoutState = EditorLayoutState()) {
    var popover by mutableStateOf<ChromePopover?>(null)
    var sheet by mutableStateOf<ChromeSheet?>(null)
    var findOpen by mutableStateOf(false)
    var focusMode by mutableStateOf(false)
    var toolbarCollapsed by layout::toolbarCollapsed

    /** The document whose name is being changed. */
    var renaming by mutableStateOf<String?>(null)
    var stylusHint by mutableStateOf(false)

    /** The page overview as a side panel (wide windows; narrow ones use [ChromeSheet.Pages]). */
    var pagePanelOpen by layout::pagePanelOpen

    /** Read mode: the tool that was active before it began (restored when it ends); null = not reading. */
    var toolBeforeReading by mutableStateOf<Tool?>(null)
    val readMode: Boolean get() = toolBeforeReading != null

    /** Goes a step back inside the page panel, where pages are being chosen or another view of it is open; null when there is none to go. */
    var pagesBack by mutableStateOf<(() -> Unit)?>(null)

    /** The stylus hint is shown at most once per editor session. */
    var stylusHintShown = false

    /**
     * The tool that comes back when the shapes tool was only chosen for what stands above its shapes;
     * null once a shape was drawn.
     */
    private var beforeShapes: Tool? = null

    /** The pen is on the page: what is chosen now is meant. */
    fun onStroke() {
        popover = null
        beforeShapes = null
    }

    /** Something was laid on the page from the options of the shapes tool: they close, and the hand has its pen again. */
    fun onPageTool(select: (Tool) -> Unit) {
        popover = null
        giveBackTool(select)
    }

    /** The shapes tool was only chosen for what stands above its shapes: the hand has the tool it had before. */
    fun giveBackTool(select: (Tool) -> Unit) {
        beforeShapes?.let(select)
        beforeShapes = null
    }

    /** Bounds in root coordinates, reported by the toolbar. */
    var activeToolBounds by mutableStateOf(Rect.Zero)
    var insertBounds by mutableStateOf(Rect.Zero)
    var dockBounds by mutableStateOf(Rect.Zero)
    val insertInView = BringIntoViewRequester()

    /** The same of the two pills at the top; not observed. */
    var tabsBounds = Rect.Zero
    var actionsBounds = Rect.Zero

    /** How wide the bar of a recording is, in px; not observed either. */
    var audioWidth = 0

    /** The same of the handle between the halves. */
    var dividerBounds by mutableStateOf(Rect.Zero)

    /** All quick settings of the active tool are in sight in the toolbar (reported by it). */
    var fullStrip by mutableStateOf(false)

    /** Bounds of the open popover (not observed, only hit-tested). */
    var popoverBounds: Rect? = null

    /** The rectangle the open popover grows out of, in root coordinates. */
    fun anchorOf(popover: ChromePopover): Rect = when (popover) {
        is ChromePopover.ToolOptions -> activeToolBounds
        ChromePopover.Insert -> insertBounds
        is ChromePopover.Context -> Rect(popover.position, popover.position)
        is ChromePopover.Overflow -> popover.anchor
        is ChromePopover.TabMenu -> popover.anchor
        is ChromePopover.Divider -> dividerBounds
        is ChromePopover.SelectionMore -> popover.anchor
        is ChromePopover.TextMenu -> popover.anchor
    }

    /**
     * Called for every pointer press anywhere in the editor: presses outside close the popover.
     * Presses on the popover's own anchor are left to that button, which toggles it.
     *
     * @return whether this press closed one; a tap that does so does nothing else
     */
    fun onRootPress(position: Offset): Boolean {
        val open = popover ?: return false
        val insidePopover = popoverBounds?.contains(position) == true
        val insideDock = (open is ChromePopover.ToolOptions || open == ChromePopover.Insert) && dockBounds.contains(position)
        val onAnchor = open !is ChromePopover.Context && anchorOf(open).contains(position)
        if (insidePopover || insideDock || onAnchor) return false
        popover = null
        return true
    }

    /** Opens [next], or closes it when the same kind of popover is already open (button toggles). */
    fun toggle(next: ChromePopover) {
        popover = if (popover?.let { it::class } == next::class) null else next
    }

    /** A tool button was tapped: select it, or toggle its options when it already is active. They have [hasMore] than the settings of the tool. */
    fun onToolTapped(tool: Tool, active: Tool, select: (Tool) -> Unit, hasMore: Boolean = false) {
        if (tool != active) {
            popover = null
            beforeShapes = if (tool != Tool.SHAPE) null else if (active == Tool.HIGHLIGHTER) active else Tool.PEN
            select(tool)
        } else if (hasMore || tool.hasOptions(fullStrip)) {
            popover = if (popover is ChromePopover.ToolOptions) null else ChromePopover.ToolOptions(tool)
        }
    }

    fun toggleInsert() {
        popover = if (popover == ChromePopover.Insert) null else ChromePopover.Insert
    }

    /** Closes whatever asks about one notebook (menus, sheets, dialogs): another one becomes the active one. */
    fun closeQuestions() {
        popover = null
        sheet = null
        renaming = null
    }

    /** Closes the top-most transient UI; false when nothing was open. */
    fun dismissTransient(): Boolean = when {
        popover != null -> {
            popover = null
            true
        }
        findOpen -> {
            findOpen = false
            true
        }
        else -> false
    }
}

/**
 * How the editor is set up around the page. Every tab is an editor of its own; whoever keeps this
 * for all of them finds the page panel and a folded toolbar as they were left. The panel is kept
 * beyond that, in the settings.
 */
@Stable
class EditorLayoutState(pagePanelOpen: Boolean = false, toolbarCollapsed: Boolean = false) {
    var pagePanelOpen by mutableStateOf(pagePanelOpen)
    var toolbarCollapsed by mutableStateOf(toolbarCollapsed)

    /** The graphs that somebody was building when their notebook, the editor or the app was left. */
    internal val shelf = GraphShelf()

    /** The editor was left: next time it starts with its toolbar, and with the page panel if that is [pagePanelOpen]. */
    fun reset(pagePanelOpen: Boolean) {
        this.pagePanelOpen = pagePanelOpen
        toolbarCollapsed = false
        shelf.goAway()
    }

    companion object {
        val Saver: Saver<EditorLayoutState, Any> = listSaver(
            save = { listOf<Any>(it.pagePanelOpen, it.toolbarCollapsed) + it.shelf.saved() },
            restore = { EditorLayoutState(it[0] as Boolean, it[1] as Boolean).apply { shelf.restore(it.drop(2).filterIsInstance<String>()) } },
        )
    }
}

/**
 * Tools with settings in a popover (text formatting appears while editing instead). What the
 * lasso and the laser pointer have to offer is already there while [fullStrip].
 */
internal fun Tool.hasOptions(fullStrip: Boolean): Boolean = when (this) {
    Tool.PEN, Tool.HIGHLIGHTER, Tool.ERASER, Tool.SHAPE -> true
    Tool.LASSO, Tool.LASER -> !fullStrip
    Tool.TEXT, Tool.PAN -> false
}

@Composable
internal fun rememberEditorChromeState(layout: EditorLayoutState = remember { EditorLayoutState() }): EditorChromeState = remember(layout) { EditorChromeState(layout) }
