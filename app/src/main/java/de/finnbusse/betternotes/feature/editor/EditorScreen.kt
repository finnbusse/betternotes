package de.finnbusse.betternotes.feature.editor

import android.graphics.RectF
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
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
import androidx.compose.runtime.SideEffect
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.withResumed
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.data.IntegrityEvent
import de.finnbusse.betternotes.core.data.PageTransfer
import de.finnbusse.betternotes.core.data.PaperBefore
import de.finnbusse.betternotes.core.data.SearchRepository
import de.finnbusse.betternotes.core.data.isImported
import de.finnbusse.betternotes.core.data.withPaper
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.ScrollMode
import de.finnbusse.betternotes.core.model.TextPayload
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.core.model.ToolbarAnchor
import de.finnbusse.betternotes.core.ui.LocalFlightPage
import de.finnbusse.betternotes.core.ui.SheetHost
import de.finnbusse.betternotes.core.ui.components.BnSnackbarHost
import de.finnbusse.betternotes.core.ui.components.CanvasCovers
import de.finnbusse.betternotes.core.ui.components.IntegrityNotices
import de.finnbusse.betternotes.core.ui.components.LocalCanvasCovers
import de.finnbusse.betternotes.core.ui.components.interrupt
import de.finnbusse.betternotes.core.ui.components.isAbout
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.audio.AudioBar
import de.finnbusse.betternotes.feature.audio.AudioError
import de.finnbusse.betternotes.feature.audio.AudioState
import de.finnbusse.betternotes.feature.audio.RecordingsSheet
import de.finnbusse.betternotes.feature.audio.audioBarHeight
import de.finnbusse.betternotes.feature.audio.barVisibleFor
import de.finnbusse.betternotes.feature.audio.docId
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
import de.finnbusse.betternotes.feature.editor.chrome.DividerMenu
import de.finnbusse.betternotes.feature.editor.chrome.DocumentPill
import de.finnbusse.betternotes.feature.editor.chrome.EarlierStatesSheet
import de.finnbusse.betternotes.feature.editor.chrome.EditorChromeState
import de.finnbusse.betternotes.feature.editor.chrome.EditorLayoutState
import de.finnbusse.betternotes.feature.editor.chrome.EditorShortcut
import de.finnbusse.betternotes.feature.editor.chrome.ExportSheet
import de.finnbusse.betternotes.feature.editor.chrome.FLOATS_FROM
import de.finnbusse.betternotes.feature.editor.chrome.FindPanel
import de.finnbusse.betternotes.feature.editor.chrome.FloatingVisibility
import de.finnbusse.betternotes.feature.editor.chrome.FocusRestoreHandle
import de.finnbusse.betternotes.feature.editor.chrome.HandwritingModelDialog
import de.finnbusse.betternotes.feature.editor.chrome.InsertActions
import de.finnbusse.betternotes.feature.editor.chrome.InsertMenu
import de.finnbusse.betternotes.feature.editor.chrome.InsertTarget
import de.finnbusse.betternotes.feature.editor.chrome.LiftedTabLayer
import de.finnbusse.betternotes.feature.editor.chrome.LowWindow
import de.finnbusse.betternotes.feature.editor.chrome.NameTag
import de.finnbusse.betternotes.feature.editor.chrome.NameTags
import de.finnbusse.betternotes.feature.editor.chrome.NotebookPickerDialog
import de.finnbusse.betternotes.feature.editor.chrome.NoticePill
import de.finnbusse.betternotes.feature.editor.chrome.OverflowActions
import de.finnbusse.betternotes.feature.editor.chrome.OverflowMenu
import de.finnbusse.betternotes.feature.editor.chrome.PageActions
import de.finnbusse.betternotes.feature.editor.chrome.PageIndicator
import de.finnbusse.betternotes.feature.editor.chrome.PageOverviewPanel
import de.finnbusse.betternotes.feature.editor.chrome.PageOverviewSheet
import de.finnbusse.betternotes.feature.editor.chrome.PEN_HAS_RESTED_MS
import de.finnbusse.betternotes.feature.editor.chrome.PageRoom
import de.finnbusse.betternotes.feature.editor.chrome.PanelPadding
import de.finnbusse.betternotes.feature.editor.chrome.PaperSheet
import de.finnbusse.betternotes.feature.editor.chrome.PasteSource
import de.finnbusse.betternotes.feature.editor.chrome.PopoverSide
import de.finnbusse.betternotes.feature.editor.chrome.PopoverSlots
import de.finnbusse.betternotes.feature.editor.chrome.RenameDialog
import de.finnbusse.betternotes.feature.editor.chrome.SelectionActions
import de.finnbusse.betternotes.feature.editor.chrome.SelectionBar
import de.finnbusse.betternotes.feature.editor.chrome.SelectionMoreActions
import de.finnbusse.betternotes.feature.editor.chrome.SelectionMoreMenu
import de.finnbusse.betternotes.feature.editor.chrome.SplitChooser
import de.finnbusse.betternotes.feature.editor.chrome.SplitChooserState
import de.finnbusse.betternotes.feature.editor.chrome.StickerSheet
import de.finnbusse.betternotes.feature.editor.chrome.SystemClipboard
import de.finnbusse.betternotes.feature.editor.chrome.TabActions
import de.finnbusse.betternotes.feature.editor.chrome.TabLiftState
import de.finnbusse.betternotes.feature.editor.chrome.TabMenu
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
import de.finnbusse.betternotes.feature.editor.chrome.paperInWords
import de.finnbusse.betternotes.feature.editor.chrome.pasteSource
import de.finnbusse.betternotes.feature.editor.chrome.rememberChromeHaptics
import de.finnbusse.betternotes.feature.editor.chrome.rememberDockRoom
import de.finnbusse.betternotes.feature.editor.chrome.rememberEditorChromeState
import de.finnbusse.betternotes.feature.editor.chrome.rememberFloatingState
import de.finnbusse.betternotes.feature.editor.chrome.rememberInsertLaunchers
import de.finnbusse.betternotes.feature.editor.chrome.rememberLastNonNull
import de.finnbusse.betternotes.feature.editor.chrome.rememberPagePanelLayout
import de.finnbusse.betternotes.feature.editor.chrome.rememberPageRoom
import de.finnbusse.betternotes.feature.editor.chrome.rememberRecordingPlace
import de.finnbusse.betternotes.feature.editor.chrome.rememberToolbarDockState
import de.finnbusse.betternotes.feature.editor.chrome.replaySeekTarget
import de.finnbusse.betternotes.feature.editor.chrome.shareBitmap
import de.finnbusse.betternotes.feature.editor.chrome.shortcutFor
import de.finnbusse.betternotes.feature.editor.chrome.show
import de.finnbusse.betternotes.feature.editor.chrome.stickyNotePayload
import de.finnbusse.betternotes.feature.editor.chrome.toolbarDepth
import de.finnbusse.betternotes.feature.editor.chrome.toolbarLayout
import de.finnbusse.betternotes.feature.editor.chrome.toolbarLength
import de.finnbusse.betternotes.feature.editor.graph.FormulaKeyboardState
import de.finnbusse.betternotes.feature.editor.graph.GraphShelf
import de.finnbusse.betternotes.feature.editor.graph.rememberFormulaKeyboardState
import de.finnbusse.betternotes.feature.handwriting.HwrModelStatus
import de.finnbusse.betternotes.feature.share.ShareArrivalNotices
import de.finnbusse.betternotes.feature.welcome.tour.TourCard
import de.finnbusse.betternotes.feature.welcome.tour.TourGhost
import de.finnbusse.betternotes.feature.welcome.tour.above
import de.finnbusse.betternotes.feature.welcome.tour.rememberTour
import java.io.IOException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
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
 * @param onSwitchDocument another tab was chosen: [docId] is that document from then on
 */
