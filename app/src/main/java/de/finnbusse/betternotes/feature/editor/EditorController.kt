package de.finnbusse.betternotes.feature.editor

import android.graphics.Bitmap
import android.graphics.RectF
import android.net.Uri
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.engine.EnginePage
import de.finnbusse.betternotes.core.model.TextFont
import de.finnbusse.betternotes.core.model.TextPayload
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.core.model.ToolState
import de.finnbusse.betternotes.feature.editor.graph.OpenGraph
import de.finnbusse.betternotes.feature.editor.render.InkContrast
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield

/** Whether the ink and text of a selection adapts to what lies under it (`InkContrast`). */
enum class InkAdaption {
    /** Neutral ink or text that is shown readable everywhere; also when only a part of it is. */
    AUTOMATIC,

    /** All of it is shown exactly in its stored colours. */
    EXACT,

    /** Nothing in the selection ever adapts: coloured ink, highlighter, images. */
    NONE,
}

/** The current selection as the chrome needs it. All geometry is px relative to the canvas composable. */
data class SelectionInfo(
    val pageId: String,
    val count: Int,
    /** Bit mask of `NativeEngine.KIND_*` contained in the selection. */
    val kinds: Int,
    /** Axis aligned bounds on screen; follows panning and zooming. While it is [transforming] they are what they were before. */
    val bounds: Rect,
    /** True while the user drags, scales or rotates the selection; contextual UI should hide. */
    val transforming: Boolean = false,
    /** Element id when exactly one image / one text box is selected, else 0. */
    val singleImageId: Long = 0,
    val singleTextId: Long = 0,
    /**
     * Common colour (ARGB) of the selected strokes; null when no stroke is selected or their colours
     * differ. For a selection of text boxes only, their common text colour.
     */
    val strokeColor: Int? = null,
    /** Mean nominal width (pt) of the selected strokes; 0 when no stroke is selected. */
    val strokeWidth: Float = 0f,
    val adaption: InkAdaption = InkAdaption.NONE,
)

/** Formatting at the cursor/selection of the text box being edited. */
data class TextEditInfo(
    val pageId: String,
    val elementId: Long,
    /** Bounds of the text box on screen (px, canvas relative). */
    val bounds: Rect,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val strike: Boolean = false,
    val color: Int = 0xFF1F1F1F.toInt(),
    val fontSize: Float = 14f,
    val font: TextFont = TextFont.SANS,
    /** 0 = start, 1 = centre, 2 = end. */
    val align: Int = 0,
    /** 0 = none, 1 = bullet, 2 = numbered, 3/4 = check box. */
    val list: Int = 0,
    /** Sticky note fill, 0 = none. */
    val background: Int = 0,
    /** Text highlight (ARGB) at the cursor/selection; null = none or mixed. */
    val highlight: Int? = null,
    /** True when the text being edited is page text (flows across pages; no sticky-note fill). */
    val pageText: Boolean = false,
    /** Whether the whole text adapts to what lies under it; NONE when all of it is coloured. */
    val adaption: InkAdaption = InkAdaption.AUTOMATIC,
)

/** A formatting command for the text box being edited (applies to the selection or the typing style). */
sealed interface TextFormat {
    data object ToggleBold : TextFormat
    data object ToggleItalic : TextFormat
    data object ToggleUnderline : TextFormat
    data object ToggleStrike : TextFormat
    data class Color(val argb: Int) : TextFormat
    data class Size(val pt: Float) : TextFormat
    data class Font(val font: TextFont) : TextFormat
    data class Align(val align: Int) : TextFormat
    data class ListStyle(val list: Int) : TextFormat
    data class Highlight(val argb: Int?) : TextFormat
    data class Background(val argb: Int) : TextFormat

    /** Whether the whole text (page text: on all its pages) adapts to what lies under it. */
    data class Adapt(val adapts: Boolean) : TextFormat
}

/** Time window of an audio recording being replayed; elements after [cursorMs] are dimmed. */
data class ReplayRange(val startMs: Long, val endMs: Long, val cursorMs: Long)

/** One-shot messages from the canvas to its host. */
sealed interface EditorEvent {
    /** A hyperlink was tapped. */
    data class OpenUri(val uri: String) : EditorEvent

