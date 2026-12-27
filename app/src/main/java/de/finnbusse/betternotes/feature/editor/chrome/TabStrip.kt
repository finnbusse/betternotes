package de.finnbusse.betternotes.feature.editor.chrome

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.data.db.OpenTab
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.ui.components.BnIconButton
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.editor.SplitSide
import de.finnbusse.betternotes.feature.library.components.contextClick
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNot
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** Two notebooks on screen, in the order in which they lie there: [first] is the left or the upper one. */
internal data class TabPair(val first: String, val last: String, val active: SplitSide)

/** What the strip asks for. A [SplitSide] is given for the notebooks of a [TabPair], which may be the same one twice. */
internal class TabActions(
    val onRename: () -> Unit,
    val onSwitch: (docId: String, side: SplitSide?) -> Unit,
    val onClose: (docId: String, side: SplitSide?) -> Unit,
    val onMenu: (docId: String, side: SplitSide?, anchor: Rect) -> Unit,
    /** The halves a tab can be laid into; none where there is no room for two notebooks. */
    val sides: (docId: String) -> List<SplitSide> = { emptyList() },
    val onPut: (docId: String, side: SplitSide) -> Unit = { _, _ -> },
    /** The name of the notebook one works on was tapped, in a pair: one asks which half that is. */
    val onWhere: (SplitSide) -> Unit = {},
    /** The halves lie one above the other. */
    val stacked: Boolean = false,
)

/** One tab of the strip: [side] when its notebook is one of the two on screen. */
private class TabEntry(val key: String, val docId: String, val coverColor: Int, val side: SplitSide?)

/**
 * The open documents. The active one carries the title and a close button; tabs slide and fade when
 * one is opened or closed. Two notebooks that are on screen at once come first and hang together as
 * one capsule, in the order in which they lie.
 *
 * @param onlyActive there is room for one name: that has all of it, and is never cut by the end of the strip.
 * Where it could not be read beside its cross, the notebook is closed by the menu.
 * @param lift takes a tab out of the strip; null where a long press only opens its menu
 */
