package de.finnbusse.betternotes.feature.editor.chrome

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.rememberTooltipState
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.PlainTooltip
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.ButtonGroup
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.TextFont
import de.finnbusse.betternotes.feature.editor.render.TextFonts
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import de.finnbusse.betternotes.core.ui.components.BnFloatingSurface
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.core.ui.components.BnIconButton
import de.finnbusse.betternotes.core.ui.components.BnListGroup
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.editor.InkAdaption
import de.finnbusse.betternotes.feature.editor.TextEditInfo
import de.finnbusse.betternotes.feature.editor.TextFormat

/** Font sizes (pt) the stepper walks through. */
internal val TextSizes = listOf(8f, 9f, 10f, 11f, 12f, 14f, 16f, 18f, 20f, 24f, 28f, 32f, 40f, 48f, 64f, 96f)

/** The next larger ([up]) or smaller size in [TextSizes] relative to [current]. */
internal fun stepTextSize(current: Float, up: Boolean): Float =
    if (up) TextSizes.firstOrNull { it > current + 0.01f } ?: TextSizes.last() else TextSizes.lastOrNull { it < current - 0.01f } ?: TextSizes.first()

/** Text colours offered next to the user's pen palette. */
internal val TextColors = listOf(0xFF1F1F1F.toInt(), 0xFF5F6368.toInt(), 0xFFFFFFFF.toInt())

/**
 * Formatting bar shown while a text box is edited: style toggles as a connected button group,
 * size stepper, colour, marker, alignment, list, font, note colour and "done". In a [compact]
 * window the first ones are so much narrower that half of the next one is seen: the bar goes on.
 */
@Composable
internal fun TextFormatBar(
    info: TextEditInfo,
    onFormat: (TextFormat) -> Unit,
    onMenu: (TextMenuKind, Rect) -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val haptics = rememberChromeHaptics()
    BnFloatingSurface(modifier) {
        Row(Modifier.padding(ChromeDefaults.PillPadding), verticalAlignment = Alignment.CenterVertically) {
            val scroll = rememberScrollState()
            Row(Modifier.weight(1f, fill = false).fadingEdges(scroll, if (compact) CompactFade else FadeEdge).horizontalScroll(scroll), verticalAlignment = Alignment.CenterVertically) {
                StyleToggles(info, onFormat, if (compact) 40.dp else 44.dp)
                Hairline()
                BnIconButton(
                    R.drawable.ms_text_decrease,
                    stringResource(R.string.editor_text_smaller),
                    {
                        haptics.tick()
                        onFormat(TextFormat.Size(stepTextSize(info.fontSize, up = false)))
                    },
                    Modifier.stepWidth(compact),
                    size = 40.dp,
                )
                Text(
                    info.fontSize.toInt().toString(),
                    style = BnTheme.type.numeral.copy(fontSize = 15.sp, lineHeight = 20.sp),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.widthIn(min = 28.dp),
                )
                BnIconButton(
                    R.drawable.ms_text_increase,
                    stringResource(R.string.editor_text_larger),
                    {
                        haptics.tick()
                        onFormat(TextFormat.Size(stepTextSize(info.fontSize, up = true)))
                    },
                    Modifier.stepWidth(compact),
                    size = 40.dp,
                )
                Hairline()
                MenuButton(R.drawable.ms_format_color_text, stringResource(R.string.editor_text_color), TextMenuKind.COLOR, onMenu, underline = info.color)
                MenuButton(R.drawable.ms_ink_highlighter, stringResource(R.string.editor_text_highlight), TextMenuKind.HIGHLIGHT, onMenu)
                BnIconButton(
                    alignIcon(info.align),
                    stringResource(R.string.editor_text_align),
                    {
                        haptics.tick()
                        onFormat(TextFormat.Align((info.align + 1) % 3))
                    },
                )
                MenuButton(
                    if (info.list == 2) R.drawable.ms_format_list_numbered else if (info.list >= 3) R.drawable.ms_checklist else R.drawable.ms_format_list_bulleted,
                    stringResource(R.string.editor_text_list),
                    TextMenuKind.LIST,
                    onMenu,
                    active = info.list != 0,
                )
                MenuButton(R.drawable.ms_format_size, stringResource(R.string.editor_text_font), TextMenuKind.FONT, onMenu)
                // page text flows over the paper: a sticky-note background has no meaning there
                if (!info.pageText) {
                    MenuButton(
                        R.drawable.ms_sticky_note_2,
                        stringResource(R.string.editor_text_note),
                        TextMenuKind.NOTE,
                        onMenu,
                        active = info.background != 0,
                        activeIcon = R.drawable.ms_sticky_note_2_fill,
                    )
                }
            }
            Hairline()
            BnIconButton(R.drawable.ms_check, stringResource(R.string.action_done), onDone)
        }
    }
}

