package de.finnbusse.betternotes.feature.editor.chrome

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.model.EraserMode
import de.finnbusse.betternotes.core.model.LaserMode
import de.finnbusse.betternotes.core.model.LassoMode
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PenStyle
import de.finnbusse.betternotes.core.model.ShapeKind
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.core.model.ToolState
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.core.ui.components.BnListGroup
import de.finnbusse.betternotes.feature.editor.chrome.rows.MakeRoomRow
import de.finnbusse.betternotes.feature.editor.render.InkContrast

/**
 * Content of the popover that grows out of the active tool: everything that can be set for
 * [tool]. All changes go through [onUpdate] immediately – there is no "apply".
 *
 * @param initialEditColor palette index to open the colour picker for right away, or null
 * @param paperColor paper of the current page, so previews show ink on the real background
 * @param stripShown the toolbar right beside shows the quick settings of the tool: they are left out here
 * @param setSquare whether it lies on the page
 * @param onSetSquare lays it there or takes it away; null where there is no page
 * @param onAxes begins a graph; null where nothing can be written
 * @param onRoom "Platz schaffen"; null where nothing lies below
 */
@Composable
internal fun ToolOptions(
    tool: Tool,
    state: ToolState,
    onUpdate: ((ToolState) -> ToolState) -> Unit,
    modifier: Modifier = Modifier,
    initialEditColor: Int? = null,
    paperColor: Int = PaperColors.WHITE,
    stripShown: Boolean = false,
    setSquare: Boolean = false,
    onSetSquare: ((Boolean) -> Unit)? = null,
    onAxes: (() -> Unit)? = null,
    onRoom: (() -> Unit)? = null,
) {
    var page by remember(tool, initialEditColor) { mutableStateOf<OptionsPage?>(initialEditColor?.let(OptionsPage::Colour)) }
    val onEdit = { index: Int -> page = OptionsPage.Colour(index) }
    AdjustSteps(page, onBack = { page = null }, modifier.widthIn(max = 344.dp.withLetters()).fillMaxWidth()) { shown ->
        when (shown) {
            OptionsPage.Pen -> PenAdjustments(state, onUpdate, onBack = { page = null })
            is OptionsPage.Colour -> PaletteEditor(tool, shown.index, state, onUpdate, onBack = { page = null })
            null -> Column(
                // As in the menus: the corners of what has a field of its own run along with those of the window.
                Modifier.verticalScroll(rememberScrollState()).padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when (tool) {
                    Tool.PEN -> PenOptions(state, onUpdate, paperColor, stripShown, onEdit, onAdjust = { page = OptionsPage.Pen })
                    Tool.HIGHLIGHTER -> HighlighterOptions(state, onUpdate, paperColor, stripShown, onEdit)
                    Tool.ERASER -> EraserOptions(state, onUpdate, stripShown)
                    Tool.LASSO -> LassoOptions(state, onUpdate, stripShown, onRoom)
                    Tool.SHAPE -> ShapeOptions(state, onUpdate, stripShown, setSquare, onSetSquare, onAxes, onEdit)
                    Tool.LASER -> LaserOptions(state, onUpdate)
                    Tool.TEXT, Tool.PAN -> Unit
                }
            }
        }
    }
}

/**
 * For what stands in the window without a field of its own: its edges are 20 dp from those of the window,
 * below as well where it is the [last].
 */
private fun Modifier.bare(last: Boolean = false): Modifier =
    padding(start = 12.dp, top = 4.dp, end = 12.dp, bottom = if (last) 12.dp else 4.dp)

/** For a [ConnectedChoice]: to touch it is 48 dp high, but its room is that of the 40 dp one sees. */
private fun Modifier.choice(): Modifier = fillMaxWidth().bleed(0.dp, vertical = 4.dp)

/** What lies behind the options of a tool. */
private sealed interface OptionsPage {
    /** "Adjust pen". */
    data object Pen : OptionsPage

    /** The colour at [index] of the palette. */
    data class Colour(val index: Int) : OptionsPage
}

// ------------------------------------------------------------------------------------------- pen

