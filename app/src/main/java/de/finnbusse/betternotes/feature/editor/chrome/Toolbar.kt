package de.finnbusse.betternotes.feature.editor.chrome

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.EraserMode
import de.finnbusse.betternotes.core.model.LaserMode
import de.finnbusse.betternotes.core.model.LassoMode
import de.finnbusse.betternotes.core.model.PenStyle
import de.finnbusse.betternotes.core.model.ShapeKind
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.core.model.ToolState
import de.finnbusse.betternotes.core.model.ToolbarAnchor
import de.finnbusse.betternotes.core.ui.StepContent
import de.finnbusse.betternotes.core.ui.components.BnFloatingSurface
import de.finnbusse.betternotes.core.ui.components.BnIconButton
import java.util.Locale

/** The tools of the floating toolbar in display order. */
internal val ToolbarTools = listOf(Tool.PEN, Tool.HIGHLIGHTER, Tool.ERASER, Tool.LASSO, Tool.SHAPE, Tool.TEXT, Tool.LASER)

@DrawableRes
internal fun toolIcon(tool: Tool, penStyle: PenStyle, filled: Boolean): Int = when (tool) {
    Tool.PEN -> when (penStyle) {
        PenStyle.FOUNTAIN -> if (filled) R.drawable.ms_stylus_fountain_pen_fill else R.drawable.ms_stylus_fountain_pen
        PenStyle.BALLPOINT -> if (filled) R.drawable.ms_ink_pen_fill else R.drawable.ms_ink_pen
        PenStyle.FELT -> if (filled) R.drawable.ms_ink_marker_fill else R.drawable.ms_ink_marker
        PenStyle.PENCIL -> if (filled) R.drawable.ms_stylus_pencil_fill else R.drawable.ms_stylus_pencil
    }
    Tool.HIGHLIGHTER -> if (filled) R.drawable.ms_ink_highlighter_fill else R.drawable.ms_ink_highlighter
    Tool.ERASER -> if (filled) R.drawable.ms_ink_eraser_fill else R.drawable.ms_ink_eraser
    Tool.LASSO -> if (filled) R.drawable.ms_lasso_select_fill else R.drawable.ms_lasso_select
    Tool.SHAPE -> if (filled) R.drawable.ms_shapes_fill else R.drawable.ms_shapes
    Tool.TEXT -> if (filled) R.drawable.ms_title_fill else R.drawable.ms_title
    Tool.LASER -> if (filled) R.drawable.ms_stylus_laser_pointer_fill else R.drawable.ms_stylus_laser_pointer
    Tool.PAN -> if (filled) R.drawable.ms_pan_tool_fill else R.drawable.ms_pan_tool
}

@StringRes
internal fun toolLabel(tool: Tool): Int = when (tool) {
    Tool.PEN -> R.string.editor_tool_pen
    Tool.HIGHLIGHTER -> R.string.editor_tool_highlighter
    Tool.ERASER -> R.string.editor_tool_eraser
    Tool.LASSO -> R.string.editor_tool_lasso
    Tool.SHAPE -> R.string.editor_tool_shape
    Tool.TEXT -> R.string.editor_tool_text
    Tool.LASER -> R.string.editor_tool_laser
    Tool.PAN -> R.string.editor_tool_pan
}

@DrawableRes
internal fun shapeIcon(kind: ShapeKind): Int = when (kind) {
    ShapeKind.AUTO -> R.drawable.ms_draw_abstract
    ShapeKind.LINE -> R.drawable.ms_horizontal_rule
    ShapeKind.ARROW -> R.drawable.ms_north_east
    ShapeKind.RECTANGLE -> R.drawable.ms_square
    ShapeKind.ELLIPSE -> R.drawable.ms_circle
    ShapeKind.TRIANGLE -> R.drawable.ms_change_history
}

