package de.finnbusse.betternotes.feature.editor

import android.graphics.RectF
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.data.IntegrityEvent
import de.finnbusse.betternotes.core.data.PageTransfer
import de.finnbusse.betternotes.core.data.PaperBefore
import de.finnbusse.betternotes.core.data.SearchRepository
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.ScrollMode
import de.finnbusse.betternotes.core.model.TextPayload
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.core.model.ToolbarAnchor
import de.finnbusse.betternotes.core.ui.SheetHost
import de.finnbusse.betternotes.core.ui.components.BnListGroup
import de.finnbusse.betternotes.core.ui.components.BnSnackbarHost
import de.finnbusse.betternotes.core.ui.components.CanvasCovers
import de.finnbusse.betternotes.core.ui.components.IntegrityNotices
import de.finnbusse.betternotes.core.ui.components.LocalCanvasCovers
import de.finnbusse.betternotes.core.ui.components.isAbout
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.audio.AudioBar
import de.finnbusse.betternotes.feature.audio.AudioError
import de.finnbusse.betternotes.feature.audio.AudioState
import de.finnbusse.betternotes.feature.audio.RecordingsSheet
import de.finnbusse.betternotes.feature.audio.barVisibleFor
import de.finnbusse.betternotes.feature.audio.withoutTicks
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.EditorCanvas
import de.finnbusse.betternotes.feature.editor.canvas.StylusPresence
import de.finnbusse.betternotes.feature.editor.canvas.rememberEditorController
import de.finnbusse.betternotes.feature.editor.chrome.ActionsPill
import de.finnbusse.betternotes.feature.editor.chrome.AnchoredPopover
import de.finnbusse.betternotes.feature.editor.chrome.CanvasContextMenu
import de.finnbusse.betternotes.feature.editor.chrome.ChromeDefaults
import de.finnbusse.betternotes.feature.editor.chrome.ChromePopover
import de.finnbusse.betternotes.feature.editor.chrome.ChromeSheet
import de.finnbusse.betternotes.feature.editor.chrome.CompactWidth
import de.finnbusse.betternotes.feature.editor.chrome.ContextBarLayout
import de.finnbusse.betternotes.feature.editor.chrome.ContextBarVisibility
import de.finnbusse.betternotes.feature.editor.chrome.CropBar
import de.finnbusse.betternotes.feature.editor.chrome.DocumentPill
import de.finnbusse.betternotes.feature.editor.chrome.EarlierStatesSheet
import de.finnbusse.betternotes.feature.editor.chrome.EditorChromeState
import de.finnbusse.betternotes.feature.editor.chrome.EditorLayoutState
import de.finnbusse.betternotes.feature.editor.chrome.EditorShortcut
import de.finnbusse.betternotes.feature.editor.chrome.ExportSheet
import de.finnbusse.betternotes.feature.editor.chrome.FindPanel
import de.finnbusse.betternotes.feature.editor.chrome.FloatingVisibility
import de.finnbusse.betternotes.feature.editor.chrome.FocusRestoreHandle
import de.finnbusse.betternotes.feature.editor.chrome.HandwritingModelDialog
import de.finnbusse.betternotes.feature.editor.chrome.InsertActions
import de.finnbusse.betternotes.feature.editor.chrome.InsertMenu
import de.finnbusse.betternotes.feature.editor.chrome.InsertTarget
import de.finnbusse.betternotes.feature.editor.chrome.MenuRow
import de.finnbusse.betternotes.feature.editor.chrome.NotebookPickerDialog
import de.finnbusse.betternotes.feature.editor.chrome.NoticePill
import de.finnbusse.betternotes.feature.editor.chrome.OverflowActions
import de.finnbusse.betternotes.feature.editor.chrome.OverflowMenu
import de.finnbusse.betternotes.feature.editor.chrome.PageActions
import de.finnbusse.betternotes.feature.editor.chrome.PageIndicator
import de.finnbusse.betternotes.feature.editor.chrome.PageOverviewPanel
import de.finnbusse.betternotes.feature.editor.chrome.PageOverviewSheet
import de.finnbusse.betternotes.feature.editor.chrome.PEN_HAS_RESTED_MS
import de.finnbusse.betternotes.feature.editor.chrome.PanelPadding
import de.finnbusse.betternotes.feature.editor.chrome.PaperSheet
import de.finnbusse.betternotes.feature.editor.chrome.PasteSource
import de.finnbusse.betternotes.feature.editor.chrome.PopoverMenu
import de.finnbusse.betternotes.feature.editor.chrome.PopoverSide
import de.finnbusse.betternotes.feature.editor.chrome.PopoverSlots
import de.finnbusse.betternotes.feature.editor.chrome.RenameDialog
import de.finnbusse.betternotes.feature.editor.chrome.SelectionActions
import de.finnbusse.betternotes.feature.editor.chrome.SelectionBar
import de.finnbusse.betternotes.feature.editor.chrome.SelectionMoreActions
import de.finnbusse.betternotes.feature.editor.chrome.SelectionMoreMenu
import de.finnbusse.betternotes.feature.editor.chrome.StickerSheet
import de.finnbusse.betternotes.feature.editor.chrome.SystemClipboard
import de.finnbusse.betternotes.feature.editor.chrome.TextFormatBar
import de.finnbusse.betternotes.feature.editor.chrome.TextMenu
import de.finnbusse.betternotes.feature.editor.chrome.ToolOptions
import de.finnbusse.betternotes.feature.editor.chrome.ToolPill
import de.finnbusse.betternotes.feature.editor.chrome.ToolbarActions
import de.finnbusse.betternotes.feature.editor.chrome.ToolbarDock
import de.finnbusse.betternotes.feature.editor.chrome.ToolbarDockState
import de.finnbusse.betternotes.feature.editor.chrome.UserStickers
import de.finnbusse.betternotes.feature.editor.chrome.emojiPayload
import de.finnbusse.betternotes.feature.editor.chrome.hasEarlierStates
import de.finnbusse.betternotes.feature.editor.chrome.isGone
import de.finnbusse.betternotes.feature.editor.chrome.isVertical
import de.finnbusse.betternotes.feature.editor.chrome.matchingRegions
import de.finnbusse.betternotes.feature.editor.chrome.offerTransferUndo
import de.finnbusse.betternotes.feature.editor.chrome.openLink
import de.finnbusse.betternotes.feature.editor.chrome.pagePanelShown
import de.finnbusse.betternotes.feature.editor.chrome.pasteSource
import de.finnbusse.betternotes.feature.editor.chrome.rememberChromeHaptics
import de.finnbusse.betternotes.feature.editor.chrome.rememberDockRoom
import de.finnbusse.betternotes.feature.editor.chrome.rememberEditorChromeState
import de.finnbusse.betternotes.feature.editor.chrome.rememberFloatingState
import de.finnbusse.betternotes.feature.editor.chrome.rememberInsertLaunchers
import de.finnbusse.betternotes.feature.editor.chrome.rememberLastNonNull
import de.finnbusse.betternotes.feature.editor.chrome.rememberPagePanelLayout
import de.finnbusse.betternotes.feature.editor.chrome.rememberPageRoom
import de.finnbusse.betternotes.feature.editor.chrome.rememberToolbarDockState
import de.finnbusse.betternotes.feature.editor.chrome.replaySeekTarget
import de.finnbusse.betternotes.feature.editor.chrome.shareBitmap
import de.finnbusse.betternotes.feature.editor.chrome.shortcutFor
import de.finnbusse.betternotes.feature.editor.chrome.show
import de.finnbusse.betternotes.feature.editor.chrome.stickyNotePayload
import de.finnbusse.betternotes.feature.editor.chrome.toolbarLayout
import de.finnbusse.betternotes.feature.editor.chrome.toolbarLength
import de.finnbusse.betternotes.feature.editor.graph.GraphCardPlace
import de.finnbusse.betternotes.feature.editor.graph.GraphOnCanvas
import de.finnbusse.betternotes.feature.editor.graph.GraphRoom
import de.finnbusse.betternotes.feature.editor.graph.rememberGraphCard
import de.finnbusse.betternotes.feature.handwriting.HwrModelStatus
import de.finnbusse.betternotes.feature.share.ShareArrivalNotices
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The editor for one document: canvas plus floating chrome.
 *
 * @param initialPageId page to show first (search hit), null = last viewed page
 * @param markedWords what was searched for: marked on that page once it is there
 * @param layout what stays the same from one tab to the next
 * @param onBack leave the editor (back to the library)
 * @param onSwitchDocument another tab was chosen; the host navigates to that document
 * @param onOpenInNewWindow open [docId] in a second window (multi-window)
 */
