package de.finnbusse.betternotes.feature.library.home

import de.finnbusse.betternotes.core.ui.components.DelayedLoading
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.core.ui.components.BnListGroup
import de.finnbusse.betternotes.core.ui.components.BnListRow
import de.finnbusse.betternotes.core.ui.components.BnSectionHeader
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.library.DayPart
import de.finnbusse.betternotes.feature.library.LibraryActions
import de.finnbusse.betternotes.feature.library.LibraryData
import de.finnbusse.betternotes.feature.library.LibraryLogic
import de.finnbusse.betternotes.feature.library.LibrarySection
import de.finnbusse.betternotes.feature.library.Overlay
import de.finnbusse.betternotes.feature.library.components.DocumentCard
import de.finnbusse.betternotes.feature.library.components.DocumentMenu
import de.finnbusse.betternotes.feature.library.components.DocumentRow
import de.finnbusse.betternotes.feature.library.components.LocalLibraryClock
import de.finnbusse.betternotes.feature.library.components.LocalNow
import de.finnbusse.betternotes.feature.library.components.LocalShellChrome
import de.finnbusse.betternotes.feature.library.components.PaneHeader
import de.finnbusse.betternotes.feature.library.goodnotes.GoodNotesImportRow
import de.finnbusse.betternotes.feature.library.sheets.rememberDocumentActionHandler
import java.time.Instant

/** Start: greeting, quick-create actions, the documents last worked on, favourites and folders. */
@Composable
fun HomeScreen(data: LibraryData, actions: LibraryActions, modifier: Modifier = Modifier) {
    val chrome = LocalShellChrome.current
    if (!data.loaded) {
        DelayedLoading(modifier.fillMaxSize())
        return
    }
    val settings by actions.vm.settings.collectAsStateWithLifecycle()
    val name = settings.displayName.trim()
    Column(modifier.fillMaxSize()) {
        if (chrome.openDrawer != null) PaneHeader(title = null) else Spacer(Modifier.height(28.dp))
        if (data.isEmpty) {
            FirstRun(name, actions, Modifier.weight(1f).fillMaxWidth())
        } else {
            Column(
                Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = chrome.contentPadding)
                    .padding(bottom = 32.dp),
            ) {
                Text(greeting(name), style = BnTheme.type.heroSerif, color = MaterialTheme.colorScheme.onSurface)
                Spacer(Modifier.height(6.dp))
                Text(
                    pluralStringResource(R.plurals.library_home_subline, data.documents.size, data.documents.size),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(20.dp))
                QuickCreate(actions)
                Spacer(Modifier.height(20.dp))
                GoodNotesImportRow(onOpen = actions.importGoodNotes, modifier = Modifier.padding(bottom = 20.dp))
                Recents(data, actions)
                Shelves(data, actions)
            }
        }
    }
}

@Composable
private fun greeting(name: String): String {
    val zone = LocalLibraryClock.current.zone
    val hour = Instant.ofEpochMilli(LocalNow.current).atZone(zone).hour
    val part = LibraryLogic.dayPart(hour)
    return if (name.isEmpty()) {
        stringResource(
            when (part) {
                DayPart.MORNING -> R.string.library_greeting_morning
                DayPart.DAY -> R.string.library_greeting_day
                DayPart.EVENING -> R.string.library_greeting_evening
                DayPart.NIGHT -> R.string.library_greeting_night
            },
        )
    } else {
        stringResource(
            when (part) {
                DayPart.MORNING -> R.string.library_greeting_morning_name
                DayPart.DAY -> R.string.library_greeting_day_name
                DayPart.EVENING -> R.string.library_greeting_evening_name
                DayPart.NIGHT -> R.string.library_greeting_night_name
            },
            name,
        )
    }
}

/** The one filled button of Start plus its two quiet siblings. */
@Composable
private fun QuickCreate(actions: LibraryActions, modifier: Modifier = Modifier, centered: Boolean = false) {
    FlowRow(
        modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp, if (centered) Alignment.CenterHorizontally else Alignment.Start),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Button(onClick = { actions.show(Overlay.NewNotebook(null)) }, shapes = ButtonDefaults.shapes()) {
            BnIcon(R.drawable.ms_add, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.library_new_notebook))
        }
        FilledTonalButton(onClick = { actions.show(Overlay.NewWhiteboard(null)) }, shapes = ButtonDefaults.shapes()) {
            Text(stringResource(R.string.type_whiteboard))
        }
        FilledTonalButton(onClick = { actions.importPdf(null) }, shapes = ButtonDefaults.shapes()) {
            Text(stringResource(R.string.library_import_pdf))
        }
    }
}