@StringRes
internal fun shapeLabel(kind: ShapeKind): Int = when (kind) {
    ShapeKind.AUTO -> R.string.editor_shape_auto
    ShapeKind.LINE -> R.string.editor_shape_line
    ShapeKind.ARROW -> R.string.editor_shape_arrow
    ShapeKind.RECTANGLE -> R.string.editor_shape_rectangle
    ShapeKind.ELLIPSE -> R.string.editor_shape_ellipse
    ShapeKind.TRIANGLE -> R.string.editor_shape_triangle
}

/** Fixed colours offered for the laser pointer. */
internal val LaserColors = listOf(0xFFFF3B30.toInt(), 0xFF34C759.toInt(), 0xFF0A84FF.toInt())

/** Callbacks of the floating toolbar. */
internal class ToolbarActions(
    val onToolTap: (Tool) -> Unit,
    val onInsert: () -> Unit,
    /** Folds the toolbar to its active tool, or unfolds it. */
    val onCollapse: (Boolean) -> Unit,
    val onUpdate: ((ToolState) -> ToolState) -> Unit,
    /** Open the active tool's options, optionally straight at the colour picker for a palette index. */
    val onOpenOptions: (editColor: Int?) -> Unit,
    val onInsertText: (sticky: Boolean) -> Unit,
    val onActiveToolBounds: (Rect) -> Unit,
    val onInsertBounds: (Rect) -> Unit,
    /** Whether all quick settings of the active tool are in sight; its options then leave them out. */
    val onFullStrip: (Boolean) -> Unit = {},
    /** Starts or continues page text on the current page; null where there are no pages (whiteboards). */
    val onPageText: (() -> Unit)? = null,
    /** Brings the button for inserting into sight, where the toolbar is longer than its place. */
    val insertInView: BringIntoViewRequester = BringIntoViewRequester(),
)

/**
 * How the toolbar lays itself out in the space it has. This depends on the window alone, never on
 * the active tool: the tools must not move under the pen when another one is chosen.
 */
@Immutable
internal data class ToolbarLayout(
    val buttonSize: Dp,
    /** Length of the pill with the tools only. */
    val tools: Dp,
    /** Tools and quick settings share one pill, whatever tool is active. */
    val single: Boolean,
    /** Length the toolbar is placed by: the longest it gets with any tool. */
    val length: Dp,
)

internal fun toolbarLayout(vertical: Boolean, maxWidth: Dp, maxHeight: Dp, state: ToolState): ToolbarLayout {
    val buttonSize = if (!vertical && maxWidth < 420.dp) 40.dp else ChromeDefaults.ButtonSize
    val tools = GripLength + ChromeDefaults.PillPadding + (buttonSize + 2.dp) * (ToolbarTools.size + 1) + HairlineLength
    val longest = maxOf(state.penPalette.size + state.penWidths.size, state.highlighterPalette.size, ShapeKind.entries.size, 2 + LaserColors.size)
    val available = if (vertical) maxHeight else maxWidth
    val full = tools + HairlineLength + StripItemLength(vertical) * longest
    val single = full <= available
    // On a short side dock the pen keeps two quick settings, its colour and its width.
    val length = if (single) full else if (vertical) tools + HairlineLength + StripItemLength(true) * 2 else tools
    return ToolbarLayout(buttonSize, tools, single, minOf(length, available))
}

/** How far a toolbar at the top or bottom reaches into the window: in [twoRows] the quick settings have a pill of their own. */
internal fun toolbarDepth(twoRows: Boolean): Dp = ChromeDefaults.PillHeight + if (twoRows) StripGap + ChromeDefaults.PillHeight else 0.dp

/** The quick settings of the active tool that are in the pill with the tools. */
private fun inlineItems(layout: ToolbarLayout, vertical: Boolean, state: ToolState, actions: ToolbarActions): List<StripItem> = when {
    layout.single -> stripItems(state, compact = false, actions = actions)
    vertical -> stripItems(state, compact = true, actions = actions)
    else -> emptyList()
}

private fun toolPillLength(layout: ToolbarLayout, vertical: Boolean, inline: Int): Dp =
    // Behind the last button, the one to insert, there is no gap.
    layout.tools - 2.dp + if (inline == 0) 0.dp else HairlineLength + StripItemLength(vertical) * inline

