package de.finnbusse.betternotes.feature.library.shell

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.ShortNavigationBar
import androidx.compose.material3.ShortNavigationBarArrangement
import androidx.compose.material3.ShortNavigationBarItem
import androidx.compose.material3.ShortNavigationBarItemDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.core.ui.components.BnIconButton
import de.finnbusse.betternotes.core.ui.components.serifCentred
import de.finnbusse.betternotes.core.ui.layoutBy
import de.finnbusse.betternotes.core.ui.theme.BnPalette
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.library.FolderNode
import de.finnbusse.betternotes.feature.library.DropMouth
import de.finnbusse.betternotes.feature.library.LibraryData
import de.finnbusse.betternotes.feature.library.LibraryDragState
import de.finnbusse.betternotes.feature.library.LibraryLogic
import de.finnbusse.betternotes.feature.library.LibraryNavigator
import de.finnbusse.betternotes.feature.library.LibrarySection
import de.finnbusse.betternotes.feature.library.components.ColorDot
import de.finnbusse.betternotes.feature.library.components.rememberNameOrder
import de.finnbusse.betternotes.feature.library.folderDropTarget
import de.finnbusse.betternotes.feature.library.spot
import kotlin.math.roundToInt

@get:StringRes
internal val LibrarySection.label: Int
    get() = when (this) {
        LibrarySection.HOME -> R.string.library_nav_home
        LibrarySection.NOTES -> R.string.library_nav_notes
        LibrarySection.SEARCH -> R.string.library_nav_search
        LibrarySection.TRASH -> R.string.library_nav_trash
        LibrarySection.SETTINGS -> R.string.library_nav_settings
    }

@DrawableRes
internal fun LibrarySection.icon(selected: Boolean): Int = when (this) {
    LibrarySection.HOME -> if (selected) R.drawable.ms_home_fill else R.drawable.ms_home
    LibrarySection.NOTES -> if (selected) R.drawable.ms_note_stack_fill else R.drawable.ms_note_stack
    LibrarySection.SEARCH -> if (selected) R.drawable.ms_search_fill else R.drawable.ms_search
    LibrarySection.TRASH -> if (selected) R.drawable.ms_delete_fill else R.drawable.ms_delete
    LibrarySection.SETTINGS -> if (selected) R.drawable.ms_settings_fill else R.drawable.ms_settings
}

/** Search is not a place but a tool: it sits at the top right of each of them. */
private val PrimarySections = LibrarySection.entries.filter { it.isPlace }

/**
 * The navigation column that sits directly on the backdrop: destinations as quiet pills (the
 * selected one paper-white), and – while [expanded] – the folder tree and the tags as secondary
 * entries. Collapsed it is an icon rail with tooltips.
 *
 * @param edge where the column ends while it opens or closes; what is in it stays where it is and
 * is uncovered up to there. Null inside the drawer: that is as wide as it is, and has no toggle
 * @param onToggle collapses/expands the column
 * @param onNavigated called after any destination was chosen (the drawer closes itself)
 */