@Composable
private fun PenOptions(
    state: ToolState,
    onUpdate: ((ToolState) -> ToolState) -> Unit,
    paperColor: Int,
    stripShown: Boolean,
    onEdit: (Int) -> Unit,
    onAdjust: () -> Unit,
) {
    ConnectedChoice(
        choices = listOf(
            Choice(PenStyle.FOUNTAIN, stringResource(R.string.editor_pen_fountain)),
            Choice(PenStyle.BALLPOINT, stringResource(R.string.editor_pen_ballpoint)),
            Choice(PenStyle.FELT, stringResource(R.string.editor_pen_felt)),
            Choice(PenStyle.PENCIL, stringResource(R.string.editor_pen_pencil)),
        ),
        selected = state.penStyle,
        onSelect = { style -> onUpdate { it.copy(penStyle = style) } },
        modifier = Modifier.choice(),
    )
    StrokePreview(
        brush = state.penStyle.previewBrush(),
        color = InkContrast.preview(state.pen.color, paperColor, state.adaptInk && inkAdaptsAtAll()),
        widthPt = state.pen.width,
        modifier = Modifier.fillMaxWidth().height(72.dp),
        paperColor = paperColor,
    )
    PenWidth(state, onUpdate)
    if (!stripShown) QuickInk(state, onUpdate, onEdit, Modifier.bare())
    BnListGroup { AdjustRow(stringResource(R.string.editor_pen_adjust), penInWords(state), onAdjust) }
}

/** What of [PenAdjustments] is on, in words so short that all of it has room in one line. */
@Composable
private fun penInWords(state: ToolState): String {
    val on = buildList {
        if (state.holdToShape) add(stringResource(R.string.editor_shape_hold_short))
        if (state.snapFigures) add(stringResource(R.string.editor_shape_snap))
        if (state.adaptInk && inkAdaptsAtAll()) add(stringResource(R.string.editor_adapt_short))
    }
    return if (on.isEmpty()) stringResource(R.string.editor_all_off) else on.joinToString(" · ")
}

/** What one sets about the pen once and for all. */
@Composable
private fun PenAdjustments(state: ToolState, onUpdate: ((ToolState) -> ToolState) -> Unit, onBack: () -> Unit) {
    AdjustPage(stringResource(R.string.editor_pen_adjust), onBack, Modifier.padding(8.dp)) {
        BnListGroup {
            MenuSwitch(
                stringResource(R.string.editor_shape_hold),
                checked = state.holdToShape,
                onCheckedChange = { on -> onUpdate { it.copy(holdToShape = on) } },
                supporting = stringResource(R.string.editor_shape_hold_hint),
                icon = R.drawable.ms_shapes,
            )
            MenuSwitch(
                stringResource(R.string.editor_shape_snap),
                checked = state.snapFigures,
                onCheckedChange = { on -> onUpdate { it.copy(snapFigures = on) } },
                supporting = stringResource(R.string.editor_shape_snap_hint),
                icon = R.drawable.ms_grid_4x4,
            )
            // It is about black and white, whatever colour the pen has now. Off for everything it could do nothing.
            if (inkAdaptsAtAll()) {
                MenuSwitch(
                    stringResource(R.string.editor_adapt),
                    checked = state.adaptInk,
                    onCheckedChange = { on -> onUpdate { it.copy(adaptInk = on) } },
                    supporting = stringResource(R.string.editor_adapt_coloured),
                    icon = R.drawable.ms_contrast,
                )
            }
        }
    }
}

/** Moving the slider while one of the three quick widths is chosen changes that one. */
@Composable
private fun PenWidth(state: ToolState, onUpdate: ((ToolState) -> ToolState) -> Unit) {
    Column(Modifier.bare()) {
        SectionLabel(stringResource(R.string.editor_width_label, formatWidth(state.pen.width)))
        Slider(
            value = state.pen.width,
            onValueChange = { raw ->
                val value = roundWidth(raw)
                onUpdate { current ->
                    val preset = matchingPreset(current.penWidths, current.pen.width)
                    val widths = if (preset >= 0) current.penWidths.toMutableList().also { it[preset] = value } else current.penWidths
                    current.withPen(current.pen.copy(width = value)).copy(penWidths = widths)
                }
            },
            valueRange = 0.3f..8f,
        )
    }
}

