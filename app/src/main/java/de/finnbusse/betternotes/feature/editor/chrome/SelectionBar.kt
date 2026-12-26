package de.finnbusse.betternotes.feature.editor.chrome

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.roundToIntRect
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.ui.StepContent
import de.finnbusse.betternotes.core.ui.components.BnFloatingSurface
import de.finnbusse.betternotes.core.ui.components.BnIconButton
import de.finnbusse.betternotes.core.ui.components.BnListGroup
import de.finnbusse.betternotes.feature.editor.InkAdaption
import de.finnbusse.betternotes.feature.editor.SelectionInfo

/**
 * Where a contextual bar of [bar] size goes for a selection with [bounds]: centred above it,
 * below it when there is no room above, and as a last resort over its top edge – always fully
 * inside the area left free by [topInset] / [bottomInset]. The distance is [gapAbove] or [gap].
 */
internal fun placeContextBar(
    bounds: IntRect,
    bar: IntSize,
    container: IntSize,
    margin: Int,
    gap: Int,
    topInset: Int,
    bottomInset: Int,
    gapAbove: Int = gap,
): IntOffset {
    val maxX = (container.width - margin - bar.width).coerceAtLeast(margin)
    val x = ((bounds.left + bounds.right) / 2 - bar.width / 2).coerceIn(margin, maxX)
    val minY = topInset + margin
    val maxY = (container.height - bottomInset - margin - bar.height).coerceAtLeast(minY)
    val above = bounds.top - gapAbove - bar.height
    val below = bounds.bottom + gap
    val y = when {
        above >= minY -> above
        below <= maxY -> below
        else -> (bounds.top + gap).coerceIn(minY, maxY)
    }
    return IntOffset(x, y.coerceIn(minY, maxY))
}

/**
 * Places [content] next to [bounds] (root px) with [placeContextBar]; fills its parent. [bounds]
 * and [topInset] are asked for while placing, so content that moves is followed without composing or
 * measuring.
 */
@Composable
internal fun ContextBarLayout(
    bounds: () -> Rect,
    modifier: Modifier = Modifier,
    topInset: () -> Dp = { 0.dp },
    bottomInset: Dp = 0.dp,
    gap: Dp = 16.dp,
    /** Above the content, where something may stick out of it (the knob that turns a selection). */
    gapAbove: Dp = gap,
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val margin = with(density) { ChromeDefaults.CompactMargin.roundToPx() }
    val gapPx = with(density) { gap.roundToPx() }
    val gapAbovePx = with(density) { gapAbove.roundToPx() }
    val bottom = with(density) { bottomInset.roundToPx() }
    Layout(content, modifier.fillMaxSize()) { measurables, constraints ->
        val placeable = measurables.firstOrNull()?.measure(
            Constraints(maxWidth = (constraints.maxWidth - 2 * margin).coerceAtLeast(0), maxHeight = constraints.maxHeight),
        )
        layout(constraints.maxWidth, constraints.maxHeight) {
            if (placeable != null) {
                val layer = coordinates?.positionInRoot() ?: Offset.Zero
                placeable.place(
                    placeContextBar(
                        bounds = bounds().translate(-layer.x, -layer.y).roundToIntRect(),
                        bar = IntSize(placeable.width, placeable.height),
                        container = IntSize(constraints.maxWidth, constraints.maxHeight),
                        margin = margin,
                        gap = gapPx,
                        topInset = topInset().roundToPx(),
                        bottomInset = bottom,
                        gapAbove = gapAbovePx,
                    ),
                )
            }
        }
    }
}

/** What the selection bar can do. */
internal class SelectionActions(
    val onRecolor: (Int) -> Unit,
    /** Whether the selected ink and text adapts to what lies under it. */
    val onAdapt: (Boolean) -> Unit,
    val onScaleWidth: (Float) -> Unit,
    val onDuplicate: () -> Unit,
    val onCopy: () -> Unit,
    val onCut: () -> Unit,
    val onDelete: () -> Unit,
    val onCrop: () -> Unit,
    val onMore: (anchor: Rect) -> Unit,
)

