package de.finnbusse.betternotes.core.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import kotlin.math.roundToInt

/**
 * Surface for chrome that hovers above content (toolbars, pills, popovers, menus): paper-white
 * (raised charcoal in dark mode) with a soft, wide shadow and a hairline edge, so it reads on the
 * backdrop as well as on a white page. Always use this instead of rolling your own elevated surface.
 */
@Composable
fun BnFloatingSurface(
    modifier: Modifier = Modifier,
    shape: Shape = CircleShape,
    content: @Composable () -> Unit,
) {
    val dark = BnTheme.isDark
    Surface(
        modifier = modifier.coversCanvas(FloatingShadowReach).floatingShadow(shape, dark),
        shape = shape,
        color = BnTheme.floating,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (dark) 0.7f else 0.55f)),
        content = content,
    )
}

/** How much is seen of a control that cannot be used at the moment but keeps its place; everywhere the same. */
const val DisabledAlpha = 0.38f

/**
 * For a serif title in one row with icons. A row centres the line, and in that the letters of the
 * serif stand high: by this much lower the middle of its capitals is where the icons have theirs.
 */
fun Modifier.serifCentred(fontSize: TextUnit): Modifier = offset { IntOffset(0, (fontSize.toPx() * 0.11f).roundToInt()) }

/**
 * The standard icon button: Material Symbols icon, expressive press shape-morph, and a tooltip +
 * content description from [label] (every icon-only control must explain itself).
 *
 * @param selected renders the active state: filled icon ([selectedIcon]) on an ink-coloured circle
 */
@Composable
fun BnIconButton(
    @DrawableRes icon: Int,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    selected: Boolean = false,
    @DrawableRes selectedIcon: Int = icon,
    tint: Color = Color.Unspecified,
    size: Dp = 44.dp,
    iconSize: Dp = 22.dp,
) {
    val scheme = MaterialTheme.colorScheme
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text(label) } },
        state = rememberTooltipState(),
    ) {
        IconButton(
            onClick = onClick,
            shapes = IconButtonDefaults.shapes(),
            modifier = modifier.size(size),
            enabled = enabled,
            colors = if (selected) {
                IconButtonDefaults.filledIconButtonColors(containerColor = scheme.primary, contentColor = scheme.onPrimary)
            } else {
                IconButtonDefaults.iconButtonColors(
                    contentColor = if (tint != Color.Unspecified) tint else scheme.onSurface,
                    disabledContentColor = scheme.onSurface.copy(alpha = DisabledAlpha),
                )
            },
        ) {
            BnIcon(if (selected) selectedIcon else icon, label, Modifier.size(iconSize))
        }
    }
}

/**
 * Borderless filter/choice chip. Unselected chips are quiet card-toned pills; the selected chip
 * takes the ink colour, or where it is one of several equal options ([neutral]) their darker tone.
 * [ground]: the pill itself, where the chip does not lie in a pane.
 */
@Composable
fun BnChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    @DrawableRes icon: Int? = null,
    neutral: Boolean = false,
    ground: Color = BnTheme.card,
) {
    val scheme = MaterialTheme.colorScheme
    val onSelected = if (neutral) scheme.onSurface else scheme.onPrimary
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label, style = MaterialTheme.typography.labelLarge) },
        modifier = modifier,
        leadingIcon = if (icon != null) {
            { BnIcon(icon, null, Modifier.size(18.dp)) }
        } else {
            null
        },
        shape = CircleShape,
        border = null,
        colors = FilterChipDefaults.filterChipColors(
            containerColor = ground,
            labelColor = scheme.onSurface,
            iconColor = scheme.onSurfaceVariant,
            selectedContainerColor = if (neutral) BnTheme.chosen else scheme.primary,
            selectedLabelColor = onSelected,
            selectedLeadingIconColor = onSelected,
        ),
    )
}

/** Title of a section inside a pane, with an optional quiet action at the end. */
@Composable
fun BnSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    action: (@Composable () -> Unit)? = null,
) {
    Row(modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            title,
            style = MaterialTheme.typography.titleMediumEmphasized,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        if (action != null) action()
    }
}