/** How long the pill with the tools is at an edge with this much room. */
internal fun toolbarLength(vertical: Boolean, maxWidth: Dp, maxHeight: Dp, state: ToolState, actions: ToolbarActions): DockLength {
    val layout = toolbarLayout(vertical, maxWidth, maxHeight, state)
    val seen = toolPillLength(layout, vertical, inlineItems(layout, vertical, state, actions).size)
    val row = if (vertical || layout.single) 0.dp else stripPillLength(stripItems(state, compact = false, actions = actions).size)
    return DockLength(layout.length, minOf(seen, if (vertical) maxHeight else maxWidth), minOf(row, maxWidth - StripEdge * 2))
}

/** How long the pill is that the quick settings have for themselves, with so many [items]. */
private fun stripPillLength(items: Int): Dp = ChromeDefaults.PillPadding * 2 + StripItemLength(false) * items

/** What is at least beside the pill of the quick settings. */
private val StripEdge = 12.dp

/**
 * The floating tool pill of the design specimen: tools as icon buttons (the active one filled on
 * an ink circle), a hairline, the quick settings of the active tool (colour swatches, width
 * dots, mode toggles) and the insert button. Lays itself out horizontally or vertically for the
 * edge it is [docked] at, moves the quick settings into a second pill when one row is too narrow,
 * and folds to the active tool alone. [onTools] hears where in all this the pill with the tools
 * is, whenever it is measured.
 */