    /** Show a transient message (snackbar), with a way to [show] what it is about if there is one. */
    data class Message(val text: String, val show: (() -> Unit)? = null) : EditorEvent

    /** [graph] was thrown away, in which something had been done; of a finished one only that: it can still be brought back. */
    class GraphDiscarded internal constructor(internal val graph: OpenGraph) : EditorEvent

    /** Long press with a finger on the canvas: offer paste / insert at [position] (px, canvas relative). */
    data class ContextMenu(val position: Offset, val onSelection: Boolean) : EditorEvent

    /** During audio replay an element was tapped; seek the recording to [timeMs] (epoch ms). */
    data class ReplaySeek(val timeMs: Long) : EditorEvent

    /** For the first time ink was scribbled through and is gone, with the step [step] of the document. */
    data class ScratchedOut(val step: Int) : EditorEvent

    /** A stylus was used for the first time in this session. */
    data object StylusDetected : EditorEvent
}

/**
 * Contract between the canvas (`feature/editor/canvas`, which owns the engine pages, input and
 * rendering) and the editor chrome (`feature/editor/chrome`: toolbars, sheets, dialogs).
 *
 * This base class is a functional in-memory implementation of all *state* (tools, flags) with
 * no-op document behaviour, so chrome UI can be previewed and screenshot-tested without the
 * engine. The real implementation is `CanvasEditorController`, created by
 * `rememberEditorController`.
 *
 * All members are main-thread only.
 */
open class EditorController {

    // ------------------------------------------------------------------ document / view

    protected val mutableDocument = MutableStateFlow<DocumentEntity?>(null)
    open val document: StateFlow<DocumentEntity?> get() = mutableDocument

    protected val mutablePages = MutableStateFlow<List<PageEntity>>(emptyList())
    open val pages: StateFlow<List<PageEntity>> get() = mutablePages

    protected val mutableCurrentPage = MutableStateFlow(0)

    /** Index of the page occupying the centre of the viewport (0 for whiteboards). */
    open val currentPageIndex: StateFlow<Int> get() = mutableCurrentPage

    protected val mutableZoom = MutableStateFlow(1f)

    /** Zoom relative to "page fits the viewport width" (1.0 = 100 %). */
    open val zoom: StateFlow<Float> get() = mutableZoom

    protected val mutableIsDrawing = MutableStateFlow(false)

    /** True while a stroke/erase/lasso gesture is in progress; chrome fades secondary UI. */
    open val isDrawing: StateFlow<Boolean> get() = mutableIsDrawing

    /** The page the latest gesture of [isDrawing] is or was on. */
    open val drawnPageId: String? get() = null

    open fun scrollToPage(index: Int, animate: Boolean = true) {
        mutableCurrentPage.value = index.coerceIn(0, (pages.value.size - 1).coerceAtLeast(0))
    }

    /**
     * Scrolls to the page with [pageId] once it is part of [pages]. A page that was just inserted
     * reaches the controller asynchronously (after the database transaction commits), so scrolling
     * by index right after the insert would target the old layout. Gives up after [timeoutMs].
     * Returns true when the page was found.
     */
    open suspend fun scrollToPageId(pageId: String, animate: Boolean = true, timeoutMs: Long = 5_000): Boolean {
        val list = withTimeoutOrNull(timeoutMs) { pages.first { list -> list.any { it.id == pageId } } } ?: return false
        // The implementation lays the new page out right after publishing the list; let that finish.
        yield()
        val index = pages.value.indexOfFirst { it.id == pageId }.takeIf { it >= 0 } ?: list.indexOfFirst { it.id == pageId }
        scrollToPage(index, animate)
        return true
    }

    open fun setZoom(zoom: Float, animate: Boolean = true) {
        mutableZoom.value = zoom
    }

    /** Fits the page width (paged documents) or all content (whiteboards) into the viewport. */
    open fun zoomToFit(animate: Boolean = true) {
        mutableZoom.value = 1f
    }

    /** Briefly highlights areas of a page (search hits); rects are page coordinates in pt. */
    open fun flashRegions(pageId: String, regions: List<RectF>) = Unit

