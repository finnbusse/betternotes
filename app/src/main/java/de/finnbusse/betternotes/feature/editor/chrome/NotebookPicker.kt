package de.finnbusse.betternotes.feature.editor.chrome

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.data.db.FolderEntity
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.ui.DocumentThumbnail
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.core.ui.components.BnTextField
import de.finnbusse.betternotes.core.ui.components.DelayedLoading
import de.finnbusse.betternotes.core.ui.components.EmptyState
import de.finnbusse.betternotes.core.ui.moving
import de.finnbusse.betternotes.core.ui.theme.BnTheme

/** One row of the notebook picker. */
internal sealed interface PickerEntry {
    val key: String

    /** Quiet title above a group of rows: recently opened (or the open [tabs]), or the library. */
    data class Section(val recent: Boolean, val tabs: Boolean = false) : PickerEntry {
        override val key get() = "section-$recent-$tabs"
    }

    /** Leaves [folder] for its parent. */
    data class Up(val folder: FolderEntity) : PickerEntry {
        override val key get() = "up-${folder.id}"
    }

    /** A folder holding [count] possible targets (in it or below it). */
    data class Folder(val folder: FolderEntity, val count: Int) : PickerEntry {
        override val key get() = "folder-${folder.id}"
    }

    /** A notebook pages can go to; [folderName] is shown where the folder is not obvious. */
    data class Notebook(val document: DocumentEntity, val folderName: String?, val recent: Boolean = false) : PickerEntry {
        override val key get() = (if (recent) "recent-" else "doc-") + document.id
    }
}

/** Documents that can take pages: paged (or any with [whiteboards]), not in the trash, not [excludeDocId]. */
internal fun pageTargets(documents: List<DocumentEntity>, excludeDocId: String, whiteboards: Boolean = false): List<DocumentEntity> =
    documents.filter { it.trashedAt == null && (whiteboards || it.type != DocumentType.WHITEBOARD) && it.id != excludeDocId }

/**
 * The rows of the notebook picker. With a [query]: every matching notebook, those whose title or one
 * of its words begins with it before those that only contain it, and recently opened first.
 * At the library root: the recently opened notebooks, then the folders and notebooks of the root.
 * Inside [folderId]: a way up, its sub folders and notebooks. Folders without targets are left out.
 * With [openTabs] (document ids in tab order) the open tabs take the place of the recent ones;
 * [whiteboards] lists whiteboards too (for showing a document, not for taking pages).
 */
internal fun notebookPickerEntries(
    documents: List<DocumentEntity>,
    folders: List<FolderEntity>,
    excludeDocId: String,
    query: String,
    folderId: String?,
    recentLimit: Int = 4,
    openTabs: List<String> = emptyList(),
    whiteboards: Boolean = false,
): List<PickerEntry> {
    val targets = pageTargets(documents, excludeDocId, whiteboards)
    val byId = folders.associateBy { it.id }
    val recency = compareByDescending<DocumentEntity> { it.lastOpenedAt ?: 0L }.thenByDescending { it.modifiedAt }
    val needle = query.trim()
    if (needle.isNotEmpty()) {
        return targets.filter { it.title.contains(needle, ignoreCase = true) }
            .sortedWith(compareBy<DocumentEntity> { whereFound(it.title, needle) }.then(recency))
            .map { PickerEntry.Notebook(it, it.folderId?.let { id -> byId[id]?.name }) }
    }
    // Number of targets per folder, counted up the chain of parents.
    val counts = HashMap<String, Int>()
    for (doc in targets) {
        var id = doc.folderId
        var guard = 0
        while (id != null && guard++ < 64) {
            counts[id] = (counts[id] ?: 0) + 1
            id = byId[id]?.parentId
        }
    }
    val result = mutableListOf<PickerEntry>()
    val here = folderId?.let { byId[it] }
    if (here != null) {
        result += PickerEntry.Up(here)
    } else {
        val byDoc = targets.associateBy { it.id }
        val tabs = openTabs.mapNotNull { byDoc[it] }
        val recents = tabs.ifEmpty { targets.filter { it.lastOpenedAt != null }.sortedWith(recency).take(recentLimit) }
        if (recents.isNotEmpty()) {
            result += PickerEntry.Section(recent = true, tabs = tabs.isNotEmpty())
            recents.forEach { result += PickerEntry.Notebook(it, it.folderId?.let { id -> byId[id]?.name }, recent = true) }
            result += PickerEntry.Section(recent = false)
        }
    }
    val parent = here?.id
    folders.filter { it.parentId == parent && (counts[it.id] ?: 0) > 0 }
        .sortedBy { it.name.lowercase() }
        .forEach { result += PickerEntry.Folder(it, counts.getValue(it.id)) }
    targets.filter { it.folderId == parent }
        .sortedBy { it.title.lowercase() }
        .forEach { result += PickerEntry.Notebook(it, null) }
    return result
}