@Composable
internal fun ToolPill(
    docked: Docked,
    toolState: ToolState,
    actions: ToolbarActions,
    modifier: Modifier = Modifier,
    onTools: (IntRect) -> Unit = {},
) {
    val vertical = docked.anchor.isVertical
    val maxWidth = docked.maxWidth
    val maxHeight = docked.maxHeight
    val collapsed = docked.collapsed
    val folding = docked.folding
    val tool = toolState.active
    val layout = toolbarLayout(vertical, maxWidth, maxHeight, toolState)
    val buttonSize = layout.buttonSize
    val single = layout.single
    val available = if (vertical) maxHeight else maxWidth
    val fullStrip = !collapsed && (single || !vertical)
    SideEffect { actions.onFullStrip(fullStrip) }
    // Horizontal: split into two pills when too narrow. Vertical: condense the quick settings.
    val inline = inlineItems(layout, vertical, toolState, actions)
    val detached = if (!collapsed && !single && !vertical) stripItems(toolState, compact = false, actions = actions) else emptyList()
    // Scrolling is only attached when the pill really is too long: a scroll container would
    // otherwise swallow the drags that move the toolbar.
    val toolsOverflow = toolPillLength(layout, vertical, inline.size) > available
    val stripOverflow = stripPillLength(detached.size) > maxWidth - StripEdge * 2

    // Everything but the active tool; composed for as long as any of it is there.
    val unfolded = !collapsed || !folding.isFolded
    val open = remember(folding) { { folding.open } }
    val inlineFolding = rememberFolding(inline.isEmpty())
    val inlineThere = remember(folding, inlineFolding) { { minOf(folding.open, inlineFolding.open) } }

    val disc = rememberInkDisc(tool)
    val haptics = rememberChromeHaptics()
    val pillPadding = remember(vertical, open) { GripPadding(vertical, open) }
    val toolsPill = @Composable {
        BnFloatingSurface {
            Axis(
                vertical,
                Modifier
                    .padding(pillPadding)
                    .then(
                        when {
                            !toolsOverflow -> Modifier
                            vertical -> Modifier.heightIn(max = maxHeight - ChromeDefaults.PillPadding * 2).verticalScroll(rememberScrollState(), enabled = !collapsed)
                            else -> Modifier.widthIn(max = maxWidth - ChromeDefaults.PillPadding * 2).horizontalScroll(rememberScrollState(), enabled = !collapsed)
                        },
                    )
                    .inkDisc(disc),
            ) {
                if (unfolded) Foldable(collapsed, open) { Grip(vertical) { actions.onCollapse(true) } }
                ToolbarTools.forEach { item ->
                    val active = item == tool
                    if (active || unfolded) key(item) {
                        Foldable(collapsed && !active, if (active) Whole else open) {
                            ToolButton(
                                tool = item,
                                disc = disc,
                                icon = toolIcon(item, toolState.penStyle, filled = false),
                                selectedIcon = toolIcon(item, toolState.penStyle, filled = true),
                                label = if (collapsed) stringResource(R.string.editor_toolbar_expand) else stringResource(toolLabel(item)),
                                onClick = {
                                    if (collapsed) {
                                        actions.onCollapse(false)
                                    } else {
                                        if (!active) {
                                            haptics.tick()
                                            disc.onTapped(item)
                                        }
                                        actions.onToolTap(item)
                                    }
                                },
                                modifier = Modifier
                                    .padding(if (vertical) PaddingVerticalGap else PaddingHorizontalGap)
                                    .then(if (active) Modifier.onGloballyPositioned { actions.onActiveToolBounds(it.boundsInRoot()) } else Modifier),
                                size = buttonSize,
                                selected = active && !collapsed,
                            )
                        }
                    }
                }
                val strip = rememberLastNonNull(QuickSettings(tool, inline).takeIf { inline.isNotEmpty() })
                if (unfolded && strip != null && !(inline.isEmpty() && inlineFolding.isFolded)) {
                    Foldable(collapsed || inline.isEmpty(), inlineThere) {
                        Axis(vertical) {
                            Hairline(vertical)
                            QuickStrip(strip, vertical)
                        }
                    }
                }
                if (unfolded) Foldable(collapsed, open) {
                    Axis(vertical) {
                        Hairline(vertical)
                        BnIconButton(
                            icon = R.drawable.ms_add,
                            label = stringResource(R.string.editor_insert),
                            onClick = actions.onInsert,
                            modifier = Modifier.bringIntoViewRequester(actions.insertInView).onGloballyPositioned { actions.onInsertBounds(it.boundsInRoot()) },
                            size = buttonSize,
                        )
                    }
                }
            }
        }
    }
    val below = docked.anchor == ToolbarAnchor.TOP
    val detachedStrip = rememberLastNonNull(QuickSettings(tool, detached).takeIf { detached.isNotEmpty() })
    val stripPill = @Composable {
        FloatingVisibility(
            detached.isNotEmpty(),
            Modifier.padding(horizontal = StripEdge, vertical = StripGap),
            origin = if (below) Alignment.TopCenter else Alignment.BottomCenter,
        ) {
            BnFloatingSurface {
                Row(
                    Modifier
                        .padding(ChromeDefaults.PillPadding)
                        .then(
                            if (stripOverflow) {
                                Modifier.widthIn(max = maxWidth - ChromeDefaults.PillPadding * 2 - StripEdge * 2).horizontalScroll(rememberScrollState())
                            } else {
                                Modifier
                            },
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    detachedStrip?.let { QuickStrip(it, vertical = false) }
                }
            }
        }
    }
    // The quick settings sit on the side facing the page. Both pills stay themselves when that changes.
    Layout(
        content = {
            toolsPill()
            stripPill()
        },
        modifier = modifier,
    ) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val tools = measurables[0].measure(loose)
        val strip = measurables.getOrNull(1)?.measure(loose)
        // The pill with the tools may be shorter than the toolbar; the strip has its middle where that of the toolbar is.
        val half = docked.placed(tools.width) / 2
        val middle = if (layoutDirection == LayoutDirection.Rtl) tools.width - half else half
        val stripLeft = if (strip == null) 0 else middle - strip.width / 2
        val left = maxOf(0, -stripLeft)
        val stripHeight = strip?.height ?: 0
        val top = if (below) 0 else stripHeight
        onTools(IntRect(IntOffset(left, top), IntSize(tools.width, tools.height)))
        layout(maxOf(left + tools.width, left + stripLeft + (strip?.width ?: 0)), tools.height + stripHeight) {
            // Placed last is on top: the shadow of the upper one falls behind the lower one.
            if (below) tools.place(left, top)
            strip?.place(left + stripLeft, if (below) tools.height else 0)
            if (!below) tools.place(left, top)
        }
    }
}