@Composable
fun EditorScreen(
    docId: String,
    initialPageId: String?,
    onBack: () -> Unit,
    onSwitchDocument: (docId: String) -> Unit,
    onOpenInNewWindow: (docId: String) -> Unit,
    modifier: Modifier = Modifier,
    split: SplitViewState = rememberSaveable(saver = SplitViewState.Saver) { SplitViewState() },
    markedWords: String? = null,
    layout: EditorLayoutState = rememberSaveable(saver = EditorLayoutState.Saver) { EditorLayoutState() },
) {
    val app = LocalAppContainer.current
    BoxWithConstraints(modifier.fillMaxSize()) {
        // Two documents side by side only on wide windows; on narrower ones the split waits.
        val wide = maxWidth >= SplitDefaults.MinWindowWidth
        // Narrower while the second pane was the active one: that notebook stays on screen, alone
        // (the split is kept and comes back on a wide window), with the controller it had beside
        // the other one: what was written there can still be undone.
        val aloneId = split.secondDocId?.takeIf { !wide && split.secondActive }
        val shownId = aloneId ?: docId
        // The page of a search hit is shown once, when its document first opens; a pane created
        // again later (another width, the other tab and back) returns to where the user was.
        var hitPageId by rememberSaveable(initialPageId) { mutableStateOf(initialPageId) }
        // One pen: a hand resting on one pane while the pen is at the other is known in both.
        val stylus = remember { StylusPresence() }
        val first = if (aloneId == null) key(docId) { rememberEditorController(docId, hitPageId, stylus) } else null
        LaunchedEffect(first) { if (first != null) hitPageId = null }
        // The words of the search hit light up once, when the page has come to rest.
        var wordsToMark by rememberSaveable(initialPageId, markedWords) { mutableStateOf(markedWords) }
        LaunchedEffect(first) {
            val words = wordsToMark ?: return@LaunchedEffect
            if (first == null || initialPageId == null) return@LaunchedEffect
            first.pages.first { pages -> pages.any { it.id == initialPageId } }
            delay(HIT_MARK_DELAY_MS)
            wordsToMark = null
            first.markWords(app.search, docId, initialPageId, words)
        }
        val secondId = split.secondDocId.takeIf { wide }
        val other = (secondId ?: aloneId)?.let { key(it) { rememberEditorController(it, stylus = stylus) } }
        val primary = first ?: other!!
        val second = other.takeIf { first != null }
        val secondActive = second != null && split.secondActive

        fun activate(toSecond: Boolean) {
            if (split.secondActive == toSecond) return
            // On a narrow window the one pane shows the active document; it is the one left.
            val leaving = (if (wide && !toSecond) second else primary) ?: return
            // Only the active pane has a selection or a text box being edited.
            if (leaving.textEdit.value != null) leaving.finishTextEditing()
            if (leaving.cropping.value) leaving.finishCrop(false)
            if (leaving.selection.value != null) leaving.clearSelection()
            split.secondActive = toSecond
        }
        // Input meant for the other pane (the pen, or a finger once it is a tap, long press, stroke
        // or pan; never a resting hand) makes it the active one; the canvas handles it right away,
        // so nothing is lost.
        DisposableEffect(primary, second) {
            if (second != null) {
                primary.onEngaged = { activate(false) }
                second.onEngaged = { activate(true) }
            }
            onDispose {
                primary.onEngaged = null
                second?.onEngaged = null
            }
        }

        // A widget asked for one of the two. On a narrow window the one pane shows it from then on,
        // and this runs once more with its controller.
        LaunchedEffect(split.wanted, primary, second) {
            val wanted = split.wanted ?: return@LaunchedEffect
            val second = wanted.docId == split.secondDocId
            activate(second)
            val pane = (if (second) other else first) ?: return@LaunchedEffect
            if (wanted.pageId != null) pane.scrollToPageId(wanted.pageId)
            split.wanted = null
        }

        val panes = remember(primary, second, docId, secondId) {
            if (second != null && secondId != null) listOf(SplitPane(docId, primary), SplitPane(secondId, second)) else null
        }
        val host = if (!wide) {
            null
        } else {
            SplitHost(
                state = split,
                panes = panes,
                onOpen = { id -> split.open(id) },
                onClose = { split.close() },
                onActivate = ::activate,
            )
        }
        // A tab chosen while two documents are shown: one already in a pane becomes the active
        // pane; another one replaces the active pane's document.
        val switch: (String) -> Unit = { id ->
            // On a narrow window the same rules pick which of the two documents the one pane shows.
            val showing = split.isOpen
            when {
                showing && split.secondActive && id == docId -> activate(false)
                showing && !split.secondActive && id == split.secondDocId -> activate(true)
                showing && split.secondActive -> split.open(id)
                else -> onSwitchDocument(id)
            }
        }
        // What the chrome lays over the canvases, so that wet ink knows where it is not covered.
        val covers = remember { CanvasCovers() }
        CompositionLocalProvider(LocalCanvasCovers provides covers) {
            EditorScaffold(
                docId = if (secondActive) secondId!! else shownId,
                controller = if (secondActive) second!! else primary,
                onBack = onBack,
                onSwitchDocument = switch,
                onOpenInNewWindow = onOpenInNewWindow,
                split = host,
                splitTabs = split.secondDocId?.let { SplitTabs(docId, it, split::close) },
                chrome = rememberEditorChromeState(layout),
                canvas = { canvasModifier, padding ->
                    if (second == null) {
                        EditorCanvas(primary, canvasModifier, padding)
                    } else {
                        SplitPanes(
                            state = split,
                            padding = padding,
                            onSettle = { settle ->
                                when (settle) {
                                    is SplitSettle.Snap -> split.settleAt(settle.fraction)
                                    SplitSettle.KeepFirst -> split.close()
                                    SplitSettle.KeepSecond -> {
                                        val stays = secondId
                                        split.close()
                                        if (stays != null && stays != docId) onSwitchDocument(stays)
                                    }
                                }
                            },
                            first = { m, p -> EditorCanvas(primary, m, p) },
                            second = { m, p -> EditorCanvas(second, m, p) },
                            modifier = canvasModifier,
                            stylus = stylus,
                        )
                    }
                },
            )
        }
    }
}

/** Shows where the words that match [query] stand on [pageId]; nothing when the index does not know their places. */
internal suspend fun EditorController.markWords(search: SearchRepository, docId: String, pageId: String, query: String) {
    val hits = runCatching { search.search(query, docId) }.getOrDefault(emptyList())
    val regions = hits.filter { it.pageId == pageId }.flatMap { matchingRegions(it.regions, query) }.map { RectF(it.l, it.t, it.r, it.b) }
    if (regions.isNotEmpty()) flashRegions(pageId, regions)
}

/** The screen has opened by then, so nobody misses where the words are. */
private const val HIT_MARK_DELAY_MS = 350L

/** The two places of the page indicator: whether it is the upper one. */
private val TopAndBottom = booleanArrayOf(true, false)

/** One pane of the split view: its document and controller. */
internal class SplitPane(val docId: String, val controller: EditorController)

/**
 * What the chrome needs of the split view: [panes] (first, second) while two documents are shown,
 * null otherwise. Present only on windows wide enough for a split.
 */
internal class SplitHost(
    val state: SplitViewState,
    val panes: List<SplitPane>?,
    val onOpen: (docId: String) -> Unit,
    val onClose: () -> Unit,
    val onActivate: (second: Boolean) -> Unit,
)

/**
 * The two documents of an open split view, also while a narrow window shows only one of them:
 * their tabs belong together ([onClose] ends the split) whatever the width.
 */
internal class SplitTabs(val first: String, val second: String, val onClose: () -> Unit)

/**
 * The floating chrome around a canvas driven by [controller]. Split from [EditorScreen] so the
 * chrome can be previewed and screenshot-tested with any controller and a stand-in [canvas].
 */