@Composable
private fun Recents(data: LibraryData, actions: LibraryActions) {
    val recents = remember(data.documents) {
        val opened = data.documents.filter { it.lastOpenedAt != null }.sortedByDescending { it.lastOpenedAt }
        // Nothing opened yet (fresh import, restored backup): fall back to the latest changes.
        (opened + data.documents.filter { it.lastOpenedAt == null }).take(12)
    }
    if (recents.isEmpty()) return
    val onAction = rememberDocumentActionHandler(actions)
    BnSectionHeader(
        stringResource(R.string.library_home_continue),
        action = { QuietLink(R.string.library_home_all) { actions.nav.openFolder(null) } },
    )
    Spacer(Modifier.height(4.dp))
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val gap = 12.dp
        val columns = ((maxWidth + gap) / (212.dp + gap)).toInt().coerceIn(2, 6)
        val rows = if (columns <= 2) 2 else 1
        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            recents.take(columns * rows).chunked(columns).forEach { line ->
                Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                    line.forEach { doc ->
                        DocumentCard(
                            doc = doc,
                            tags = data.tagsOf(doc.id),
                            onClick = { actions.openDocument(doc) },
                            modifier = Modifier.weight(1f),
                            menu = { expanded, dismiss -> DocumentMenu(doc, expanded, dismiss, { onAction(it, doc) }, selectable = false) },
                        )
                    }
                    repeat(columns - line.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
    Spacer(Modifier.height(20.dp))
}

/** Favourites and top-level folders as two quiet lists, side by side where there is room. */
@Composable
private fun Shelves(data: LibraryData, actions: LibraryActions) {
    val favorites = remember(data.documents) { data.documents.filter { it.favorite }.take(4) }
    val folders = remember(data.folders, data.documents) { LibraryLogic.buildFolderTree(data.folders, data.documents).take(4) }
    if (favorites.isEmpty() && folders.isEmpty()) return

    val favoriteList: @Composable (Modifier) -> Unit = { m ->
        Column(m) {
            BnSectionHeader(
                stringResource(R.string.library_nav_favorites),
                action = { QuietLink(R.string.library_home_all) { actions.nav.open(LibrarySection.FAVORITES) } },
            )
            Spacer(Modifier.height(4.dp))
            BnListGroup {
                favorites.forEach { doc ->
                    DocumentRow(doc = doc, tags = emptyList(), onClick = { actions.openDocument(doc) }, trailing = {})
                }
            }
        }
    }
    val folderList: @Composable (Modifier) -> Unit = { m ->
        Column(m) {
            BnSectionHeader(
                stringResource(R.string.library_nav_folders),
                action = { QuietLink(R.string.library_home_all) { actions.nav.openFolder(null) } },
            )
            Spacer(Modifier.height(4.dp))
            BnListGroup {
                folders.forEach { node ->
                    BnListRow(
                        headline = node.folder.name,
                        icon = R.drawable.ms_folder,
                        onClick = { actions.nav.openFolder(node.folder.id) },
                        trailing = {
                            Text(node.totalCount.toString(), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        },
                    )
                }
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth < 640.dp || favorites.isEmpty() || folders.isEmpty()) {
            Column(Modifier.widthIn(max = 720.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                if (favorites.isNotEmpty()) favoriteList(Modifier.fillMaxWidth())
                if (folders.isNotEmpty()) folderList(Modifier.fillMaxWidth())
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                favoriteList(Modifier.weight(1f))
                folderList(Modifier.weight(1f))
            }
        }
    }
}

/** Text link at the end of a section header; its label ends flush with the content edge. */
@Composable
private fun QuietLink(label: Int, onClick: () -> Unit) {
    TextButton(onClick = onClick, shapes = ButtonDefaults.shapes(), modifier = Modifier.offset(x = 12.dp)) {
        Text(stringResource(label), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Empty library: one serif line, one sentence, the three ways to begin. */
@Composable
private fun FirstRun(name: String, actions: LibraryActions, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Box(modifier.padding(horizontal = LocalShellChrome.current.contentPadding), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 520.dp).padding(bottom = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            BnIcon(R.drawable.ms_stylus_note, null, Modifier.size(36.dp), scheme.onSurface)
            Spacer(Modifier.height(20.dp))
            Text(
                if (name.isEmpty()) stringResource(R.string.library_welcome) else stringResource(R.string.library_welcome_name, name),
                style = BnTheme.type.heroSerif,
                color = scheme.onSurface,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(10.dp))
            Text(
                stringResource(R.string.library_welcome_text),
                style = MaterialTheme.typography.bodyLarge,
                color = scheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(28.dp))
            QuickCreate(actions, centered = true)
            Spacer(Modifier.height(12.dp))
            // Moving in from another app is the typical first step; this goes away with the first note.
            TextButton(onClick = actions.importGoodNotes, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.library_goodnotes_entry), color = scheme.onSurfaceVariant)
            }
            // After a reinstall the copies are still on the tablet, and the app may not see them by itself.
            TextButton(onClick = actions.bringBackNotebooks, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.copy_offer), color = scheme.onSurfaceVariant, textAlign = TextAlign.Center)
            }
            GoodNotesImportRow(onOpen = actions.importGoodNotes, modifier = Modifier.padding(top = 12.dp))
        }
    }
}