/**
 * Group of related rows in the segmented style: 2dp gaps, large outer radius, no dividers.
 * Fill it with [BnListRow]s.
 */
@Composable
fun BnListGroup(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = modifier.clip(RoundedCornerShape(20.dp)),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        content = content,
    )
}

/** Space of a [BnListRow] at each end, and between its text and what is at its end. */
internal val BnListRowPadding = 16.dp
internal val BnListRowGap = 12.dp

/**
 * Row of a [BnListGroup]. Selection is shown with a neutral tone and the filled icon, never with
 * a coloured container.
 */
@Composable
fun BnListRow(
    headline: String,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    @DrawableRes icon: Int? = null,
    @DrawableRes selectedIcon: Int? = icon,
    selected: Boolean = false,
    onClick: (() -> Unit)? = null,
    /** Lines of [headline] and of [supporting] before they are cut; what must be read whole passes more. */
    headlineMaxLines: Int = 1,
    supportingMaxLines: Int = 2,
    /** Without an icon in a group where others have one: the words begin where theirs do. */
    keepsIconPlace: Boolean = false,
    /** Where the words have too little room beside [trailing], as on a narrow phone, that stands below them. */
    trailingMayDrop: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val headlineStyle = if (selected) MaterialTheme.typography.titleSmallEmphasized else MaterialTheme.typography.titleSmall
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .background(if (selected) BnTheme.cardSelected else BnTheme.card)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .heightIn(min = 56.dp)
            .padding(horizontal = BnListRowPadding, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val shownIcon = if (selected) selectedIcon else icon
        if (shownIcon != null) {
            BnIcon(shownIcon, null, Modifier.size(22.dp), if (selected) scheme.onSurface else scheme.onSurfaceVariant)
            Spacer(Modifier.width(16.dp))
        } else if (keepsIconPlace) {
            Spacer(Modifier.width(22.dp + 16.dp))
        }
        val words: @Composable (Modifier) -> Unit = { place ->
            Column(place) {
                Text(headline, style = headlineStyle, color = scheme.onSurface, maxLines = headlineMaxLines, overflow = TextOverflow.Ellipsis)
                if (supporting != null) {
                    Text(
                        supporting,
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                        maxLines = supportingMaxLines,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        if (trailing != null && trailingMayDrop) {
            val measurer = rememberTextMeasurer()
            val supportingStyle = MaterialTheme.typography.bodySmall
            BesideOrBelow({ words(Modifier) }, trailing, Modifier.weight(1f)) { width ->
                val room = Constraints(maxWidth = width)
                measurer.measure(headline, headlineStyle, constraints = room).lineCount == 1 &&
                    (supporting == null || measurer.measure(supporting, supportingStyle, constraints = room).lineCount <= 2)
            }
        } else {
            words(Modifier.weight(1f))
            if (trailing != null) {
                Spacer(Modifier.width(BnListRowGap))
                trailing()
            }
        }
    }
}

/** [words] with [trailing] at their end, or below them when the width that leaves them is not enough ([fits]). */
@Composable
private fun BesideOrBelow(words: @Composable () -> Unit, trailing: @Composable () -> Unit, modifier: Modifier, fits: (Int) -> Boolean) {
    Layout(listOf(words, trailing), modifier) { (wordsPart, trailingPart), constraints ->
        val width = constraints.maxWidth
        val end = trailingPart.single().measure(Constraints(maxWidth = width))
        val beside = width - BnListRowGap.roundToPx() - end.width
        if (beside > 0 && fits(beside)) {
            val text = wordsPart.single().measure(Constraints(maxWidth = beside))
            val height = maxOf(text.height, end.height)
            layout(width, height) {
                text.placeRelative(0, (height - text.height) / 2)
                end.placeRelative(width - end.width, (height - end.height) / 2)
            }
        } else {
            val text = wordsPart.single().measure(Constraints(maxWidth = width))
            val top = text.height + 8.dp.roundToPx()
            layout(width, top + end.height) {
                text.placeRelative(0, 0)
                end.placeRelative(0, top)
            }
        }
    }
}