    /**
     * The user gives up on a damaged page that cannot be read (`PageHealth.DAMAGED`) and starts
     * over on it: its files are set aside (kept) and the page becomes an empty writable page.
     * Returns false when that is not possible (see `PageStore.resetDamagedPage`).
     */
    open suspend fun startOverOnDamagedPage(pageId: String): Boolean = false

    // ------------------------------------------------------------------ tools

    protected val mutableToolState = MutableStateFlow(ToolState())
    open val toolState: StateFlow<ToolState> get() = mutableToolState

    protected val mutableEffectiveTool = MutableStateFlow(Tool.PEN)

    /** Tool currently acting on input; differs from `toolState.active` while a stylus button overrides it. */
    open val effectiveTool: StateFlow<Tool> get() = mutableEffectiveTool

    /** Changes tool settings; the implementation persists them. */
    open fun updateTools(transform: (ToolState) -> ToolState) {
        mutableToolState.update(transform)
        mutableEffectiveTool.value = mutableToolState.value.active
    }

    fun selectTool(tool: Tool) = updateTools { it.copy(active = tool) }

    /**
     * The colour of what most of [page] shows under its ink: its paper, or for a PDF page white
     * or dark paper, whatever is printed on it. For previews of the pens.
     */
    open fun groundColor(page: PageEntity): Int = InkContrast.paperOf(page)

    /**
     * Read mode: the canvas only scrolls, zooms and follows links. Taps select nothing, double
     * taps do not open text for editing, there is no context menu, finger taps do not undo and
     * the stylus (also its button and eraser end) only pans.
     */
    open var readOnly: Boolean = false

    // ------------------------------------------------------------------ history

    protected val mutableCanUndo = MutableStateFlow(false)
    open val canUndo: StateFlow<Boolean> get() = mutableCanUndo

    protected val mutableCanRedo = MutableStateFlow(false)
    open val canRedo: StateFlow<Boolean> get() = mutableCanRedo

    open fun undo() = Unit
    open fun redo() = Unit

    /** The press at [timeMs] (uptime) closed a menu above the canvas: as a tap it does nothing else. */
    open fun onPressTaken(timeMs: Long) = Unit

    // ------------------------------------------------------------------ selection

    protected val mutableSelection = MutableStateFlow<SelectionInfo?>(null)
    open val selection: StateFlow<SelectionInfo?> get() = mutableSelection

    /** A measure stands beside the selection where its bar would come: that waits until it has been read. Snapshot state. */
    open val isSelectionMeasured: Boolean get() = false

    protected val mutableCanPaste = MutableStateFlow(false)
    open val canPaste: StateFlow<Boolean> get() = mutableCanPaste

    open fun clearSelection() {
        mutableSelection.value = null
    }

    open fun deleteSelection() = clearSelection()
    open fun duplicateSelection() = Unit
    open fun copySelection() {
        mutableCanPaste.value = selection.value != null
    }

    open fun cutSelection() {
        copySelection()
        deleteSelection()
    }

    /**
     * Cuts what is selected right now and returns a picture of it (longest side ≤ [maxSizePx])
     * for other apps, or null when none could be made. The content goes to the clipboard at once;
     * while the picture is being rendered the selection may change, but exactly the elements
     * that were selected at the call are removed.
     */
    open suspend fun cutSelectionWithPicture(maxSizePx: Int): Bitmap? {
        if (selection.value == null) return null
        copySelection()
        val picture = selectionBitmap(maxSizePx)
        deleteSelection()
        return picture
    }

    /** Pastes the clipboard at [position] (px, canvas relative) or at the viewport centre. */
    open fun paste(position: Offset? = null) = Unit

    /** Gives the selected ink and text the colour [argb]; ink set to exact colours stays exact. */
    open fun recolorSelection(argb: Int) = Unit

    /**
     * Switches whether the selected ink and text adapts to what lies under it ([SelectionInfo.adaption]).
     * A change of the notes: one undo step, saved with the page.
     */
    open fun setSelectionAdapts(adapts: Boolean) = Unit
    /** Makes the selected ink [factor] times as thick; false when nothing changed because it is as thin or as thick as ink can be. */
    open fun scaleSelectionStrokeWidth(factor: Float): Boolean = false
    open fun reorderSelection(toFront: Boolean) = Unit
    open fun selectAllOnCurrentPage() = Unit

