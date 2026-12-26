package de.finnbusse.betternotes.feature.library.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.modifiers.TextAutoSizeLayoutScope
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.zIndex
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.StartSort
import de.finnbusse.betternotes.core.ui.StepContent
import de.finnbusse.betternotes.core.ui.components.BnChip
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.core.ui.components.BnListGroup
import de.finnbusse.betternotes.core.ui.components.BnSectionHeader
import de.finnbusse.betternotes.core.ui.components.DelayedLoading
import de.finnbusse.betternotes.core.ui.layoutBy
import de.finnbusse.betternotes.core.ui.moving
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.library.DayPart
import de.finnbusse.betternotes.feature.library.DocumentFilter
import de.finnbusse.betternotes.feature.library.DragLogic
import de.finnbusse.betternotes.feature.library.LibraryActions
import de.finnbusse.betternotes.feature.library.LibraryData
import de.finnbusse.betternotes.feature.library.LibraryLogic
import de.finnbusse.betternotes.feature.library.LibrarySection
import de.finnbusse.betternotes.feature.library.Overlay
import de.finnbusse.betternotes.feature.library.components.CardGap
import de.finnbusse.betternotes.feature.library.components.DocumentCard
import de.finnbusse.betternotes.feature.library.components.DocumentMenu
import de.finnbusse.betternotes.feature.library.components.LibraryMenuChoice
import de.finnbusse.betternotes.feature.library.components.LibraryMenuLabel
import de.finnbusse.betternotes.feature.library.components.LibraryPopover
import de.finnbusse.betternotes.feature.library.components.LocalLibraryClock
import de.finnbusse.betternotes.feature.library.components.LocalNow
import de.finnbusse.betternotes.feature.library.components.LocalShellChrome
import de.finnbusse.betternotes.feature.library.components.PaneHeader
import de.finnbusse.betternotes.feature.library.components.PaneMiddle
import de.finnbusse.betternotes.feature.library.components.PaneMiddleFoot
import de.finnbusse.betternotes.feature.library.components.QuietLink
import de.finnbusse.betternotes.feature.library.components.SearchAndOptions
import de.finnbusse.betternotes.feature.library.components.ShellChrome
import de.finnbusse.betternotes.feature.library.components.atPaneEnd
import de.finnbusse.betternotes.feature.library.components.filterLabel
import de.finnbusse.betternotes.feature.library.components.folderCards
import de.finnbusse.betternotes.feature.library.components.overhanging
import de.finnbusse.betternotes.feature.library.components.rememberNameOrder
import de.finnbusse.betternotes.feature.library.components.toPaneEnd
import de.finnbusse.betternotes.feature.library.components.withLinesThatStay
import de.finnbusse.betternotes.feature.library.dragScroll
import de.finnbusse.betternotes.feature.library.goodnotes.GoodNotesImportRow
import de.finnbusse.betternotes.feature.library.sheets.rememberDocumentActionHandler
import java.time.Instant

/**
 * Start: greeting, quick-create actions, the notebooks to go on with (pinned ones first), and
 * below them the top level of the library: folders and notebooks as the same cards.
 */
@Composable
fun HomeScreen(data: LibraryData, actions: LibraryActions, modifier: Modifier = Modifier) {
    if (!data.loaded) {
        DelayedLoading(modifier.fillMaxSize())
        return
    }
    StepContent(data, modifier.fillMaxSize(), contentKey = { it.isEmpty }) { Start(it, actions) }
}