private enum class SelectionBarMode { MAIN, COLOR, WIDTH }

/**
 * The contextual pill of a selection. Ink selections get colour and stroke-width controls, text colour ones, a
 * single image gets crop; everything gets duplicate, copy, cut, delete and "more".
 */
@Composable
internal fun SelectionBar(
    info: SelectionInfo,
    palette: List<Int>,
    actions: SelectionActions,
    modifier: Modifier = Modifier,
    moreOpen: Boolean = false,
) {
    val hasInk = info.kinds and (NativeEngine.KIND_STROKE or NativeEngine.KIND_HIGHLIGHT) != 0
    val hasColor = hasInk || info.kinds and NativeEngine.KIND_TEXT != 0
    var mode by remember(info.pageId) { mutableStateOf(SelectionBarMode.MAIN) }
    if (mode == SelectionBarMode.COLOR && !hasColor || mode == SelectionBarMode.WIDTH && !hasInk) mode = SelectionBarMode.MAIN
    BackHandler(enabled = mode != SelectionBarMode.MAIN) { mode = SelectionBarMode.MAIN }
    var moreBounds by remember { mutableStateOf(Rect.Zero) }
    val haptics = rememberChromeHaptics()
    BnFloatingSurface(modifier) {
        StepContent(mode, depth = { if (it == SelectionBarMode.MAIN) 0 else 1 }, sized = true) { current ->
            Row(Modifier.padding(ChromeDefaults.PillPadding), verticalAlignment = Alignment.CenterVertically) {
                when (current) {
                    SelectionBarMode.MAIN -> {
                        if (hasColor) {
                            BnIconButton(R.drawable.ms_palette, stringResource(R.string.editor_selection_color), { mode = SelectionBarMode.COLOR })
                        }
                        if (hasInk) {
                            BnIconButton(R.drawable.ms_pen_size_2, stringResource(R.string.editor_selection_width), { mode = SelectionBarMode.WIDTH })
                        }
                        if (info.singleImageId != 0L) {
                            BnIconButton(R.drawable.ms_crop, stringResource(R.string.editor_selection_crop), actions.onCrop)
                        }
                        BnIconButton(R.drawable.ms_content_copy, stringResource(R.string.editor_selection_copy), actions.onCopy)
                        BnIconButton(R.drawable.ms_content_cut, stringResource(R.string.editor_selection_cut), actions.onCut)
                        BnIconButton(R.drawable.ms_library_add, stringResource(R.string.action_duplicate), actions.onDuplicate)
                        BnIconButton(R.drawable.ms_delete, stringResource(R.string.action_delete), actions.onDelete)
                        QuietToggleButton(
                            R.drawable.ms_more_vert,
                            stringResource(R.string.action_more),
                            selected = moreOpen,
                            onClick = { actions.onMore(moreBounds) },
                            modifier = Modifier.onGloballyPositioned { moreBounds = it.boundsInRoot() },
                        )
                    }
                    SelectionBarMode.COLOR -> {
                        BnIconButton(R.drawable.ms_arrow_back, stringResource(R.string.action_back), { mode = SelectionBarMode.MAIN })
                        // on a phone the colours scroll beside the toggle
                        val scroll = rememberScrollState()
                        Row(Modifier.weight(1f, fill = false).fadingEdges(scroll).horizontalScroll(scroll)) {
                            palette.forEach { color ->
                                ColorSwatch(
                                    color = color,
                                    selected = color == info.strokeColor,
                                    onClick = {
                                        haptics.tick()
                                        actions.onRecolor(color)
                                    },
                                    label = stringResource(R.string.editor_color_value, colorToHex(color)),
                                )
                            }
                        }
                        // Coloured ink never changes, and nothing does while that is off in the settings.
                        if (inkAdaptsAtAll() && info.adaption != InkAdaption.NONE) {
                            val automatic = info.adaption == InkAdaption.AUTOMATIC
                            Hairline()
                            QuietToggleButton(
                                R.drawable.ms_contrast,
                                stringResource(R.string.editor_adapt),
                                selected = automatic,
                                onClick = {
                                    haptics.toggle(!automatic)
                                    actions.onAdapt(!automatic)
                                },
                                selectedIcon = R.drawable.ms_contrast_fill,
                                text = stringResource(R.string.editor_adapt_short),
                            )
                        }
                    }
                    SelectionBarMode.WIDTH -> {
                        BnIconButton(R.drawable.ms_arrow_back, stringResource(R.string.action_back), { mode = SelectionBarMode.MAIN })
                        BnIconButton(
                            R.drawable.ms_remove,
                            stringResource(R.string.editor_selection_thinner),
                            {
                                haptics.tick()
                                actions.onScaleWidth(1f / WidthStep)
                            },
                        )
                        Text(
                            if (info.strokeWidth > 0f) {
                                stringResource(R.string.editor_width_label, formatWidth(info.strokeWidth))
                            } else {
                                stringResource(R.string.editor_selection_width)
                            },
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.padding(horizontal = 8.dp),
                        )
                        BnIconButton(
                            R.drawable.ms_add,
                            stringResource(R.string.editor_selection_thicker),
                            {
                                haptics.tick()
                                actions.onScaleWidth(WidthStep)
                            },
                        )
                    }
                }
            }
        }
    }
}

