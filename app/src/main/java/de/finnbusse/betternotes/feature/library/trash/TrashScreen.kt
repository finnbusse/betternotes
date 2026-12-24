package de.finnbusse.betternotes.feature.library.trash

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.ui.StepContent
import de.finnbusse.betternotes.core.ui.components.BnIconButton
import de.finnbusse.betternotes.core.ui.components.BnSectionHeader
import de.finnbusse.betternotes.core.ui.components.DelayedLoading
import de.finnbusse.betternotes.core.ui.components.EmptyState
import de.finnbusse.betternotes.core.ui.moving
import de.finnbusse.betternotes.feature.library.LibraryActions
import de.finnbusse.betternotes.feature.library.LibraryData
import de.finnbusse.betternotes.feature.library.LibraryLogic
import de.finnbusse.betternotes.feature.library.Overlay
import de.finnbusse.betternotes.feature.library.components.DocumentRow
import de.finnbusse.betternotes.feature.library.components.LibraryMenu
import de.finnbusse.betternotes.feature.library.components.LibraryMenuItem
import de.finnbusse.betternotes.feature.library.components.LocalNow
import de.finnbusse.betternotes.feature.library.components.LocalShellChrome
import de.finnbusse.betternotes.feature.library.components.PaneHeader
import de.finnbusse.betternotes.feature.library.components.overhanging
import de.finnbusse.betternotes.feature.library.components.relativeTime
import de.finnbusse.betternotes.feature.library.components.toPaneEnd
import de.finnbusse.betternotes.feature.library.components.withLinesThatStay

/**
 * Papierkorb: deleted documents with the time they have left, restore and delete-for-good per
 * row, single pages and recordings grouped by their notebook ([DeletedGroupCard]), and "empty
 * trash". Says plainly how long things are kept.
 */
@Composable
fun TrashScreen(data: LibraryData, actions: LibraryActions, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme
    val deleted = remember(data.deleted, data.documents, data.trash) {
        Deleted(data.trash, deletedGroups(data.deleted, (data.documents + data.trash).associate { it.id to it.title }))
    }
    Column(modifier.fillMaxSize()) {
        PaneHeader(
            title = stringResource(R.string.library_nav_trash),
            actions = {
                AnimatedVisibility(
                    !deleted.isEmpty,
                    Modifier.offset(x = 12.dp),
                    enter = fadeIn(motion.defaultEffectsSpec()),
                    exit = fadeOut(motion.fastEffectsSpec()),
                ) {
                    TextButton(onClick = { actions.show(Overlay.EmptyTrash) }, shapes = ButtonDefaults.shapes()) {
                        Text(stringResource(R.string.library_trash_empty_action), color = scheme.onSurfaceVariant)
                    }
                }
            },
        )
        if (!data.loaded) {
            DelayedLoading(Modifier.fillMaxSize())
            return@Column
        }
        // The last one that goes takes the list with it.
        StepContent(deleted, contentKey = { it.isEmpty }) { shown ->
            if (shown.isEmpty) {
                Box(Modifier.toPaneEnd(LocalShellChrome.current).fillMaxSize().padding(bottom = 64.dp), contentAlignment = Alignment.Center) {
                    EmptyState(
                        icon = R.drawable.ms_delete,
                        title = stringResource(R.string.library_trash_none_title),
                        message = stringResource(R.string.library_trash_retention, LibraryLogic.TRASH_RETENTION_DAYS),
                    )
                }
            } else {
                DeletedList(shown, actions)
            }
        }
    }
}

@Immutable
private data class Deleted(val documents: List<DocumentEntity>, val groups: List<DeletedGroup>) {
    val isEmpty: Boolean get() = documents.isEmpty() && groups.isEmpty()
}

@Composable
private fun DeletedList(deleted: Deleted, actions: LibraryActions) {
    val chrome = LocalShellChrome.current
    val now = LocalNow.current
    val (documents, groups) = deleted
    LazyColumn(
        Modifier.fillMaxSize().overhanging(chrome),
        contentPadding = PaddingValues(start = chrome.contentPadding, end = chrome.contentPadding + chrome.overhang, top = 4.dp, bottom = 32.dp),
    ) {
        item(key = "retention") {
            Text(
                stringResource(R.string.library_trash_retention, LibraryLogic.TRASH_RETENTION_DAYS),
                // Where one line is not enough, each of its sentences gets one.
                style = MaterialTheme.typography.bodyMedium.copy(lineBreak = LineBreak.Heading),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.withLinesThatStay(chrome, RowWidth).padding(bottom = 16.dp),
            )
        }
        itemsIndexed(documents, key = { _, doc -> doc.id }) { index, doc ->
            val trashedAt = doc.trashedAt ?: now
            val age = actions.vm.trashAge(trashedAt, now)
            val daysLeft = LibraryLogic.trashDaysLeft(now - age, now)
            // Always relative ("3 days ago"), so it reads naturally next to the days that are left.
            val deletedDays = (age / 86_400_000L).toInt()
            val meta = stringResource(
                R.string.library_trash_meta,
                if (deletedDays >= 2) pluralStringResource(R.plurals.library_time_days, deletedDays, deletedDays) else relativeTime(trashedAt),
                pluralStringResource(R.plurals.library_trash_days_left, daysLeft, daysLeft),
            )
            val shape = when {
                documents.size == 1 -> RoundedCornerShape(20.dp)
                index == 0 -> RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomStart = 6.dp, bottomEnd = 6.dp)
                index == documents.lastIndex -> RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp, bottomStart = 20.dp, bottomEnd = 20.dp)
                else -> RoundedCornerShape(6.dp)
            }
            DocumentRow(
                doc = doc,
                tags = emptyList(),
                onClick = {},
                modifier = moving().toPaneEnd(chrome, RowWidth).padding(bottom = 2.dp).clip(shape),
                meta = meta,
                clickOpensMenu = true,
                menu = { expanded, dismiss ->
                    LibraryMenu(expanded, dismiss) {
                        LibraryMenuItem(
                            stringResource(R.string.library_trash_restore),
                            R.drawable.ms_restore_from_trash,
                            onClick = {
                                dismiss()
                                actions.vm.restore(listOf(doc.id))
                            },
                        )
                        LibraryMenuItem(
                            stringResource(R.string.library_delete_forever),
                            R.drawable.ms_delete_forever,
                            onClick = {
                                dismiss()
                                actions.show(Overlay.DeleteForever(setOf(doc.id)))
                            },
                            destructive = true,
                        )
                    }
                },
                trailing = {
                    BnIconButton(
                        R.drawable.ms_restore_from_trash,
                        stringResource(R.string.library_trash_restore),
                        { actions.vm.restore(listOf(doc.id)) },
                    )
                },
            )
        }
        if (groups.isNotEmpty() && documents.isNotEmpty()) {
            item(key = "items") {
                BnSectionHeader(stringResource(R.string.trash_items_header), moving().toPaneEnd(chrome, RowWidth).padding(top = 24.dp, bottom = 8.dp))
            }
        }
        items(groups, key = { "items_" + it.docId }) { group ->
            DeletedGroupCard(
                group = group,
                daysLeft = { LibraryLogic.trashDaysLeft(now - actions.vm.trashAge(it.deletedAt, now), now) },
                onRestore = actions.vm::restoreItems,
                onDelete = { actions.show(Overlay.DeleteItems(it)) },
                modifier = moving().toPaneEnd(chrome, RowWidth).padding(bottom = 12.dp),
            )
        }
    }
}

/** As wide as the settings: a name and what can be done with it stay together on a tablet. */
private val RowWidth = 720.dp