@Composable
internal fun TabStrip(
    title: String,
    activeDocId: String,
    tabs: List<OpenTab>,
    actions: TabActions,
    modifier: Modifier = Modifier,
    pair: TabPair? = null,
    onlyActive: Boolean = false,
    lift: TabLiftState? = null,
) {
    // The active document is always shown, even before its tab row arrives from the database.
    val open = tabs.inOrder(lift?.order).let { all -> if (all.any { it.docId == activeDocId }) all else all + OpenTab(activeDocId, all.size, title, DocumentType.NOTEBOOK, 0) }
    val entries = remember(open, pair, onlyActive, activeDocId) {
        fun entry(docId: String, side: SplitSide?, key: String = docId) = TabEntry(key, docId, open.firstOrNull { it.docId == docId }?.coverColor ?: 0, side)
        when {
            pair != null -> listOf(entry(pair.first, SplitSide.START), entry(pair.last, SplitSide.END, if (pair.last == pair.first) pair.last + TWICE else pair.last)) +
                open.filter { it.docId != pair.first && it.docId != pair.last }.map { entry(it.docId, null) }
            onlyActive -> listOf(entry(activeDocId, null))
            else -> open.map { entry(it.docId, null) }
        }
    }
    val index = if (pair != null) 0 else entries.indexOfFirst { it.docId == activeDocId }
    val list = rememberLazyListState(index.coerceAtLeast(0))
    val front = pair?.let { it.first to it.last }
    if (pair != null) LaunchedEffect(entries.size, front) { list.animateScrollToItem(0) }
    // The strip holds on to its first tab and would go along when that one goes behind another.
    val shownFront = remember { arrayOf(front) }
    SideEffect {
        if (front == shownFront[0]) return@SideEffect
        shownFront[0] = front
        if (front != null && list.firstVisibleItemIndex == 0) list.requestScrollToItem(0)
    }
    if (lift != null) {
        val haptics = rememberChromeHaptics()
        val edge = with(LocalDensity.current) { ScrollEdge.toPx() }
        SideEffect { lift.onStrip(list, sorted = if (pair != null) 2 else 0) }
        LaunchedEffect(lift, list) { lift.scrollAtEnds(edge, haptics::tick) }
    }

    // Tabs glide when they change places. When one only becomes wider the others keep close to it, and until
    // they have come from the library nothing has been seen that could glide.
    val keys = entries.map { it.key }
    var settled by remember(tabs.isEmpty()) { mutableStateOf(keys) }
    LaunchedEffect(keys) {
        delay(GLIDE_MS)
        settled = keys
    }
    val glides = settled != keys
    // What comes with them is there at once, the cross of the open one, too.
    val seen = remember { booleanArrayOf(false) }
    val comes = !seen[0]
    SideEffect { seen[0] = tabs.isNotEmpty() }

    val untitled = stringResource(R.string.editor_untitled)
    fun label(entry: TabEntry): String {
        val tab = tabs.firstOrNull { it.docId == entry.docId }
        // The title of a document that is only just being opened comes a moment after its tab.
        val known = title.takeIf { entry.docId == activeDocId && it.isNotBlank() } ?: tab?.title.orEmpty()
        return known.ifBlank { if (tab != null) untitled else "" }
    }

    // How wide the two names of a pair would like to be, whichever of them is the active one.
    var stripWidth by remember { mutableIntStateOf(0) }
    val measurer = rememberTextMeasurer(NAMES)
    val wide = MaterialTheme.typography.labelLargeEmphasized
    val slim = MaterialTheme.typography.labelLarge
    val names = pair?.let { listOf(label(entries[0]), label(entries[1])) }
    val others = entries.size > 2
    val density = LocalDensity.current
    val shares = remember(names, wide, density, others) {
        names?.map { measurer.measure(it, wide, maxLines = 1).size.width + 1 }?.let { (first, last) -> PairShares(density, first, last, others) }
    }
    if (pair == null) {
        val labels = entries.map(::label)
        val places = remember(keys, labels, index, density, wide, slim) {
            // Asked for when the strip has been laid out, and only then.
            lazy(LazyThreadSafetyMode.NONE) {
                with(density) {
                    TabPlaces(
                        IntArray(labels.size) { at ->
                            val active = at == index
                            val name = measurer.measure(labels[at], if (active) wide else slim, maxLines = 1).size.width
                            (LabelEdge + if (active && open.size > 1) CrossEdge else LabelEdge).roundToPx() + name.coerceIn(leastWidth(labels[at]).roundToPx(), TabMaxWidth.roundToPx())
                        },
                        TabGap.roundToPx(),
                    )
                }
            }
        }
        KeepInSight(list, lift, WantedTab(activeDocId, index, entries.size, isKnown = tabs.any { it.docId == activeDocId }), places)
    }

    LazyRow(
        modifier = modifier.fadingEdges(list).layout { measurable, constraints ->
            stripWidth = constraints.maxWidth
            val placeable = measurable.measure(constraints)
            layout(placeable.width, placeable.height) { placeable.place(0, 0) }
        }.onGloballyPositioned { lift?.stripAt = it },
        state = list,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(TabGap),
    ) {
        itemsIndexed(entries, key = { _, it -> it.key }) { at, entry ->
            val active = if (pair != null) entry.side == pair.active else entry.docId == activeDocId
            val motion = MaterialTheme.motionScheme
            TabChip(
                entry = entry,
                label = label(entry),
                active = active,
                closable = active && (pair != null || open.size > 1),
                comes = comes,
                joined = if (entry.side == SplitSide.START) Corner.END else if (entry.side == SplitSide.END) Corner.START else Corner.NONE,
                width = { cross ->
                    if (shares != null && at < 2) shares.at(stripWidth, at).let { LabelWidth(it, it, shares.hasCross(stripWidth)) }
                    else {
                        val hasCross = cross && (!onlyActive || stripWidth >= (LabelEdge + CrossEdge + TabMinWidth).roundToPx())
                        val most = if (onlyActive) stripWidth - (LabelEdge + if (hasCross) CrossEdge else LabelEdge).roundToPx() else TabMaxWidth.roundToPx()
                        val least = leastWidth(label(entry)).roundToPx()
                        LabelWidth(least, most.coerceIn(least, TabMaxWidth.roundToPx()), hasCross)
                    }
                },
                stateText = if (pair != null && entry.side != null) stringResource(entry.side.named(actions.stacked, SideName)) else null,
                onClick = {
                    when {
                        !active -> actions.onSwitch(entry.docId, entry.side)
                        // The first tap may have made it the active one: a second one does not ask for a new name.
                        entry.side != null -> actions.onWhere(entry.side)
                        else -> actions.onRename()
                    }
                },
                onClose = { actions.onClose(entry.docId, entry.side) },
                onMenu = { bounds -> actions.onMenu(entry.docId, entry.side, bounds) },
                sides = actions.sides(entry.docId),
                stacked = actions.stacked,
                onPut = { actions.onPut(entry.docId, it) },
                lift = lift,
                modifier = Modifier
                    // On its way into the pair or in it a tab lies above those that make room for it.
                    .zIndex(if (entry.side != null) 1f else 0f)
                    .animateItem(if (comes) null else motion.defaultEffectsSpec(), if (glides) motion.defaultSpatialSpec() else null, motion.fastEffectsSpec())
                    .then(if (entry.side == SplitSide.END && others) Modifier.padding(end = AfterPair) else Modifier),
            )
        }
    }
}