/** The colours and widths of the pen in one row, as in the strip of the toolbar: for where that is missing, and for the shapes, whose strip holds their kinds. */
@Composable
private fun QuickInk(state: ToolState, onUpdate: ((ToolState) -> ToolState) -> Unit, onEdit: (Int) -> Unit, modifier: Modifier) {
    val haptics = rememberChromeHaptics()
    BoxWithConstraints(modifier.fillMaxWidth()) {
        // As wide as they can be with the first and the last dot at the edges.
        val count = state.penPalette.size + state.penWidths.size
        val item = ((maxWidth - QuickDot - QuickLine) / (count - 1)).coerceAtMost(48.dp)
        Row(
            Modifier.fillMaxWidth().bleed(swatchInset(QuickDot, item), vertical = (48.dp - QuickRow) / 2),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            state.penPalette.forEachIndexed { index, color ->
                val selected = color == state.pen.color
                ColorSwatch(
                    color = color,
                    selected = selected,
                    onClick = {
                        haptics.tick()
                        if (selected) onEdit(index) else onUpdate { it.withPen(it.pen.copy(color = color)) }
                    },
                    label = stringResource(R.string.editor_color_value, colorToHex(color)),
                    dotSize = QuickDot,
                    width = item,
                    height = 48.dp,
                    editable = true,
                    onLongClick = { onEdit(index) },
                )
            }
            Box(Modifier.width(QuickLine).padding(horizontal = (QuickLine - 1.dp) / 2).height(24.dp).background(MaterialTheme.colorScheme.outlineVariant))
            state.penWidths.forEach { width ->
                WidthDot(
                    widthPt = width,
                    selected = matchingPreset(listOf(width), state.pen.width) == 0,
                    onClick = {
                        haptics.tick()
                        onUpdate { it.withPen(it.pen.copy(width = width)) }
                    },
                    modifier = Modifier.size(item, 48.dp),
                )
            }
        }
    }
}

private val QuickDot = 24.dp

/** The room the row takes: the dots with the ring of the chosen one. To touch they are 48 dp high. */
private val QuickRow = 32.dp

/** The line between colours and widths with the air beside it. */
private val QuickLine = 9.dp

/**
 * "Black and white always readable" under the colours of a text. Says why it has no effect when the colour is not
 * [neutral], or when nothing adapts at all.
 */
@Composable
internal fun AdaptRow(neutral: Boolean, adapts: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val atAll = inkAdaptsAtAll()
    SwitchRow(
        title = stringResource(R.string.editor_adapt),
        // always one line, so nothing jumps while colours are tried
        supporting = stringResource(if (atAll) R.string.editor_adapt_coloured else R.string.editor_adapt_off_everywhere),
        enabled = atAll && neutral,
        checked = adapts && atAll,
        onCheckedChange = onChange,
        modifier = modifier,
    )
}

/** The switch for everything (`AppSettings.adaptInk`): without it the ones for pens and selections have no effect. */
@Composable
internal fun inkAdaptsAtAll(): Boolean = LocalAppContainer.current.settings.settings.collectAsStateWithLifecycle().value.adaptInk

/** Colour picker page for one palette entry of the pen or the highlighter. */
@Composable
private fun PaletteEditor(
    tool: Tool,
    index: Int,
    state: ToolState,
    onUpdate: ((ToolState) -> ToolState) -> Unit,
    onBack: () -> Unit,
) {
    val highlighter = tool == Tool.HIGHLIGHTER
    val palette = if (highlighter) state.highlighterPalette else state.penPalette
    val color = palette.getOrElse(index) { if (highlighter) state.highlighterColor else state.pen.color }
    val latestColor by rememberUpdatedState(color)
    val latestUpdate by rememberUpdatedState(onUpdate)
    // Once the user is done with the picker, the new colour is "recently used", and so is the one
    // it took the place of: a colour is never gone by accident.
    DisposableEffect(Unit) {
        val before = color
        onDispose {
            latestUpdate {
                val recent = if (latestColor == before) it.recentColors else addRecentColor(it.recentColors, before)
                it.copy(recentColors = addRecentColor(recent, latestColor))
            }
        }
    }
    AdjustPage(stringResource(R.string.editor_color_edit), onBack, Modifier.padding(8.dp)) {
        ColorPicker(
            color = color,
            onColorChange = { picked ->
                onUpdate { current ->
                    if (highlighter) {
                        val next = current.highlighterPalette.toMutableList().also { if (index in it.indices) it[index] = picked }
                        current.copy(highlighterPalette = next, highlighterColor = picked)
                    } else {
                        val next = current.penPalette.toMutableList().also { if (index in it.indices) it[index] = picked }
                        current.copy(penPalette = next).withPen(current.pen.copy(color = picked))
                    }
                }
            },
            recentColors = state.recentColors,
            modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
        )
    }
}

// ----------------------------------------------------------------------------------- highlighter

