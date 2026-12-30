package de.finnbusse.betternotes.feature.library.components

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.data.db.TagEntity
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.LibrarySort
import de.finnbusse.betternotes.core.model.StartSort
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.core.ui.components.BnListGroup
import de.finnbusse.betternotes.core.ui.theme.BnPalette
import de.finnbusse.betternotes.feature.editor.chrome.AdjustPage
import de.finnbusse.betternotes.feature.editor.chrome.AdjustRow
import de.finnbusse.betternotes.feature.editor.chrome.AdjustSteps
import de.finnbusse.betternotes.feature.library.DocumentFilter
import kotlin.math.roundToInt

// ---------------------------------------------------------------------------------------------
// The menu of a list
// ---------------------------------------------------------------------------------------------

/** What is set once in a while about a list, each on a page behind its menu. */
enum class OptionsPage(@StringRes val title: Int, @DrawableRes val icon: Int) {
    FILTER(R.string.library_filter, R.drawable.ms_filter_list),
    SORT(R.string.library_sort, R.drawable.ms_sort),
    FOLDER(R.string.library_field_folder, R.drawable.ms_folder),
}

/**
 * The options of a list of notebooks, anchored to what surrounds them like every [LibraryPopover]: the [front], and the
 * [page]s it opens in the same window. It always begins in front, stays under its button and never gets higher than the
 * window has room there.
 */
@Composable
fun OptionsMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    page: @Composable ColumnScope.(OptionsPage) -> Unit,
    front: @Composable ColumnScope.(open: (OptionsPage) -> Unit) -> Unit,
) {
    var foot by remember { mutableIntStateOf(0) }
    Spacer(Modifier.onGloballyPositioned { foot = it.parentLayoutCoordinates?.boundsInWindow()?.bottom?.roundToInt() ?: 0 })
    val room = roomBelow(foot)
    LibraryPopover(expanded, onDismiss) {
        var open by remember { mutableStateOf<OptionsPage?>(null) }
        // Opened again before it was gone, it is still here.
        LaunchedEffect(expanded) { if (expanded) open = null }
        AdjustSteps(open, onBack = { open = null }) { shown ->
            if (shown == null) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { front { open = it } }
            } else {
                AdjustPage(stringResource(shown.title), { open = null }, Modifier.heightIn(max = room)) { page(shown) }
            }
        }
    }
}

/** The row that leads to [page] and says in small what applies [now]. */
@Composable
fun OptionsRow(page: OptionsPage, now: String, open: (OptionsPage) -> Unit) = AdjustRow(stringResource(page.title), now, { open(page) }, icon = page.icon)

/**
 * How high a page of a menu can be whose button ends at [foot] (px of the window). A popup compares that place with the
 * height between the bars, so both of them count.
 */
@Composable
private fun roomBelow(foot: Int): Dp {
    val density = LocalDensity.current
    val bars = WindowInsets.safeDrawing
    val window = LocalWindowInfo.current.containerSize.height
    return with(density) { (window - bars.getTop(density) - bars.getBottom(density) - foot).toDp() - MenuGap - MenuFoot - MenuPadding * 2 }
        .coerceAtLeast(PageLeast)
}

/** What a [LibraryPopover] keeps free: under its button, at the lower edge of the window (Material's own measure) and above and below its content. */
private val MenuGap = 4.dp
private val MenuFoot = 48.dp
private val MenuPadding = 8.dp

/** The name of a page and two of its rows; with less room the menu lies over its button. */
private val PageLeast = 152.dp

/**
 * What a list can be narrowed to: one kind of notebook, and with [onManageTags] any number of [tags] as well. A choice
 * works like every other one in these menus; what is chosen has the tick, and chosen again it goes.
 */
