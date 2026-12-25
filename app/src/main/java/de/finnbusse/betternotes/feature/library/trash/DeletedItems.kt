package de.finnbusse.betternotes.feature.library.trash

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.data.TrashItem
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.ui.PageFileThumbnail
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.core.ui.components.BnIconButton
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.audio.formatClock
import de.finnbusse.betternotes.feature.library.components.LibraryMenu
import de.finnbusse.betternotes.feature.library.components.LibraryMenuItem
import de.finnbusse.betternotes.feature.library.components.typeIcon

/** What was deleted out of one notebook, pages in their old order. */
internal data class DeletedGroup(val docId: String, val title: String, val icon: Int, val pages: List<TrashItem>, val recordings: List<TrashItem>) {
    val items: List<TrashItem> get() = pages + recordings
}

/** [items] by notebook; the notebook something was deleted from last comes first. [titles] are those of today. */
internal fun deletedGroups(items: List<TrashItem>, titles: Map<String, String>): List<DeletedGroup> = items.groupBy { it.docId }.map { (docId, group) ->
    val newest = group.maxBy { it.deletedAt }
    DeletedGroup(
        docId = docId,
        title = titles[docId] ?: newest.record.document.title,
        icon = typeIcon(newest.record.document.type),
        pages = group.filter { it.page != null }.sortedWith(compareBy({ it.page!!.position }, { it.deletedAt })),
        recordings = group.filter { it.recording != null }.sortedBy { it.recording!!.startedAt },
    )
}

@Composable
internal fun deleteItemsTitle(items: List<TrashItem>): String {
    val pages = items.count { it.page != null }
    items.singleOrNull()?.let { item ->
        item.page?.let { return stringResource(R.string.library_delete_page_title, it.position + 1) }
        item.recording?.let { return pluralStringResource(R.plurals.library_delete_forever_title, 1, 1, it.title) }
    }
    return when (pages) {
        items.size -> pluralStringResource(R.plurals.trash_delete_pages_title, pages, pages)
        0 -> pluralStringResource(R.plurals.trash_delete_recordings_title, items.size, items.size)
        else -> stringResource(R.string.trash_delete_items_title, items.first().record.document.title)
    }
}

/**
 * The pages and recordings deleted out of one notebook: its name, which opens what can be done with
 * all of them, the pages as small sheets of paper, the recordings as rows.
 */