@Composable
private fun Start(data: LibraryData, actions: LibraryActions) {
    val chrome = LocalShellChrome.current
    val settings by actions.vm.settings.collectAsStateWithLifecycle()
    val name = settings.displayName.trim()
    // Lasts as long as Start is shown: coming back, everything is there again.
    var type by remember { mutableStateOf<DocumentType?>(null) }
    val options: @Composable () -> Unit = {
        SearchAndOptions(onSearch = { actions.nav.open(LibrarySection.SEARCH) }) { expanded, dismiss ->
            StartOptions(expanded, dismiss, type, { type = it }, settings.startSort, actions.vm::setStartSort)
        }
    }
    Column(Modifier.fillMaxSize()) {
        if (data.isEmpty) {
            if (chrome.openDrawer != null) PaneHeader(title = null) else Spacer(Modifier.height(28.dp))
            FirstRun(name, actions, Modifier.weight(1f).fillMaxWidth())
        } else {
            // Narrow windows have the menu button above the greeting; wide ones greet in the first line.
            if (chrome.openDrawer != null) PaneHeader(title = null, actions = { options() })
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val width = maxWidth - chrome.contentPadding * 2
                val columns = ((width + CardGap) / (chrome.cardWidth + CardGap)).toInt().coerceAtLeast(2)
                // One row where the window is low, so the folders are in sight right away.
                val rows = if (columns == 2 || maxHeight > 900.dp) 2 else 1
                val nameOrder = rememberNameOrder()
                val shelves = remember(data, type, settings.startSort, columns, rows, nameOrder) {
                    LibraryLogic.startShelves(data, type, settings.startSort, columns, rows, nameOrder)
                }
                val grid = rememberLazyGridState()
                val greetingEnd = remember { mutableIntStateOf(0) }
                if (chrome.openDrawer == null) GreetingLine(name, greetingEnd, grid, options)
                LazyVerticalGrid(
                    columns = GridCells.Fixed(columns),
                    state = grid,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(top = if (chrome.openDrawer == null) chrome.headerHeight else 0.dp)
                        .overhanging(chrome)
                        .dragScroll(actions.drag, grid),
                    contentPadding = PaddingValues(start = chrome.contentPadding, end = chrome.contentPadding + chrome.overhang, bottom = 32.dp),
                    horizontalArrangement = Arrangement.spacedBy(CardGap),
                ) {
                    item(key = "greeting", span = { GridItemSpan(maxLineSpan) }, contentType = "greeting") {
                        Column {
                            if (chrome.openDrawer != null) {
                                Spacer(Modifier.height(8.dp))
                                Text(greeting(name), style = BnTheme.type.heroSerif, color = MaterialTheme.colorScheme.onSurface)
                                Spacer(Modifier.height(GreetingGap))
                            } else {
                                Spacer(Modifier.under(greetingEnd, chrome))
                            }
                            Column(Modifier.toPaneEnd(chrome)) {
                                QuickCreate(actions)
                                Spacer(Modifier.height(12.dp))
                                GoodNotesImportRow(onOpen = actions.showImport, modifier = Modifier.padding(top = 8.dp, bottom = 12.dp))
                            }
                        }
                    }
                    if (shelves.next.isNotEmpty() || type != null) {
                        item(key = "next", span = { GridItemSpan(maxLineSpan) }, contentType = "header") {
                            // Cards on their way to another row pass over the words.
                            NextHeader(type, { type = null }, settings.startSort, shelves.next.isEmpty(), actions, moving(Modifier.zIndex(-1f)))
                        }
                    }
                    documentCards(shelves.next, data, actions)
                    if (shelves.folders.isNotEmpty() || shelves.loose.isNotEmpty()) {
                        item(key = "notes", span = { GridItemSpan(maxLineSpan) }, contentType = "header") {
                            Column(moving(Modifier.zIndex(-1f)).toPaneEnd(chrome).padding(top = 8.dp)) {
                                BnSectionHeader(
                                    stringResource(R.string.library_nav_notes),
                                    Modifier.heightIn(min = 48.dp),
                                    action = { QuietLink(stringResource(R.string.library_home_all), { actions.nav.openFolder(null) }) },
                                )
                                Spacer(Modifier.height(4.dp))
                            }
                        }
                    }
                    folderCards(shelves.folders, data, actions)
                    documentCards(shelves.loose, data, actions)
                }
            }
        }
    }
}

/**
 * The first line of Start on a wide window, over the [list] that begins below it. The words belong
 * to the list and leave with it; the buttons stay, where they are in the notes, too. [end] is told
 * where the line ends, with as many lines as the greeting needs. It looks at the clock itself: the
 * page around it is not composed again each minute.
 */