/** The fade of the bar in a compact window: the button it falls on is still seen. */
private val CompactFade = 16.dp

/** Both steps of the size stand a little closer to it in a [compact] window. */
private fun Modifier.stepWidth(compact: Boolean): Modifier = if (compact) width(36.dp) else this

@DrawableRes
private fun alignIcon(align: Int): Int = when (align) {
    1 -> R.drawable.ms_format_align_center
    2 -> R.drawable.ms_format_align_right
    else -> R.drawable.ms_format_align_left
}

@Composable
private fun MenuButton(
    @DrawableRes icon: Int,
    label: String,
    kind: TextMenuKind,
    onMenu: (TextMenuKind, Rect) -> Unit,
    underline: Int? = null,
    active: Boolean = false,
    @DrawableRes activeIcon: Int = icon,
) {
    var bounds by remember { mutableStateOf(Rect.Zero) }
    val ring = MaterialTheme.colorScheme.outlineVariant
    Box(contentAlignment = Alignment.BottomCenter) {
        BnIconButton(
            if (active) activeIcon else icon,
            label,
            { onMenu(kind, bounds) },
            Modifier.onGloballyPositioned { bounds = it.boundsInRoot() },
            tint = if (active) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (underline != null) {
            // The current text colour as a small bar under the glyph.
            Canvas(Modifier.padding(bottom = 11.dp).size(width = 18.dp, height = 4.dp)) {
                drawRoundRect(Color(underline), cornerRadius = CornerRadius(size.height / 2f))
                drawRoundRect(ring, Offset.Zero, Size(size.width, size.height), CornerRadius(size.height / 2f), style = Stroke(1.dp.toPx()))
            }
        }
    }
}

/**
 * Bold / italic / underline / strike-through as one connected, multi-select button group. The
 * active styles are shown neutrally; the ink colour is left to "done".
 */
@Composable
private fun StyleToggles(info: TextEditInfo, onFormat: (TextFormat) -> Unit, width: Dp) {
    val haptics = rememberChromeHaptics()
    val scheme = MaterialTheme.colorScheme
    val colors = ToggleButtonDefaults.colors(
        containerColor = ChromeDefaults.wellColor,
        contentColor = scheme.onSurfaceVariant,
        checkedContainerColor = ChromeDefaults.wellSelectedColor,
        checkedContentColor = scheme.onSurface,
    )
    val bold = stringResource(R.string.editor_text_bold)
    val italic = stringResource(R.string.editor_text_italic)
    val underline = stringResource(R.string.editor_text_underline)
    val strike = stringResource(R.string.editor_text_strike)
    data class Style(val icon: Int, val label: String, val checked: Boolean, val format: TextFormat)
    val styles = listOf(
        Style(R.drawable.ms_format_bold, bold, info.bold, TextFormat.ToggleBold),
        Style(R.drawable.ms_format_italic, italic, info.italic, TextFormat.ToggleItalic),
        Style(R.drawable.ms_format_underlined, underline, info.underline, TextFormat.ToggleUnderline),
        Style(R.drawable.ms_format_strikethrough, strike, info.strike, TextFormat.ToggleStrike),
    )
    ButtonGroup(
        overflowIndicator = {},
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
    ) {
        styles.forEachIndexed { index, style ->
            customItem(
                buttonGroupContent = {
                    val interactionSource = remember { MutableInteractionSource() }
                    TooltipBox(
                        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
                        tooltip = { PlainTooltip { Text(style.label) } },
                        state = rememberTooltipState(),
                        // The width animation must sit on the direct child of the group.
                        modifier = Modifier.width(width).animateWidth(interactionSource),
                    ) {
                        ToggleButton(
                            checked = style.checked,
                            onCheckedChange = {
                                haptics.toggle(it)
                                onFormat(style.format)
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics { contentDescription = style.label },
                            shapes = when (index) {
                                0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                                styles.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                                else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                            },
                            colors = colors,
                            contentPadding = PaddingValues(0.dp),
                            interactionSource = interactionSource,
                        ) {
                            BnIcon(style.icon, null, Modifier.size(20.dp))
                        }
                    }
                },
                menuContent = {},
            )
        }
    }
    Spacer(Modifier.width(2.dp))
}

/** Sub menus of the text format bar. */
@Composable
internal fun TextMenu(
    kind: TextMenuKind,
    info: TextEditInfo,
    palette: List<Int>,
    highlights: List<Int>,
    onFormat: (TextFormat) -> Unit,
    onDismiss: () -> Unit,
) {
    val haptics = rememberChromeHaptics()
    when (kind) {
        TextMenuKind.COLOR -> SwatchMenu(
            colors = (TextColors + palette).distinct(),
            selected = info.color,
            onPick = {
                haptics.tick()
                onFormat(TextFormat.Color(it))
            },
            width = 340.dp,
            perRow = 7,
        ) {
            AdaptRow(
                neutral = info.adaption != InkAdaption.NONE,
                adapts = info.adaption != InkAdaption.EXACT,
                onChange = { onFormat(TextFormat.Adapt(it)) },
                modifier = Modifier.padding(horizontal = 8.dp),
            )
        }
        TextMenuKind.HIGHLIGHT -> SwatchMenu(
            colors = highlights,
            selected = info.highlight,
            onPick = {
                haptics.tick()
                onFormat(TextFormat.Highlight(it))
            },
            noneLabel = stringResource(R.string.editor_text_highlight_none),
            onNone = {
                onFormat(TextFormat.Highlight(null))
                onDismiss()
            },
            width = 244.dp,
            perRow = 5,
        )
        TextMenuKind.NOTE -> SwatchMenu(
            colors = StickyColors,
            selected = info.background.takeIf { it != 0 },
            onPick = {
                haptics.tick()
                onFormat(TextFormat.Background(it))
            },
            noneLabel = stringResource(R.string.editor_text_note_none),
            onNone = {
                onFormat(TextFormat.Background(0))
                onDismiss()
            },
            width = 288.dp,
            perRow = 6,
        )
        TextMenuKind.LIST -> PopoverMenu(width = 240.dp) {
            BnListGroup {
                listOf(
                    Triple(0, R.string.editor_text_list_none, R.drawable.ms_notes),
                    Triple(1, R.string.editor_text_list_bullets, R.drawable.ms_format_list_bulleted),
                    Triple(2, R.string.editor_text_list_numbers, R.drawable.ms_format_list_numbered),
                    Triple(3, R.string.editor_text_list_checks, R.drawable.ms_checklist),
                ).forEach { (value, label, icon) ->
                    MenuRow(
                        stringResource(label),
                        icon = icon,
                        selected = info.list == value || (value == 3 && info.list == 4),
                        onClick = {
                            onFormat(TextFormat.ListStyle(value))
                            onDismiss()
                        },
                    )
                }
            }
        }
        TextMenuKind.FONT -> PopoverMenu(width = 240.dp) {
            val context = LocalContext.current
            val base = MaterialTheme.typography.titleMedium
            BnListGroup {
                listOf(
                    TextFont.SANS to R.string.editor_text_font_sans,
                    TextFont.SERIF to R.string.editor_text_font_serif,
                    TextFont.MONO to R.string.editor_text_font_mono,
                    TextFont.HAND to R.string.editor_text_font_hand,
                ).forEach { (font, label) ->
                    // each name is set in its own face, so the menu doubles as a preview
                    val family = remember(font) {
                        TextFonts.install(context)
                        FontFamily(TextFonts.typeface(font))
                    }
                    MenuRow(
                        stringResource(label),
                        selected = info.font == font,
                        onClick = {
                            onFormat(TextFormat.Font(font))
                            onDismiss()
                        },
                        headlineStyle = base.copy(
                            fontFamily = family,
                            fontWeight = FontWeight.Normal,
                            fontSize = if (font == TextFont.HAND) 20.sp else 16.sp,
                        ),
                    )
                }
            }
        }
    }
}

/** Colours [perRow] in a row, 44dp each, in a popover so [width] that they fit. */
@Composable
private fun SwatchMenu(
    colors: List<Int>,
    selected: Int?,
    onPick: (Int) -> Unit,
    width: Dp,
    perRow: Int,
    noneLabel: String? = null,
    onNone: () -> Unit = {},
    below: (@Composable () -> Unit)? = null,
) {
    PopoverMenu(width = width) {
        FlowRow(Modifier.padding(4.dp), maxItemsInEachRow = perRow) {
            colors.forEach { color ->
                ColorSwatch(
                    color = color,
                    selected = color == selected,
                    onClick = { onPick(color) },
                    label = stringResource(R.string.editor_color_value, colorToHex(color)),
                    dotSize = 26.dp,
                    width = 44.dp,
                    height = 44.dp,
                )
            }
        }
        if (noneLabel != null) {
            BnListGroup { MenuRow(noneLabel, icon = R.drawable.ms_cancel, onClick = onNone) }
        }
        below?.invoke()
    }
}
