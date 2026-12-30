package de.finnbusse.betternotes.feature.paper

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.OwnPaper
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperStandards
import de.finnbusse.betternotes.core.model.pattern
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.editor.chrome.ColorSwatch
import de.finnbusse.betternotes.feature.library.components.rememberHaptics
import de.finnbusse.betternotes.feature.library.create.ChoiceRow
import kotlin.math.roundToInt

/** Between the tiles. */
internal val TileGap = 8.dp

/** From this width on a tile has the measures of a tablet. */
private val WideTile = 90.dp

/** From this width on "Adjust paper" fits under a tile. */
private val WordyTile = 100.dp

/** How narrow a tile is inside: its paddings and corners. */
private class TileMeasures(width: Dp) {
    val inset = if (width >= WideTile) 8.dp else 6.dp
    val corner = if (width >= WideTile) 20.dp else 16.dp
    val picture = if (width >= WideTile) 12.dp else 8.dp
    val icon = if (width >= WideTile) 24.dp else 22.dp
    val pictureWidth = width - inset * 2
}

/**
 * The words of a row of tiles in one size: as the letters of the device want it, but no larger than its longest
 * word fits a tile of [width]. A single one that is chosen by the user, as the name of an own paper, does not count.
 */
@Composable
internal fun rememberTileWords(words: List<String>, width: Dp): TextStyle {
    val style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 0.sp)
    val widest = MaterialTheme.typography.labelMediumEmphasized.copy(letterSpacing = 0.sp)
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    return remember(words, width, style, density) {
        val room = with(density) { (width - 9.dp).toPx() }
        val needs = words.maxOfOrNull { measurer.measure(it, widest, softWrap = false).size.width } ?: 0
        val share = if (needs > room) room / needs else 1f
        style.copy(fontSize = style.fontSize * share, lineHeight = style.lineHeight * share)
    }
}

/** A paper to choose: what it looks like and below it its [word], which is [spoken] in another way if need be. */
@Composable
internal fun PaperTile(
    word: String,
    chosen: Boolean,
    onClick: () -> Unit,
    width: Dp,
    style: TextStyle,
    modifier: Modifier = Modifier,
    spoken: String = word,
    ownWord: Boolean = false,
    picture: @Composable (Modifier) -> Unit,
) {
    val measures = remember(width) { TileMeasures(width) }
    val haptics = rememberHaptics()
    Column(
        modifier
            .width(width)
            // As high as its neighbours, of which one may have a name of two lines.
            .fillMaxHeight()
            .clip(RoundedCornerShape(measures.corner))
            .background(if (chosen) BnTheme.chosen else BnTheme.card)
            .clickable(role = Role.RadioButton) {
                haptics.tick()
                onClick()
            }
            .semantics(mergeDescendants = true) {
                selected = chosen
                contentDescription = spoken
            }
            .padding(start = measures.inset, end = measures.inset, top = measures.inset, bottom = 7.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        picture(Modifier.width(measures.pictureWidth))
        TileWord(word, chosen, style, width, ownWord)
    }
}

/** How much smaller than the other words a name may get before it is cut. */
private const val SmallestName = 0.8f

@Composable
private fun TileWord(word: String, chosen: Boolean, style: TextStyle, width: Dp, ownWord: Boolean) {
    val shown = if (chosen) style.copy(fontWeight = MaterialTheme.typography.labelMediumEmphasized.fontWeight) else style
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    // A name gets a little smaller until its longest word fits, and goes on in a second line.
    val share = remember(word, shown, width, density, ownWord) {
        if (!ownWord) 1f else word.split(' ').maxOf { measurer.measure(it, shown, softWrap = false).size.width }.let { with(density) { (width - 9.dp).toPx() } / it.coerceAtLeast(1) }
    }
    val lines = if (ownWord && share >= SmallestName) 2 else 1
    // The tile speaks for all of it. A word may stand closer to its edge than the picture does.
    Text(
        word,
        Modifier.clearAndSetSemantics {}.widerBy(3.dp),
        color = MaterialTheme.colorScheme.onSurface,
        style = shown.copy(fontSize = shown.fontSize * share.coerceIn(SmallestName, 1f)),
        textAlign = TextAlign.Center,
        maxLines = lines,
        softWrap = lines > 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** May be [amount] wider than its place, half of it on either side. */
private fun Modifier.widerBy(amount: Dp): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints.copy(minWidth = 0, maxWidth = if (constraints.hasBoundedWidth) constraints.maxWidth + amount.roundToPx() else constraints.maxWidth))
    val width = placeable.width.coerceAtMost(constraints.maxWidth)
    layout(width, placeable.height) { placeable.place((width - placeable.width) / 2, 0) }
}

/**
 * The papers one mostly wants and, at the last place, the way to all others: [onAdjust]. A paper that is chosen
 * there and is none of these stands on that place, with its name.
 */
@Composable
internal fun PaperRow(paper: PaperStandards, onChange: (PaperStandards) -> Unit, onAdjust: () -> Unit, own: OwnPaper?, modifier: Modifier = Modifier, board: Boolean = false) {
    val spec = paper.chosen(board)
    val patterns = if (board) PaperStandards.BOARDS else EverydayPatterns
    val pattern = spec.template.pattern
    val other = spec.own != null || pattern !in patterns
    val density = LocalDensity.current.density
    val window = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val width = (maxWidth - TileGap * patterns.size) / (patterns.size + 1)
        val measures = remember(width) { TileMeasures(width) }
        val specs = patterns.map { of -> paper.with(of, board).chosen(board) }
        val scale = commonScale(specs, measures.pictureWidth, density)
        val adjust = stringResource(R.string.paper_adjust)
        val words = patterns.map { stringResource(it.label) }
        val last = when {
            spec.own != null -> own?.name ?: stringResource(R.string.pdf_own_paper)
            other -> stringResource(pattern.label)
            width >= WordyTile -> adjust
            else -> stringResource(R.string.paper_adjust_short)
        }
        val style = rememberTileWords(if (spec.own != null) words else words + last, width)
        // In a low window what stands below them would not be seen at all.
        val high = min(measures.pictureWidth * spec.ratio.coerceIn(0.62f, 1.5f), window * 0.25f)
        val shape = Modifier.height(high)
        Row(Modifier.height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(TileGap)) {
            patterns.forEachIndexed { index, of ->
                PaperTile(words[index], chosen = !other && of == pattern, onClick = { onChange(paper.with(of, board)) }, width = width, style = style) {
                    PaperPicture(specs[index], it.then(shape), lineScale(specs[index], scale, measures.pictureWidth, high), corner = measures.picture)
                }
            }
            PaperTile(
                last, chosen = other, onClick = onAdjust, width = width, style = style,
                spoken = if (other) "$last, $adjust" else adjust, ownWord = spec.own != null,
            ) {
                if (other) {
                    // At a scale of its own: choosing it changes nothing about the others.
                    val near = if (spec.own == null) commonScale(listOf(spec), measures.pictureWidth, density) else null
                    PaperPicture(spec, it.then(shape), near, corner = measures.picture) { AdjustDisc(Modifier.align(Alignment.BottomEnd)) }
                } else {
                    Hollow(R.drawable.ms_tune, measures, it.then(shape))
                }
            }
        }
    }
}

