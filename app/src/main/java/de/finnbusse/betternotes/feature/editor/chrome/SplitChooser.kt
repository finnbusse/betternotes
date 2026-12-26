package de.finnbusse.betternotes.feature.editor.chrome

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.data.db.OpenTab
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.ui.StepContent
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.core.ui.components.BnIconButton
import de.finnbusse.betternotes.core.ui.components.BnListGroup
import de.finnbusse.betternotes.core.ui.components.BnListRow
import de.finnbusse.betternotes.core.ui.components.serifCentred
import de.finnbusse.betternotes.core.ui.theme.BnDimens
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.editor.HalfPadding
import de.finnbusse.betternotes.feature.library.QuickCreate
import de.finnbusse.betternotes.feature.library.components.DocumentCard
import de.finnbusse.betternotes.feature.library.components.PictureRatio
import kotlinx.coroutines.launch

/** How deep one has gone into the chooser of a half. */
@Stable
internal class SplitChooserState {
    /** The whole library is shown, not the shelf with what one is likely to want. */
    var all by mutableStateOf(false)

    /** One is in its search field: a keyboard comes for the half that asks. */
    var searches by mutableStateOf(false)

    /** One level up; false on the shelf, from where one leaves the chooser. */
    fun back(): Boolean = all.also { all = false }
}

/**
 * What a half shows in which a notebook is still to be chosen: a shelf with the open tabs and the
 * latest notebooks, no more than fit, and one level below it the whole library.
 *
 * @param beside the notebook in the other half; it is not on the shelf, but can be found in the
 *   library, to have two of its pages at once
 * @param covered the notebook this half had: closing the chooser brings it back
 * @param used false once something was chosen: what is on its way out stays as it was
 */
@Composable
internal fun SplitChooser(
    state: SplitChooserState,
    beside: String?,
    covered: String?,
    used: Boolean,
    room: HalfPadding,
    onPick: (docId: String) -> Unit,
    onDismiss: () -> Unit,
) {
    val app = LocalAppContainer.current
    val library = app.library
    val documents by remember(library) { library.observeDocuments() }.collectAsStateWithLifecycle(initialValue = null)
    val folders by remember(library) { library.observeFolders() }.collectAsStateWithLifecycle(initialValue = emptyList())
    val tabs by remember(library) { library.observeTabs() }.collectAsStateWithLifecycle(initialValue = emptyList())
    val likely = remember(documents, tabs, beside, covered) { documents?.let { likelyBeside(it, tabs, beside, covered) } }
    val shelf = rememberLastNonNull(likely.takeIf { used }).orEmpty()
    DisposableEffect(state) { onDispose { state.all = false; state.searches = false } }
    val instead = rememberLastNonNull((covered != null).takeIf { used }) == true
    val scope = rememberCoroutineScope()
    var creates by remember { mutableStateOf(false) }
    val create: () -> Unit = {
        if (used && !creates) {
            creates = true
            scope.launch { onPick(QuickCreate.create(app, DocumentType.NOTEBOOK)) }.invokeOnCompletion { creates = false }
        }
    }
    val beneath = remember(room) { Beneath(room) }
    Box(Modifier.fillMaxSize().padding(remember(room) { Above(room) }).aboveKeyboard(room).onFocusChanged { state.searches = state.all && it.hasFocus }, Alignment.TopCenter) {
        StepContent(state.all, Modifier.widthIn(max = MaxWidth).fillMaxSize(), depth = { if (it) 1 else 0 }) { all ->
            if (all) {
                Column(Modifier.fillMaxSize()) {
                    Row(Modifier.fillMaxWidth().padding(start = 12.dp, top = 12.dp, end = Side), verticalAlignment = Alignment.CenterVertically) {
                        BnIconButton(R.drawable.ms_arrow_back, stringResource(R.string.action_back), { state.back() })
                        Text(
                            stringResource(R.string.editor_chooser_all),
                            Modifier.padding(start = 4.dp).serifCentred(BnTheme.type.titleSerif.fontSize).semantics { heading() },
                            style = BnTheme.type.titleSerif,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                        )
                    }
                    NotebookList(documents, folders, excludeDocId = "", onPick = { if (used) onPick(it.id) }, whiteboards = true, recentLimit = 0, inset = Side, contentPadding = beneath)
                }
            } else {
                Shelf(shelf, instead, beneath, { if (used) onPick(it) }, onNew = create, onAll = { if (used) state.all = true }, onDismiss = { if (used) onDismiss() })
            }
        }
    }
}