    /** Renders the selection (ink, images, text) on a transparent background, longest side ≤ [maxSizePx]. */
    open suspend fun selectionBitmap(maxSizePx: Int = 1024): Bitmap? = null

    /** Engine page holding the selection, for handwriting recognition of the selected ink. */
    open fun selectionPage(): EnginePage? = null

    /** Replaces the selected ink by a text box containing [text] (handwriting → text). */
    open fun replaceSelectionWithText(text: String) = Unit

    /**
     * Handwriting → text: replaces what is selected at the call by the text [recognize] reads from
     * it, false when it finds none. [recognize] gets the page while that selection is the engine's
     * and must read the ink before it suspends. Exactly that ink is replaced even if the selection
     * changes while the recogniser works; a selection made meanwhile stays.
     */
    open suspend fun convertSelectionToText(recognize: suspend (EnginePage) -> String?): Boolean {
        val page = selectionPage() ?: return false
        val text = recognize(page)
        if (text.isNullOrBlank()) return false
        replaceSelectionWithText(text)
        return true
    }

    // ------------------------------------------------------------------ insert

    /** Imports the image into the document's assets and places it in the viewport centre, selected. */
    open fun insertImage(uri: Uri) = insertImage(uri, null)

    /** Like [insertImage], centred on [position] (px, canvas relative; e.g. where a long press opened the context menu) when given. */
    open fun insertImage(uri: Uri, position: Offset?) = Unit

    /** Places a built-in sticker (`"sticker:<id>"`) or a user sticker file (absolute path) in the viewport centre. */
    open fun insertSticker(assetOrPath: String) = Unit

    /** Adds a text box in the viewport centre (or at [position]) and starts editing it. */
    open fun insertText(payload: TextPayload = TextPayload(), position: Offset? = null) = Unit

    // ------------------------------------------------------------------ text editing

    protected val mutableTextEdit = MutableStateFlow<TextEditInfo?>(null)

    /** Non-null while a text box is being edited. */
    open val textEdit: StateFlow<TextEditInfo?> get() = mutableTextEdit

    open fun applyTextFormat(format: TextFormat) = Unit
    open fun finishTextEditing() {
        mutableTextEdit.value = null
    }

    // ------------------------------------------------------------------ page text

    protected val mutableHasPageText = MutableStateFlow(false)

    /** True when the page in the viewport centre has page text. */
    open val hasPageText: StateFlow<Boolean> get() = mutableHasPageText

    /**
     * Page text ("type a whole page"): starts editing the page text of the page in the viewport
     * centre, creating it when the page has none (inside the page margins, on the ruling of ruled
     * paper), or continues it at its end. Text that no longer fits flows on to the next page;
     * pages are inserted as needed. While it is edited, [textEdit] reports `pageText = true`.
     */
    open fun startPageText() = Unit

    /** Removes the page text of the page in the viewport centre (with its continuation on following pages); undoable. */
    open fun removePageText() = Unit

    // ------------------------------------------------------------------ image cropping

    protected val mutableCropping = MutableStateFlow(false)

    /** True while the selected image shows crop handles. */
    open val cropping: StateFlow<Boolean> get() = mutableCropping

    open fun startCrop() {
        mutableCropping.value = selection.value?.singleImageId != 0L && selection.value != null
    }

    open fun finishCrop(apply: Boolean) {
        mutableCropping.value = false
    }

    // ------------------------------------------------------------------ audio replay

    /** Dims ink written after the replay cursor; null switches replay off. */
    open fun setReplay(range: ReplayRange?) = Unit

    // ------------------------------------------------------------------ events / lifecycle

    protected val mutableEvents = MutableSharedFlow<EditorEvent>(extraBufferCapacity = 16)
    open val events: SharedFlow<EditorEvent> get() = mutableEvents

    /**
     * Called by the canvas once per gesture that is really meant for it: the pen goes down, or a
     * finger became a tap, long press, stroke or pan (never where it only touched, and never for a
     * palm or the hand that holds the pen), before the gesture is acted on (no allocation; main
     * thread). The split view uses it to make the pane used last the active one without
     * swallowing the input.
     */
    var onEngaged: (() -> Unit)? = null

    /** Writes pending changes to disk (called when the editor stops). */
    open suspend fun flush() = Unit
}