@Composable
private fun HighlighterOptions(
    state: ToolState,
    onUpdate: ((ToolState) -> ToolState) -> Unit,
    paperColor: Int,
    stripShown: Boolean,
    onEdit: (Int) -> Unit,
) {
    val haptics = rememberChromeHaptics()
    StrokePreview(
        brush = PreviewBrush.HIGHLIGHTER,
        color = state.highlighterColor,
        widthPt = state.highlighterWidth,
        modifier = Modifier.fillMaxWidth().height(72.dp),
        paperColor = paperColor,
    )
    Column(Modifier.bare()) {
        SectionLabel(stringResource(R.string.editor_width_label, formatWidth(state.highlighterWidth)))
        Slider(
            value = state.highlighterWidth,
            onValueChange = { value -> onUpdate { it.copy(highlighterWidth = roundWidth(value)) } },
            valueRange = 6f..30f,
        )
    }
    if (!stripShown) Column(Modifier.bare()) {
        SectionLabel(stringResource(R.string.editor_color_label))
        Spacer(Modifier.height(4.dp))
        Row(Modifier.fillMaxWidth().bleed(swatchInset(28.dp, 48.dp)), horizontalArrangement = Arrangement.SpaceBetween) {
            state.highlighterPalette.forEachIndexed { index, color ->
                val selected = color == state.highlighterColor
                ColorSwatch(
                    color = color,
                    selected = selected,
                    onClick = {
                        haptics.tick()
                        if (selected) onEdit(index) else onUpdate { it.copy(highlighterColor = color) }
                    },
                    label = stringResource(R.string.editor_color_value, colorToHex(color)),
                    dotSize = 28.dp,
                    width = 48.dp,
                    height = 48.dp,
                    editable = true,
                    onLongClick = { onEdit(index) },
                )
            }
        }
    }
    BnListGroup {
        MenuSwitch(
            stringResource(R.string.editor_highlighter_straighten),
            checked = state.highlighterStraighten,
            onCheckedChange = { on -> onUpdate { it.copy(highlighterStraighten = on) } },
            supporting = stringResource(R.string.editor_highlighter_straighten_hint),
            icon = R.drawable.ms_straighten,
        )
    }
}

// ---------------------------------------------------------------------------------------- eraser

@Composable
private fun EraserOptions(state: ToolState, onUpdate: ((ToolState) -> ToolState) -> Unit, stripShown: Boolean) {
    if (!stripShown) ConnectedChoice(
        choices = listOf(
            Choice(EraserMode.STROKE, stringResource(R.string.editor_eraser_stroke), R.drawable.ms_stroke_full),
            Choice(EraserMode.PIXEL, stringResource(R.string.editor_eraser_pixel), R.drawable.ms_stroke_partial),
        ),
        selected = state.eraserMode,
        onSelect = { mode -> onUpdate { it.copy(eraserMode = mode) } },
        modifier = Modifier.choice(),
    )
    Column(Modifier.bare()) {
        val outline = MaterialTheme.colorScheme.onSurface
        SectionLabel(stringResource(R.string.editor_eraser_size, formatWidth(state.eraserRadius * 2f))) {
            Canvas(Modifier.size(40.dp)) {
                val radius = (state.eraserRadius * PreviewScale * density / 2f).coerceIn(2.dp.toPx(), 19.dp.toPx())
                drawCircle(outline, radius, style = Stroke(1.5.dp.toPx()))
            }
        }
        Slider(
            value = state.eraserRadius,
            onValueChange = { value -> onUpdate { it.copy(eraserRadius = roundWidth(value)) } },
            valueRange = 3f..30f,
        )
    }
    BnListGroup {
        if (!stripShown) {
            MenuSwitch(
                stringResource(R.string.editor_eraser_highlighter_only),
                checked = state.eraserHighlighterOnly,
                onCheckedChange = { on -> onUpdate { it.copy(eraserHighlighterOnly = on) } },
                supporting = stringResource(R.string.editor_eraser_highlighter_only_hint),
                icon = R.drawable.ms_ink_highlighter,
            )
        }
        MenuSwitch(
            stringResource(R.string.gestures_scratch),
            checked = state.scratchToErase,
            onCheckedChange = { on -> onUpdate { it.copy(scratchToErase = on) } },
            icon = R.drawable.ms_gesture,
        )
    }
}

// ----------------------------------------------------------------------------------------- lasso