/** The tab that has to be in sight, one of [count]. Until it [isKnown], come from the library, nothing has been seen that could move. */
private data class WantedTab(val docId: String, val index: Int, val count: Int, val isKnown: Boolean)

/**
 * Brings the [wanted] tab into sight by the shortest way: with one movement when another one was
 * chosen, along with the edge of the strip when only the room has changed. A tab that is in sight stays
 * where it is. The finger comes first: nothing moves while it scrolls or holds a tab, or because it has.
 *
 * @param places where the tabs of the strip will lie
 */
@Composable
private fun KeepInSight(list: LazyListState, lift: TabLiftState?, wanted: WantedTab, places: Lazy<TabPlaces>) {
    val latest by rememberUpdatedState(wanted to places)
    val spring = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    val edge = with(LocalDensity.current) { FadeEdge.roundToPx() }
    val cross = with(LocalDensity.current) { CrossEdge.roundToPx() }
    LaunchedEffect(list, lift, edge) {
        var shown: WantedTab? = null
        var isAtIt = false
        fun way(tab: WantedTab, lying: Lazy<TabPlaces>, room: Int) =
            lying.value.wayTo(tab.index, list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset, room, edge.coerceAtMost(room / 3)).toFloat()
        // Where all the tabs have room, or this one lies far from both ends, nobody has to measure all the names.
        fun isClear(tab: WantedTab, room: Int): Boolean {
            if (!list.canScrollForward && !list.canScrollBackward) return true
            val lies = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == tab.index } ?: return false
            return (tab.index == 0 || lies.offset >= edge + cross) && lies.offset + lies.size + cross + edge <= room
        }
        snapshotFlow {
            Triple(latest, list.layoutInfo.viewportSize.width, list.canScrollForward || list.canScrollBackward)
        }.filterNot { (latest, room) ->
            // While the strip opens it grows in every frame, and in nearly all of them there is nothing to do.
            val (tab, lying) = latest
            room == 0 || tab.index < 0 || tab == shown && !isAtIt && (isClear(tab, room) || way(tab, lying, room) == 0f)
        }.collectLatest { (latest, room) ->
            val (tab, lying) = latest
            fun way() = way(tab, lying, room)
            isAtIt = true
            try {
                snapshotFlow { list.isScrollInProgress || lift?.lifted != null }.first { !it }
                val isChosen = shown != null && shown != tab
                // With the tabs the strip begins with nothing moves.
                if (shown == null) snapshotFlow { list.layoutInfo.totalItemsCount }.first { it == tab.count }
                val isDone = shown == null && isClear(tab, room) || way() == 0f
                if (tab.isKnown) shown = tab
                if (isDone) return@collectLatest
                if (isChosen) list.glideBy(way(), spring) else list.scrollBy(way())
                // The strip ends where the cross of its last tab has come to by now.
                withTimeoutOrNull(GLIDE_MS) {
                    while (way() > 0f) {
                        snapshotFlow { list.canScrollForward }.first { it }
                        if (list.isScrollInProgress) break
                        list.scrollBy(way())
                    }
                }
            } finally {
                isAtIt = false
            }
        }
    }
}