/** The active tool: it is there whatever the toolbar does. */
private val Whole: () -> Float = { 1f }

/** Around the tools. The grip reaches the edge of the pill; the less there is of it, the more the button has the padding of all pills. */
private class GripPadding(private val vertical: Boolean, private val open: () -> Float) : PaddingValues {
    private val padding = ChromeDefaults.PillPadding
    private val begin: Dp get() = padding * (1f - open()).coerceIn(0f, 1f)

    override fun calculateLeftPadding(layoutDirection: LayoutDirection): Dp = if (!vertical && layoutDirection == LayoutDirection.Ltr) begin else padding
    override fun calculateRightPadding(layoutDirection: LayoutDirection): Dp = if (!vertical && layoutDirection == LayoutDirection.Rtl) begin else padding
    override fun calculateTopPadding(): Dp = if (vertical) begin else padding
    override fun calculateBottomPadding(): Dp = padding
}

private val GripLength = 26.dp

/** The last part of the grip before the pen, where a tap does nothing: beside the pen one misses easily. */
private val GripClearance = 4.dp
private val HairlineLength = 13.dp

/** Between the pill with the tools and the one with their quick settings. */
private val StripGap = 4.dp
private val PaddingHorizontalGap = PaddingValues(horizontal = 1.dp)
private val PaddingVerticalGap = PaddingValues(vertical = 1.dp)

@Suppress("FunctionName")
private fun StripItemLength(vertical: Boolean): Dp = if (vertical) 44.dp else 40.dp

/** Small grip: tells that the pill can be dragged; a tap collapses it. */
@Composable
private fun Grip(vertical: Boolean, onClick: () -> Unit) {
    val label = stringResource(R.string.editor_toolbar_collapse)
    val length = GripLength - GripClearance
    Box(
        Modifier
            .padding(end = if (vertical) 0.dp else GripClearance, bottom = if (vertical) GripClearance else 0.dp)
            .size(if (vertical) 44.dp else length, if (vertical) length else 44.dp)
            .clip(CircleShape)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = ripple(bounded = false, radius = 18.dp),
                role = Role.Button,
                onClickLabel = label,
                onClick = onClick,
            )
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(if (vertical) 18.dp else 4.dp, if (vertical) 4.dp else 18.dp)
                .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f), CircleShape),
        )
    }
}

// ------------------------------------------------------------------------------------ quick strip

/** One control of the quick settings next to the tools. */
private sealed interface StripItem {
    data class Swatch(val color: Int, val selected: Boolean, val editable: Boolean, val onClick: () -> Unit) : StripItem
    data class Width(val widthPt: Float, val selected: Boolean, val onClick: () -> Unit) : StripItem
    data class Toggle(
        @DrawableRes val icon: Int,
        @DrawableRes val selectedIcon: Int,
        @StringRes val label: Int,
        val selected: Boolean,
        val onClick: () -> Unit,
    ) : StripItem
}

/**
 * Quick settings of the active tool. The [compact] form (vertical toolbar on a short screen)
 * keeps one control per kind; everything else stays one tap away in the options popover.
 */