@Composable
private fun GreetingLine(name: String, end: MutableIntState, list: LazyGridState, options: @Composable () -> Unit) {
    val chrome = LocalShellChrome.current
    val style = BnTheme.type.heroSerif
    Row(
        Modifier
            .layoutBy("greeting line", end) { measurable, constraints ->
                val placeable = measurable.measure(constraints)
                end.intValue = placeable.height
                layout(placeable.width, placeable.height) { placeable.placeRelative(0, 0) }
            }
            .padding(horizontal = chrome.contentPadding)
            .padding(top = chrome.topPadding),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            greeting(name),
            style = style,
            autoSize = OnOneLine(style.fontSize),
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f).leavingWith(list).withLinesThatStay(chrome).padding(top = 4.dp),
        )
        Box(Modifier.atPaneEnd(chrome)) { options() }
    }
}

/** Scrolls with [list], and is gone when the first row of it is. */
private fun Modifier.leavingWith(list: LazyGridState): Modifier = layoutBy("leavingWith", list) { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    layout(placeable.width, placeable.height) {
        if (list.firstVisibleItemIndex == 0) placeable.placeRelativeWithLayer(0, -list.firstVisibleItemScrollOffset)
    }
}

/** Free under the greeting. */
private val GreetingGap = 20.dp

/** The room in the list for a greeting down to [end], and the [GreetingGap] below it. */
private fun Modifier.under(end: MutableIntState, chrome: ShellChrome): Modifier = layoutBy("under", end, chrome) { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    layout(placeable.width, (end.intValue + GreetingGap.roundToPx() - chrome.headerHeight.roundToPx()).coerceAtLeast(0)) {}
}

private fun LazyGridScope.documentCards(documents: List<DocumentEntity>, data: LibraryData, actions: LibraryActions) {
    items(documents, key = { it.id }, contentType = { "card" }) { doc ->
        val onAction = rememberDocumentActionHandler(actions)
        DocumentCard(
            doc = doc,
            tags = data.tagsOf(doc.id),
            onClick = { actions.openDocument(doc) },
            modifier = moving(actions.above(doc.id)).padding(bottom = CardGap),
            menu = { expanded, dismiss -> DocumentMenu(doc, expanded, dismiss, { onAction(it, doc) }, selectable = false) },
            drag = actions.drag,
            dragPayload = { DragLogic.payload(doc.id, false, emptySet(), data.documents) },
        )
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

/** At [size], or down to three quarters of it where that takes one line. What is still longer gets more lines, at [size]. */
private data class OnOneLine(val size: TextUnit) : TextAutoSize {
    override fun TextAutoSizeLayoutScope.getFontSize(constraints: Constraints, text: AnnotatedString): TextUnit =
        (0..10).firstNotNullOfOrNull { step ->
            (size * (1f - step * 0.025f)).takeIf { performLayout(constraints, text, it).lineCount == 1 }
        } ?: size
}

/** The one filled button of Start plus its two quiet siblings. */
@Composable
private fun QuickCreate(actions: LibraryActions, modifier: Modifier = Modifier, centered: Boolean = false) {
    // The three belong in one line, also on a phone: a short name, and the rare one as an icon.
    val short = LocalShellChrome.current.compact && !centered
    FlowRow(
        modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp, if (centered) Alignment.CenterHorizontally else Alignment.Start),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Button(onClick = { actions.show(Overlay.NewNotebook(null)) }, shapes = ButtonDefaults.shapes()) {
            BnIcon(R.drawable.ms_add, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(if (short) R.string.type_notebook else R.string.library_new_notebook))
        }
        FilledTonalButton(onClick = { actions.show(Overlay.NewWhiteboard(null)) }, shapes = ButtonDefaults.shapes()) {
            Text(stringResource(R.string.type_whiteboard))
        }
        if (short) {
            // Its touch target is wider than its picture; the gap between the three stays the same.
            FilledTonalIconButton(onClick = { actions.importFiles(null) }, shapes = IconButtonDefaults.shapes(), modifier = Modifier.offset(x = (-4).dp)) {
                BnIcon(R.drawable.ms_upload_file, stringResource(R.string.library_import), Modifier.size(20.dp))
            }
        } else {
            FilledTonalButton(onClick = { actions.importFiles(null) }, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.library_import))
            }
        }
    }
}