/** Scrolls by [way] in one movement, which catches up where the strip has still to grow. */
private suspend fun LazyListState.glideBy(way: Float, spring: AnimationSpec<Float>) = scroll {
    var gone = 0f
    animate(0f, way, animationSpec = spring) { value, _ -> gone += scrollBy(value - gone) }
}

/** Where the tabs of a strip lie that are so wide ([widths], px) once every name and cross has its room. */
internal class TabPlaces(widths: IntArray, private val gap: Int) {
    private val starts = widths.runningFold(0) { at, width -> at + width + gap }

    /**
     * How far (px) a strip has to be scrolled until tab [index] is wholly in sight, clear of the [edge]
     * that fades out where more tabs follow. It is [room] wide and begins [offset] behind the beginning of tab [first].
     */
    fun wayTo(index: Int, first: Int, offset: Int, room: Int, edge: Int): Int {
        val now = starts[first.coerceAtMost(starts.lastIndex)] + offset
        val furthest = (starts.last() - gap - room).coerceAtLeast(0)
        // What is wider than its room begins in sight.
        val latest = (starts[index] - edge).coerceIn(0, furthest)
        val earliest = (starts[index + 1] - gap + edge - room).coerceIn(0, furthest).coerceAtMost(latest)
        return now.coerceIn(earliest, latest) - now
    }
}

/** These tabs in the [order] of their documents; as they are when that is not about exactly these tabs. */
internal fun List<OpenTab>.inOrder(order: List<String>?): List<OpenTab> {
    if (order == null || order.size != size) return this
    val byId = associateBy { it.docId }
    val arranged = order.mapNotNull(byId::get)
    return if (arranged.size == size) arranged else this
}

private enum class Corner { NONE, START, END }

/** Between which widths (px) a label may choose, and whether there is room for the cross behind it. */
private class LabelWidth(val min: Int, val max: Int, val hasCross: Boolean)

/** How two names share the strip: evenly, but a short one leaves the other what it does not need. */
private class PairShares(density: Density, first: Int, last: Int, others: Boolean) {
    private val least = with(density) { TabMinWidth.roundToPx() }
    private val most = with(density) { TabMaxWidth.roundToPx() }
    private val first = first.coerceAtMost(most)
    private val last = last.coerceAtMost(most)
    private val bare = with(density) { (LabelEdge * 4 + TabGap).roundToPx() }
    private val cross = with(density) { (CrossEdge - LabelEdge).roundToPx() }
    private val edge = if (others) with(density) { FadeEdge.roundToPx() } else 0
    private val more = if (others) edge + with(density) { (AfterPair + TabMinWidth / 2).roundToPx() } else 0

    /** In a strip where the names could not be read otherwise, notebooks are closed by the menu. */
    fun hasCross(strip: Int): Boolean = strip - bare - cross >= 2 * least

    fun at(strip: Int, index: Int): Int {
        val room = strip - bare - if (hasCross(strip)) cross else 0
        // The next tab looks out behind them, if that leaves them their names. Without it they end before the strip fades out.
        return shareOut(if (room - more >= 2 * least) room - more else room - edge, first, last, least)[index]
    }
}