@Composable
internal fun EditorScaffold(
    docId: String,
    controller: EditorController,
    onBack: () -> Unit,
    onSwitchDocument: (docId: String) -> Unit,
    onOpenInNewWindow: (docId: String) -> Unit,
    modifier: Modifier = Modifier,
    chrome: EditorChromeState = rememberEditorChromeState(),
    dockState: ToolbarDockState = rememberToolbarDockState(),
    split: SplitHost? = null,
    splitTabs: SplitTabs? = null,
    canvas: @Composable (Modifier, PaddingValues) -> Unit = { canvasModifier, padding -> EditorCanvas(controller, canvasModifier, padding) },
) {
    val app = LocalAppContainer.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptics = rememberChromeHaptics()
    val snackbar = remember { SnackbarHostState() }

    // ------------------------------------------------------------------ state
    // Keyed by what it is read from: when the other pane becomes the active one, not even the
    // first frame shows (or acts on) the pages, title or selection of the notebook before.
    // Only declared here: the pen, a selection being dragged and every save change some of it, and
    // whoever reads one of them composes again each time. That may be the part that shows it, or
    // [derived] what it needs to know, never this whole function (`ShellCompositionTest`).
    val document by key(controller, docId) {
        remember { controller.document.orUntilThen(app.library.observeDocument(docId)) { it != null } }.collectAsStateWithLifecycle(controller.document.value)
    }
    val pages by key(controller, docId) {
        remember { controller.pages.orUntilThen(app.pages.observePages(docId)) { it.isNotEmpty() } }.collectAsStateWithLifecycle(controller.pages.value)
    }
    val pageIndex by key(controller) { controller.currentPageIndex.collectAsState() }
    val zoom by key(controller) { controller.zoom.collectAsState() }
    val isDrawing by key(controller) { controller.isDrawing.collectAsState() }
    val toolState by key(controller) { controller.toolState.collectAsState() }
    val canUndo by key(controller) { controller.canUndo.collectAsState() }
    val canRedo by key(controller) { controller.canRedo.collectAsState() }
    val selection by key(controller) { controller.selection.collectAsState() }
    val canPaste by key(controller) { controller.canPaste.collectAsState() }
    val textEdit by key(controller) { controller.textEdit.collectAsState() }
    val hasPageText by key(controller) { controller.hasPageText.collectAsState() }
    val cropping by key(controller) { controller.cropping.collectAsState() }
    val settings by app.settings.settings.collectAsStateWithLifecycle()
    val tabs by remember { app.library.observeTabs() }.collectAsStateWithLifecycle(initialValue = emptyList())
    // Without level and position: they change many times a second, and only the audio bar shows them.
    val audioState by remember(app) { app.audio.state.withoutTicks() }.collectAsStateWithLifecycle(app.audio.state.value.withoutTicks())
    val hwrStatus by app.handwriting.status.collectAsStateWithLifecycle()

    val currentPage by remember(controller, docId) { derivedStateOf { pages.getOrNull(pageIndex) } }
    val pageCount = derived { pages.size }
    val infinite = derived { document?.type == DocumentType.WHITEBOARD || currentPage?.isInfinite == true }
    val title = derived { document?.title.orEmpty() }
    val textEditing = derived { textEdit != null }
    val pageActions = remember(app, docId) { PageActions(app, docId) }
    var origin by remember { mutableStateOf(Offset.Zero) }
    /** Waiting for the handwriting model: whose selection is to become text once it is there. */
    var hwrWaiting by remember { mutableStateOf<EditorController?>(null) }
    var recognizing by remember { mutableStateOf(false) }
    val stylusKnownAtOpen = remember { app.settings.settings.value.stylusSeen }
    // Every document on screen: one, or the two panes of the split view (the active one is [controller]).
    val splitPanes = split?.panes
    val panes = remember(splitPanes, docId, controller) { splitPanes ?: listOf(SplitPane(docId, controller)) }
    val secondActive = splitPanes != null && splitPanes[1].controller === controller
    var rootWidth by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl

    /** Where [pane]'s canvas starts in the root (its events and geometry are relative to it). */
    fun originOf(pane: SplitPane): Offset {
        if (splitPanes == null || rootWidth == 0) return origin
        val width = with(density) { rootWidth.toDp() }
        val (firstWidth, secondStart) = splitGeometry(width, split?.state?.fraction ?: 0.5f)
        val second = pane === splitPanes[1]
        val start = with(density) {
            when {
                !rtl -> if (second) secondStart.toPx() else 0f
                second -> 0f
                else -> (width - firstWidth).toPx()
            }
        }
        return origin + Offset(start, 0f)
    }
    val currentController by rememberUpdatedState(controller)
    fun canvasOrigin(): Offset = panes.firstOrNull { it.controller === controller }?.let(::originOf) ?: origin

    // Messages (looked up here because events arrive outside composition).
    val linkFailed = stringResource(R.string.editor_link_failed)
    val nothingRecognized = stringResource(R.string.editor_hwr_nothing)
    val stickerSaved = stringResource(R.string.editor_sticker_saved)
    val actionFailed = stringResource(R.string.editor_action_failed)
    val recordingFailed = stringResource(R.string.editor_recording_failed)
    val recordingSaved = stringResource(R.string.editor_recording_saved)
    val recordingShow = stringResource(R.string.editor_recording_show)
    val exportSaved = stringResource(R.string.editor_export_saved)

    val showLabel = stringResource(R.string.library_show)
    val undoLabel = stringResource(R.string.action_undo)
    val graphDiscarded = stringResource(R.string.graph_discarded)

    fun message(text: String, show: (() -> Unit)? = null) {
        scope.launch {
            val done = snackbar.showSnackbar(text, showLabel.takeIf { show != null }, duration = SnackbarDuration.Short)
            if (done == SnackbarResult.ActionPerformed) show?.invoke()
        }
    }

    // What lies on the pages. The card of a graph stays while somebody writes in the other pane.
    val canvas = controller as? CanvasEditorController
    val graphing = derived { panes.firstNotNullOfOrNull { pane -> (pane.controller as? CanvasEditorController)?.takeIf { it.graphs.session != null } } }
    val graphCard = rememberGraphCard(graphing?.graphs)

    /** The pane showing [id], the active one first (both may show the same document); null when none does. */
    fun paneOf(id: String): SplitPane? = panes.firstOrNull { it.docId == id && it.controller === controller } ?: panes.firstOrNull { it.docId == id }

    // ---------------------------------------------------------------- effects
    /** A document whose tab is being closed: it may be the one shown for a moment before the other one takes over. */
    var closing by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(docId) {
        if (docId == closing) return@LaunchedEffect
        closing = null
        app.library.openTab(docId)
    }
    // Menus belong to one pane, sheets and dialogs ask about one notebook: they go with it.
    DisposableEffect(controller) { onDispose { chrome.popover = null } }
    DisposableEffect(docId) { onDispose { chrome.closeQuestions() } }
    LaunchedEffect(dockState) {
        // Follow later changes of the stored edge (settings screen, second window), not the initial value.
        app.settings.settings.map { it.toolbarAnchor }.distinctUntilChanged().drop(1).collect { edge ->
            if (!dockState.isDragging) dockState.anchor = edge
        }
    }
    val replayed = (audioState as? AudioState.Playing)?.recording?.docId?.takeIf { doc -> panes.any { it.docId == doc } }
    val lifecycle = LocalLifecycleOwner.current
    LaunchedEffect(replayed, panes, lifecycle) {
        fun show(playing: AudioState.Playing?) {
            for (pane in panes) {
                pane.controller.setReplay(
                    playing?.recording?.takeIf { it.docId == pane.docId }?.let {
                        ReplayRange(it.startedAt, it.startedAt + it.durationMs, it.startedAt + playing.positionMs)
                    },
                )
            }
        }
        if (replayed == null) return@LaunchedEffect show(null)
        // The ink follows the position, with or without the audio bar.
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            app.audio.watch().use { app.audio.state.collect { show(it as? AudioState.Playing) } }
        }
    }
    // Damaged or restored pages and failing saves of this document (the content stays in memory
    // and saving is retried; the user should still know), and storage running out.
    IntegrityNotices(
        snackbar,
        accepts = { event -> event is IntegrityEvent.StorageLow || panes.any { event.isAbout(it.docId) } },
        onStartOver = { event -> paneOf(event.docId)?.controller?.startOverOnDamagedPage(event.pageId) },
    )
    ShareArrivalNotices(snackbar, onArrival = { chrome.sheet = null }) { paneOf(it)?.controller }
    // How a recording ended: that it is there and where, or that it broke off.
    val panesNow by rememberUpdatedState(panes)
    val splitNow by rememberUpdatedState(split)
    LaunchedEffect(Unit) {
        var broke = false
        launch {
            app.audio.errors.collect { error ->
                when (error) {
                    AudioError.RECORDING_FAILED -> {
                        broke = true
                        message(recordingFailed)
                    }
                }
            }
        }
        var running: AudioState.Recording? = null
        app.audio.state.withoutTicks().collect { state ->
            val ended = running
            running = state as? AudioState.Recording
            if (ended == null || running != null) return@collect
            // The error comes right behind the end it caused.
            delay(50)
            if (!broke && panesNow.any { it.docId == ended.docId }) {
                scope.launch {
                    if (snackbar.showSnackbar(recordingSaved, recordingShow, duration = SnackbarDuration.Short) == SnackbarResult.ActionPerformed) {
                        splitNow?.let { host ->
                            host.panes?.indexOfFirst { it.docId == ended.docId }?.takeIf { it >= 0 }?.let { host.onActivate(it == 1) }
                        }
                        chrome.sheet = ChromeSheet.Recordings
                    }
                }
            }
            broke = false
        }
    }
    LaunchedEffect(toolState.active) {
        // Another tool was chosen some other way (keyboard, second window): reading is over.
        if (chrome.readMode && toolState.active != Tool.PAN) chrome.toolBeforeReading = null
    }
    LaunchedEffect(panes, chrome.readMode) { panes.forEach { it.controller.readOnly = chrome.readMode } }
    DisposableEffect(Unit) {
        onDispose {
            // Leaving the editor while reading must not leave the user with the hand tool next time.
            chrome.toolBeforeReading?.let { previous ->
                chrome.toolBeforeReading = null
                app.scope.launch { app.settings.updateToolState { if (it.active == Tool.PAN) it.copy(active = previous) else it } }
            }
        }
    }
    LaunchedEffect(panes) {
      for (pane in panes) launch {
        pane.controller.events.collect { event ->
            when (event) {
                is EditorEvent.OpenUri -> if (!openLink(context, event.uri)) message(linkFailed)
                is EditorEvent.Message -> message(event.text, event.show)
                EditorEvent.GraphDiscarded -> launch {
                    val graphs = (pane.controller as? CanvasEditorController)?.graphs ?: return@launch
                    if (snackbar.showSnackbar(graphDiscarded, undoLabel, duration = SnackbarDuration.Short) == SnackbarResult.ActionPerformed) {
                        // thrown away by reading, perhaps: that is over then
                        chrome.toolBeforeReading?.let { previous ->
                            chrome.toolBeforeReading = null
                            pane.controller.selectTool(previous)
                            pane.controller.readOnly = false
                        }
                        graphs.bringBack()
                    } else {
                        graphs.forget()
                    }
                }
                is EditorEvent.ContextMenu -> {
                    val room = (pane.controller as? CanvasEditorController)?.makeRoom?.takeIf { !event.onSelection }
                    room?.look(event.position.x, event.position.y)
                    // The long press may have made this pane the active one just now: the menu
                    // opens once the chrome acts on it.
                    val active = withTimeoutOrNull(500) { snapshotFlow { currentController }.first { it === pane.controller } }
                    room?.looked()
                    if (active != null) {
                        val at = event.position + originOf(pane)
                        chrome.popover = if (event.onSelection) ChromePopover.SelectionMore(Rect(at, 1f)) else ChromePopover.Context(at, event.position, false)
                    }
                }
                is EditorEvent.ReplaySeek -> {
                    val playing = (app.audio.state.value as? AudioState.Playing)?.recording
                    val target = replaySeekTarget(playing, event.timeMs, pane.docId) { app.audio.observeRecordings(pane.docId).first() }
                    when {
                        target == null -> Unit
                        target.recording.id == playing?.id -> app.audio.seekTo(target.offsetMs)
                        else -> app.audio.play(target.recording.id, target.offsetMs)
                    }
                }
                EditorEvent.StylusDetected -> if (!stylusKnownAtOpen && !chrome.stylusHintShown) {
                    chrome.stylusHintShown = true
                    chrome.stylusHint = true
                    app.settings.update { it.copy(stylusSeen = true) }
                }
            }
        }
      }
    }
    LaunchedEffect(chrome.stylusHint) {
        if (chrome.stylusHint) {
            delay(7000)
            chrome.stylusHint = false
        }
    }
    val view = LocalView.current
    DisposableEffect(view, settings.keepScreenOn) {
        view.keepScreenOn = settings.keepScreenOn
        onDispose { view.keepScreenOn = false }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { app.scope.launch(Dispatchers.Main.immediate) { panes.forEach { it.controller.flush() } } }
    DisposableEffect(controller) {
        onDispose { app.scope.launch(Dispatchers.Main.immediate) { controller.flush() } }
    }
    // The chrome steps back the moment the pen goes down and only returns after a short rest,
    // so it does not flicker between the strokes of a word. Read only in `graphicsLayer`: the
    // frame with the first dot of a stroke has nothing to compose.
    val effects = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    var stepBack by remember { mutableStateOf(false) }
    val steppedBack = remember { Animatable(0f) }
    LaunchedEffect(controller) {
        controller.isDrawing.collectLatest { drawing ->
            if (drawing) chrome.onStroke() else delay(PEN_HAS_RESTED_MS)
            stepBack = drawing
        }
    }
    LaunchedEffect(effects) {
        // Each in its own coroutine: one that turns round takes over the speed of the one before.
        snapshotFlow { stepBack }.collect { back -> launch { steppedBack.animateTo(if (back) 1f else 0f, effects) } }
    }
    fun secondaryAlpha() = 1f - 0.7f * steppedBack.value
    fun toolbarAlpha() = 1f - 0.35f * steppedBack.value

    // ---------------------------------------------------------------- actions
    fun convertToText(target: EditorController = controller) {
        if (app.handwriting.status.value != HwrModelStatus.READY) {
            app.handwriting.refreshStatus()
            hwrWaiting = target
            return
        }
        if (target.selection.value == null || panes.none { it.controller === target }) return
        // Undispatched: what is selected now is read and replaced, whatever is selected or active later.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            recognizing = true
            val converted = try {
                target.convertSelectionToText(app.handwriting::recognizeSelection)
            } finally {
                recognizing = false
            }
            if (!converted) message(nothingRecognized)
        }
    }

    fun startReading() {
        if (chrome.readMode) return
        chrome.popover = null
        if (textEdit != null) controller.finishTextEditing()
        if (cropping) controller.finishCrop(false)
        controller.clearSelection()
        chrome.toolBeforeReading = toolState.active
        controller.selectTool(Tool.PAN)
        haptics.toggle(true)
    }

    fun endReading() {
        val previous = chrome.toolBeforeReading ?: return
        chrome.toolBeforeReading = null
        if (controller.toolState.value.active == Tool.PAN) controller.selectTool(previous)
        haptics.toggle(false)
    }

    /**
     * Copies (or cuts) the selection into the engine clipboard and puts a picture of it on the
     * Android clipboard for other apps. The picture is rendered before a cut removes the content.
     */
    fun copySelection(cut: Boolean) {
        if (selection == null) return
        val target = controller
        if (!cut) {
            target.copySelection()
            SystemClipboard.markEngineCopy()
        }
        // Undispatched: a cut takes what is selected at this moment, before anything else can change it.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val picture = if (cut) {
                runCatching { target.cutSelectionWithPicture(2048) }.getOrNull().also { SystemClipboard.markEngineCopy() }
            } else {
                runCatching { target.selectionBitmap(2048) }.getOrNull()
            }
            if (picture != null) SystemClipboard.publishImage(context, app.files, picture)
        }
    }

    /** Pastes the newest clipboard content: ink from the engine, or text / an image from other apps. */
    fun paste(position: Offset?): Boolean = when (pasteSource(controller.canPaste.value, SystemClipboard.engineCopiedAt, SystemClipboard.describe(context))) {
        PasteSource.ENGINE -> {
            controller.paste(position)
            true
        }
        PasteSource.SYSTEM_TEXT -> SystemClipboard.text(context)?.let { text ->
            controller.insertText(TextPayload(text = text), position)
            true
        } ?: false
        PasteSource.SYSTEM_IMAGE -> SystemClipboard.imageUri(context)?.let { uri ->
            controller.insertImage(uri, position)
            true
        } ?: false
        PasteSource.NONE -> false
    }

    fun closeTab(id: String) {
        if (splitTabs != null && (id == splitTabs.first || id == splitTabs.second)) {
            // A document of the split view: the other one stays, alone. The same on a narrow
            // window, which shows only one of the two for now.
            val first = splitTabs.first
            val second = splitTabs.second
            if (id == first && second != first) closing = id
            splitTabs.onClose()
            if (id != first || second != first) {
                scope.launch {
                    app.library.closeTab(id)
                    if (id == first) onSwitchDocument(second)
                }
                return
            }
            // The same document in both panes: closing its tab leaves it as before.
        }
        scope.launch {
            val index = tabs.indexOfFirst { it.docId == id }
            app.library.closeTab(id)
            if (id == docId) {
                val next = tabs.getOrNull(index + 1) ?: tabs.getOrNull(index - 1)
                if (next != null && next.docId != docId) onSwitchDocument(next.docId) else onBack()
            }
        }
    }

    fun newPage() {
        scope.launch {
            val page = pageActions.add(pageIndex + 1)
            controller.scrollToPageId(page.id)
        }
    }

    // Pickers, camera and scanner answer the notebook that asked, whichever pane is active by then.
    val launchers = rememberInsertLaunchers(
        target = { InsertTarget(docId, controller.currentPageIndex.value) },
        onImage = { uri, asked ->
            val pane = paneOf(asked.docId)
            if (pane == null) {
                message(actionFailed)
            } else {
                // A picture arrives selected, and only the active pane has a selection.
                if (pane.controller !== controller && splitPanes != null) split.onActivate(pane === splitPanes[1])
                pane.controller.insertImage(uri, asked.at)
            }
        },
        onPdfInserted = { asked, first, _ ->
            val shown = paneOf(asked.docId)?.controller
            // On the main thread whatever dispatcher the composition uses: this moves the editor.
            if (shown != null) scope.launch(Dispatchers.Main.immediate) {
                // Scroll once the controller knows the imported pages (they arrive asynchronously).
                app.pages.getPages(asked.docId).getOrNull(first)?.let { shown.scrollToPageId(it.id) }
            }
        },
        onMessage = ::message,
    )

    fun shortcut(action: EditorShortcut): Boolean {
        when (action) {
            EditorShortcut.ESCAPE -> return when {
                chrome.dismissTransient() -> true
                textEdit != null -> {
                    controller.finishTextEditing()
                    true
                }
                cropping -> {
                    controller.finishCrop(false)
                    true
                }
                selection != null -> {
                    controller.clearSelection()
                    true
                }
                chrome.focusMode -> {
                    chrome.focusMode = false
                    true
                }
                chrome.readMode -> {
                    endReading()
                    true
                }
                else -> false
            }
            EditorShortcut.FIND -> chrome.findOpen = true
            EditorShortcut.COPY -> if (selection != null) copySelection(cut = false) else return false
            // Reading changes nothing: only leaving, finding and copying stay.
            else -> if (chrome.readMode) return false else when (action) {
                EditorShortcut.UNDO -> controller.undo()
                EditorShortcut.REDO -> controller.redo()
                EditorShortcut.CUT -> if (selection != null) copySelection(cut = true) else return false
                EditorShortcut.PASTE -> return paste(null)
                EditorShortcut.DELETE -> if (selection != null) controller.deleteSelection() else return false
                EditorShortcut.SELECT_ALL -> controller.selectAllOnCurrentPage()
                EditorShortcut.DUPLICATE -> if (selection != null) controller.duplicateSelection() else return false
                else -> return false
            }
        }
        return true
    }

    // Page overview panel: closed by back once nothing above it wants back (registered first, so it
    // yields). Only while it is shown: a compact window or focus mode hides an open panel.
    val panelShownForBack = rootWidth > 0 && pagePanelShown(chrome.pagePanelOpen, with(density) { rootWidth.toDp() }, chrome.focusMode)
    BackHandler(enabled = panelShownForBack) { chrome.pagePanelOpen = false }
    val paperChanged = stringResource(R.string.undo_paper_changed)
    fun announceTransfer(transfer: PageTransfer, text: String) {
        scope.launch { offerTransferUndo(snackbar, app.pages, transfer, text, undoLabel, actionFailed) }
    }

    val escapes = derived { chrome.popover != null || chrome.findOpen || textEdit != null || cropping || selection != null || chrome.focusMode || chrome.readMode }
    BackHandler(enabled = escapes) { shortcut(EditorShortcut.ESCAPE) }

    // ----------------------------------------------------------------- layout
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val imeVisible = WindowInsets.isImeVisible
    val insets = WindowInsets.safeDrawing.asPaddingValues()
    val layoutDirection = LocalLayoutDirection.current

    BoxWithConstraints(
        modifier
            .fillMaxSize()
            .background(BnTheme.backdrop)
            .onGloballyPositioned {
                origin = it.positionInRoot()
                rootWidth = it.size.width
            }
            .focusRequester(focus)
            .focusable()
            .onPreviewKeyEvent { event ->
                // a field of text has the keys for itself
                if (graphing != null && graphCard != null && textEdit == null && !chrome.findOpen &&
                    graphCard.onKey(event, onInsert = { graphing.graphs.insert() }, onCancel = graphing.graphs::cancel)
                ) {
                    return@onPreviewKeyEvent true
                }
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val action = shortcutFor(event.key, event.isCtrlPressed, event.isShiftPressed, textEdit != null)
                action != null && shortcut(action)
            }
            .pointerInput(panes) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    // A tap beside a menu closes it and leaves no dot on the page.
                    if (chrome.onRootPress(down.position + origin)) panes.forEach { it.controller.onPressTaken(down.uptimeMillis) }
                }
            },
    ) {
        val compact = maxWidth < CompactWidth
        val windowWidth = maxWidth
        // The edge the toolbar has, not the one it is held over: page and chrome move once, when it is let go.
        val anchor = dockState.anchor
        val pagePanelOpen = pagePanelShown(chrome.pagePanelOpen, windowWidth, chrome.focusMode)
        val pagePanel = rememberPagePanelLayout(pagePanelOpen, windowWidth)
        val margin = if (compact) ChromeDefaults.CompactMargin else ChromeDefaults.Margin
        val topChrome = ChromeDefaults.Margin + ChromeDefaults.PillHeight + ChromeDefaults.Gap
        // The room a toolbar at the top or bottom takes with any tool, also while it is collapsed:
        // neither the page nor what keeps clear of the toolbar moves when a tool is chosen.
        val sideInsets = insets.calculateStartPadding(layoutDirection) + insets.calculateEndPadding(layoutDirection)
        fun toolbarAlong(width: Dp) = toolbarLayout(vertical = false, maxWidth = width - sideInsets - pagePanel.targetSpace - margin * 2, maxHeight = maxHeight, toolState)
        val twoRows by remember(anchor, windowWidth, pagePanel, sideInsets, margin, toolState) {
            derivedStateOf { !anchor.isVertical && !toolbarAlong(windowWidth).single }
        }
        val alongEdge = ChromeDefaults.PillHeight + ChromeDefaults.Gap + if (twoRows) ChromeDefaults.PillHeight + ChromeDefaults.Gap else 0.dp
        val topDock = if (anchor == ToolbarAnchor.TOP) alongEdge else 0.dp
        val bottomDock = if (anchor == ToolbarAnchor.BOTTOM) alongEdge else 0.dp
        // The rooms of the panel and of the toolbar are animated: they are read only while laying out
        // (PanelPadding), so the page and the chrome follow them without recomposing.
        val dockRoom = rememberDockRoom(anchor, along = alongEdge)
        // The card of a graph. On a phone it lies where the toolbar is, and the page ends above it.
        val low = maxHeight < GraphCardPlace.LowWindow
        val graphArea = DpSize(windowWidth - sideInsets - pagePanel.targetSpace, maxHeight - insets.calculateTopPadding() - insets.calculateBottomPadding())
        val barsAtTop = margin + ChromeDefaults.PillHeight + ChromeDefaults.Gap + topDock
        val graphPlace = GraphCardPlace.of(graphArea, compact, low, anchor, top = barsAtTop, dock = bottomDock)
        val underCard = graphCard != null && (compact || low)
        val graphLines = derived { graphCard?.session?.lines?.size ?: 0 }
        val cardRoom = if (graphCard != null && compact && !low) graphPlace.bottom + graphPlace.heightOf(graphLines) + ChromeDefaults.Gap - bottomDock else ChromeDefaults.Margin
        val chromePadding = PaddingValues(
            start = insets.calculateStartPadding(layoutDirection),
            end = insets.calculateEndPadding(layoutDirection),
            top = insets.calculateTopPadding() + topChrome,
            bottom = insets.calculateBottomPadding() + cardRoom,
        )
        // In px on the canvas of the pane the graph is in, or would be.
        val graphPane = panes.firstOrNull { it.controller === (graphing ?: controller) } ?: panes[0]
        val left = insets.calculateLeftPadding(layoutDirection) + if (rtl) pagePanel.targetSpace else 0.dp
        val graphRoom = remember(graphPlace, graphArea, left, insets.calculateTopPadding(), compact || low, density, graphPane, rootWidth) {
            with(density) {
                val at = originOf(graphPane) - origin
                val area = Rect(Offset(left.toPx(), insets.calculateTopPadding().toPx()), graphArea.toSize()).translate(-at)
                GraphRoom(graphPlace, area, isPhone = compact, density) {
                    val top = Rect(area.left, 0f, area.right, area.top + (barsAtTop - ChromeDefaults.Gap).toPx())
                    if (compact || low) listOf(top) else listOf(top, chrome.dockBounds.translate(-originOf(graphPane)))
                }
            }
        }
        val besideChrome = remember(chromePadding, pagePanel, dockRoom) { PanelPadding(chromePadding, pagePanel, dockRoom) }
        val pageRoom = rememberPageRoom(besideChrome, remember(panes) { panes.map { it.controller.isDrawing } })
        val panelRoom = remember(pagePanel) { PanelPadding(PaddingValues(), pagePanel) }
        canvas(Modifier.fillMaxSize(), pageRoom)

        Box(Modifier.fillMaxSize().padding(panelRoom).windowInsetsPadding(WindowInsets.safeDrawing)) {
            val topRow = margin + ChromeDefaults.PillHeight + ChromeDefaults.Gap
            // What comes to a place waits until what was there has gone: the handle of focus mode and the
            // actions have one corner, the pill of read mode and the toolbar one edge.
            val handleState = rememberFloatingState(chrome.focusMode)
            val chromeShown = !chrome.focusMode && derived { handleState.isGone }
            val actionsState = rememberFloatingState(chromeShown)
            // Same rule as the audio bar itself: playback of another document's recording shows nothing.
            // In the split view the bar of a recording or playback in either pane stays.
            val audioDoc = panes.firstOrNull { audioState.barVisibleFor(it.docId) }?.docId ?: docId
            // Measured, while recording and while playing: the player is higher than a pill, and wraps on a phone.
            val barHeights = remember { mutableStateMapOf<Boolean, Int>() }
            val barHeight = with(density) { (barHeights[audioState is AudioState.Recording] ?: 0).toDp() }
            val audioRoom = if (audioState.barVisibleFor(audioDoc)) maxOf(ChromeDefaults.PillHeight, barHeight) + ChromeDefaults.Gap else 0.dp
            // Where the chrome goes on below the bar; it stays there while all of it goes.
            val topReserved = topRow + audioRoom
            val pillRoom = roomForTheBar(audioRoom)
            val noticeRoom = roomForTheBar(if (chromeShown) audioRoom else 0.dp)
            // Room for a message above whatever is at the bottom.
            val messageRoom = margin + maxOf(bottomDock, ChromeDefaults.PillHeight + ChromeDefaults.Gap)
            // On narrow windows a bottom toolbar spans the width: the page indicator moves up.
            // Derived: the chrome recomposes when the answer flips, not whenever something it rests on changes.
            val indicatorOnTop by remember(anchor, windowWidth, pagePanel, sideInsets, margin, toolState) {
                derivedStateOf {
                    // While the panel makes room it comes down once that is there.
                    val panel = maxOf(pagePanel.space, pagePanel.targetSpace)
                    anchor == ToolbarAnchor.BOTTOM && (windowWidth - sideInsets - panel - toolbarAlong(windowWidth).length) / 2 < 112.dp
                }
            }

            // Top row: document pill and actions pill, each from its corner.
            Row(
                Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(margin).graphicsLayer { alpha = secondaryAlpha() },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.weight(1f)) {
                    FloatingVisibility(chromeShown, origin = Alignment.TopStart) {
                        DocumentPill(
                            title = title,
                            activeDocId = docId,
                            tabs = tabs,
                            onBack = onBack,
                            onRename = { chrome.renaming = true },
                            onSwitch = onSwitchDocument,
                            onClose = ::closeTab,
                            onTabMenu = { id, bounds -> chrome.popover = ChromePopover.TabMenu(id, bounds) },
                            onAdd = { chrome.sheet = ChromeSheet.Documents },
                            compact = compact,
                        )
                    }
                }
                Spacer(Modifier.width(ChromeDefaults.Gap))
                FloatingVisibility(chromeShown && !(low && graphCard != null), origin = Alignment.TopEnd, state = actionsState) {
                    ActionsPill(
                        canUndo = canUndo && !chrome.readMode,
                        canRedo = canRedo && !chrome.readMode,
                        onUndo = controller::undo,
                        onRedo = controller::redo,
                        onAudio = { chrome.sheet = ChromeSheet.Recordings },
                        onPages = { if (compact) chrome.sheet = ChromeSheet.Pages else chrome.pagePanelOpen = !chrome.pagePanelOpen },
                        onOverflow = { chrome.toggle(ChromePopover.Overflow(it)) },
                        compact = compact,
                        overflowOpen = chrome.popover is ChromePopover.Overflow,
                        pagesOpen = pagePanelOpen,
                    )
                }
            }

            // Second row: audio transport, find panel, running work.
            AudioBar(
                audioDoc,
                Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = topRow, start = margin, end = margin)
                    .graphicsLayer { alpha = secondaryAlpha() },
                visible = chromeShown,
                onHeight = { recording, px -> if (px > 0) barHeights[recording] = px },
            )
            FloatingVisibility(
                chrome.findOpen && chromeShown,
                // Below the audio bar when one is shown, so the two never overlap.
                Modifier.align(Alignment.TopEnd).padding(top = topRow, start = margin, end = margin).below(pillRoom).padding(dockRoom.beside),
                origin = Alignment.TopEnd,
            ) {
                FindPanel(
                    docId = docId,
                    onClose = { chrome.findOpen = false },
                    foldOnHit = compact,
                    onOpenHit = controller::show,
                )
            }
            val notice = when {
                panes.any { launchers.isImporting(it.docId) } -> stringResource(R.string.editor_pdf_importing)
                recognizing -> stringResource(R.string.editor_hwr_recognizing)
                else -> null
            }
            FloatingVisibility(
                notice != null,
                Modifier.align(Alignment.TopCenter).padding(top = topRow).offset { IntOffset(0, (noticeRoom.value + dockRoom.top).roundToPx()) },
                origin = Alignment.TopCenter,
            ) {
                NoticePill(rememberLastNonNull(notice).orEmpty(), busy = true)
            }

            // Page indicator; in the split view one per pane, in the pane's outer corner. It makes room
            // for the toolbar that is held over the top: let go there, that is at the top itself.
            val numberOnTop = indicatorOnTop && !derived { dockState.dragAnchor == ToolbarAnchor.TOP }
            if (splitPanes != null) {
                splitPanes.forEachIndexed { index, pane ->
                    val second = index == 1
                    // It has two places and is never on its way between them: it goes at one and comes at the other.
                    for (onTop in TopAndBottom) FloatingVisibility(
                        chromeShown && (if (onTop) numberOnTop && !(chrome.findOpen && second) else !indicatorOnTop && !underCard) && !(textEditing && imeVisible),
                        if (onTop) {
                            Modifier.align(if (second) Alignment.TopEnd else Alignment.TopStart).padding(top = topRow, start = margin, end = margin).below(pillRoom)
                        } else {
                            Modifier.align(if (second) Alignment.BottomEnd else Alignment.BottomStart).padding(margin)
                        },
                        origin = BiasAlignment(if (second) 1f else -1f, if (onTop) -1f else 1f),
                    ) {
                        PanePageIndicator(
                            controller = pane.controller,
                            active = second == secondActive,
                            onClick = { infinitePane ->
                                split?.onActivate(second)
                                when {
                                    infinitePane -> pane.controller.zoomToFit()
                                    else -> chrome.pagePanelOpen = !chrome.pagePanelOpen
                                }
                            },
                            modifier = Modifier.graphicsLayer { alpha = secondaryAlpha() },
                        )
                    }
                }
            }
            for (onTop in TopAndBottom) FloatingVisibility(
                splitPanes == null && chromeShown && (if (onTop) numberOnTop && !chrome.findOpen else !indicatorOnTop && !underCard) && pageCount > 0 && !(textEditing && imeVisible),
                if (onTop) Modifier.align(Alignment.TopEnd).padding(top = topRow, end = margin).below(pillRoom) else Modifier.align(Alignment.BottomEnd).padding(margin),
                origin = if (onTop) Alignment.TopEnd else Alignment.BottomEnd,
            ) {
                PageIndicator(
                    pageIndex = pageIndex,
                    pageCount = pageCount,
                    zoom = zoom,
                    infinite = infinite,
                    onClick = {
                        when {
                            infinite -> controller.zoomToFit()
                            compact -> chrome.sheet = ChromeSheet.Pages
                            else -> chrome.pagePanelOpen = !chrome.pagePanelOpen
                        }
                    },
                    modifier = Modifier.graphicsLayer { alpha = secondaryAlpha() },
                )
            }

            // The tool pill; it steps back entirely while reading.
            val readState = rememberFloatingState(chrome.readMode && chromeShown)
            val toolbarShown = chromeShown && !(textEditing && imeVisible) && !chrome.readMode && !underCard && derived { readState.isGone }
            val toolbarState = rememberFloatingState(toolbarShown)
            FloatingVisibility(
                toolbarShown,
                state = toolbarState,
                origin = when (anchor) {
                    ToolbarAnchor.TOP -> Alignment.TopCenter
                    ToolbarAnchor.BOTTOM -> Alignment.BottomCenter
                    ToolbarAnchor.START -> Alignment.CenterStart
                    ToolbarAnchor.END -> Alignment.CenterEnd
                },
            ) {
                // Reading begins with the hand: the toolbar that goes still looks as it was used.
                val tools = rememberLastNonNull(toolState.takeUnless { chrome.readMode || it.active == Tool.PAN }) ?: toolState
                val toolbarActions = ToolbarActions(
                    onToolTap = { tool -> chrome.onToolTapped(tool, toolState.active, controller::selectTool) },
                    onInsert = chrome::toggleInsert,
                    onCollapse = { collapse ->
                        // A second finger on the toolbar that the first one holds folds nothing.
                        if (collapse != chrome.toolbarCollapsed && !dockState.isDragging) {
                            chrome.popover = null
                            chrome.toolbarCollapsed = collapse
                            haptics.toggle(!collapse)
                        }
                    },
                    onUpdate = controller::updateTools,
                    onOpenOptions = { index -> chrome.popover = ChromePopover.ToolOptions(toolState.active, index) },
                    onInsertText = { sticky -> controller.insertText(if (sticky) stickyNotePayload() else TextPayload()) },
                    onPageText = if (infinite) null else ({ controller.startPageText() }),
                    onActiveToolBounds = { if (toolbarShown) chrome.activeToolBounds = it },
                    onInsertBounds = { if (toolbarShown) chrome.insertBounds = it },
                    onFullStrip = { chrome.fullStrip = it },
                )
                ToolbarDock(
                    state = dockState,
                    onAnchorChange = { edge -> scope.launch { app.settings.update { it.copy(toolbarAnchor = edge) } } },
                    margin = margin,
                    topReserved = topReserved,
                    top = { topRow + pillRoom.value },
                    // Counts at the sides only, and there the page indicator is at the bottom.
                    bottomReserved = margin + ChromeDefaults.PillHeight,
                    modifier = Modifier.graphicsLayer { alpha = toolbarAlpha() },
                    collapsed = chrome.toolbarCollapsed,
                    length = { edge, maxWidth, maxHeight -> toolbarLength(edge.isVertical, maxWidth, maxHeight, tools, toolbarActions) },
                    inUse = toolbarShown,
                    onBounds = { if (toolbarShown) chrome.dockBounds = it },
                    onTaken = { chrome.popover = null },
                ) { docked ->
                    ToolPill(docked, tools, toolbarActions, onTools = { dockState.tools = it })
                }
            }

            // The card of a graph, above the toolbar or in its place. It is asked before what lies below it when Back is pressed.
            val cardOf = rememberLastNonNull(graphing)
            if (cardOf != null) key(cardOf) { GraphOnCanvas(cardOf.graphDesk, graphCard, graphRoom) }
            BackHandler(enabled = graphCard != null && (chrome.popover != null || chrome.findOpen)) { shortcut(EditorShortcut.ESCAPE) }

            // Read mode: a quiet pill in place of the tool pill, which also ends it.
            FloatingVisibility(
                chrome.readMode && chromeShown && derived { toolbarState.isGone },
                Modifier.align(Alignment.BottomCenter).padding(bottom = margin),
                origin = Alignment.BottomCenter,
                state = readState,
            ) {
                NoticePill(
                    stringResource(R.string.editor_read_mode),
                    icon = R.drawable.ms_auto_stories,
                    actionLabel = stringResource(R.string.editor_read_mode_end),
                    onAction = ::endReading,
                    modifier = Modifier.graphicsLayer { alpha = secondaryAlpha() },
                )
            }

            // Stylus hint, just above a bottom toolbar.
            FloatingVisibility(
                chrome.stylusHint,
                Modifier.align(Alignment.BottomCenter).padding(bottom = messageRoom + ChromeDefaults.Gap),
                origin = Alignment.BottomCenter,
            ) {
                NoticePill(
                    stringResource(R.string.editor_stylus_hint),
                    icon = R.drawable.ms_stylus_note,
                    actionLabel = stringResource(R.string.action_ok),
                    onAction = { chrome.stylusHint = false },
                )
            }

            // Selection / crop bar next to the selection. Its place is read while laying out: a drag, or
            // the page scrolling below it, moves the bar and composes nothing.
            OwnScope {
                val shownSelection = rememberLastNonNull(derived { selection?.copy(bounds = Rect.Zero) })
                if (shownSelection != null) {
                    ContextBarLayout(
                        rememberLastPlace { selection?.bounds?.translate(canvasOrigin()) },
                        topInset = topRow - margin + topDock,
                        bottomInset = bottomDock,
                        // The knob that turns the selection stands above it; the crop frame has none.
                        gapAbove = if (cropping) 16.dp else 44.dp,
                    ) {
                        ContextBarVisibility(derived { selection?.transforming == false && !isDrawing } && !textEditing) {
                            if (cropping) {
                                CropBar(onCancel = { controller.finishCrop(false) }, onApply = { controller.finishCrop(true) })
                            } else {
                                SelectionBar(
                                    info = shownSelection,
                                    palette = toolState.penPalette,
                                    actions = SelectionActions(
                                        onRecolor = controller::recolorSelection,
                                        onAdapt = controller::setSelectionAdapts,
                                        onScaleWidth = controller::scaleSelectionStrokeWidth,
                                        onDuplicate = controller::duplicateSelection,
                                        onCopy = { copySelection(cut = false) },
                                        onCut = { copySelection(cut = true) },
                                        onDelete = controller::deleteSelection,
                                        onCrop = controller::startCrop,
                                        onMore = { chrome.toggle(ChromePopover.SelectionMore(it)) },
                                    ),
                                    moreOpen = chrome.popover is ChromePopover.SelectionMore,
                                )
                            }
                        }
                    }
                }
            }

            // Text format bar: docked above the keyboard, or floating at the box without one.
            OwnScope {
                val shownText = rememberLastNonNull(derived { textEdit?.copy(bounds = Rect.Zero) })
                if (shownText != null) {
                    val bar = @Composable {
                        ContextBarVisibility(textEditing) {
                            TextFormatBar(
                                info = shownText,
                                onFormat = controller::applyTextFormat,
                                onMenu = { kind, bounds -> chrome.toggle(ChromePopover.TextMenu(kind, bounds)) },
                                onDone = controller::finishTextEditing,
                            )
                        }
                    }
                    if (imeVisible) {
                        Box(Modifier.align(Alignment.BottomCenter).padding(horizontal = margin, vertical = ChromeDefaults.Gap)) { bar() }
                    } else {
                        ContextBarLayout(rememberLastPlace { textEdit?.bounds?.translate(canvasOrigin()) }, topInset = topRow - margin + topDock, bottomInset = bottomDock) { bar() }
                    }
                }
            }

            // Focus mode: only this small handle remains.
            FloatingVisibility(
                chrome.focusMode && derived { actionsState.isGone },
                Modifier.align(Alignment.TopEnd).padding(margin),
                origin = Alignment.TopEnd,
                state = handleState,
            ) {
                FocusRestoreHandle({ chrome.focusMode = false }, Modifier.graphicsLayer { alpha = if (stepBack) 0.3f else 0.8f })
            }

            BnSnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = messageRoom))
        }

        // Page overview as a side panel on wide windows; the chrome above keeps clear of it.
        OwnScope {
            PageOverviewPanel(
                layout = pagePanel,
                open = pagePanelOpen,
                docId = docId,
                pages = pages,
                isDrawing = controller.isDrawing,
                drawnPage = { controller.drawnPageId },
                currentIndex = pageIndex,
                onClose = { chrome.pagePanelOpen = false },
                onJump = { index -> controller.scrollToPage(index) },
                onExport = { ids -> chrome.sheet = ChromeSheet.Export(ids) },
                onTransferred = ::announceTransfer,
            )
        }

        // ------------------------------------------------------------- popover
        val open = chrome.popover
        val popovers = remember { PopoverSlots() }
        popovers.with(open).forEach { shown ->
            val fromDock = shown is ChromePopover.ToolOptions || shown == ChromePopover.Insert
            val side = when {
                fromDock -> when (dockState.anchor) {
                    ToolbarAnchor.BOTTOM -> PopoverSide.ABOVE
                    ToolbarAnchor.TOP -> PopoverSide.BELOW
                    ToolbarAnchor.START -> PopoverSide.END
                    ToolbarAnchor.END -> PopoverSide.START
                }
                shown is ChromePopover.SelectionMore || shown is ChromePopover.TextMenu -> PopoverSide.ABOVE
                else -> PopoverSide.BELOW
            }
            key(shown::class) {
                AnchoredPopover(
                    visible = shown == open,
                    anchor = { chrome.anchorOf(shown) },
                    side = side,
                    modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing),
                    avoid = { if (fromDock) chrome.dockBounds else chrome.anchorOf(shown) },
                    topMargin = if (side == PopoverSide.START || side == PopoverSide.END) topChrome else ChromeDefaults.Margin,
                    // One that makes room for another has no say any more.
                    onBounds = { if (chrome.popover == null || chrome.popover == shown) chrome.popoverBounds = it },
                ) {
                    when (shown) {
                        is ChromePopover.ToolOptions -> ToolOptions(
                            setSquare = canvas?.setSquare?.isOn == true,
                            onSetSquare = canvas?.let {
                                { on ->
                                    if (on) chrome.onPageTool(controller::selectTool)
                                    it.setSquare.set(on, graphRoom.taken(graphLines))
                                }
                            },
                            onAxes = canvas?.let {
                                {
                                    chrome.onPageTool(controller::selectTool)
                                    // one card at a time
                                    panes.forEach { pane -> (pane.controller as? CanvasEditorController)?.takeIf { other -> other !== it }?.graphs?.cancel() }
                                    scope.launch { it.graphDesk.start(graphRoom.taken(1), compact) }
                                }
                            },
                            onRoom = canvas?.makeRoom?.let { room ->
                                // whoever draws with the finger has no menu of a long press
                                if (shown.tool == Tool.LASSO) LaunchedEffect(room) { room.look() }
                                if (shown.tool != Tool.LASSO || !room.canOpen) null else {
                                    {
                                        chrome.popover = null
                                        room.open()
                                    }
                                }
                            },
                            tool = shown.tool,
                            state = toolState,
                            onUpdate = controller::updateTools,
                            initialEditColor = shown.editColor,
                            paperColor = currentPage?.let(controller::groundColor) ?: PaperColors.WHITE,
                            stripShown = chrome.fullStrip,
                        )
                        ChromePopover.Insert -> InsertMenu(
                            actions = InsertActions(
                                onPhoto = {
                                    chrome.popover = null
                                    launchers.pickPhoto(null)
                                },
                                onCamera = {
                                    chrome.popover = null
                                    launchers.takePhoto()
                                },
                                onSticker = {
                                    chrome.popover = null
                                    chrome.sheet = ChromeSheet.Stickers
                                },
                                onText = {
                                    chrome.popover = null
                                    controller.insertText()
                                },
                                onPageText = {
                                    chrome.popover = null
                                    controller.startPageText()
                                },
                                onSticky = {
                                    chrome.popover = null
                                    controller.insertText(stickyNotePayload())
                                },
                                onPdf = {
                                    chrome.popover = null
                                    launchers.pickPdf()
                                },
                                onNewPage = {
                                    chrome.popover = null
                                    newPage()
                                },
                                onScan = launchers.scan?.let { scan ->
                                    {
                                        chrome.popover = null
                                        scan()
                                    }
                                },
                            ),
                            paged = !infinite,
                        )
                        is ChromePopover.Context -> CanvasContextMenu(
                            canPaste = canPaste || remember(shown) { SystemClipboard.describe(context) != null },
                            onPaste = {
                                chrome.popover = null
                                paste(shown.canvasPosition)
                            },
                            onText = {
                                chrome.popover = null
                                controller.insertText(TextPayload(), shown.canvasPosition)
                            },
                            onSticky = {
                                chrome.popover = null
                                controller.insertText(stickyNotePayload(), shown.canvasPosition)
                            },
                            onImage = {
                                chrome.popover = null
                                launchers.pickPhoto(shown.canvasPosition)
                            },
                            onRoom = canvas?.makeRoom?.takeIf { it.canOpen }?.let { room ->
                                {
                                    chrome.popover = null
                                    room.open()
                                }
                            },
                        )
                        is ChromePopover.Overflow -> OverflowMenu(
                            actions = OverflowActions(
                                onExport = {
                                    chrome.popover = null
                                    chrome.sheet = ChromeSheet.Export()
                                },
                                onFind = {
                                    chrome.popover = null
                                    chrome.findOpen = true
                                },
                                onAudio = {
                                    chrome.popover = null
                                    chrome.sheet = ChromeSheet.Recordings
                                },
                                onPages = {
                                    chrome.popover = null
                                    if (compact) chrome.sheet = ChromeSheet.Pages else chrome.pagePanelOpen = true
                                },
                                onPaper = {
                                    chrome.popover = null
                                    // An imported PDF page has no paper of its own: then it is about the others.
                                    chrome.sheet = ChromeSheet.Paper(allPages = currentPage?.pdfAsset != null)
                                },
                                onToggleScrollMode = {
                                    val next = if (document?.scrollMode == ScrollMode.HORIZONTAL) ScrollMode.VERTICAL else ScrollMode.HORIZONTAL
                                    scope.launch { app.library.setScrollMode(docId, next) }
                                },
                                onZoomToFit = {
                                    chrome.popover = null
                                    controller.zoomToFit()
                                },
                                onToggleBookmark = {
                                    currentPage?.let { page -> scope.launch { app.pages.setBookmarked(page.id, !page.bookmarked, docId) } }
                                },
                                onToggleFingerDrawing = {
                                    haptics.toggle(!settings.fingersDraw)
                                    scope.launch { app.settings.update { it.withFingersDrawing(!it.fingersDraw) } }
                                },
                                onToggleReadMode = {
                                    chrome.popover = null
                                    if (chrome.readMode) endReading() else startReading()
                                },
                                onFocusMode = {
                                    chrome.popover = null
                                    chrome.focusMode = true
                                },
                                onNewWindow = {
                                    chrome.popover = null
                                    onOpenInNewWindow(docId)
                                },
                                onRemovePageText = {
                                    chrome.popover = null
                                    controller.removePageText()
                                },
                                onSplit = split?.let { host ->
                                    {
                                        chrome.popover = null
                                        if (host.panes != null) host.onClose() else chrome.sheet = ChromeSheet.SideBySide
                                    }
                                },
                                onEarlierStates = if (hasEarlierStates(currentPage?.takeIf { infinite })) {
                                    {
                                        chrome.popover = null
                                        chrome.sheet = ChromeSheet.EarlierStates
                                    }
                                } else {
                                    null
                                },
                            ),
                            splitOpen = splitPanes != null,
                            compact = compact,
                            paged = !infinite,
                            paperEditable = pages.any { it.pdfAsset == null },
                            scrollMode = document?.scrollMode ?: ScrollMode.VERTICAL,
                            bookmarked = currentPage?.bookmarked == true,
                            fingerDrawing = settings.fingersDraw,
                            readMode = chrome.readMode,
                            pageText = hasPageText,
                        )
                        is ChromePopover.TabMenu -> PopoverMenu(width = 240.dp) {
                            BnListGroup {
                                MenuRow(
                                    stringResource(R.string.editor_tab_close),
                                    icon = R.drawable.ms_close,
                                    onClick = {
                                        chrome.popover = null
                                        closeTab(shown.docId)
                                    },
                                )
                                MenuRow(
                                    stringResource(R.string.editor_menu_new_window),
                                    icon = R.drawable.ms_new_window,
                                    onClick = {
                                        chrome.popover = null
                                        onOpenInNewWindow(shown.docId)
                                    },
                                )
                                if (split != null) {
                                    if (splitPanes != null) {
                                        MenuRow(
                                            stringResource(R.string.editor_split_close),
                                            icon = R.drawable.ms_crop_landscape,
                                            onClick = {
                                                chrome.popover = null
                                                split.onClose()
                                            },
                                        )
                                    } else {
                                        MenuRow(
                                            stringResource(R.string.editor_split_open),
                                            icon = R.drawable.ms_splitscreen_right,
                                            onClick = {
                                                chrome.popover = null
                                                split.onOpen(shown.docId)
                                            },
                                        )
                                    }
                                }
                            }
                        }
                        is ChromePopover.SelectionMore -> {
                            val info = rememberLastNonNull(selection)
                            if (info != null) {
                                // some milliseconds, once for each menu that opens
                                val axes = remember(shown) { canvas?.takeIf { shown == open }?.graphDesk?.drawnAxes() }
                                SelectionMoreMenu(
                                    info = info,
                                    actions = SelectionMoreActions(
                                        onAddFunction = axes?.let {
                                            {
                                                chrome.popover = null
                                                canvas?.graphDesk?.add(it, compact)
                                            }
                                        },
                                        onToFront = { controller.reorderSelection(toFront = true) },
                                        onToBack = { controller.reorderSelection(toFront = false) },
                                        onConvertToText = {
                                            chrome.popover = null
                                            convertToText()
                                        },
                                        onSaveSticker = {
                                            chrome.popover = null
                                            // Undispatched: the picture shows what is selected now.
                                            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                                                val saved = controller.selectionBitmap(512)?.let { UserStickers(app.files).save(it) }
                                                message(if (saved != null) stickerSaved else actionFailed)
                                            }
                                        },
                                        onShareImage = {
                                            chrome.popover = null
                                            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                                                val shared = controller.selectionBitmap(2048)?.let { shareBitmap(context, app.files, it) } ?: false
                                                if (!shared) message(actionFailed)
                                            }
                                        },
                                    ),
                                )
                            }
                        }
                        is ChromePopover.TextMenu -> {
                            val info = rememberLastNonNull(textEdit)
                            if (info != null) {
                                TextMenu(
                                    kind = shown.kind,
                                    info = info,
                                    palette = toolState.penPalette,
                                    highlights = toolState.highlighterPalette,
                                    onFormat = controller::applyTextFormat,
                                    onDismiss = { chrome.popover = null },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // ------------------------------------------------------- sheets and dialogs
    SheetHost(chrome.sheet, which = { it::class }) { sheet ->
        when (sheet) {
            ChromeSheet.Pages -> PageOverviewSheet(
                docId = docId,
                pages = pages,
                currentIndex = pageIndex,
                onDismiss = { chrome.sheet = null },
                onJump = { index ->
                    chrome.sheet = null
                    controller.scrollToPage(index)
                },
                onExport = { ids -> chrome.sheet = ChromeSheet.Export(ids) },
                onTransferred = { transfer, text ->
                    chrome.sheet = null
                    announceTransfer(transfer, text)
                },
            )
            ChromeSheet.EarlierStates -> currentPage?.let { page ->
                EarlierStatesSheet(page, onDismiss = { chrome.sheet = null }) { before, text ->
                    chrome.sheet = null
                    before?.let { announceTransfer(PageTransfer.ofState(it), text) }
                }
            }
            is ChromeSheet.Paper -> PaperSheet(
                pages = pages,
                currentIndex = pageIndex,
                allPages = sheet.allPages,
                onDismiss = { chrome.sheet = null },
                onApply = { ids, spec, resize, all ->
                    chrome.sheet = null
                    scope.launch {
                        val before = pageActions.changePaper(ids, spec, resize)
                        val current = document
                        if (all && current != null) {
                            // New pages follow the paper the user just chose for the whole document.
                            app.library.updateDocument(
                                (app.library.getDocument(docId) ?: current).copy(
                                    defaultTemplate = spec.template,
                                    defaultPaperColor = spec.paperColor,
                                    defaultSpacing = spec.spacing,
                                    defaultWidth = if (resize) spec.width else current.defaultWidth,
                                    defaultHeight = if (resize) spec.height else current.defaultHeight,
                                ),
                            )
                        }
                        announceTransfer(PageTransfer.ofPaper(docId, PaperBefore(before, current.takeIf { all })), paperChanged)
                    }
                },
            )
            ChromeSheet.Stickers -> StickerSheet(
                onDismiss = { chrome.sheet = null },
                onInsert = { asset ->
                    chrome.sheet = null
                    controller.insertSticker(asset)
                },
                onEmoji = { emoji ->
                    chrome.sheet = null
                    controller.insertText(emojiPayload(emoji))
                },
            )
            is ChromeSheet.Export -> ExportSheet(
                docId = docId,
                title = title,
                currentPageId = currentPage?.id,
                pageCount = pageCount,
                selection = sheet.pageIds,
                onDismiss = { chrome.sheet = null },
                onSaved = { message(exportSaved) },
            )
            ChromeSheet.Recordings -> RecordingsSheet(docId, currentPage?.id, onDismiss = { chrome.sheet = null })
            ChromeSheet.SideBySide -> NotebookPickerDialog(
                count = 0,
                move = false,
                excludeDocId = "",
                onDismiss = { chrome.sheet = null },
                onPick = { picked ->
                    chrome.sheet = null
                    split?.onOpen(picked.id)
                },
                title = stringResource(R.string.editor_split_open),
                openTabs = tabs.map { it.docId }.filter { it != docId },
                whiteboards = true,
            )
            ChromeSheet.Documents -> NotebookPickerDialog(
                count = 0,
                move = false,
                excludeDocId = docId,
                onDismiss = { chrome.sheet = null },
                onPick = { picked ->
                    chrome.sheet = null
                    onSwitchDocument(picked.id)
                },
                title = stringResource(R.string.editor_documents_title),
                openTabs = tabs.map { it.docId }.filter { it != docId },
                whiteboards = true,
            )
        }
    }
    if (chrome.renaming) {
        RenameDialog(
            current = title,
            onDismiss = { chrome.renaming = false },
            onRename = { name ->
                chrome.renaming = false
                scope.launch { app.library.renameDocument(docId, name) }
            },
        )
    }
    hwrWaiting?.let { target ->
        HandwritingModelDialog(
            status = hwrStatus,
            onDownload = app.handwriting::downloadModel,
            onReady = {
                hwrWaiting = null
                convertToText(target)
            },
            onDismiss = { hwrWaiting = null },
        )
    }
}

/**
 * The page indicator of one pane of the split view: its own page and zoom. The inactive pane's
 * indicator steps back, which is all that marks the active pane.
 */
@Composable
private fun PanePageIndicator(
    controller: EditorController,
    active: Boolean,
    onClick: (infinite: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val document by controller.document.collectAsState()
    val pages by controller.pages.collectAsState()
    val pageIndex by controller.currentPageIndex.collectAsState()
    val zoom by controller.zoom.collectAsState()
    val pageCount = derived { pages.size }
    if (pageCount == 0) return
    val infinite = derived { document?.type == DocumentType.WHITEBOARD || pages.getOrNull(pageIndex)?.isInfinite == true }
    PageIndicator(
        pageIndex = pageIndex,
        pageCount = pageCount,
        zoom = zoom,
        infinite = infinite,
        onClick = { onClick(infinite) },
        modifier = modifier,
        quiet = !active,
    )
}

/**
 * The [room] the audio bar takes from what is there. That makes way quickly, for the bar comes to
 * its place, and goes back with the bar's edge; neither swings into the bar.
 */
@Composable
private fun roomForTheBar(room: Dp): State<Dp> {
    val motion = MaterialTheme.motionScheme
    val last = remember { arrayOf(room) }
    val spec = remember(room, motion) { (if (room > last[0]) motion.fastEffectsSpec<Dp>() else motion.slowEffectsSpec()).also { last[0] = room } }
    return animateDpAsState(room, spec, label = "roomForTheBar")
}

/** Lower by [room], which is on its way: read only while laying out. */
private fun Modifier.below(room: State<Dp>): Modifier = offset { IntOffset(0, room.value.roundToPx()) }

/** What this has once [known] says that it is something, and what is [stored] until then. */
@OptIn(ExperimentalCoroutinesApi::class)
private fun <T> StateFlow<T>.orUntilThen(stored: Flow<T>, known: (T) -> Boolean): Flow<T> =
    map(known).distinctUntilChanged().flatMapLatest { if (it) this else stored }

/** The result of [read]; who calls this composes again when the result changes, not with everything it was read from. */
@Composable
private fun <T> derived(read: () -> T): T = remember(read) { derivedStateOf(read) }.value

/** What [content] reads composes only [content] again, not what is around it. */
@Composable
private fun OwnScope(content: @Composable () -> Unit) = content()

/** For the layout: [place], and once there is none any more, the last one. What stood there fades out there. */
@Composable
private fun rememberLastPlace(place: () -> Rect?): () -> Rect {
    val last = remember { arrayOf(Rect.Zero) }
    return remember(place) { { place()?.also { last[0] = it } ?: last[0] } }
}
