package de.finnbusse.betternotes.feature.editor.chrome

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.data.PageTransfer
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.ui.components.BnFloatingSurface
import de.finnbusse.betternotes.feature.editor.graph.FormulaKeyboardState
import de.finnbusse.betternotes.feature.editor.graph.rememberFormulaKeyboardState
import kotlin.math.max
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch

internal object PagePanelDefaults {
    /**
     * The panel grows with the window. At the least it is one column of thumbnails and a row of
     * four tools; from a tablet in landscape on there are two columns.
     */
    val NarrowWidth = 208.dp
    val NarrowMaxWidth = 376.dp
    const val NARROW_FRACTION = 0.22f

    /** The same panel as a grid: three columns on a tablet in landscape, four on a larger screen. */
    val ExpandedWidth = 392.dp
    val ExpandedMaxWidth = 616.dp
    const val EXPANDED_FRACTION = 0.36f

    /** Smallest cells of the two forms. */
    val NarrowCell = 116.dp
    val GridCell = 128.dp

    /** Share of the window the expanded panel may take at most, so the page stays usable. */
    const val MAX_FRACTION = 0.45f
}

/** Width of the page panel in a window [windowWidth] wide. */
internal fun pagePanelWidth(expanded: Boolean, windowWidth: Dp): Dp =
    if (expanded) {
        val wide = (windowWidth * PagePanelDefaults.EXPANDED_FRACTION).coerceIn(PagePanelDefaults.ExpandedWidth, PagePanelDefaults.ExpandedMaxWidth)
        min(wide, windowWidth * PagePanelDefaults.MAX_FRACTION).coerceAtLeast(PagePanelDefaults.NarrowWidth)
    } else {
        (windowWidth * PagePanelDefaults.NARROW_FRACTION).coerceIn(PagePanelDefaults.NarrowWidth, PagePanelDefaults.NarrowMaxWidth)
    }

/** A swipe of [offsetPx] towards the edge (of a panel [widthPx] wide) at [velocity] px/s closes the panel. */
internal fun swipeCloses(offsetPx: Float, widthPx: Float, velocity: Float): Boolean =
    offsetPx > widthPx * 0.3f || (velocity > 1200f && offsetPx > 0f)

/**
 * Where the page panel is: how far it has slid in ([reveal], 0..1), its [width], and the room it
 * takes from the end of the window ([space], animated with it), which the canvas and the floating
 * chrome leave free. What only has to know where all this ends asks for [targetWidth], [targetSpace]
 * and [widthAs].
 */
@Stable
internal class PagePanelLayout(
    private val openState: State<Boolean>,
    private val windowState: State<Dp>,
    private val targetState: State<Dp>,
    private val revealState: State<Float>,
    private val widthState: State<Dp>,
    private val needsRoomState: MutableState<Boolean>,
) {
    val reveal: Float get() = revealState.value
    val width: Dp get() = widthState.value

    /** The width it has or is on its way to. */
    val targetWidth: Dp get() = targetState.value

    // Derived: whoever composes with it in the very composition that tells it to open would do so twice.
    private val targetSpaceState = derivedStateOf { if (openState.value) targetWidth + ChromeDefaults.Margin else 0.dp }

    /** The width of the strip, or of the [expanded] grid. */
    fun widthAs(expanded: Boolean): Dp = pagePanelWidth(expanded, windowState.value)

    /** The room it takes once it has arrived. */
    val targetSpace: Dp get() = targetSpaceState.value

    /** The current view of the panel needs the wide panel (paper chooser, contents). */
    var needsRoom: Boolean
        get() = needsRoomState.value
        set(value) {
            needsRoomState.value = value
        }

    // never negative: the spring may swing a little past closed
    val space: Dp get() = ((width + ChromeDefaults.Margin) * reveal).coerceAtLeast(0.dp)

    // Derived, so the panel is not recomposed on every frame of its slide.
    private val visibleState = derivedStateOf { revealState.value > 0f }
    val visible: Boolean get() = visibleState.value
}

/** Narrower editors are compact: no side panel, sheets instead. */
internal val CompactWidth = 600.dp

/** Lower ones are a phone lying down: the formula keyboard stands beside the page, and no bar takes two rows of it where one will do. */
internal val LowWindow = 480.dp

/** Whether the page panel shows: [open], on a window that is not compact and outside focus mode. */
internal fun pagePanelShown(open: Boolean, windowWidth: Dp, focusMode: Boolean): Boolean =
    open && windowWidth >= CompactWidth && !focusMode

/**
 * [base] plus the room the page panel takes at the end edge and the toolbar at its [dock]. Both are
 * read when the padding is asked for, so layouts that ask while measuring follow them frame by
 * frame without recomposing.
 */