/** What each of two names gets of [room] when they want [first] and [last]: never less than [least], unless it wants less. */
internal fun shareOut(room: Int, first: Int, last: Int, least: Int): IntArray = when {
    first + last <= room -> intArrayOf(first, last)
    first <= room / 2 -> intArrayOf(first, max(least, room - first))
    last <= room / 2 -> intArrayOf(max(least, room - last), last)
    else -> intArrayOf(max(least, room / 2), max(least, room / 2))
}

/** Tells the second one of two tabs of the same notebook from the first. */
private const val TWICE = "#2"

/** So many names are measured only once: those of a full strip, slim and wide. */
private const val NAMES = 32

/** Longer than a tab glides. */
private const val GLIDE_MS = 700L

private val TabHeight = 44.dp
private val TabGap = 2.dp
private val AfterPair = 4.dp

/** So close to an end of the strip a held tab makes it go on. */
private val ScrollEdge = 40.dp

/** From the label of a tab to its end; with the cross between them. */
private val LabelEdge = 14.dp
private val CrossEdge = 42.dp

/** Widest label of a tab. */
internal val TabMaxWidth = 180.dp

/** To this a name can be cut off: enough for a short word, never a fragment. A tab is as wide until its name is known. */
private val TabMinWidth = 64.dp

/** Of a tab, for a very short name and for one that is not known yet. */
private fun leastWidth(label: String): Dp = if (label.isEmpty()) TabMinWidth else TabHeight - LabelEdge * 2

/** Corners of a tab: round, and where the other half of a pair begins hardly at all. */
private val RoundCorner = TabHeight / 2
private val JoinedCorner = 6.dp

/**
 * A tab. Its cross comes and goes with a room of its own behind the name, which stays where it is.
 * A tab that was lifted leaves its place empty behind it.
 *
 * @param comes it is only just being shown: nobody has seen it otherwise, so nothing of it moves
 */
