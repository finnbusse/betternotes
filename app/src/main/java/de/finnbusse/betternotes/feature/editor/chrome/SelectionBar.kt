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
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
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
    /** Something in the middle of the upper or the lower edge that the bar does not lie over (px of the root); empty for nothing. */
    clearOf: () -> Rect = { Rect.Zero },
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
                val bar = IntSize(placeable.width, placeable.height)
                fun place(top: Int, bottom: Int) = placeContextBar(
                    bounds = bounds().translate(-layer.x, -layer.y).roundToIntRect(),
                    bar = bar,
                    container = IntSize(constraints.maxWidth, constraints.maxHeight),
                    margin = margin,
                    gap = gapPx,
                    topInset = top,
                    bottomInset = bottom,
                    gapAbove = gapAbovePx,
                )
                val top = topInset().roundToPx()
                val at = place(top, bottom)
                val other = clearOf().translate(-layer.x, -layer.y).roundToIntRect()
                placeable.place(
                    when {
                        other.isEmpty || !IntRect(at, bar).overlaps(other) -> at
                        other.center.y < constraints.maxHeight / 2 -> place(maxOf(top, other.bottom), bottom)
                        else -> place(top, maxOf(bottom, constraints.maxHeight - other.top))
                    },
                )
            }
        }
    }
}

/** What the selection bar can do. */
internal class SelectionActions(
    val onRecolor: (Int) -> Unit,
    /** Makes the selected ink so many times as thick; false when it is as thin or as thick as ink can be. */
    val onScaleWidth: (Float) -> Boolean,
    val onDuplicate: () -> Unit,
    val onCopy: () -> Unit,
    val onCut: () -> Unit,
    val onDelete: () -> Unit,
    val onCrop: () -> Unit,
    val onMore: (anchor: Rect) -> Unit,
)

private enum class SelectionBarMode { MAIN, COLOR }

/**
 * The contextual pill of a selection. Ink and text get a colour, and behind it ink its width as well, a single image
 * gets crop; everything gets copy, cut, duplicate, delete and "more".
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
    if (!hasColor) mode = SelectionBarMode.MAIN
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
                        // where a narrow window has no room for all of it, it scrolls beside the way back
                        val scroll = rememberScrollState()
                        val window = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() }
                        val tight = hasInk && window < RoomyWindow
                        Row(Modifier.weight(1f, fill = false).fadingEdges(scroll).horizontalScroll(scroll), verticalAlignment = Alignment.CenterVertically) {
                            palette.forEach { color ->
                                ColorSwatch(
                                    color = color,
                                    selected = color == info.strokeColor,
                                    onClick = {
                                        haptics.tick()
                                        actions.onRecolor(color)
                                    },
                                    label = stringResource(R.string.editor_color_value, colorToHex(color)),
                                    width = if (tight) 37.dp else 40.dp,
                                )
                            }
                            if (hasInk) {
                                Hairline()
                                WidthStepButton(thicker = false, info.strokeWidth, actions.onScaleWidth)
                                if (!tight) Spacer(Modifier.width(WidthStepGap))
                                WidthStepButton(thicker = true, info.strokeWidth, actions.onScaleWidth)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Makes the ink a step thinner or thicker, seen at once on the page. Where it cannot go on, that is felt. */
@Composable
private fun WidthStepButton(thicker: Boolean, strokeWidth: Float, onScale: (Float) -> Boolean) {
    val haptics = rememberChromeHaptics()
    val width = if (strokeWidth > 0f) stringResource(R.string.editor_width_value, formatWidth(strokeWidth)) else null
    BnIconButton(
        if (thicker) R.drawable.ic_stroke_thicker else R.drawable.ic_stroke_thinner,
        stringResource(if (thicker) R.string.editor_selection_thicker else R.string.editor_selection_thinner),
        { if (onScale(if (thicker) WidthStep else 1f / WidthStep)) haptics.tick() else haptics.reject() },
        Modifier.semantics { if (width != null) stateDescription = width },
    )
}

private const val WidthStep = 1.25f

/** So that a finger has 48 dp for each of the two. */
private val WidthStepGap = 4.dp

/** From here on the colours and the widths have room beside each other at their full size. */
private val RoomyWindow = 377.dp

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
    /** Whether the selected ink and text adapts to what lies under it. */
    val onAdapt: (Boolean) -> Unit,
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
        BnListGroup {
            if (hasInk) MenuRow(stringResource(R.string.editor_selection_to_text), icon = R.drawable.ms_text_fields, onClick = actions.onConvertToText)
            MenuRow(stringResource(R.string.editor_selection_share), icon = R.drawable.ms_ios_share, onClick = actions.onShareImage)
            MenuRow(stringResource(R.string.editor_selection_sticker), icon = R.drawable.ms_add_reaction, onClick = actions.onSaveSticker)
        }
        BnListGroup {
            MenuRow(stringResource(R.string.editor_selection_front), icon = R.drawable.ms_flip_to_front, onClick = actions.onToFront)
            MenuRow(stringResource(R.string.editor_selection_back), icon = R.drawable.ms_flip_to_back, onClick = actions.onToBack)
        }
        // Coloured ink never changes, and nothing does while that is off in the settings.
        if (info.adaption != InkAdaption.NONE && inkAdaptsAtAll()) {
            BnListGroup {
                MenuSwitch(
                    stringResource(R.string.editor_adapt_short),
                    checked = info.adaption == InkAdaption.AUTOMATIC,
                    onCheckedChange = actions.onAdapt,
                    icon = R.drawable.ms_contrast,
                )
            }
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