/** 0: [title] begins with [needle], 1: a later word of it does, 2: it stands somewhere within a word. */
private fun whereFound(title: String, needle: String): Int {
    val text = title.trimStart()
    var at = text.indexOf(needle, ignoreCase = true)
    if (at == 0) return 0
    while (at > 0) {
        if (!text[at - 1].isLetterOrDigit()) return 1
        at = text.indexOf(needle, at + 1, ignoreCase = true)
    }
    return 2
}

/** Corners of a row: large at both ends of its group, small between rows (a section title begins a group). */
internal fun pickerRowShape(entries: List<PickerEntry>, index: Int): RoundedCornerShape {
    val top = if (index == 0 || entries[index - 1] is PickerEntry.Section) 20.dp else 6.dp
    val bottom = if (index == entries.lastIndex || entries[index + 1] is PickerEntry.Section) 20.dp else 6.dp
    return RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom)
}

/** Compact dialog for choosing the notebook pages are moved or copied to. */
@Composable
internal fun NotebookPickerDialog(
    count: Int,
    move: Boolean,
    excludeDocId: String,
    onDismiss: () -> Unit,
    onPick: (DocumentEntity) -> Unit,
    title: String? = null,
    openTabs: List<String> = emptyList(),
    whiteboards: Boolean = false,
) {
    val library = LocalAppContainer.current.library
    val documents by remember(library) { library.observeDocuments() }.collectAsStateWithLifecycle(initialValue = null)
    val folders by remember(library) { library.observeFolders() }.collectAsStateWithLifecycle(initialValue = null)
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        NotebookPicker(count, move, documents, folders.orEmpty(), excludeDocId, onDismiss, onPick, title = title, openTabs = openTabs, whiteboards = whiteboards)
    }
}

@Composable
internal fun NotebookPicker(
    count: Int,
    move: Boolean,
    documents: List<DocumentEntity>?,
    folders: List<FolderEntity>,
    excludeDocId: String,
    onDismiss: () -> Unit,
    onPick: (DocumentEntity) -> Unit,
    modifier: Modifier = Modifier,
    title: String? = null,
    openTabs: List<String> = emptyList(),
    whiteboards: Boolean = false,
) {
    Surface(
        modifier = modifier.padding(24.dp).widthIn(max = 440.dp).fillMaxWidth().heightIn(max = 600.dp),
        shape = ChromeDefaults.PopoverShape,
        color = BnTheme.pane,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(Modifier.padding(top = 20.dp)) {
            SheetHeader(
                title ?: pluralStringResource(if (move) R.plurals.editor_pages_move_title else R.plurals.editor_pages_copy_title, count, count),
                foot = 0.dp,
            )
            NotebookList(documents, folders, excludeDocId, onPick, Modifier.weight(1f, fill = false), openTabs = openTabs, whiteboards = whiteboards)
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.action_cancel)) }
            }
        }
    }
}

/**
 * The notebooks of the library with its folders, and a field to search them, [inset] from both sides:
 * the body of [NotebookPicker], also where there is no dialog around it. The list keeps the largest
 * height it has had: the field stands still under the fingers that type into it.
 */