private const val WidthStep = 1.25f

/** Apply / cancel while an image shows crop handles. */
@Composable
internal fun CropBar(onCancel: () -> Unit, onApply: () -> Unit, modifier: Modifier = Modifier) {
    BnFloatingSurface(modifier) {
        Row(Modifier.padding(ChromeDefaults.PillPadding), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onCancel, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.action_cancel)) }
            Spacer(Modifier.width(4.dp))
            PrimaryButton(stringResource(R.string.editor_crop_apply), onApply)
        }
    }
}

/** Remaining selection actions, shown in a popover from the bar's "more" button. */
internal class SelectionMoreActions(
    val onToFront: () -> Unit,
    val onToBack: () -> Unit,
    val onConvertToText: () -> Unit,
    val onSaveSticker: () -> Unit,
    val onShareImage: () -> Unit,
    /** Axes are selected: further functions for them, or ([changesGraph]) all of the graph is still known and can be changed. */
    val onGraph: (() -> Unit)? = null,
    val changesGraph: Boolean = false,
)

@Composable
internal fun SelectionMoreMenu(info: SelectionInfo, actions: SelectionMoreActions) {
    val hasInk = info.kinds and NativeEngine.KIND_STROKE != 0
    PopoverMenu(width = 264.dp) {
        if (actions.onGraph != null) {
            val text = if (actions.changesGraph) R.string.graph_change else R.string.graph_add_function
            BnListGroup { MenuRow(stringResource(text), icon = R.drawable.ic_axes_curve, onClick = actions.onGraph) }
        }
        if (hasInk) {
            BnListGroup {
                MenuRow(stringResource(R.string.editor_selection_to_text), icon = R.drawable.ms_text_fields, onClick = actions.onConvertToText)
            }
        }
        BnListGroup {
            MenuRow(stringResource(R.string.editor_selection_front), icon = R.drawable.ms_flip_to_front, onClick = actions.onToFront)
            MenuRow(stringResource(R.string.editor_selection_back), icon = R.drawable.ms_flip_to_back, onClick = actions.onToBack)
        }
        BnListGroup {
            MenuRow(stringResource(R.string.editor_selection_sticker), icon = R.drawable.ms_add_reaction, onClick = actions.onSaveSticker)
            MenuRow(stringResource(R.string.editor_selection_share), icon = R.drawable.ms_ios_share, onClick = actions.onShareImage)
        }
    }
}

/** Fades and scales a contextual bar in and out around its centre. */
@Composable
internal fun ContextBarVisibility(visible: Boolean, content: @Composable () -> Unit) {
    // Starts hidden so the bar also grows in the first time it is shown.
    FloatingVisibility(
        visible,
        from = 0.9f,
        comes = MaterialTheme.motionScheme.fastEffectsSpec(),
        state = remember { MutableTransitionState(false) },
        content = content,
    )
}