internal class PanelPadding(private val base: PaddingValues, private val panel: PagePanelLayout, private val dock: DockRoom? = null) : PaddingValues {
    override fun calculateLeftPadding(layoutDirection: LayoutDirection): Dp =
        base.calculateLeftPadding(layoutDirection) + (dock?.left(layoutDirection) ?: 0.dp) + if (layoutDirection == LayoutDirection.Rtl) panel.space else 0.dp

    override fun calculateRightPadding(layoutDirection: LayoutDirection): Dp =
        base.calculateRightPadding(layoutDirection) + (dock?.right(layoutDirection) ?: 0.dp) + if (layoutDirection == LayoutDirection.Ltr) panel.space else 0.dp

    override fun calculateTopPadding(): Dp = base.calculateTopPadding() + (dock?.top ?: 0.dp)

    override fun calculateBottomPadding(): Dp = base.calculateBottomPadding() + (dock?.bottom ?: 0.dp)
}

@Composable
internal fun rememberPagePanelLayout(open: Boolean, windowWidth: Dp): PagePanelLayout {
    val needsRoom = remember { mutableStateOf(false) }
    val settings = LocalAppContainer.current.settings.settings.collectAsStateWithLifecycle()
    // Who calls this composes again when the width changes, not with every setting.
    val expanded by remember(settings) { derivedStateOf { settings.value.pagePanelExpanded } }
    val reveal = animateFloatAsState(if (open) 1f else 0f, MaterialTheme.motionScheme.defaultSpatialSpec(), label = "pagePanel")
    val target = rememberUpdatedState(pagePanelWidth(expanded || needsRoom.value, windowWidth))
    val width = animateDpAsState(target.value, MaterialTheme.motionScheme.defaultSpatialSpec(), label = "pagePanelWidth")
    val shown = rememberUpdatedState(open)
    val window = rememberUpdatedState(windowWidth)
    return remember(reveal, width) { PagePanelLayout(shown, window, target, reveal, width, needsRoom) }
}

/** As wide as the panel is just now, asked while laying out: its way to another width composes nothing. */
private fun Modifier.panelWidth(layout: PagePanelLayout): Modifier = layout { measurable, constraints ->
    val width = constraints.constrainWidth(layout.width.roundToPx())
    val panel = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
    layout(panel.width, panel.height) { panel.place(0, 0) }
}

/**
 * For what is in the panel: it has the [width] it is made for and stays at the start edge of the
 * [panel], so everything in it takes its place once and the edge that moves uncovers it.
 */
private fun Modifier.ofWidth(panel: PagePanelLayout?, width: PagePanelLayout.() -> Dp): Modifier = if (panel == null) this else layout { measurable, constraints ->
    val own = panel.width().roundToPx()
    val content = measurable.measure(constraints.copy(minWidth = own, maxWidth = own))
    layout(constraints.constrainWidth(own), content.height) { content.placeRelative(0, 0) }
}

/** What takes the whole panel: as wide as that is going to be, and for as long as it is still wider so is this. */
internal fun Modifier.atTargetWidth(panel: PagePanelLayout?): Modifier = ofWidth(panel) { maxOf(targetWidth, width) }

/** What belongs to the strip or to the [expanded] grid: it keeps that width also while it goes. */
internal fun Modifier.atWidthAs(expanded: Boolean, panel: PagePanelLayout?): Modifier = ofWidth(panel) { widthAs(expanded) }

/**
 * [pages] for the small pictures next to a page somebody writes on. What a save changes on the page
 * the pen is on ([drawnPage]) is the picture alone, below one's own hand: it comes once the pen has
 * rested for [PEN_REST_MS] or has gone on to another page, one for all the saves until then, and
 * every [PICTURE_MS] if somebody writes on and on. Everything else (another page, a new one, another
 * paper, a bookmark) is there at once.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Composable
private fun pagesOnceThePenRests(pages: List<PageEntity>, isDrawing: StateFlow<Boolean>, drawnPage: () -> String?): List<PageEntity> {
    val latest by rememberUpdatedState(pages)
    var shown by remember(isDrawing) { mutableStateOf(pages) }
    LaunchedEffect(isDrawing) {
        val resting = isDrawing.transformLatest { drawing ->
            if (!drawing) delay(PEN_REST_MS)
            emit(!drawing)
        }.onStart { emit(!isDrawing.value) }
        launch {
            combine(resting, snapshotFlow { latest }, ::Pair).collect { (rests, now) ->
                val below = if (rests) null else drawnPage()
                shown = now.withPicturesOf(shown) { it.id == below }
            }
        }
        snapshotFlow { shown != latest }.collectLatest { waits ->
            if (waits) {
                delay(PICTURE_MS)
                shown = latest
            }
        }
    }
    // Which picture comes when is decided above; the rest does not wait for that.
    return remember(pages, shown) { pages.withPicturesOf(shown) { true } }
}

/** These pages; those that are [held] and differ from [shown] in nothing but what is written on them stay as they are there. */
private inline fun List<PageEntity>.withPicturesOf(shown: List<PageEntity>, held: (PageEntity) -> Boolean): List<PageEntity> {
    val before = shown.associateBy { it.id }
    val pages = map { page ->
        before[page.id]?.takeIf { held(page) && it.copy(modifiedAt = page.modifiedAt, thumbVersion = page.thumbVersion) == page } ?: page
    }
    return if (pages == shown) shown else pages
}