private fun stripItems(state: ToolState, compact: Boolean, actions: ToolbarActions): List<StripItem> {
    val update = actions.onUpdate
    return when (state.active) {
        Tool.PEN -> {
            val pen = state.pen
            val swatches = if (compact) {
                listOf(StripItem.Swatch(pen.color, selected = true, editable = false) { actions.onOpenOptions(null) })
            } else {
                state.penPalette.mapIndexed { index, color ->
                    val selected = color == pen.color
                    StripItem.Swatch(color, selected, editable = true) {
                        if (selected) actions.onOpenOptions(index) else update { it.withPen(it.pen.copy(color = color)) }
                    }
                }
            }
            val widths = if (compact) {
                val current = matchingPreset(state.penWidths, pen.width)
                val next = state.penWidths[(current + 1).mod(state.penWidths.size)]
                listOf(StripItem.Width(pen.width, selected = true) { update { it.withPen(it.pen.copy(width = next)) } })
            } else {
                state.penWidths.map { width ->
                    StripItem.Width(width, selected = matchingPreset(listOf(width), pen.width) == 0) {
                        update { it.withPen(it.pen.copy(width = width)) }
                    }
                }
            }
            swatches + widths
        }
        Tool.HIGHLIGHTER -> if (compact) {
            listOf(StripItem.Swatch(state.highlighterColor, selected = true, editable = false) { actions.onOpenOptions(null) })
        } else {
            state.highlighterPalette.mapIndexed { index, color ->
                val selected = color == state.highlighterColor
                StripItem.Swatch(color, selected, editable = true) {
                    if (selected) actions.onOpenOptions(index) else update { it.copy(highlighterColor = color) }
                }
            }
        }
        Tool.ERASER -> {
            val stroke = StripItem.Toggle(
                R.drawable.ms_stroke_full, R.drawable.ms_stroke_full_fill, R.string.editor_eraser_stroke,
                state.eraserMode == EraserMode.STROKE,
            ) { update { it.copy(eraserMode = EraserMode.STROKE) } }
            val pixel = StripItem.Toggle(
                R.drawable.ms_stroke_partial, R.drawable.ms_stroke_partial_fill, R.string.editor_eraser_pixel,
                state.eraserMode == EraserMode.PIXEL,
            ) { update { it.copy(eraserMode = EraserMode.PIXEL) } }
            val highlighterOnly = StripItem.Toggle(
                R.drawable.ms_ink_highlighter, R.drawable.ms_ink_highlighter_fill, R.string.editor_eraser_highlighter_only,
                state.eraserHighlighterOnly,
            ) { update { it.copy(eraserHighlighterOnly = !it.eraserHighlighterOnly) } }
            if (compact) {
                listOf(if (state.eraserMode == EraserMode.STROKE) pixel.copy(selected = false) else stroke.copy(selected = false))
            } else {
                listOf(stroke, pixel, highlighterOnly)
            }
        }
        Tool.LASSO -> {
            val free = StripItem.Toggle(
                R.drawable.ms_lasso_select, R.drawable.ms_lasso_select_fill, R.string.editor_lasso_freeform,
                state.lassoMode == LassoMode.FREEFORM,
            ) { update { it.copy(lassoMode = LassoMode.FREEFORM) } }
            val rect = StripItem.Toggle(
                R.drawable.ms_select, R.drawable.ms_select_fill, R.string.editor_lasso_rectangle,
                state.lassoMode == LassoMode.RECTANGLE,
            ) { update { it.copy(lassoMode = LassoMode.RECTANGLE) } }
            if (compact) {
                listOf(if (state.lassoMode == LassoMode.FREEFORM) rect.copy(selected = false) else free.copy(selected = false))
            } else {
                listOf(free, rect)
            }
        }
        Tool.SHAPE -> if (compact) {
            listOf(
                StripItem.Toggle(shapeIcon(state.shapeKind), shapeIcon(state.shapeKind), shapeLabel(state.shapeKind), false) {
                    actions.onOpenOptions(null)
                },
            )
        } else {
            ShapeKind.entries.map { kind ->
                StripItem.Toggle(shapeIcon(kind), shapeIcon(kind), shapeLabel(kind), state.shapeKind == kind) {
                    update { it.copy(shapeKind = kind) }
                }
            }
        }
        Tool.TEXT -> listOfNotNull(
            StripItem.Toggle(R.drawable.ms_text_fields, R.drawable.ms_text_fields, R.string.editor_insert_text, false) {
                actions.onInsertText(false)
            },
            actions.onPageText?.let { onPageText ->
                StripItem.Toggle(R.drawable.ms_article, R.drawable.ms_article, R.string.editor_insert_page_text, false) { onPageText() }
            },
            StripItem.Toggle(R.drawable.ms_sticky_note_2, R.drawable.ms_sticky_note_2, R.string.editor_insert_sticky, false) {
                actions.onInsertText(true)
            },
        )
        Tool.LASER -> {
            val colors = if (compact) {
                listOf(StripItem.Swatch(state.laserColor, selected = true, editable = false) { actions.onOpenOptions(null) })
            } else {
                LaserColors.map { color ->
                    StripItem.Swatch(color, state.laserColor == color, editable = false) { update { it.copy(laserColor = color) } }
                }
            }
            val trail = StripItem.Toggle(
                R.drawable.ms_gesture, R.drawable.ms_gesture, R.string.editor_laser_trail,
                state.laserMode == LaserMode.TRAIL,
            ) { update { it.copy(laserMode = LaserMode.TRAIL) } }
            val dot = StripItem.Toggle(
                R.drawable.ms_circle, R.drawable.ms_circle_fill, R.string.editor_laser_dot,
                state.laserMode == LaserMode.DOT,
            ) { update { it.copy(laserMode = LaserMode.DOT) } }
            if (compact) colors else listOf(trail, dot) + colors
        }
        Tool.PAN -> emptyList()
    }
}