@Composable
fun EditorScreen(
    docId: String,
    initialPageId: String?,
    onBack: () -> Unit,
    onSwitchDocument: (docId: String) -> Unit,
    modifier: Modifier = Modifier,
    split: SplitViewState = rememberSaveable(saver = SplitViewState.Saver) { SplitViewState() },
    markedWords: String? = null,
    layout: EditorLayoutState = rememberSaveable(saver = EditorLayoutState.Saver) { EditorLayoutState() },
) {
    val app = LocalAppContainer.current
    val desk = rememberSplitDesk { left -> app.scope.launch(Dispatchers.Main.immediate) { left.flush() } }
    // The page of a search hit is shown once, when its document first opens; one that is shown
    // again later (another width, the other tab and back) returns to where the user was.
    val hitDocId = rememberSaveable(initialPageId) { docId }
    var hitPageId by rememberSaveable(initialPageId) { mutableStateOf(initialPageId) }
    // The words of the search hit light up once, when the page has come to rest.
    var wordsToMark by rememberSaveable(initialPageId, markedWords) { mutableStateOf(markedWords) }
    val chooser = remember { SplitChooserState() }
    val lift = remember { TabLiftState() }
    // One pen: a hand resting on one half while the pen is at the other is known in both.
    val stylus = remember { StylusPresence() }
    BoxWithConstraints(modifier.fillMaxSize()) {
        // Two documents only where there is room for both; elsewhere the active one is shown and
        // the split waits.
        val axis = splitAxis(maxWidth, maxHeight)
        val wish = SplitWish.of(docId, split, axis)
        // Derived: that the desk now shows what was made for it here is nothing new.
        val scene = remember(desk, wish) { derivedStateOf { desk.scene.next(wish) } }.value
        // Every notebook has one controller for as long as one sees it, in whichever half and
        // however large: what was written can still be undone after the halves have changed places
        // or one of them has closed.
        for (paper in scene.papers) key(paper) {
            val controller = rememberEditorController(paper.docId, hitPageId.takeIf { paper.docId == hitDocId }, stylus)
            paper.controller = controller
            DisposableEffect(controller) {
                onDispose {
                    controller.onEngaged = null
                    (controller as? CanvasEditorController)?.let { layout.shelf.leave(it.graphDesk) }
                }
            }
        }
        val fraction = split.fraction
        SideEffect { desk.show(scene, fraction) }
        val active = scene.active!!.paper!!
        val controller = active.controller!!

        val showOwn by rememberUpdatedState(onSwitchDocument)
        val host = remember(scene, split.secondDocId, split.secondLeads, split.activeSide, docId, axis) { SplitHost(split, axis, docId, desk, scene, chooser, lift) { showOwn(it) } }
        // Input meant for the other half (the pen, or a finger once it is a tap, long press, stroke
        // or pan; never a resting hand) makes it the active one; the canvas handles it right away,
        // so nothing is lost.
        SideEffect {
            for (place in scene.places) {
                val engaged = if (host.isSplit && !place.leaves) ({ host.activate(place.side) }) else null
                for (paper in place.papers) {
                    paper.controller?.onEngaged = engaged.takeIf { paper === place.paper }
                    (paper.controller as? CanvasEditorController)?.isLeaving = place.leaves || paper !== place.paper
                }
            }
        }

        LaunchedEffect(controller) {
            hitPageId = null
            val words = wordsToMark ?: return@LaunchedEffect
            if (initialPageId == null || active.docId != hitDocId) return@LaunchedEffect
            controller.pages.first { pages -> pages.any { it.id == initialPageId } }
            delay(HIT_MARK_DELAY_MS)
            wordsToMark = null
            controller.markWords(app.search, hitDocId, initialPageId, words)
        }

        // Asked for from outside (a widget). What is not on screen yet comes there first, and this
        // runs once more with its controller.
        LaunchedEffect(split.wanted, scene) {
            val wanted = split.wanted ?: return@LaunchedEffect
            if (wanted.docId != active.docId || split.choosing == split.activeSide) {
                host.bring(wanted.docId)
                split.wanted = wanted
                return@LaunchedEffect
            }
            if (wanted.pageId != null) controller.scrollToPageId(wanted.pageId)
            split.wanted = null
        }
        // A notebook that is no longer there (deleted in another window) leaves its half to the other one.
        val pair = host.pair
        LaunchedEffect(pair) {
            if (pair == null) return@LaunchedEffect
            val gone = combine(pair.map { app.library.observeDocument(it) }) { documents -> documents.indexOfFirst { it == null || it.trashedAt != null } }.first { it >= 0 }
            host.close(SplitSide.entries[gone])
        }
        // Also what is covered or on its way out: nobody knows when the app comes back.
        val papers by rememberUpdatedState(scene.papers)
        LifecycleEventEffect(Lifecycle.Event.ON_STOP) { app.scope.launch(Dispatchers.Main.immediate) { papers.forEach { it.controller?.flush() } } }

        // One keyboard for formulas, below both notebooks.
        val formulaKeyboard = rememberFormulaKeyboardState()
        // What the chrome lays over the canvases, so that wet ink knows where it is not covered.
        val covers = remember { CanvasCovers() }
        val flight = LocalFlightPage.current
        val chrome = rememberEditorChromeState(layout)
        val handle = remember(chrome, host) {
            SplitHandle(
                onMenu = { byKey -> chrome.toggle(ChromePopover.Divider(byKey)) },
                onTaken = { if (chrome.popover is ChromePopover.Divider) chrome.popover = null },
                onPlaced = { chrome.dividerBounds = it },
            )
        }
        CompositionLocalProvider(LocalCanvasCovers provides covers) {
            EditorScaffold(
                docId = active.docId,
                controller = controller,
                onBack = onBack,
                onSwitchDocument = host::show,
                split = host,
                chrome = chrome,
                formulaKeyboard = formulaKeyboard,
                shelf = layout.shelf,
                canvas = { canvasModifier, padding ->
                    SplitPanes(
                        desk = desk,
                        scene = scene,
                        fraction = fraction,
                        padding = padding,
                        onSettle = host::settle,
                        onSwap = host::swap,
                        handle = handle,
                        modifier = canvasModifier,
                        stylus = stylus,
                        apart = padding::apart,
                        bar = padding.bar,
                        canvas = { place, paper, room ->
                            // Out of its card and back into it flies the page of the notebook one works
                            // on, and out of the strip that of the tab that was let go here.
                            val out = if (lift.landsOn(paper.docId, place.side)) lift.page else flight.takeIf { paper === active }
                            CompositionLocalProvider(LocalFlightPage provides out) {
                                paper.controller?.let { EditorCanvas(it, Modifier.fillMaxSize(), room, below = room::below, keyboard = formulaKeyboard.covers) }
                            }
                        },
                        chooser = { place, room ->
                            SplitChooser(
                                chooser,
                                beside = split.withOffer(docId).documentOn(place.side.other, docId),
                                covered = split.documentOn(place.side, docId).takeIf { split.isOpen },
                                used = place.chooses,
                                room = room,
                                onPick = host::pick,
                                onDismiss = host::stopChoosing,
                            )
                        },
                    )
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

/** Whoever is still in the notebook so long after back has closed the page panel has closed it for good. */
private const val STAYS_MS = 2_000L

/** The two places of a page indicator: whether it is the one that keeps clear of a toolbar at the bottom. */
private val TopAndBottom = booleanArrayOf(true, false)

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
    modifier: Modifier = Modifier,
    chrome: EditorChromeState = rememberEditorChromeState(),
    dockState: ToolbarDockState = rememberToolbarDockState(),
    split: SplitHost? = null,
    formulaKeyboard: FormulaKeyboardState = rememberFormulaKeyboardState(),
    shelf: GraphShelf = remember { GraphShelf() },
    canvas: @Composable (Modifier, PageRoom) -> Unit = { canvasModifier, padding -> EditorCanvas(controller, canvasModifier, padding, keyboard = formulaKeyboard.covers) },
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
    val zoom = key(controller) { controller.zoom.collectAsState() }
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
    // They come from the library right after the first frame, and then only what shows them composes again.
    val pageCount by remember(controller, docId) { derivedStateOf { pages.size } }
    val infinite by remember(controller, docId) { derivedStateOf { document?.type == DocumentType.WHITEBOARD || currentPage?.isInfinite == true } }
    val title by remember(controller, docId) { derivedStateOf { document?.title.orEmpty() } }
    val textEditing = derived { textEdit != null }
    val pageActions = remember(app, docId) { PageActions(app, docId) }
    var origin by remember { mutableStateOf(Offset.Zero) }
    /** Waiting for the handwriting model: whose selection is to become text once it is there. */
    var hwrWaiting by remember { mutableStateOf<EditorController?>(null) }
    var recognizing by remember { mutableStateOf(false) }
    val stylusKnownAtOpen = remember { app.settings.settings.value.stylusSeen }
    // Every document on screen: one, or those of the two halves (the active one is [controller]).
    val onScreen = split?.panes
    val panes = remember(onScreen, docId, controller) { onScreen ?: listOf(SplitPane(docId, controller)) }
    val isSplit = split?.isSplit == true
    val hasTwo = panes.any { it.docId != docId }
    val lift = split?.lift
    var rootWidth by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl

    /** Where [pane]'s canvas starts in the root (its events and geometry are relative to it). */
    fun originOf(pane: SplitPane): Offset = origin + pane.origin
    val currentController by rememberUpdatedState(controller)
    fun canvasOrigin(): Offset = originOf(panes.firstOrNull { it.controller === controller } ?: return origin)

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
    val scratched = stringResource(R.string.gestures_scratched)
    val graphWords = GraphWords(stringResource(R.string.graph_discarded), stringResource(R.string.graph_change_discarded), undoLabel)

    fun message(text: String, show: (() -> Unit)? = null) {
        scope.launch {
            snackbar.interrupt()
            val done = snackbar.showSnackbar(text, showLabel.takeIf { show != null }, duration = SnackbarDuration.Short)
            if (done == SnackbarResult.ActionPerformed) show?.invoke()
        }
    }

    // The set square, the graph and making room.
    val pageTools = rememberPageTools(controller, panes, chrome, scope)

    // The tour through somebody's first page, while it runs on this notebook.
    val tour = rememberTour(controller, docId, remember(panes) { panes.mapTo(HashSet()) { it.docId } }, isSplit, chrome, ::canvasOrigin)

    /** The pane showing [id], the active one first (both may show the same document); null when none does. */
    fun paneOf(id: String): SplitPane? = panes.firstOrNull { it.docId == id && it.controller === controller } ?: panes.firstOrNull { it.docId == id }

    // ---------------------------------------------------------------- effects
    LaunchedEffect(docId) { app.library.openTab(docId) }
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
                        splitNow?.let { host -> host.panes.firstOrNull { it.docId == ended.docId }?.let { host.activate(it.side) } }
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
    // One for each notebook, and it goes on when the one beside it changes: whatever is said or offered in between is not lost.
    for (pane in panes) key(pane.controller) {
        val paneNow by rememberUpdatedState(pane)
        val discarded = remember { DiscardedGraphs(pane.controller) }
        DisposableEffect(Unit) { onDispose { discarded.leave(shelf) } }
        LaunchedEffect(Unit) {
            pane.controller.events.collect { event ->
                when (event) {
                    is EditorEvent.OpenUri -> if (!openLink(context, event.uri)) message(linkFailed)
                    is EditorEvent.Message -> message(event.text, event.show)
                    is EditorEvent.GraphDiscarded -> launch { discarded.offer(event.graph, chrome, snackbar, graphWords) }
                    is EditorEvent.ScratchedOut -> launch { offerScratchedBack(pane.controller, snackbar, scratched, undoLabel, event.step) }
                    is EditorEvent.ContextMenu -> {
                        val room = pane.controller.roomBelow(event)
                        // The long press may have made this pane the active one just now: the menu
                        // opens once the chrome acts on it.
                        val active = withTimeoutOrNull(500) { snapshotFlow { currentController }.first { it === pane.controller } }
                        room?.looked()
                        if (active != null) {
                            val at = event.position + originOf(paneNow)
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
    val keepsScreenOn = derived { settings.keepScreenOn }
    DisposableEffect(view, keepsScreenOn) {
        view.keepScreenOn = keepsScreenOn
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
            if (drawing) {
                chrome.onStroke()
                lift?.cancel()
            } else {
                delay(PEN_HAS_RESTED_MS)
            }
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

    fun closeTab(id: String, side: SplitSide? = null) {
        val shown = split?.tabPair
        if (side != null && shown != null && shown.first == shown.last) {
            // One of two halves with the same notebook: that stays open in the other one.
            split.close(side)
            return
        }
        // One of the two halves, also on a window that shows only one of them for now: the other
        // notebook stays, alone.
        if (split?.closeNotebook(id) == true) {
            scope.launch { app.library.closeTab(id) }
            return
        }
        scope.launch {
            val index = tabs.indexOfFirst { it.docId == id }
            app.library.closeTab(id)
            if (id == docId) {
                val next = tabs.getOrNull(index + 1) ?: tabs.getOrNull(index - 1)
                when {
                    next == null || next.docId == docId -> onBack()
                    split != null -> split.follow(next.docId)
                    else -> onSwitchDocument(next.docId)
                }
            }
        }
    }

    /** Another notebook: beside a second one it is chosen in its half, and while a half asks already, from all there are. */
    fun addNotebook() {
        when {
            split?.isSplit != true -> chrome.sheet = ChromeSheet.Documents
            split.state.choosing != null -> split.chooser.all = true
            else -> split.choose(split.state.activeSide)
        }
    }

    /** Looks for something in the notebook one works on: nobody chooses another one meanwhile, the panel would lie over it. */
    fun find() {
        if (split?.isSplit == true && split.state.choosing != null) split.stopChoosing()
        chrome.findOpen = true
    }
    val asks = split?.isSplit == true && split.state.choosing != null
    LaunchedEffect(asks) { if (asks) chrome.findOpen = false }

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
                split?.activate(pane.side)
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
                split?.lift?.cancel() == true -> true
                chrome.dismissTransient() -> true
                textEdit != null -> {
                    controller.finishTextEditing()
                    true
                }
                split?.leaveChooser() == true -> true
                chrome.pagesBack?.invoke() != null -> true
                cropping -> {
                    controller.finishCrop(false)
                    true
                }
                selection != null -> {
                    controller.clearSelection()
                    true
                }
                panes.any { it.openRoom != null } -> {
                    panes.forEach { it.openRoom?.close() }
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
            EditorShortcut.FIND -> find()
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

    // The next notebook opens with the page panel as it was left in the last one, also when the app has
    // been ended since.
    fun keepPages(open: Boolean) = app.scope.launch { app.settings.update { it.copy(pagePanelOpen = open) } }
    var leaving by remember { mutableStateOf<Job?>(null) }
    fun showPages(open: Boolean) {
        leaving?.cancel()
        chrome.pagePanelOpen = open
        // A compact window has a sheet for the pages; what is said about the panel is said elsewhere.
        if (with(density) { rootWidth.toDp() } >= CompactWidth) keepPages(open)
    }

    // The panel is closed by back once nothing above it wants back (registered first, so it yields).
    // Only while it is shown: a compact window or focus mode hides an open panel. That can be the first
    // of two steps out of the notebook, and then nobody has closed it: it counts for who stays.
    OwnScope {
        BackHandler(enabled = derived { rootWidth > 0 && pagePanelShown(chrome.pagePanelOpen, with(density) { rootWidth.toDp() }, chrome.focusMode) }) {
            chrome.pagePanelOpen = false
            leaving?.cancel()
            leaving = scope.launch {
                delay(STAYS_MS)
                keepPages(false)
            }
        }
    }
    val paperChanged = stringResource(R.string.undo_paper_changed)
    val paperNotChanged = stringResource(R.string.paper_not_changed)
    fun announceTransfer(transfer: PageTransfer, text: String) {
        scope.launch { offerTransferUndo(snackbar, app.pages, transfer, text, undoLabel, actionFailed) }
    }

    // What lies above the keyboard for formulas goes before that does, with Back as with Escape.
    val isCovered = derived { split?.isInTheWay == true || chrome.popover != null || chrome.findOpen || textEdit != null || cropping || selection != null || chrome.pagesBack != null || panes.any { it.openRoom != null } }
    val escapes = isCovered || chrome.focusMode || chrome.readMode
    BackHandler(enabled = escapes) { shortcut(EditorShortcut.ESCAPE) }

    // ----------------------------------------------------------------- layout
    // The shortcuts of a keyboard are the editor's again as soon as nobody types any more: neither in a
    // field of the chrome nor on a page. An editor on its way out takes them from nobody: what comes in
    // its place may be the search, with its keyboard.
    val focus = remember { FocusRequester() }
    var hasFocus by remember { mutableStateOf(false) }
    val screen = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    // watched and not composed: whatever takes them away and is gone again would compose all of this twice
    LaunchedEffect(textEditing, screen) {
        if (!textEditing) snapshotFlow { hasFocus }.filter { !it }.collect { screen.withResumed { runCatching { focus.requestFocus() } } }
    }
    val imeVisible = WindowInsets.isImeVisible
    // A keyboard that has come for the search of a half that asks is there for that half ([searched]) until
    // it has gone again, and takes nothing from the page beside it. Typing on that page is something else.
    val keys = WindowInsets.ime
    val hasKeys = derived { keys.getBottom(density) > 0 }
    var searched by remember { mutableStateOf<SplitSide?>(null) }
    val searches = split?.takeIf { asks && imeVisible && it.chooser.searches }?.state?.choosing
    LaunchedEffect(searches, hasKeys) { if (searches != null) searched = searches else if (!hasKeys) searched = null }
    val searching = searched != null && !textEditing
    val systemInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout)
    val withoutKeys = systemInsets.asPaddingValues()
    val insetsOf = if (searching) systemInsets else WindowInsets.safeDrawing
    val insets = insetsOf.asPaddingValues()
    val layoutDirection = LocalLayoutDirection.current

    BoxWithConstraints(
        modifier
            .fillMaxSize()
            .background(BnTheme.backdrop)
            .onGloballyPositioned {
                origin = it.positionInRoot()
                rootWidth = it.size.width
            }
            .onFocusChanged { hasFocus = it.hasFocus }
            .focusRequester(focus)
            .focusable()
            .onPreviewKeyEvent { event ->
                // a field of text has the keys for itself, on the page and wherever else one is typed in
                val isTyped = textEdit != null || chrome.findOpen || view.onCheckIsTextEditor()
                if (!isTyped && !(isCovered && event.key == Key.Escape) && formulaKeyboard.onKey(event)) return@onPreviewKeyEvent true
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val action = shortcutFor(event.key, event.isCtrlPressed, event.isShiftPressed, textEdit != null)
                action != null && shortcut(action)
            }
            .pointerInput(panes, lift) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    tour.touched(down.type)
                    // A tap beside a menu closes it and leaves no dot on the page.
                    if (chrome.onRootPress(down.position + origin)) panes.forEach { it.controller.onPressTaken(down.uptimeMillis) }
                    // Whoever touches the editor finds a sheet that is still on its way where it belongs.
                    lift?.land()
                }
            },
    ) {
        val compact = maxWidth < CompactWidth
        val windowWidth = maxWidth
        val windowHeight = maxHeight
        // The edge the toolbar has, not the one it is held over: page and chrome move once, when it is let go.
        val anchor = dockState.anchor
        val pagePanelOpen = pagePanelShown(chrome.pagePanelOpen, windowWidth, chrome.focusMode)
        val pagePanel = rememberPagePanelLayout(pagePanelOpen, windowWidth)
        // Beside the panel a window can have as little room for its bars as a compact one.
        val narrow = windowWidth - pagePanel.targetSpace < CompactWidth
        val margin = if (compact) ChromeDefaults.CompactMargin else ChromeDefaults.Margin
        val topChrome = ChromeDefaults.Margin + ChromeDefaults.PillHeight + ChromeDefaults.Gap
        // The room a toolbar at the top or bottom takes with any tool, also while it is collapsed:
        // neither the page nor what keeps clear of the toolbar moves when a tool is chosen.
        val sideInsets = insets.calculateStartPadding(layoutDirection) + insets.calculateEndPadding(layoutDirection)
        fun toolbarAlong(width: Dp) = toolbarLayout(vertical = false, maxWidth = width - sideInsets - pagePanel.targetSpace - margin * 2, maxHeight = maxHeight, toolState)
        val twoRows by remember(windowWidth, pagePanel, sideInsets, margin, toolState) {
            derivedStateOf { !toolbarAlong(windowWidth).single }
        }
        val alongEdge = ChromeDefaults.PillHeight + ChromeDefaults.Gap + if (twoRows) ChromeDefaults.PillHeight + ChromeDefaults.Gap else 0.dp
        val topDock = if (anchor == ToolbarAnchor.TOP) alongEdge else 0.dp
        val bottomDock = if (anchor == ToolbarAnchor.BOTTOM) alongEdge else 0.dp
        // The rooms of the panel and of the toolbar are animated: they are read only while laying out
        // (PanelPadding), so the page and the chrome follow them without recomposing.
        val dockRoom = rememberDockRoom(anchor, along = alongEdge)
        // The page goes on as low as the higher one of the two keyboards; what stands beside it takes nothing of it.
        val lower = insetsOf.union(formulaKeyboard.covers.only(WindowInsetsSides.Bottom)).asPaddingValues()
        val chromePadding = remember(lower, topChrome) { ChromePadding(lower, top = topChrome) }
        val besideChrome = remember(chromePadding, pagePanel, dockRoom) { PanelPadding(chromePadding, pagePanel, dockRoom) }
        // What comes to a place waits until what was there has gone: the handle of focus mode and the
        // actions have one corner, the pill of read mode and the toolbar one edge.
        val handleState = rememberFloatingState(chrome.focusMode)
        val chromeShown = !chrome.focusMode && derived { handleState.isGone }
        val actionsState = rememberFloatingState(chromeShown)
        // Same rule as the audio bar itself: playback of another document's recording shows nothing.
        // In the split view the bar of a recording or playback in either pane stays.
        val audioDoc = panes.firstOrNull { audioState.barVisibleFor(it.docId) }?.docId ?: docId
        // Whose it is, where another notebook is in sight as well.
        val audioTitle = audioState.docId?.let { id -> tabs.firstOrNull { it.docId == id } }?.title?.takeIf { it.isNotBlank() && panes.any { pane -> pane.docId != audioState.docId } }
        // Measured, while recording and while playing: the player is higher than a pill, and wraps on a phone.
        val barHeights = remember { mutableStateMapOf<Boolean, Int>() }
        val barWidth = windowWidth - sideInsets - pagePanel.targetSpace - margin * 2
        val isRecording = audioState is AudioState.Recording
        val barHeight = barHeights[isRecording]?.let { with(density) { it.toDp() } } ?: audioBarHeight(isRecording, barWidth, windowHeight < LowWindow)
        val audioRoom = if (audioState.barVisibleFor(audioDoc)) barHeight + ChromeDefaults.Gap else 0.dp
        // Pills glide out of the way of the bar and back with its edge, which takes its place without a swing; read only
        // while laying out. The toolbar and the page never do: the bar finds its place where they leave one.
        val pillRoom = roomForTheBar(audioRoom)
        val noticeRoom = roomForTheBar(if (chromeShown) audioRoom else 0.dp)
        // The canvas with the formula keyboard, what is free of it, and what gives way as long as that is there: a toolbar
        // at the top does, and the bar of a recording has its place. In focus mode there is none.
        val graphRoom = pageTools.rememberRoom(IntSize(constraints.maxWidth, constraints.maxHeight), insets, pagePanel, margin, if (chromeShown) audioRoom else 0.dp, formulaKeyboard)
        val isBuilding = pageTools.graphing != null
        val isBelow = isBuilding && split?.isStacked == true && panes.any { it.controller === pageTools.graphing && it.side == SplitSide.END }
        val pageRoom = rememberPageRoom(
            besideChrome,
            remember(panes) { panes.map { it.controller.isDrawing } },
            apart = {
                when {
                    split?.isStacked != true -> pagePanel.space
                    // The lower half has room for its search or its graph above the keyboard, and the upper one gives way.
                    searched == SplitSide.END -> with(density) { keys.getBottom(this).toDp() }
                    isBelow -> with(density) { formulaKeyboard.covers.getBottom(this).toDp() }
                    else -> 0.dp
                }
            },
            bar = { noticeRoom.value },
        )
        val panelRoom = remember(pagePanel) { PanelPadding(PaddingValues(), pagePanel) }
        val beside = remember(panelRoom, insets, formulaKeyboard, margin, density) { BesideKeyboard(formulaKeyboard, insets, panelRoom, margin - ChromeDefaults.Gap, density) }
        canvas(Modifier.fillMaxSize(), pageRoom)
        if (split != null) OwnScope {
            val barEnd = with(density) { (insets.calculateTopPadding() + margin + ChromeDefaults.PillHeight).toPx() }
            val ids = remember(tabs) { tabs.map { it.docId } }
            SideEffect { split.lift.attach(split, ids, origin, origin.y + barEnd, rtl) { order -> scope.launch { app.library.reorderTabs(order) } } }
            LaunchedEffect(ids) { split.lift.onStored(ids) }
            LiftedTabLayer(split.lift)
        }

        Box(Modifier.fillMaxSize().padding(panelRoom).windowInsetsPadding(WindowInsets.safeDrawing)) {
            // Where the chrome goes on below the first row; also what a toolbar at a side has above it, as it has a pill below it.
            val topRow = margin + ChromeDefaults.PillHeight + ChromeDefaults.Gap
            val bottomRow = margin + ChromeDefaults.PillHeight
            // Room for a message above whatever is at the bottom.
            val messageRoom = margin + maxOf(bottomDock, ChromeDefaults.PillHeight + ChromeDefaults.Gap)
            // On narrow windows a bottom toolbar spans the width: the page indicator moves up.
            // Derived: the chrome recomposes when the answer flips, not whenever something it rests on changes.
            // While the panel makes room it comes down once that is there.
            fun sideRoom(): Dp = (windowWidth - sideInsets - maxOf(pagePanel.space, pagePanel.targetSpace) - toolbarAlong(windowWidth).length) / 2
            val indicatorOnTop by remember(anchor, windowWidth, pagePanel, sideInsets, margin, toolState) {
                derivedStateOf { anchor == ToolbarAnchor.BOTTOM && sideRoom() < 112.dp }
            }

            // What has come into a half says its name there for a moment.
            val names = remember { NameTags() }

            // Top row: document pill and actions pill, each from its corner.
            Row(
                Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(beside.room).padding(margin).graphicsLayer { alpha = secondaryAlpha() },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.weight(1f)) {
                    FloatingVisibility(chromeShown, if (rtl) Modifier.along(beside) else Modifier, origin = Alignment.TopStart) {
                        DocumentPill(
                            title = title,
                            activeDocId = docId,
                            tabs = tabs,
                            onBack = onBack,
                            actions = TabActions(
                                onRename = { chrome.renaming = docId },
                                onSwitch = { id, side ->
                                    when {
                                        side == null || split == null -> onSwitchDocument(id)
                                        // The notebook under the chooser is seen again.
                                        side == split.state.choosing -> split.pick(id)
                                        else -> split.activate(side)
                                    }
                                },
                                onClose = ::closeTab,
                                onMenu = { id, side, bounds -> chrome.popover = ChromePopover.TabMenu(id, bounds, side) },
                                sides = { id -> split?.sidesFor(id, tabs.size).orEmpty() },
                                onPut = { id, side -> split?.put(id, side) },
                                onWhere = names::again,
                                stacked = split?.isStacked == true,
                            ),
                            onAdd = ::addNotebook,
                            narrow = narrow,
                            pair = split?.tabPair,
                            lift = lift?.takeIf { split.axis != null && (tabs.size > 1 || split.state.isSplit) },
                            modifier = Modifier.onGloballyPositioned { chrome.tabsBounds = it.boundsInRoot() },
                        )
                    }
                }
                Spacer(Modifier.width(ChromeDefaults.Gap))
                FloatingVisibility(chromeShown, if (rtl) Modifier else Modifier.along(beside), origin = Alignment.TopEnd, state = actionsState) {
                    ActionsPill(
                        canUndo = canUndo && !chrome.readMode,
                        canRedo = canRedo && !chrome.readMode,
                        onUndo = controller::undo,
                        onRedo = controller::redo,
                        onAudio = { chrome.sheet = ChromeSheet.Recordings },
                        onPages = { if (compact) chrome.sheet = ChromeSheet.Pages else showPages(!chrome.pagePanelOpen) },
                        onOverflow = { chrome.toggle(ChromePopover.Overflow(it)) },
                        compact = compact,
                        narrow = narrow,
                        overflowOpen = chrome.popover is ChromePopover.Overflow,
                        pagesOpen = pagePanelOpen,
                        modifier = Modifier.onGloballyPositioned { chrome.actionsBounds = it.boundsInRoot() },
                    )
                }
            }

            // Below it and a toolbar there: audio transport, find panel, running work.
            val recordingPlace = rememberRecordingPlace(
                dockState,
                room = barWidth,
                depth = toolbarDepth(twoRows),
                isBeside = anchor.isVertical && derived {
                    val band = windowHeight - withoutKeys.calculateTopPadding() - withoutKeys.calculateBottomPadding() - topRow - bottomRow
                    (band - toolbarLayout(vertical = true, maxWidth = windowWidth, maxHeight = band, toolState).length) / 2 < audioRoom
                },
                givesWay = isBuilding,
            )
            AudioBar(
                audioDoc,
                Modifier.padding(beside.room).along(beside, HALF).then(recordingPlace.modifier(topRow, margin)).onSizeChanged { chrome.audioWidth = it.width }.graphicsLayer { alpha = secondaryAlpha() },
                visible = chromeShown,
                title = audioTitle,
                isLow = windowHeight < LowWindow,
                onHeight = { recording, px -> if (px > 0) barHeights[recording] = px },
            )
            FloatingVisibility(
                chrome.findOpen && chromeShown,
                // Below the audio bar when one is shown, so the two never overlap.
                Modifier.align(Alignment.TopEnd).padding(beside.room).along(beside).padding(top = topRow, start = margin, end = margin).below(pillRoom).padding(dockRoom.beside),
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
                Modifier
                    .align(Alignment.TopCenter)
                    .padding(beside.room)
                    .along(beside, HALF)
                    .padding(top = topRow)
                    .padding(horizontal = ChromeDefaults.Gap)
                    .offset { IntOffset(0, (noticeRoom.value + dockRoom.top).roundToPx()) },
                origin = Alignment.TopCenter,
            ) {
                NoticePill(rememberLastNonNull(notice).orEmpty(), busy = true)
            }

            // Page indicator; in the split view one per half, in its outer corner. It makes room for the
            // toolbar that is held over the top: let go there, that is at the top itself.
            val numberOnTop = indicatorOnTop && !derived { dockState.dragAnchor == ToolbarAnchor.TOP }
            val stacked = split?.axis == Orientation.Vertical
            // The keyboard is for the half that asks: what stands above it would only lie over what one looks for there.
            val typing = textEditing && imeVisible || searching || isBuilding
            // Above the keyboard the hits reach to where the number stands, and the grip of making room has its whole edge.
            // In a narrow window, and in a low one, the card of the tour has the place of the number.
            val numbers = !typing && !(chrome.findOpen && imeVisible) && !((compact || windowHeight < LowWindow) && derived { tour.isOnTop })
            for (side in SplitSide.entries) key(side) {
                // Where it is seen: while the halves pass each other the numbers are gone, and change meanwhile.
                val here = derived { panes.firstOrNull { isSplit && it.sideNow == side } }
                val pane = rememberLastNonNull(here)
                val isOffered = split?.state?.offer != null
                LaunchedEffect(here?.docId, isOffered, names.asked(side)) { if (!isOffered) names.onHalf(side, here?.docId) }
                val upper = stacked && side == SplitSide.START
                // The end of the upper half is in the middle of the window, where a toolbar at the side is.
                val atStart = if (stacked) upper && anchor == ToolbarAnchor.END else side == SplitSide.START
                // It has two places and is never on its way between them: it goes at one and comes at the other.
                if (pane != null) for (aside in TopAndBottom) {
                    // Aside of a toolbar that spans the window: at the top, or above it where another half is at the top.
                    val onTop = aside && !stacked
                    val hasRoom = when {
                        upper -> !aside
                        !aside -> !indicatorOnTop
                        stacked -> indicatorOnTop
                        else -> numberOnTop && !(chrome.findOpen && side == SplitSide.END)
                    }
                    val corner = BiasAlignment(if (atStart) -1f else 1f, if (onTop) -1f else 1f)
                    val stands = here != null && chromeShown && hasRoom
                    FloatingVisibility(
                        stands && numbers && derived { here.openRoom == null },
                        when {
                            onTop -> Modifier.align(corner).padding(top = topRow, start = margin, end = margin).below(pillRoom)
                            upper -> Modifier.align(corner).padding(margin).above(pane, split, insets)
                            else -> Modifier.align(corner).padding(margin).padding(bottom = if (aside) bottomDock else 0.dp)
                        },
                        origin = corner,
                        waits = stands && isBuilding,
                    ) {
                        // Beside a toolbar at the same edge there is as much room as that leaves.
                        val besideToolbar = !upper && !aside && anchor == ToolbarAnchor.BOTTOM
                        PanePageIndicator(
                            controller = pane.controller,
                            active = pane.controller === controller,
                            // At the top it would lie over the first line of the page.
                            tag = NameTag(names.isShown(side) && !onTop, atStart) {
                                val panel = if (stacked || side == SplitSide.END) maxOf(pagePanel.space, pagePanel.targetSpace) else 0.dp
                                val half = (pane.bounds?.width?.toDp() ?: windowWidth) - panel - margin * 2
                                if (besideToolbar) minOf(half, sideRoom() - margin - ChromeDefaults.Gap) else half
                            },
                            onClick = { infinitePane ->
                                val wasActive = pane.controller === controller
                                split?.activate(pane.side)
                                when {
                                    infinitePane -> pane.controller.zoomToFit()
                                    // Open for the other notebook, the panel shows the pages of this one.
                                    else -> showPages(!wasActive || !chrome.pagePanelOpen)
                                }
                            },
                            modifier = Modifier.graphicsLayer { alpha = secondaryAlpha() * (1f - pane.fade) },
                        )
                    }
                }
            }
            for (onTop in TopAndBottom) OwnScope {
                val stands = !isSplit && chromeShown && (if (onTop) numberOnTop && !chrome.findOpen else !indicatorOnTop) && derived { pageCount > 0 }
                FloatingVisibility(
                    stands && numbers && derived { panes.none { it.openRoom != null } },
                    if (onTop) Modifier.align(Alignment.TopEnd).padding(top = topRow, end = margin).below(pillRoom) else Modifier.align(Alignment.BottomEnd).padding(margin),
                    origin = if (onTop) Alignment.TopEnd else Alignment.BottomEnd,
                    waits = stands && isBuilding,
                ) {
                    PageIndicator(
                        pageIndex = pageIndex,
                        pageCount = pageCount,
                        zoom = zoom::value,
                        infinite = infinite,
                        onClick = {
                            when {
                                infinite -> controller.zoomToFit()
                                compact -> chrome.sheet = ChromeSheet.Pages
                                else -> showPages(!chrome.pagePanelOpen)
                            }
                        },
                        modifier = Modifier.graphicsLayer { alpha = secondaryAlpha() },
                    )
                }
            }

            // The tool pill; it steps back entirely while reading.
            val readState = rememberFloatingState(chrome.readMode && chromeShown)
            val hasToolbar = chromeShown && !chrome.readMode && derived { readState.isGone }
            val toolbarShown = hasToolbar && !(if (anchor == ToolbarAnchor.TOP) textEditing && imeVisible || isBuilding else typing)
            val toolbarState = rememberFloatingState(toolbarShown)
            // For a keyboard it only fades: the two are nowhere near each other, and nothing else moves there.
            val fades = remember { BooleanArray(1) }
            if (isBuilding) fades[0] = true
            LaunchedEffect(isBuilding, toolbarState) {
                if (!isBuilding) snapshotFlow { toolbarState.isIdle && toolbarState.currentState }.first { it }.also { fades[0] = false }
            }
            FloatingVisibility(
                toolbarShown,
                state = toolbarState,
                from = if (fades[0]) 1f else FLOATS_FROM,
                origin = when (anchor) {
                    ToolbarAnchor.TOP -> Alignment.TopCenter
                    ToolbarAnchor.BOTTOM -> Alignment.BottomCenter
                    ToolbarAnchor.START -> Alignment.CenterStart
                    ToolbarAnchor.END -> Alignment.CenterEnd
                },
                waits = hasToolbar && isBuilding,
            ) {
                // Reading begins with the hand, and a graph gives back the pen: the toolbar that goes still looks as it was used,
                // and out of sight it becomes what it will be when it is back.
                val rests = rememberRests(isBuilding)
                val tools = rememberLastNonNull(toolState.takeUnless { !(toolbarShown || rests) || chrome.readMode || it.active == Tool.PAN }) ?: toolState
                val isShown by rememberUpdatedState(toolbarShown)
                val current by rememberUpdatedState(toolState)
                val toolbarActions = remember(controller, pageTools, chrome, dockState, haptics, infinite) {
                    ToolbarActions(
                        onToolTap = { tool -> pageTools.onToolTap(tool, current.active, controller::selectTool) },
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
                        onOpenOptions = { index -> chrome.popover = ChromePopover.ToolOptions(current.active, index) },
                        onInsertText = { sticky -> controller.insertText(if (sticky) stickyNotePayload() else TextPayload()) },
                        onPageText = if (infinite) null else ({ controller.startPageText() }),
                        onActiveToolBounds = { if (isShown) chrome.activeToolBounds = it },
                        onInsertBounds = { if (isShown) chrome.insertBounds = it },
                        onFullStrip = { chrome.fullStrip = it },
                        insertInView = chrome.insertInView,
                    )
                }
                ToolbarDock(
                    state = dockState,
                    onAnchorChange = { edge -> scope.launch { app.settings.update { it.copy(toolbarAnchor = edge) } } },
                    margin = margin,
                    topReserved = topRow,
                    // Counts at the sides only, and there the page indicator is at the bottom.
                    bottomReserved = bottomRow,
                    modifier = Modifier.graphicsLayer { alpha = toolbarAlpha() },
                    collapsed = chrome.toolbarCollapsed,
                    length = { edge, maxWidth, maxHeight -> toolbarLength(edge.isVertical, maxWidth, maxHeight, tools, toolbarActions) },
                    inUse = toolbarShown,
                    onBounds = { if (isShown) chrome.dockBounds = it },
                    onTaken = { chrome.popover = null },
                ) { docked ->
                    ToolPill(docked, tools, toolbarActions, onTools = { dockState.tools = it })
                }
            }

            // Read mode: a quiet pill in place of the tool pill, which also ends it.
            FloatingVisibility(
                chrome.readMode && chromeShown && derived { toolbarState.isGone },
                Modifier.align(Alignment.BottomCenter).padding(bottom = margin).padding(horizontal = ChromeDefaults.Gap),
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
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(beside.room)
                    .along(beside, HALF)
                    .above(formulaKeyboard, insets, rests = messageRoom + ChromeDefaults.Gap, clear = margin)
                    .padding(horizontal = ChromeDefaults.Gap),
                origin = Alignment.BottomCenter,
            ) {
                NoticePill(
                    stringResource(R.string.editor_stylus_hint),
                    icon = R.drawable.ms_stylus_note,
                    actionLabel = stringResource(R.string.action_ok),
                    onAction = { chrome.stylusHint = false },
                )
            }

            // The tour says what comes next in the place of that hint, and at the top where a page is pulled up from below.
            for (onTop in TopAndBottom) TourCard(
                tour, onTop, isNarrow = compact, isLow = windowHeight < LowWindow, isTyping = imeVisible,
                if (onTop) {
                    Modifier.align(Alignment.TopCenter).padding(beside.room).along(beside, HALF).padding(top = topRow + topDock, start = margin, end = margin).below(pillRoom)
                } else {
                    Modifier.align(Alignment.BottomCenter).padding(beside.room).along(beside, HALF)
                        .above(formulaKeyboard, insets, rests = if (anchor == ToolbarAnchor.BOTTOM) messageRoom else margin, clear = margin).padding(horizontal = margin)
                },
                strength = ::secondaryAlpha,
                onGraph = { pageTools.axes(graphRoom)?.invoke() },
                onClose = { tour.end(onGone = onBack) },
            )

            // Selection / crop bar next to the selection. Its place is read while laying out: a drag, or
            // the page scrolling below it, moves the bar and composes nothing.
            OwnScope {
                val shownSelection = rememberLastNonNull(derived { selection?.copy(bounds = Rect.Zero) })
                if (shownSelection != null) {
                    ContextBarLayout(
                        rememberLastPlace { selection?.bounds?.translate(canvasOrigin()) },
                        Modifier.padding(beside.room).windowInsetsPadding(formulaKeyboard.covers.only(WindowInsetsSides.Bottom)),
                        topInset = { topRow - margin + topDock + pillRoom.value },
                        bottomInset = if (isBuilding) 0.dp else bottomDock,
                        // The knob that turns the selection stands above it; the crop frame has none.
                        gapAbove = if (cropping) 16.dp else 44.dp,
                        clearOf = tour::covers,
                    ) {
                        val rests = derived { selection?.transforming == false && !isDrawing && !controller.isSelectionMeasured }
                        ContextBarVisibility(rests && !textEditing && !chrome.readMode) {
                            if (cropping) {
                                CropBar(onCancel = { controller.finishCrop(false) }, onApply = { controller.finishCrop(true) })
                            } else {
                                SelectionBar(
                                    info = shownSelection,
                                    palette = toolState.penPalette,
                                    actions = SelectionActions(
                                        onRecolor = controller::recolorSelection,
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
                                compact = compact,
                            )
                        }
                    }
                    if (imeVisible) {
                        Box(Modifier.align(Alignment.BottomCenter).padding(horizontal = margin, vertical = ChromeDefaults.Gap)) { bar() }
                    } else {
                        ContextBarLayout(
                            rememberLastPlace { textEdit?.bounds?.translate(canvasOrigin()) },
                            Modifier.padding(beside.room).windowInsetsPadding(formulaKeyboard.covers.only(WindowInsetsSides.Bottom)),
                            topInset = { topRow - margin + topDock + pillRoom.value },
                            bottomInset = if (isBuilding) 0.dp else bottomDock,
                            clearOf = tour::covers,
                        ) { bar() }
                    }
                }
            }

            // Focus mode: only this small handle remains.
            FloatingVisibility(
                chrome.focusMode && derived { actionsState.isGone },
                Modifier.align(Alignment.TopEnd).padding(beside.room).along(beside).padding(margin),
                origin = Alignment.TopEnd,
                state = handleState,
            ) {
                FocusRestoreHandle({ chrome.focusMode = false }, recording = (audioState as? AudioState.Recording)?.let { !it.paused }, strength = { if (stepBack) 0.3f else 0.8f })
            }

            BnSnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(beside.room).along(beside, HALF).above(formulaKeyboard, insets, rests = messageRoom, clear = margin).above(tour::covers, ChromeDefaults.Gap))
        }

        // The hand that shows the moves of the tour, over the page and the tools it points at.
        TourGhost(tour, origin = { canvasOrigin() - origin })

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
                onClose = { showPages(false) },
                onJump = { index -> controller.scrollToPage(index) },
                onExport = { ids -> chrome.sheet = ChromeSheet.Export(ids) },
                onTransferred = ::announceTransfer,
                name = title.takeIf { hasTwo },
                keyboard = formulaKeyboard,
                onBackChange = { chrome.pagesBack = it },
            )
        }

        // The keyboard for formulas, over the whole width of the window. Its Back comes before that of
        // what was there already, but after that of what was opened above it.
        OwnScope {
            FormulasOf(
                pageTools, panes, formulaKeyboard, graphRoom,
                activate = { split?.activate(it) },
                rejectsPalms = { settings.palmRejection },
                isCovered = isCovered,
            )
        }
        BringBackGraphs(pageTools, panes, chrome, shelf, snackbar, graphWords, onSwitchDocument)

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
                // Below the line between notebooks that lie one above the other: over it is the bar of the upper one.
                shown is ChromePopover.Divider && split?.isStacked == true -> PopoverSide.BELOW
                shown is ChromePopover.SelectionMore || shown is ChromePopover.TextMenu || shown is ChromePopover.Divider -> PopoverSide.ABOVE
                else -> PopoverSide.BELOW
            }
            key(shown::class) {
                AnchoredPopover(
                    visible = shown == open,
                    anchor = { chrome.anchorOf(shown) },
                    side = side,
                    modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.union(formulaKeyboard.covers)),
                    avoid = { if (fromDock) chrome.dockBounds else chrome.anchorOf(shown) },
                    topMargin = if (side == PopoverSide.START || side == PopoverSide.END) topChrome else ChromeDefaults.Margin,
                    // One that makes room for another has no say any more.
                    onBounds = { if (chrome.popover == null || chrome.popover == shown) chrome.popoverBounds = it },
                ) {
                    when (shown) {
                        is ChromePopover.ToolOptions -> ToolOptions(
                            tool = shown.tool,
                            state = toolState,
                            onUpdate = controller::updateTools,
                            initialEditColor = shown.editColor,
                            paperColor = currentPage?.let(controller::groundColor) ?: PaperColors.WHITE,
                            stripShown = chrome.fullStrip,
                            setSquare = pageTools.isSetSquareOn(shown),
                            onSetSquare = pageTools.setSquare(graphRoom, depth = if (audioRoom > 0.dp && anchor == ToolbarAnchor.TOP) toolbarDepth(twoRows) + ChromeDefaults.Gap else 0.dp) { chrome.dockBounds.translate(-canvasOrigin()) },
                            onAxes = pageTools.axes(graphRoom),
                            onRoom = if (shown.tool == Tool.LASSO) pageTools.makeRoom() else null,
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
                            onRoom = pageTools.makeRoom(),
                        )
                        is ChromePopover.Overflow -> OverflowMenu(
                            actions = OverflowActions(
                                onExport = {
                                    chrome.popover = null
                                    chrome.sheet = ChromeSheet.Export()
                                },
                                onFind = {
                                    chrome.popover = null
                                    find()
                                },
                                onAudio = {
                                    chrome.popover = null
                                    chrome.sheet = ChromeSheet.Recordings
                                },
                                onPages = {
                                    chrome.popover = null
                                    if (compact) chrome.sheet = ChromeSheet.Pages else showPages(true)
                                },
                                onPaper = {
                                    chrome.popover = null
                                    // An imported PDF page has no paper of its own: then it is about the others.
                                    chrome.sheet = ChromeSheet.Paper(allPages = currentPage?.isImported == true)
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
                                onRemovePageText = {
                                    chrome.popover = null
                                    controller.removePageText()
                                },
                                onSplit = split?.takeIf { it.axis != null }?.let { host ->
                                    {
                                        chrome.popover = null
                                        if (host.isSplit) host.end() else host.choose(SplitSide.END)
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
                            splitOpen = isSplit,
                            compact = compact,
                            narrow = narrow,
                            paged = !infinite,
                            paper = paperInWords(pages),
                            scrollMode = document?.scrollMode ?: ScrollMode.VERTICAL,
                            bookmarked = currentPage?.bookmarked == true,
                            fingerDrawing = settings.fingersDraw,
                            readMode = chrome.readMode,
                            pageText = hasPageText,
                        )
                        is ChromePopover.TabMenu -> TabMenu(
                            docId = shown.docId,
                            side = shown.side,
                            split = split,
                            alone = tabs.size < 2,
                            onRename = { chrome.renaming = shown.docId },
                            onClose = { closeTab(shown.docId, shown.side) },
                            onDone = { chrome.popover = null },
                        )
                        is ChromePopover.Divider -> if (split != null) DividerMenu(split, shown.byKey, onDone = { chrome.popover = null })
                        is ChromePopover.SelectionMore -> {
                            val info = rememberLastNonNull(selection)
                            if (info != null) {
                                val graph = pageTools.rememberGraphRow(shown, isOpen = shown == open, graphRoom)
                                SelectionMoreMenu(
                                    info = info,
                                    actions = SelectionMoreActions(
                                        onGraph = graph?.onClick,
                                        changesGraph = graph?.isKnown == true,
                                        onAdapt = controller::setSelectionAdapts,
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
                        val before = try {
                            pageActions.changePaper(ids, spec, resize)
                        } catch (_: IOException) {
                            // No room for the copy of an own paper; nothing has changed.
                            snackbar.showSnackbar(paperNotChanged)
                            return@launch
                        }
                        val current = document
                        if (all && current != null) {
                            // New pages follow the paper the user just chose for the whole document.
                            val latest = app.library.getDocument(docId) ?: current
                            app.library.updateDocument(latest.withPaper(if (resize || spec.own != null) spec else spec.copy(width = latest.defaultWidth, height = latest.defaultHeight)))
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
    chrome.renaming?.let { id ->
        RenameDialog(
            current = if (id == docId) title else tabs.firstOrNull { it.docId == id }?.title.orEmpty(),
            onDismiss = { chrome.renaming = null },
            onRename = { name ->
                chrome.renaming = null
                scope.launch { app.library.renameDocument(id, name) }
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
 * The page indicator of one half of the split view: its own page and zoom. That of the half that is
 * not the active one steps back.
 */
@Composable
private fun PanePageIndicator(
    controller: EditorController,
    active: Boolean,
    tag: NameTag,
    onClick: (infinite: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val document by controller.document.collectAsState()
    val pages by controller.pages.collectAsState()
    val pageIndex by controller.currentPageIndex.collectAsState()
    val zoom = controller.zoom.collectAsState()
    val pageCount = derived { pages.size }
    if (pageCount == 0) return
    val infinite = derived { document?.type == DocumentType.WHITEBOARD || pages.getOrNull(pageIndex)?.isInfinite == true }
    PageIndicator(
        pageIndex = pageIndex,
        pageCount = pageCount,
        zoom = zoom::value,
        infinite = infinite,
        onClick = { onClick(infinite) },
        modifier = modifier,
        quiet = !active,
        name = derived { document?.title.orEmpty() },
        tag = tag,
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

/** While a graph [isBuilding]: the formula keyboard is there and nothing moves any more, so what gives way to it can change out of sight. */
@Composable
private fun rememberRests(isBuilding: Boolean): Boolean {
    var rests by remember { mutableStateOf(false) }
    LaunchedEffect(isBuilding) {
        if (isBuilding) delay(RESTS_MS)
        rests = isBuilding
    }
    return isBuilding && rests
}

private const val RESTS_MS = 600L

/** What the chrome leaves at the top, and a margin at the bottom, beside the [insets] of the window: they are read only while laying out. */
private class ChromePadding(private val insets: PaddingValues, private val top: Dp) : PaddingValues {
    override fun calculateLeftPadding(layoutDirection: LayoutDirection): Dp = insets.calculateLeftPadding(layoutDirection)
    override fun calculateTopPadding(): Dp = insets.calculateTopPadding() + top
    override fun calculateRightPadding(layoutDirection: LayoutDirection): Dp = insets.calculateRightPadding(layoutDirection)
    override fun calculateBottomPadding(): Dp = insets.calculateBottomPadding() + ChromeDefaults.Margin
}

/**
 * What of the chrome stays while the [keyboard] stands at the right edge of the window. It is laid out once
 * beside that, and drawn where the edge of the keyboard leaves it just now ([along]). [insets] and [panel] are
 * what the chrome keeps clear of anyway; its own margin may lie under the keyboard by [under].
 */
private class BesideKeyboard(
    private val keyboard: FormulaKeyboardState, private val insets: PaddingValues, private val panel: PaddingValues, private val under: Dp, private val density: Density,
) {
    private fun roomFor(covered: Float): Float = with(density) {
        val taken = insets.calculateRightPadding(LayoutDirection.Ltr) + panel.calculateRightPadding(LayoutDirection.Ltr) + under
        (covered - taken.toPx()).coerceAtLeast(0f)
    }

    /** Read only while laying out. */
    val room: PaddingValues = object : PaddingValues {
        override fun calculateLeftPadding(layoutDirection: LayoutDirection): Dp = 0.dp
        override fun calculateTopPadding(): Dp = 0.dp
        override fun calculateRightPadding(layoutDirection: LayoutDirection): Dp = with(density) { roomFor(keyboard.beside.toFloat()).toDp() }
        override fun calculateBottomPadding(): Dp = 0.dp
    }

    /** So far to the right of its place in that room the edge of the keyboard is, px; read only while drawing. */
    val shift: Float get() = roomFor(keyboard.beside.toFloat()) - roomFor(keyboard.edge.x)
}

/** Goes with the edge of a keyboard at the side, by [part] of its way: something in the middle has [HALF] of it. */
private fun Modifier.along(beside: BesideKeyboard, part: Float = 1f): Modifier = graphicsLayer { translationX = beside.shift * part }

private const val HALF = .5f

/**
 * [rests] above the lower edge of the chrome, and [clear] above the [keyboard] where its edge is higher than that
 * just now: read only while drawing. [insets] is what the window has around its chrome.
 */
private fun Modifier.above(keyboard: FormulaKeyboardState, insets: PaddingValues, rests: Dp, clear: Dp): Modifier =
    graphicsLayer { translationY = -(keyboard.edge.y - insets.calculateBottomPadding().toPx() + (clear - rests).toPx()).coerceAtLeast(0f) }.padding(bottom = rests)

/** Lower by [room], which is on its way: read only while laying out. */
private fun Modifier.below(room: State<Dp>): Modifier = offset { IntOffset(0, room.value.roundToPx()) }

/** At the end of the half in which [pane] lies, wherever that is now: read only while laying out. [insets] is what the window has around its chrome. */
private fun Modifier.above(pane: SplitPane, split: SplitHost?, insets: PaddingValues): Modifier = offset {
    val height = split?.desk?.windowSize?.height ?: 0
    val below = height - (pane.bounds?.bottom ?: height)
    IntOffset(0, -(below - insets.calculateBottomPadding().roundToPx()).coerceAtLeast(0))
}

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