@Composable
internal fun NavColumn(
    data: LibraryData,
    nav: LibraryNavigator,
    expanded: Boolean,
    edge: NavEdge?,
    onToggle: () -> Unit,
    onNewFolder: () -> Unit,
    onManageTags: () -> Unit,
    modifier: Modifier = Modifier,
    onNavigated: () -> Unit = {},
    /** Folders accept dragged documents while set. */
    drag: LibraryDragState? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val fast = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    // Up here, so that they are still unfolded when the column was closed in between.
    var unfolded by rememberSaveable(stateSaver = listSaver<Set<String>, String>({ it.toList() }, { it.toSet() })) { mutableStateOf(emptySet()) }
    val labels = animateFloatAsState(if (expanded) 1f else 0f, fast, label = "labels")
    Column(modifier.fillMaxHeight()) {
        Box(Modifier.fillMaxWidth().height(48.dp)) {
            // It ends where the button begins, which glides over its place.
            androidx.compose.animation.AnimatedVisibility(
                visible = expanded,
                modifier = Modifier.align(Alignment.CenterStart).serifCentred(BnTheme.type.titleSerif.fontSize).then(
                    if (edge == null) Modifier else Modifier.uncovered(edge, before = ToggleSize),
                ),
                enter = fadeIn(fast),
                exit = fadeOut(fast),
            ) {
                Text(
                    stringResource(R.string.app_name),
                    style = BnTheme.type.titleSerif,
                    color = scheme.onSurface,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.padding(start = 16.dp),
                )
            }
            if (edge != null) {
                // At the end of the column, and in the middle of it when it is closed.
                Box(Modifier.offset { IntOffset(edge.px - ToggleSize.roundToPx() - (3.dp.toPx() * (1f - edge.open)).roundToInt(), 0) }.size(ToggleSize), Alignment.Center) {
                    BnIconButton(
                        icon = R.drawable.ms_side_navigation,
                        label = stringResource(if (expanded) R.string.library_nav_collapse else R.string.library_nav_expand),
                        onClick = onToggle,
                        tint = scheme.onSurfaceVariant,
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            val mouth = remember { DropMouth() }
            // The drawer of a phone starts with the folders: the places are in the bar below.
            if (edge != null) PrimarySections.forEach { section ->
                // An open folder or tag is marked further down instead.
                val inside = section == LibrarySection.NOTES && expanded && (nav.folderId != null || nav.filter.tagIds.size == 1)
                val selected = nav.marked == section && !inside
                NavItem(
                    label = stringResource(section.label),
                    selected = selected || (section == LibrarySection.NOTES && drag?.isOver(null) == true),
                    expanded = expanded,
                    edge = edge,
                    labels = labels,
                    // The notes are the top level: what is dropped here leaves its folder.
                    modifier = if (section == LibrarySection.NOTES) Modifier.folderDropTarget(drag, null, mouth) else Modifier,
                    onClick = {
                        if (section == LibrarySection.NOTES) nav.openFolder(null) else nav.open(section)
                        onNavigated()
                    },
                ) { IconSlot(section.icon(selected), selected, if (section == LibrarySection.NOTES) Modifier.spot(mouth.picture) else Modifier) }
                Spacer(Modifier.height(4.dp))
            }
            AnimatedVisibility(
                visible = expanded,
                enter = fadeIn(fast),
                exit = fadeOut(fast),
            ) {
                Column {
                    FolderEntries(data, nav, edge, unfolded, { unfolded = it }, onNewFolder, onNavigated, drag)
                    TagEntries(data, nav, edge, onManageTags, onNavigated)
                }
            }
        }
        Spacer(Modifier.height(24.dp))
        listOf(LibrarySection.TRASH, LibrarySection.SETTINGS).forEach { section ->
            val selected = nav.section == section
            NavItem(
                label = stringResource(section.label),
                selected = selected,
                expanded = expanded,
                edge = edge,
                labels = labels,
                onClick = {
                    nav.open(section)
                    onNavigated()
                },
            ) { IconSlot(section.icon(selected), selected) }
            if (section == LibrarySection.TRASH) Spacer(Modifier.height(4.dp))
        }
    }
}

/** While searching the place one came from stays marked: back leads there. */
private val LibraryNavigator.marked: LibrarySection get() = if (section == LibrarySection.SEARCH) place else section

@Composable
private fun FolderEntries(
    data: LibraryData,
    nav: LibraryNavigator,
    edge: NavEdge?,
    open: Set<String>,
    onOpenChange: (Set<String>) -> Unit,
    onNewFolder: () -> Unit,
    onNavigated: () -> Unit,
    drag: LibraryDragState?,
) {
    val nameOrder = rememberNameOrder()
    val tree = remember(data.folders, data.documents, nameOrder) { LibraryLogic.buildFolderTree(data.folders, data.documents, nameOrder) }
    // The path to the folder being viewed is always unfolded.
    val path = remember(nav.folderId, data.foldersById) { LibraryLogic.folderPath(nav.folderId, data.foldersById).map { it.id } }

    NavSectionLabel(stringResource(R.string.library_nav_folders)) {
        BnIconButton(R.drawable.ms_add, stringResource(R.string.library_new_folder), onNewFolder, size = 36.dp, iconSize = 18.dp, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    FolderBranches(
        nodes = tree,
        unfolded = open + path,
        onUnfold = { id -> onOpenChange(if (id in open) open - id else open + id) },
        nav = nav,
        edge = edge,
        onOpen = { id ->
            nav.openFolder(id)
            onNavigated()
        },
        drag = drag,
    )
}

/** Folders with what is in them below: it comes out from under its folder and goes back there. */
@Composable
private fun FolderBranches(
    nodes: List<FolderNode>,
    unfolded: Set<String>,
    onUnfold: (id: String) -> Unit,
    nav: LibraryNavigator,
    edge: NavEdge?,
    onOpen: (id: String) -> Unit,
    drag: LibraryDragState?,
) {
    val motion = MaterialTheme.motionScheme
    nodes.forEach { node ->
        val id = node.folder.id
        key(id) {
            val selected = nav.marked == LibrarySection.NOTES && nav.folderId == id
            val isUnfolded = id in unfolded
            val mouth = remember { DropMouth() }
            NavItem(
                label = node.folder.name,
                selected = selected || drag?.isOver(id) == true,
                edge = edge,
                modifier = Modifier.folderDropTarget(drag, id, mouth),
                indent = 16.dp * node.depth.coerceAtMost(4),
                onClick = { onOpen(id) },
                trailing = if (node.children.isNotEmpty()) {
                    {
                        val turn = animateFloatAsState(if (isUnfolded) 90f else 0f, motion.fastSpatialSpec(), label = "chevron")
                        BnIconButton(
                            icon = R.drawable.ms_chevron_right,
                            label = stringResource(if (isUnfolded) R.string.library_nav_fold else R.string.library_nav_unfold),
                            onClick = { onUnfold(id) },
                            modifier = Modifier.graphicsLayer { rotationZ = turn.value },
                            size = 36.dp,
                            iconSize = 18.dp,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    null
                },
            ) {
                IconSlot(if (selected) R.drawable.ms_folder_fill else R.drawable.ms_folder, selected, Modifier.spot(mouth.picture))
            }
            Spacer(Modifier.height(4.dp))
            AnimatedVisibility(
                visible = isUnfolded && node.children.isNotEmpty(),
                enter = expandVertically(motion.fastSpatialSpec(), Alignment.Top) + fadeIn(motion.fastEffectsSpec()),
                exit = shrinkVertically(motion.fastSpatialSpec(), Alignment.Top) + fadeOut(motion.fastEffectsSpec()),
            ) {
                Column { FolderBranches(node.children, unfolded, onUnfold, nav, edge, onOpen, drag) }
            }
        }
    }
}

@Composable
private fun TagEntries(data: LibraryData, nav: LibraryNavigator, edge: NavEdge?, onManageTags: () -> Unit, onNavigated: () -> Unit) {
    if (data.tags.isEmpty()) return
    NavSectionLabel(stringResource(R.string.library_nav_tags)) {
        BnIconButton(R.drawable.ms_tune, stringResource(R.string.library_tags_manage), onManageTags, size = 36.dp, iconSize = 18.dp, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    data.tags.forEach { tag ->
        val selected = nav.marked == LibrarySection.NOTES && nav.filter.tagIds == setOf(tag.id)
        NavItem(
            label = tag.name,
            selected = selected,
            edge = edge,
            onClick = {
                nav.openTag(tag.id)
                onNavigated()
            },
        ) {
            Box(Modifier.size(22.dp), Alignment.Center) { ColorDot(BnPalette.tone(tag.colorIndex).accent) }
        }
        Spacer(Modifier.height(4.dp))
    }
}

@Composable
private fun NavSectionLabel(text: String, action: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, top = 12.dp, end = 6.dp).height(36.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        action()
    }
}

@Composable
private fun IconSlot(@DrawableRes icon: Int, selected: Boolean, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    BnIcon(icon, null, modifier.size(22.dp), if (selected) scheme.onSurface else scheme.onSurfaceVariant)
}

/** Space of the button that opens and closes the column. */
private val ToggleSize = 48.dp

/**
 * One destination: a 48dp pill, paper-white when selected. Collapsed it shows only [icon] plus a
 * tooltip: the pill ends at the [edge] of the column, and what it says is as good as gone by the
 * time the edge comes to it.
 */
@Composable
private fun NavItem(
    label: String,
    selected: Boolean,
    edge: NavEdge?,
    onClick: () -> Unit,
    expanded: Boolean = true,
    labels: State<Float>? = null,
    indent: Dp = 0.dp,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
    icon: @Composable () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    // Fades in and out as itself, not by way of transparent black.
    val pill = animateColorAsState(BnTheme.pane.let { if (selected) it else it.copy(alpha = 0f) }, MaterialTheme.motionScheme.fastEffectsSpec(), label = "pill")
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.End),
        tooltip = { PlainTooltip { Text(label) } },
        state = rememberTooltipState(),
        enableUserInput = !expanded,
    ) {
        Surface(
            onClick = onClick,
            selected = selected,
            shape = CircleShape,
            color = Color.Transparent,
            contentColor = if (selected) scheme.onSurface else scheme.onSurfaceVariant,
            modifier = modifier
                .endingAt(edge)
                .height(48.dp)
                .drawBehind { drawRoundRect(pill.value, cornerRadius = CornerRadius(size.height / 2f)) },
        ) {
            Row(
                Modifier.wholeWidth(edge).padding(start = 16.dp + indent, end = if (trailing != null) 6.dp else 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                icon()
                Spacer(Modifier.width(14.dp))
                Text(
                    label,
                    style = if (selected) MaterialTheme.typography.labelLargeEmphasized else MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).graphicsLayer { alpha = labels?.value ?: 1f },
                )
                if (trailing != null) trailing()
            }
        }
    }
}

/** As wide as the column is open; without an [edge] as wide as there is room. */
private fun Modifier.endingAt(edge: NavEdge?): Modifier = if (edge == null) {
    fillMaxWidth()
} else {
    layoutBy("endingAt", edge) { measurable, constraints ->
        val placeable = measurable.measure(constraints.copy(minWidth = edge.px, maxWidth = edge.px))
        layout(placeable.width, placeable.height) { placeable.place(0, 0) }
    }
}

/** As wide as in the open column, however much of it is to be seen. */
private fun Modifier.wholeWidth(edge: NavEdge?): Modifier = if (edge == null) {
    this
} else {
    layoutBy("wholeWidth") { measurable, constraints ->
        val width = NavExpandedWidth.roundToPx()
        val placeable = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
        layout(constraints.maxWidth, placeable.height) { placeable.placeRelative(0, 0) }
    }
}

/** Bottom navigation of compact windows: the two places; the rest lives in the drawer. */
@Composable
internal fun CompactNavBar(nav: LibraryNavigator, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    ShortNavigationBar(modifier = modifier, arrangement = ShortNavigationBarArrangement.Centered, containerColor = Color.Transparent, contentColor = scheme.onSurfaceVariant) {
        PrimarySections.forEach { section ->
            val selected = nav.place == section
            ShortNavigationBarItem(
                selected = selected,
                onClick = { if (nav.section == LibrarySection.NOTES && section == LibrarySection.NOTES) nav.openFolder(null) else nav.open(section) },
                icon = { BnIcon(section.icon(selected), null, Modifier.size(22.dp)) },
                label = { Text(stringResource(section.label), maxLines = 1) },
                colors = ShortNavigationBarItemDefaults.colors(
                    selectedIconColor = scheme.onSurface,
                    selectedTextColorTopIconPosition = scheme.onSurface,
                    selectedTextColorStartIconPosition = scheme.onSurface,
                    selectedIndicatorColor = BnTheme.pane,
                    unselectedIconColor = scheme.onSurfaceVariant,
                    unselectedTextColor = scheme.onSurfaceVariant,
                ),
            )
        }
    }
}