/** Of [ChromeDefaults.PopoverShape]. */
private val PanelCorner = 28.dp
private val PanelShadow = 48.dp

private const val PEN_REST_MS = 2_000L
private const val PICTURE_MS = 15_000L

/** Ends higher by what [over] says, with the same corners: what lies below is not drawn. Its shadow stays beside it. */
private fun Modifier.cutAtTheEnd(over: Density.() -> Float): Modifier {
    val cut = Path()
    return drawWithContent {
        val less = over()
        if (less <= 0f) return@drawWithContent drawContent()
        val end = size.height - less
        val corner = PanelCorner.toPx()
        val far = PanelShadow.toPx()
        cut.rewind()
        cut.addRect(Rect(-far, -far, size.width + far, end - corner))
        cut.addRoundRect(RoundRect(0f, end - corner * 2, size.width, end, CornerRadius(corner)))
        clipPath(cut) { this@drawWithContent.drawContent() }
    }
}

/**
 * The page overview as a side panel: a full-height floating surface at the end edge. It is not
 * modal; the page next to it stays usable, jumps keep it open. A swipe towards the edge closes it.
 * [isDrawing] says whether the pen is at work, [drawnPage] on which page it is or was last. It ends
 * above the [keyboard] for formulas: only its drawing follows the edge of that, and what is in it is laid
 * out once, when the keyboard has got there.
 */
@Composable
internal fun PageOverviewPanel(
    layout: PagePanelLayout,
    open: Boolean,
    docId: String,
    pages: List<PageEntity>,
    isDrawing: StateFlow<Boolean>,
    drawnPage: () -> String?,
    currentIndex: Int,
    onClose: () -> Unit,
    onJump: (Int) -> Unit,
    onExport: (List<String>) -> Unit,
    onTransferred: (PageTransfer, String) -> Unit,
    modifier: Modifier = Modifier,
    name: String? = null,
    keyboard: FormulaKeyboardState = rememberFormulaKeyboardState(),
    onBackChange: ((() -> Unit)?) -> Unit = {},
) {
    if (!layout.visible) return
    val app = LocalAppContainer.current
    val shownPages = pagesOnceThePenRests(pages, isDrawing, drawnPage)
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1f else 1f
    val settings by app.settings.settings.collectAsStateWithLifecycle()
    val drag = remember { Animatable(0f) }
    var closing by remember { mutableStateOf(false) }
    LaunchedEffect(open) {
        // Opened again while it was sliding out after a swipe: back into place.
        if (open) {
            closing = false
            drag.animateTo(0f)
        }
    }
    val insets = WindowInsets.safeDrawing
    // Reopened later, the panel starts in its grid view again: drop a wish for room left over.
    DisposableEffect(layout) { onDispose { layout.needsRoom = false } }
    Box(
        modifier
            .fillMaxSize()
            .windowInsetsPadding(insets.union(keyboard.arrived.only(WindowInsetsSides.Bottom))),
        contentAlignment = Alignment.CenterEnd,
    ) {
        BnFloatingSurface(
            modifier = Modifier
                .padding(ChromeDefaults.Margin)
                .panelWidth(layout)
                .fillMaxHeight()
                .cutAtTheEnd { keyboard.edge.y - max(insets.getBottom(this), keyboard.arrived.getBottom(this)) }
                .graphicsLayer {
                    val hidden = (1f - layout.reveal) * (layout.width + ChromeDefaults.Margin * 2).toPx()
                    translationX = direction * (hidden + drag.value)
                }
                .draggable(
                    state = rememberDraggableState { delta ->
                        scope.launch { drag.snapTo((drag.value + delta * direction).coerceAtLeast(0f)) }
                    },
                    orientation = Orientation.Horizontal,
                    enabled = open && !closing,
                    onDragStopped = { velocity ->
                        if (swipeCloses(drag.value, with(density) { layout.width.toPx() }, velocity * direction)) {
                            closing = true
                            onClose()
                        } else {
                            drag.animateTo(0f)
                        }
                    },
                ),
            shape = ChromeDefaults.PopoverShape,
        ) {
            PageOverviewContent(
                docId = docId,
                pages = shownPages,
                currentIndex = currentIndex,
                onJump = onJump,
                onExport = onExport,
                layout = OverviewLayout.Panel(settings.pagePanelExpanded, layout) {
                    scope.launch { app.settings.update { it.copy(pagePanelExpanded = !it.pagePanelExpanded) } }
                },
                onTransferred = onTransferred,
                onNeedsRoom = { layout.needsRoom = it },
                onBackChange = onBackChange,
                name = name,
            )
        }
    }
}