@Composable
internal fun NotebookList(
    documents: List<DocumentEntity>?,
    folders: List<FolderEntity>,
    excludeDocId: String,
    onPick: (DocumentEntity) -> Unit,
    modifier: Modifier = Modifier,
    openTabs: List<String> = emptyList(),
    whiteboards: Boolean = false,
    recentLimit: Int = 4,
    inset: Dp = 24.dp,
    contentPadding: PaddingValues = PaddingValues(vertical = 4.dp),
) {
    var query by remember { mutableStateOf(TextFieldValue("")) }
    var folderId by remember { mutableStateOf<String?>(null) }
    Column(modifier) {
        BnTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.padding(horizontal = inset, vertical = 8.dp),
            placeholder = stringResource(R.string.editor_pages_picker_search),
        )
        val entries = remember(documents, folders, excludeDocId, query.text, folderId, openTabs, whiteboards) {
            documents?.let { notebookPickerEntries(it, folders, excludeDocId, query.text, folderId, recentLimit, openTabs, whiteboards) }
        }
        val height = remember { TallestSoFar() }
        val list = rememberLazyListState()
        Box(Modifier.weight(1f, fill = false).atLeast(height).fadesBelow(list)) {
            when {
                entries == null -> DelayedLoading(Modifier.fillMaxWidth().heightIn(min = 160.dp))
                entries.isEmpty() -> Box(Modifier.align(Alignment.Center).fillMaxWidth().padding(vertical = 24.dp), Alignment.Center) {
                    if (query.text.isBlank()) {
                        EmptyState(
                            icon = R.drawable.ms_docs,
                            title = stringResource(R.string.editor_pages_picker_empty_title),
                            message = stringResource(R.string.editor_pages_picker_empty_message),
                            titleStyle = MaterialTheme.typography.titleMediumEmphasized,
                        )
                    } else {
                        Text(
                            stringResource(R.string.editor_pages_picker_no_match),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                // the same inset as the search field and the section headers
                else -> LazyColumn(
                    state = list,
                    modifier = Modifier.padding(horizontal = inset),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    contentPadding = contentPadding,
                ) {
                    itemsIndexed(entries, key = { _, it -> it.key }) { index, entry ->
                        val shape = pickerRowShape(entries, index)
                        when (entry) {
                            is PickerEntry.Section -> Text(
                                stringResource(
                                    when {
                                        entry.tabs -> R.string.editor_pages_picker_tabs
                                        entry.recent -> R.string.editor_pages_picker_recent
                                        else -> R.string.editor_pages_picker_library
                                    },
                                ),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = moving().padding(top = 10.dp, bottom = 6.dp),
                            )
                            is PickerEntry.Up -> PickerRow(
                                shape = shape,
                                headline = entry.folder.name,
                                supporting = null,
                                onClick = { folderId = entry.folder.parentId },
                                modifier = moving(),
                            ) { BnIcon(R.drawable.ms_arrow_back, stringResource(R.string.action_back), Modifier.size(22.dp)) }
                            is PickerEntry.Folder -> PickerRow(
                                shape = shape,
                                headline = entry.folder.name,
                                supporting = pluralStringResource(R.plurals.editor_pages_picker_notebooks, entry.count, entry.count),
                                onClick = { folderId = entry.folder.id },
                                modifier = moving(),
                            ) { BnIcon(R.drawable.ms_folder, null, Modifier.size(22.dp), MaterialTheme.colorScheme.onSurfaceVariant) }
                            is PickerEntry.Notebook -> {
                                val doc = entry.document
                                val pages = if (doc.type == DocumentType.WHITEBOARD) stringResource(R.string.type_whiteboard) else pluralStringResource(R.plurals.page_count, doc.pageCount, doc.pageCount)
                                PickerRow(
                                    shape = shape,
                                    headline = doc.title.ifBlank { stringResource(R.string.editor_untitled) },
                                    supporting = entry.folderName?.let { "$it · $pages" } ?: pages,
                                    onClick = { onPick(doc) },
                                    modifier = moving(),
                                ) { NotebookThumbnail(doc) }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** The largest height something has had, see [atLeast]. */
private class TallestSoFar {
    var px = 0
}

/** As high as the content, but never lower than it was before while there is room for that. */
private fun Modifier.atLeast(before: TallestSoFar): Modifier = layout { measurable, constraints ->
    val content = measurable.measure(constraints.copy(minHeight = constraints.constrainHeight(before.px)))
    before.px = maxOf(before.px, content.height)
    layout(content.width, content.height) { content.place(0, 0) }
}

/** Lets the content go softly at its foot for as long as [list] has more of it. */
private fun Modifier.fadesBelow(list: LazyListState): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        if (list.canScrollForward) {
            val fade = 24.dp.toPx().coerceAtMost(size.height)
            drawRect(
                Brush.verticalGradient(listOf(Color.Black, Color.Transparent), startY = size.height - fade, endY = size.height),
                topLeft = Offset(0f, size.height - fade),
                size = Size(size.width, fade),
                blendMode = BlendMode.DstIn,
            )
        }
    }

/** What [document] looks like, at the start of a [PickerRow]. */
@Composable
internal fun NotebookThumbnail(document: DocumentEntity) {
    val shape = RoundedCornerShape(6.dp)
    DocumentThumbnail(
        document.id,
        Modifier
            .size(width = 30.dp, height = 40.dp)
            .shadow(1.dp, shape, ambientColor = Color.Black.copy(alpha = 0.08f), spotColor = Color.Black.copy(alpha = 0.08f))
            .clip(shape)
            .background(Color(document.defaultPaperColor)),
        widthPx = 120,
    )
}

/** A place something can go to: a notebook, a folder, or a way there. */
@Composable
internal fun PickerRow(shape: Shape, headline: String, supporting: String?, onClick: () -> Unit, modifier: Modifier = Modifier, leading: @Composable () -> Unit) {
    Row(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(BnTheme.card)
            .clickable(onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(30.dp), Alignment.Center) { leading() }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(headline, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (supporting != null) {
                Text(
                    supporting,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