@Composable
private fun TabChip(
    entry: TabEntry,
    label: String,
    active: Boolean,
    closable: Boolean,
    comes: Boolean,
    joined: Corner,
    width: Density.(cross: Boolean) -> LabelWidth,
    stateText: String?,
    onClick: () -> Unit,
    onClose: () -> Unit,
    onMenu: (Rect) -> Unit,
    sides: List<SplitSide>,
    stacked: Boolean,
    onPut: (SplitSide) -> Unit,
    lift: TabLiftState?,
    modifier: Modifier = Modifier,
) {
    val haptics = rememberChromeHaptics()
    val motion = MaterialTheme.motionScheme
    val scheme = MaterialTheme.colorScheme
    val spot = remember { TabSpot() }
    val isAway = lift?.isAway(entry.key) == true
    val well = ChromeDefaults.wellColor
    val bar = BnTheme.floating
    val ground = animateColorAsState(
        when {
            isAway -> well
            closable -> BnTheme.cardSelected
            entry.side != null -> well
            else -> well.copy(alpha = 0f)
        },
        if (comes) snap() else motion.fastEffectsSpec(),
        label = "tab",
    )
    val color = animateColorAsState(if (active) scheme.onSurface else scheme.onSurfaceVariant, motion.fastEffectsSpec(), label = "tabLabel")
    // Lifted or home again, the card says the same at the same place: nothing has to fade.
    val shown = if (isAway) 0f else 1f
    val cross = animateFloatAsState(if (closable) 1f else 0f, if (comes) snap() else motion.fastSpatialSpec(), label = "tabCross")
    val crosses by remember { derivedStateOf { cross.value > 0f } }
    val start = animateDpAsState(if (joined == Corner.START) JoinedCorner else RoundCorner, motion.fastSpatialSpec(), label = "tabStart")
    val end = animateDpAsState(if (joined == Corner.END) JoinedCorner else RoundCorner, motion.fastSpatialSpec(), label = "tabEnd")
    val menu = {
        haptics.longPress()
        onMenu(spot.bounds())
    }
    val menuLabel = stringResource(R.string.editor_tab_menu)
    val puts = sides.map { side -> CustomAccessibilityAction(stringResource(side.named(stacked, if (active || entry.side != null) LayOnSide else OpenOnSide))) { onPut(side); true } }
    Layout(
        content = {
            // Its colour is on its way while one goes from tab to tab: read only while drawing.
            BasicText(
                label,
                style = if (active) MaterialTheme.typography.labelLargeEmphasized else MaterialTheme.typography.labelLarge,
                color = { color.value },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.graphicsLayer { alpha = shown },
            )
            if (closable || crosses) {
                BnIconButton(
                    R.drawable.ms_close,
                    stringResource(R.string.editor_tab_close),
                    onClose,
                    Modifier.graphicsLayer { alpha = cross.value.coerceIn(0f, 1f) * shown },
                    size = 40.dp,
                    iconSize = 18.dp,
                    tint = scheme.onSurfaceVariant,
                    enabled = closable,
                )
            }
        },
        modifier = modifier
            .onGloballyPositioned { spot.at = it }
            .graphicsLayer {
                clip = true
                shape = RoundedCornerShape(
                    topStart = start.value.coerceAtLeast(0.dp), bottomStart = start.value.coerceAtLeast(0.dp),
                    topEnd = end.value.coerceAtLeast(0.dp), bottomEnd = end.value.coerceAtLeast(0.dp),
                )
            }
            .drawBehind {
                // Tabs that pass each other cover one another: never two names on top of each other.
                drawRect(bar)
                drawRect(ground.value)
            }
            .semantics {
                if (stateText != null) {
                    selected = active
                    stateDescription = stateText
                }
                if (puts.isNotEmpty()) customActions = puts
                if (lift != null) onLongClick(menuLabel) { menu(); true }
            }
            .contextClick(menu)
            .combinedClickable(
                // Nobody presses what is not there: the shine of the press goes when the tab is lifted.
                enabled = !isAway,
                onClickLabel = if (!active) stringResource(R.string.editor_tab_switch) else if (entry.side == null) stringResource(R.string.action_rename) else null,
                onLongClickLabel = menuLabel,
                onLongClick = if (lift == null) menu else null,
                onClick = onClick,
            )
            .then(if (lift != null) Modifier.liftsOut(lift, { LiftedTab(entry.key, entry.docId, label, active, entry.coverColor, spot) }, onMenu = { onMenu(spot.bounds()) }) else Modifier),
    ) { measurables, _ ->
        val edge = LabelEdge.roundToPx()
        val room = width(closable || crosses)
        val name = measurables[0].measure(Constraints(minWidth = room.min, maxWidth = room.max))
        val button = measurables.getOrNull(1)?.takeIf { room.hasCross }?.measure(Constraints())
        val behind = if (room.hasCross) edge + (cross.value * (CrossEdge - LabelEdge).toPx()).roundToInt() else edge
        val height = TabHeight.roundToPx()
        layout(edge + name.width + behind.coerceAtLeast(0), height) {
            name.placeRelative(edge, (height - name.height) / 2)
            button?.placeRelative(edge + name.width, (height - button.height) / 2)
        }
    }
}

/** What the halves are called, each time for left, right, top and bottom. */
internal val SideName = intArrayOf(R.string.editor_split_is_left, R.string.editor_split_is_right, R.string.editor_split_is_top, R.string.editor_split_is_bottom)

/** Of a notebook that is not on screen yet, and of one that only moves. */
internal val OpenOnSide = intArrayOf(R.string.editor_split_open_left, R.string.editor_split_open_right, R.string.editor_split_open_top, R.string.editor_split_open_bottom)
internal val LayOnSide = intArrayOf(R.string.editor_split_lay_left, R.string.editor_split_lay_right, R.string.editor_split_lay_top, R.string.editor_split_lay_bottom)

/** The one of [names] that is about this side. Left and right are the sides of the screen, whatever the reading direction. */
@Composable
internal fun SplitSide.named(stacked: Boolean, names: IntArray): Int {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val first = this == SplitSide.START
    return when {
        stacked -> names[if (first) 2 else 3]
        else -> names[if (first != rtl) 0 else 1]
    }
}