@Composable
fun FilterOptions(
    filter: DocumentFilter,
    onFilter: (DocumentFilter) -> Unit,
    tags: List<TagEntity> = emptyList(),
    onManageTags: (() -> Unit)? = null,
) {
    val haptics = rememberHaptics()
    val choose = { value: DocumentFilter ->
        haptics.tick()
        onFilter(value)
    }
    BnListGroup {
        DocumentType.entries.forEach { type ->
            val on = filter.type == type
            LibraryMenuToggle(stringResource(filterLabel(type)), on, { choose(filter.copy(type = if (on) null else type)) }) {
                BnIcon(typeIcon(type), null, Modifier.size(22.dp), MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    if (onManageTags == null) return
    if (tags.isNotEmpty()) BnListGroup {
        tags.forEach { tag ->
            val on = tag.id in filter.tagIds
            LibraryMenuToggle(tag.name, on, { choose(filter.copy(tagIds = if (on) filter.tagIds - tag.id else filter.tagIds + tag.id)) }) {
                ColorDot(BnPalette.tone(tag.colorIndex).accent)
            }
        }
    }
    BnListGroup { LibraryMenuItem(stringResource(R.string.library_tags_manage), if (tags.isEmpty()) R.drawable.ms_new_label else R.drawable.ms_label, onManageTags) }
}

/** The [orders] a list can have, and the one it has. */
@Composable
fun <T> SortOptions(orders: List<T>, order: T, label: (T) -> Int, onOrder: (T) -> Unit) {
    val haptics = rememberHaptics()
    BnListGroup {
        orders.forEach { value ->
            LibraryMenuChoice(stringResource(label(value)), value == order) {
                haptics.tick()
                onOrder(value)
            }
        }
    }
}

@StringRes
fun sortLabel(sort: LibrarySort): Int = when (sort) {
    LibrarySort.MODIFIED -> R.string.library_sort_modified
    LibrarySort.CREATED -> R.string.library_sort_created
    LibrarySort.TITLE -> R.string.library_sort_title
}

@StringRes
fun sortLabel(sort: StartSort): Int = when (sort) {
    StartSort.OPENED -> R.string.library_sort_opened
    StartSort.TITLE -> R.string.library_sort_title
}

// ---------------------------------------------------------------------------------------------
// What a list is narrowed to
// ---------------------------------------------------------------------------------------------

/** One thing a list is narrowed to, and what is left of the filter without it. */
private data class Narrowed(val key: Any, val label: String, val dot: Color?, val without: DocumentFilter)

@Composable
private fun DocumentFilter.parts(tags: List<TagEntity>): List<Narrowed> = buildList {
    type?.let { add(Narrowed(it, stringResource(filterLabel(it)), null, copy(type = null))) }
    for (tag in tags) if (tag.id in tagIds) add(Narrowed(tag.id, tag.name, BnPalette.tone(tag.colorIndex).accent, copy(tagIds = tagIds - tag.id)))
}

/** The names of what this filter narrows a list to; null when it shows everything. */
@Composable
fun DocumentFilter.inWords(tags: List<TagEntity> = emptyList()): String? = parts(tags).joinToString { it.label }.ifEmpty { null }

/**
 * Every part of the [filter] of the list below as a chip that takes it away again. Never a silent filter: it would look
 * as if notebooks had gone. All of them are seen; what has no room goes on in the next line.
 */
@Composable
fun FilterChips(filter: DocumentFilter, onFilter: (DocumentFilter) -> Unit, modifier: Modifier = Modifier, tags: List<TagEntity> = emptyList()) {
    val motion = MaterialTheme.motionScheme
    val haptics = rememberHaptics()
    val chips = remember { ShortListRows<Narrowed>() }.follow(filter.parts(tags)) { it.key }
    FlowRow(modifier) {
        for (shown in chips) key(shown.key) {
            AnimatedVisibility(
                shown.visible,
                enter = expandHorizontally(motion.slowEffectsSpec()) + fadeIn(motion.defaultEffectsSpec()),
                exit = shrinkHorizontally(motion.slowEffectsSpec()) + fadeOut(motion.fastEffectsSpec()),
            ) {
                FilterChip(shown.item, Modifier.padding(end = 8.dp)) {
                    haptics.tick()
                    onFilter(shown.item.without)
                }
            }
        }
    }
}

@Composable
private fun FilterChip(part: Narrowed, modifier: Modifier, onRemove: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val remove = stringResource(R.string.library_filter_remove)
    AssistChip(
        onClick = onRemove,
        label = { Text(part.label, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        modifier = modifier.semantics { onClick(remove, null) },
        leadingIcon = if (part.dot != null) ({ ColorDot(part.dot, Modifier.padding(start = 4.dp)) }) else null,
        trailingIcon = { BnIcon(R.drawable.ms_close, null, Modifier.size(18.dp)) },
        shape = CircleShape,
        border = null,
        colors = AssistChipDefaults.assistChipColors(
            containerColor = scheme.primary,
            labelColor = scheme.onPrimary,
            leadingIconContentColor = scheme.onPrimary,
            trailingIconContentColor = scheme.onPrimary,
        ),
    )
}