@Composable
private fun LassoOptions(state: ToolState, onUpdate: ((ToolState) -> ToolState) -> Unit, stripShown: Boolean, onRoom: (() -> Unit)?) {
    if (!stripShown) {
        ConnectedChoice(
            choices = listOf(
                Choice(LassoMode.FREEFORM, stringResource(R.string.editor_lasso_freeform), R.drawable.ms_lasso_select),
                Choice(LassoMode.RECTANGLE, stringResource(R.string.editor_lasso_rectangle), R.drawable.ms_select),
            ),
            selected = state.lassoMode,
            onSelect = { mode -> onUpdate { it.copy(lassoMode = mode) } },
            modifier = Modifier.choice(),
        )
        Text(
            stringResource(R.string.editor_lasso_hint),
            Modifier.bare(last = onRoom == null),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (onRoom != null) BnListGroup { MakeRoomRow(onRoom) }
}

// ----------------------------------------------------------------------------------------- shape

/** Shapes draw with the pen, so of it there is only what one changes from one figure to the next. */
@Composable
private fun ShapeOptions(
    state: ToolState,
    onUpdate: ((ToolState) -> ToolState) -> Unit,
    stripShown: Boolean,
    setSquare: Boolean,
    onSetSquare: ((Boolean) -> Unit)?,
    onAxes: (() -> Unit)?,
    onEdit: (Int) -> Unit,
) {
    val haptics = rememberChromeHaptics()
    if (!stripShown) ShapeGrid(state, onUpdate)
    if (onSetSquare != null || onAxes != null) {
        TileRow {
            if (onSetSquare != null) {
                MenuTile(
                    R.drawable.ic_set_square,
                    stringResource(R.string.set_square),
                    onClick = {
                        haptics.toggle(!setSquare)
                        onSetSquare(!setSquare)
                    },
                    selected = setSquare,
                )
            }
            if (onAxes != null) {
                MenuTile(
                    R.drawable.ic_axes_curve,
                    stringResource(R.string.graph_axes_title),
                    onClick = {
                        haptics.tick()
                        onAxes()
                    },
                )
            }
        }
    }
    // One row alone is a pill as high and as round as the bars beside it. Under the tiles the first dot is as far from
    // the edge below as from the one beside it.
    val alone = stripShown && onSetSquare == null && onAxes == null
    QuickInk(state, onUpdate, onEdit, if (alone) Modifier.padding(horizontal = 8.dp, vertical = (ChromeDefaults.PillHeight - QuickRow) / 2 - 8.dp) else Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
}

@Composable
private fun ShapeGrid(state: ToolState, onUpdate: ((ToolState) -> ToolState) -> Unit) {
    val haptics = rememberChromeHaptics()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ShapeKind.entries.chunked(3).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { kind ->
                    val selected = state.shapeKind == kind
                    Column(
                        Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(20.dp))
                            .background(if (selected) ChromeDefaults.wellSelectedColor else ChromeDefaults.wellColor)
                            .clickable(role = Role.RadioButton) {
                                haptics.tick()
                                onUpdate { it.copy(shapeKind = kind) }
                            }
                            .heightIn(min = 76.dp) // as high as a MenuTile
                            .padding(vertical = 8.dp, horizontal = 4.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        BnIcon(
                            shapeIcon(kind),
                            null,
                            Modifier.size(22.dp),
                            if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            stringResource(shapeLabel(kind)),
                            style = if (selected) MaterialTheme.typography.labelMediumEmphasized else MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

// ----------------------------------------------------------------------------------------- laser

@Composable
private fun LaserOptions(state: ToolState, onUpdate: ((ToolState) -> ToolState) -> Unit) {
    val haptics = rememberChromeHaptics()
    ConnectedChoice(
        choices = listOf(
            Choice(LaserMode.TRAIL, stringResource(R.string.editor_laser_trail), R.drawable.ms_gesture),
            Choice(LaserMode.DOT, stringResource(R.string.editor_laser_dot), R.drawable.ms_circle, R.drawable.ms_circle_fill),
        ),
        selected = state.laserMode,
        onSelect = { mode -> onUpdate { it.copy(laserMode = mode) } },
        modifier = Modifier.choice(),
    )
    Column(Modifier.bare()) {
        SectionLabel(stringResource(R.string.editor_color_label))
        Spacer(Modifier.height(4.dp))
        Row(Modifier.offset(x = -swatchInset(28.dp, 48.dp)), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LaserColors.forEach { color ->
                ColorSwatch(
                    color = color,
                    selected = state.laserColor == color,
                    onClick = {
                        haptics.tick()
                        onUpdate { it.copy(laserColor = color) }
                    },
                    label = stringResource(R.string.editor_color_value, colorToHex(color)),
                    dotSize = 28.dp,
                    width = 48.dp,
                    height = 48.dp,
                )
            }
        }
    }
    Text(
        stringResource(R.string.editor_laser_hint),
        Modifier.bare(last = true),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