/** Which documents Start shows, and in which order. */
@Composable
private fun StartOptions(
    expanded: Boolean,
    onDismiss: () -> Unit,
    type: DocumentType?,
    onType: (DocumentType?) -> Unit,
    sort: StartSort,
    onSort: (StartSort) -> Unit,
) {
    LibraryPopover(expanded, onDismiss, width = 256.dp) {
        LibraryMenuLabel(stringResource(R.string.library_show))
        BnListGroup {
            (listOf<DocumentType?>(null) + DocumentType.entries).forEach { value ->
                LibraryMenuChoice(stringResource(filterLabel(value)), type == value) {
                    onDismiss()
                    onType(value)
                }
            }
        }
        LibraryMenuLabel(stringResource(R.string.library_sort))
        BnListGroup {
            StartSort.entries.forEach { value ->
                val label = when (value) {
                    StartSort.OPENED -> R.string.library_sort_opened
                    StartSort.TITLE -> R.string.library_sort_title
                }
                LibraryMenuChoice(stringResource(label), sort == value) {
                    onDismiss()
                    onSort(value)
                }
            }
        }
    }
}

/** Heading of the first shelf; it says what the order is, and names a filter while there is one. */
@Composable
private fun NextHeader(type: DocumentType?, onClearType: () -> Unit, sort: StartSort, empty: Boolean, actions: LibraryActions, modifier: Modifier) {
    val clear = stringResource(R.string.library_filter_reset)
    Column(modifier.toPaneEnd(LocalShellChrome.current)) {
        BnSectionHeader(
            stringResource(
                when (sort) {
                    StartSort.OPENED -> R.string.library_home_continue
                    StartSort.TITLE -> R.string.library_home_by_title
                },
            ),
            // As high with the link as without it: nothing under it moves when a filter comes.
            Modifier.heightIn(min = 48.dp),
            // Only of one kind the notes show really all, from every folder; without a filter just the top level.
            action = if (type == null) null else ({ QuietLink(stringResource(R.string.library_home_all), { actions.nav.openFolder(null, DocumentFilter(type = type)) }) }),
        )
        Spacer(Modifier.height(4.dp))
        if (type != null) {
            // Never a silent filter: it would look as if notebooks had gone.
            BnChip(
                stringResource(filterLabel(type)),
                selected = true,
                onClick = onClearType,
                modifier = Modifier.semantics { stateDescription = clear },
                icon = R.drawable.ms_close,
            )
            Spacer(Modifier.height(8.dp))
            if (empty) {
                Text(
                    stringResource(R.string.library_home_none_of_type),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            }
        }
    }
}

/** Empty library: one serif line, one sentence, the three ways to begin. */
@Composable
private fun FirstRun(name: String, actions: LibraryActions, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val chrome = LocalShellChrome.current
    PaneMiddle(modifier.padding(horizontal = chrome.contentPadding).padding(bottom = PaneMiddleFoot)) {
        Column(Modifier.widthIn(max = 520.dp), horizontalAlignment = Alignment.CenterHorizontally) {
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
                style = MaterialTheme.typography.bodyLarge.copy(lineBreak = LineBreak.Heading),
                color = scheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(28.dp))
            QuickCreate(actions, centered = true)
            Spacer(Modifier.height(12.dp))
            // After a reinstall the copies are still on the tablet, and the app may not see them by itself.
            TextButton(onClick = actions.bringBackNotebooks, shapes = ButtonDefaults.shapes()) {
                Text(
                    stringResource(R.string.copy_offer),
                    color = scheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    style = LocalTextStyle.current.copy(lineBreak = LineBreak.Heading),
                )
            }
            GoodNotesImportRow(onOpen = actions.showImport, modifier = Modifier.padding(top = 12.dp))
        }
    }
}