/** An empty place in the shape of a sheet with what it leads to. */
@Composable
private fun Hollow(@DrawableRes icon: Int, measures: TileMeasures, modifier: Modifier) = Box(
    modifier.background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f), RoundedCornerShape(measures.picture)),
    Alignment.Center,
) {
    BnIcon(icon, null, Modifier.size(measures.icon), MaterialTheme.colorScheme.onSurfaceVariant)
}

/** On a paper that leads to its settings. */
@Composable
private fun AdjustDisc(modifier: Modifier) = Box(
    modifier.padding(4.dp).size(22.dp).background(BnTheme.pane, CircleShape).border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape),
    Alignment.Center,
) {
    BnIcon(R.drawable.ms_tune, null, Modifier.size(14.dp), MaterialTheme.colorScheme.onSurface)
}

/** Light or dark paper, each with a dot in the tone it has for this user. */
@Composable
internal fun SideChoice(paper: PaperStandards, onChange: (PaperStandards) -> Unit, modifier: Modifier = Modifier, board: Boolean = false) = ChoiceRow(
    options = listOf(false to stringResource(R.string.paper_light), true to stringResource(R.string.paper_dark)),
    selected = PaperColors.isDark(paper.chosen(board).paperColor),
    onSelect = { onChange(paper.withSide(it, board)) },
    modifier = modifier,
    leading = { dark -> ToneDot(Color(paper.tone(dark)), Modifier.size(16.dp)) },
)

/** The line around a dot in the colour of paper: white on a light card and slate on a dark one would be lost without it. */
internal val PaperEdge: Color @Composable get() = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.26f)

@Composable
private fun ToneDot(color: Color, modifier: Modifier) = Box(modifier.background(color, CircleShape).border(1.dp, PaperEdge, CircleShape))

/** A tone of paper among others; one of the user's own ([editable]) leads to where it is made. */
@Composable
internal fun ToneSwatch(color: Int, chosen: Boolean, label: String, onClick: () -> Unit, modifier: Modifier, width: Dp, editable: Boolean = false) =
    ColorSwatch(color, chosen, onClick, label, modifier, dotSize = ToneSize, width = width, height = DotReach, editable = editable, edge = PaperEdge)

internal val ToneSize = 30.dp

/** How far the ring of a chosen dot reaches over it. */
private val DotRing = 4.5.dp

/** As high as a finger needs a dot to be; the rows stand a little closer than that. */
internal val DotReach = 48.dp
private val DotLine = 44.dp

/**
 * How many of [count] dots stand in a row [width] wide: so many that all rows are full and the middles of two
 * neighbours are at least [least] apart.
 */
internal fun dotsPerRow(count: Int, width: Dp, dot: Dp, least: Dp): Int =
    (count downTo 1).first { count % it == 0 && (it <= 2 || (width - dot) / (it - 1) >= least) }

/**
 * Dots from edge to edge, their rings inside of it, as many in a row as [full] ones would have ([dotsPerRow]): fewer of them stand at the same
 * distances from the start on. [item] gets its width, which reaches half way to its neighbours, so that nothing
 * between them is missed.
 */
@Composable
internal fun DotRow(count: Int, dot: Dp, least: Dp, modifier: Modifier = Modifier, full: Int = count, item: @Composable (index: Int, width: Dp) -> Unit) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val ringed = dot + DotRing * 2
        val perRow = dotsPerRow(full, maxWidth, ringed, least)
        val step = if (perRow > 1) (maxWidth - ringed) / (perRow - 1) else maxWidth
        Layout({ repeat(count) { item(it, step) } }) { items, _ ->
            val rows = (count + perRow - 1) / perRow
            val line = DotLine.roundToPx()
            val placeables = items.map { it.measure(Constraints()) }
            layout(maxWidth.roundToPx(), rows * line) {
                placeables.forEachIndexed { index, placeable ->
                    val middle = (ringed / 2 + step * (index % perRow)).toPx()
                    placeable.placeRelative((middle - placeable.width / 2f).roundToInt(), index / perRow * line + (line - placeable.height) / 2)
                }
            }
        }
    }
}