/** The quick settings of [tool]. */
private class QuickSettings(val tool: Tool, val items: List<StripItem>)

/** [strip] along the toolbar; those of another tool take their place softly. */
@Composable
private fun QuickStrip(strip: QuickSettings, vertical: Boolean) {
    StepContent(strip.tool, sized = true) { tool ->
        val items = rememberLastNonNull(strip.items.takeIf { strip.tool == tool })
        Axis(vertical) { items?.forEach { StripItemView(it, vertical) } }
    }
}

@Composable
private fun StripItemView(item: StripItem, vertical: Boolean) {
    val haptics = rememberChromeHaptics()
    val width = if (vertical) 44.dp else 40.dp
    val height = 44.dp
    when (item) {
        is StripItem.Swatch -> ColorSwatch(
            color = item.color,
            selected = item.selected,
            onClick = {
                haptics.tick()
                item.onClick()
            },
            label = stringResource(R.string.editor_color_value, colorToHex(item.color)),
            width = width,
            height = height,
            editable = item.editable,
        )
        is StripItem.Width -> WidthDot(
            widthPt = item.widthPt,
            selected = item.selected,
            onClick = {
                haptics.tick()
                item.onClick()
            },
            modifier = Modifier.size(width, height),
        )
        is StripItem.Toggle -> QuietToggleButton(
            icon = item.icon,
            label = stringResource(item.label),
            selected = item.selected,
            onClick = {
                haptics.tick()
                item.onClick()
            },
            selectedIcon = item.selectedIcon,
            width = width,
            height = height,
        )
    }
}

/** A stroke-width preset drawn as a dot of that thickness; the selected one sits on a neutral disc. */
@Composable
internal fun WidthDot(
    widthPt: Float,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val description = stringResource(R.string.editor_width_value, formatWidth(widthPt))
    val dotColor = MaterialTheme.colorScheme.onSurface
    val discColor = ChromeDefaults.wellSelectedColor
    val disc = animateFloatAsState(if (selected) 1f else 0f, MaterialTheme.motionScheme.fastEffectsSpec(), label = "widthDot")
    Box(
        modifier
            .semantics { contentDescription = description }
            .selectable(
                selected = selected,
                interactionSource = remember { MutableInteractionSource() },
                indication = ripple(bounded = false, radius = 20.dp),
                role = Role.RadioButton,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(32.dp)) {
            drawCircle(discColor, alpha = disc.value)
            drawWidthDot(widthPt, dotColor)
        }
    }
}

/** "1,2" / "1.2" – one decimal in the user's locale. */
internal fun formatWidth(widthPt: Float): String = String.format(Locale.getDefault(), "%.1f", widthPt)