@Composable
internal fun DeletedGroupCard(
    group: DeletedGroup,
    /** Whole days until an item is deleted for good. */
    daysLeft: (TrashItem) -> Int,
    onRestore: (List<TrashItem>) -> Unit,
    onDelete: (List<TrashItem>) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    Column(modifier.clip(RoundedCornerShape(20.dp)).background(BnTheme.card).padding(bottom = if (group.recordings.isEmpty()) 16.dp else 8.dp)) {
        var menu by remember { mutableStateOf(false) }
        Box {
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(if (menu) BnTheme.cardSelected else BnTheme.card)
                    .clickable { menu = true }
                    .heightIn(min = 64.dp)
                    .padding(start = 16.dp, end = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BnIcon(group.icon, null, Modifier.size(22.dp), scheme.onSurfaceVariant)
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(group.title, style = MaterialTheme.typography.titleSmall, color = scheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(groupMeta(group), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.width(8.dp))
                BnIconButton(R.drawable.ms_restore_from_trash, stringResource(R.string.trash_restore_all), { onRestore(group.items) })
            }
            RestoreOrDelete(menu, { menu = false }, R.string.trash_restore_all, R.string.trash_delete_all, { onRestore(group.items) }, { onDelete(group.items) })
        }
        if (group.pages.isNotEmpty()) {
            FlowRow(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                group.pages.forEach { item -> DeletedPage(item, item.page!!, daysLeft(item), onRestore, onDelete) }
            }
        }
        group.recordings.forEach { item -> DeletedRecording(item, daysLeft(item), onRestore, onDelete) }
    }
}

@Composable
private fun groupMeta(group: DeletedGroup): String = buildList {
    if (group.pages.isNotEmpty()) add(pluralStringResource(R.plurals.trash_pages, group.pages.size, group.pages.size))
    if (group.recordings.isNotEmpty()) add(pluralStringResource(R.plurals.trash_recordings, group.recordings.size, group.recordings.size))
}.joinToString(" · ")

@Composable
private fun DeletedPage(item: TrashItem, page: PageEntity, daysLeft: Int, onRestore: (List<TrashItem>) -> Unit, onDelete: (List<TrashItem>) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    var menu by remember { mutableStateOf(false) }
    val aspect = if (page.isInfinite) 4f / 3f else (page.width / page.height).coerceIn(0.5f, 2f)
    val shape = RoundedCornerShape(12.dp)
    val shadow = Color.Black.copy(alpha = 0.08f)
    val number = stringResource(R.string.trash_page_number, page.position + 1)
    // Three sheets side by side on a phone.
    val narrow = LocalWindowInfo.current.containerSize.width < with(LocalDensity.current) { 600.dp.roundToPx() }
    Box {
        Column(
            Modifier
                .clip(RoundedCornerShape(16.dp))
                .background(if (menu) BnTheme.cardSelected else BnTheme.card)
                .clickable(onClickLabel = number) { menu = true }
                .padding(8.dp)
                .width(if (narrow) 92.dp else 112.dp),
        ) {
            Box(Modifier.fillMaxWidth().aspectRatio(0.74f), Alignment.Center) {
                PageFileThumbnail(
                    key = "${item.id}_${item.deletedAt}",
                    page = page,
                    files = item.pageFiles,
                    modifier = Modifier.aspectRatio(aspect).shadow(1.dp, shape, ambientColor = shadow, spotColor = shadow).clip(shape),
                    widthPx = 360,
                )
            }
            Text(
                number,
                style = MaterialTheme.typography.labelLarge,
                color = scheme.onSurface,
                maxLines = 1,
                modifier = Modifier.padding(start = 2.dp, top = 8.dp),
            )
            Text(
                pluralStringResource(R.plurals.library_trash_days_left, daysLeft, daysLeft),
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                modifier = Modifier.padding(start = 2.dp),
            )
        }
        RestoreOrDelete(menu, { menu = false }, onRestore = { onRestore(listOf(item)) }, onDelete = { onDelete(listOf(item)) })
    }
}

@Composable
private fun DeletedRecording(item: TrashItem, daysLeft: Int, onRestore: (List<TrashItem>) -> Unit, onDelete: (List<TrashItem>) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val recording = item.recording ?: return
    var menu by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier
                .fillMaxWidth()
                .background(if (menu) BnTheme.cardSelected else BnTheme.card)
                .clickable { menu = true }
                .heightIn(min = 56.dp)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BnIcon(R.drawable.ms_graphic_eq, null, Modifier.size(22.dp), scheme.onSurfaceVariant)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(recording.title, style = MaterialTheme.typography.titleSmall, color = scheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    formatClock(recording.durationMs) + " · " + pluralStringResource(R.plurals.library_trash_days_left, daysLeft, daysLeft),
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
        RestoreOrDelete(menu, { menu = false }, onRestore = { onRestore(listOf(item)) }, onDelete = { onDelete(listOf(item)) })
    }
}

/** What can be done with something in the bin. */
@Composable
internal fun RestoreOrDelete(
    open: Boolean,
    onDismiss: () -> Unit,
    @StringRes restore: Int = R.string.library_trash_restore,
    @StringRes delete: Int = R.string.library_delete_forever,
    onRestore: () -> Unit,
    onDelete: () -> Unit,
) {
    LibraryMenu(open, onDismiss) {
        LibraryMenuItem(
            stringResource(restore),
            R.drawable.ms_restore_from_trash,
            onClick = {
                onDismiss()
                onRestore()
            },
        )
        LibraryMenuItem(
            stringResource(delete),
            R.drawable.ms_delete_forever,
            onClick = {
                onDismiss()
                onDelete()
            },
            destructive = true,
        )
    }
}