@Composable
private fun Shelf(documents: List<DocumentEntity>, instead: Boolean, beneath: Beneath, onPick: (docId: String) -> Unit, onNew: () -> Unit, onAll: () -> Unit, onDismiss: () -> Unit) {
    var fits by remember { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = Side, top = 12.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(if (instead) R.string.editor_chooser_title_instead else R.string.editor_chooser_title),
                Modifier.weight(1f).serifCentred(BnTheme.type.headlineSerif.fontSize).semantics { heading() },
                style = BnTheme.type.headlineSerif,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                autoSize = TextAutoSize.StepBased(minFontSize = 18.sp, maxFontSize = BnTheme.type.headlineSerif.fontSize),
            )
            BnIconButton(R.drawable.ms_close, stringResource(R.string.action_close), onDismiss, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        LazyVerticalGrid(
            ShelfCells,
            Modifier.fillMaxSize().padding(horizontal = Side).layout { measurable, constraints ->
                fits = shelfRoom(constraints, beneath.calculateBottomPadding())
                val grid = measurable.measure(constraints)
                layout(grid.width, grid.height) { grid.place(0, 0) }
            },
            contentPadding = beneath,
            horizontalArrangement = Arrangement.spacedBy(BnDimens.cardGap),
            verticalArrangement = Arrangement.spacedBy(BnDimens.cardGap),
        ) {
            items(documents.take(fits), key = { it.id }) { DocumentCard(it, tags = emptyList(), onClick = { onPick(it.id) }) }
            item(key = "all", span = { GridItemSpan(maxLineSpan) }) {
                BnListGroup {
                    BnListRow(stringResource(R.string.editor_chooser_new), icon = R.drawable.ms_note_add, onClick = onNew)
                    BnListRow(
                        stringResource(R.string.editor_chooser_all),
                        icon = R.drawable.ms_library_books,
                        onClick = onAll,
                        trailing = { BnIcon(R.drawable.ms_chevron_right, null, Modifier.size(20.dp), MaterialTheme.colorScheme.onSurfaceVariant) },
                    )
                }
            }
        }
    }
}

/**
 * What one is likely to want beside [beside]: the other open tabs in their order, then what was open
 * last. [covered] comes back when nothing is chosen. The one notebook there is can lie beside itself.
 */
internal fun likelyBeside(documents: List<DocumentEntity>, tabs: List<OpenTab>, beside: String?, covered: String? = null): List<DocumentEntity> {
    val there = pageTargets(documents, excludeDocId = "", whiteboards = true)
    val others = there.filter { it.id != beside && it.id != covered }
    val byId = others.associateBy { it.id }
    val open = tabs.mapNotNull { byId[it.docId] }
    val latest = others.sortedWith(compareByDescending<DocumentEntity> { it.lastOpenedAt ?: 0L }.thenByDescending { it.modifiedAt })
    return (open + latest).distinct().take(MaxOnShelf).ifEmpty { there.filter { it.id == beside } }
}

/** The way into the library is always in sight, and one chooses from a shelf at a glance. */
private const val MaxOnShelf = 12

private val Side = 24.dp
private val MaxWidth = 760.dp

/** As wide as a cover on the shelf would like to be. Two that are less wide stand beside each other, down to what is still a cover. */
private val CoverWidth = 160.dp
private val CoverLeast = 112.dp

private val ShelfCells = object : GridCells {
    override fun Density.calculateCrossAxisCellSizes(availableSize: Int, spacing: Int): List<Int> {
        val columns = shelfColumns(availableSize, spacing)
        val cell = (availableSize - spacing * (columns - 1)) / columns
        return List(columns) { cell }
    }
}

private fun Density.shelfColumns(width: Int, gap: Int): Int = maxOf((width + gap) / (CoverWidth.roundToPx() + gap), minOf(2, (width + gap) / (CoverLeast.roundToPx() + gap)), 1)

/** So many covers fit into [constraints] with the ways on from there below them; one row there always is. */
private fun Density.shelfRoom(constraints: Constraints, below: Dp): Int {
    val gap = BnDimens.cardGap.roundToPx()
    val width = constraints.maxWidth
    val columns = shelfColumns(width, gap)
    val cover = (width - gap * (columns - 1)) / columns - 20.dp.roundToPx()
    val row = cover / PictureRatio + 32.dp.toPx() + 36.sp.toPx() + gap
    val free = constraints.maxHeight - (Beneath.Top + below + 112.dp).toPx()
    return columns * (free / row).toInt().coerceAtLeast(1)
}

/** What the chrome takes of a half at its top and its sides, a bar below it included. At the bottom the content goes on under it. */
private class Above(private val room: HalfPadding) : PaddingValues by room {
    override fun calculateTopPadding(): Dp = room.belowBar()

    override fun calculateBottomPadding(): Dp = 0.dp
}

/** Around what scrolls in the chooser: its end comes out from under the chrome. */
private class Beneath(private val room: HalfPadding) : PaddingValues {
    override fun calculateLeftPadding(layoutDirection: LayoutDirection): Dp = 0.dp
    override fun calculateRightPadding(layoutDirection: LayoutDirection): Dp = 0.dp
    override fun calculateTopPadding(): Dp = Top
    override fun calculateBottomPadding(): Dp = room.calculateBottomPadding() + ChromeDefaults.Gap

    companion object {
        val Top = 12.dp
    }
}

/** Ends above the keyboard; [room] is what is kept free of this half already. */
@Composable
private fun Modifier.aboveKeyboard(room: HalfPadding): Modifier {
    val ime = WindowInsets.ime
    return layout { measurable, constraints ->
        val hidden = (ime.getBottom(this) - room.below() - room.calculateBottomPadding().roundToPx()).coerceAtLeast(0)
        val placeable = measurable.measure(constraints.offset(vertical = -hidden))
        layout(placeable.width, placeable.height + hidden) { placeable.place(0, 0) }
    }
}
