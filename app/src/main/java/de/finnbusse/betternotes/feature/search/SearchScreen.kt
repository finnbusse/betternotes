package de.finnbusse.betternotes.feature.search

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.data.db.SearchKind
import de.finnbusse.betternotes.core.ui.PageThumbnail
import de.finnbusse.betternotes.core.ui.StepContent
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.core.ui.components.BnIconButton
import de.finnbusse.betternotes.core.ui.components.BnListGroup
import de.finnbusse.betternotes.core.ui.components.BnListRow
import de.finnbusse.betternotes.core.ui.components.BnSectionHeader
import de.finnbusse.betternotes.core.ui.components.DelayedLoading
import de.finnbusse.betternotes.core.ui.components.EmptyState
import de.finnbusse.betternotes.core.ui.moving
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.handwriting.HwrModelStatus
import de.finnbusse.betternotes.feature.library.components.DocumentPreview
import de.finnbusse.betternotes.feature.library.components.HeaderButton
import de.finnbusse.betternotes.feature.library.components.LocalShellChrome
import de.finnbusse.betternotes.feature.library.components.PaneHeaderRow
import de.finnbusse.betternotes.feature.library.components.overhanging
import de.finnbusse.betternotes.feature.library.components.toPaneEnd
import de.finnbusse.betternotes.feature.library.components.typeLabel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Suche: opened from the top right corner of the library. One field in place of the title, instant
 * results grouped by document. Each hit says where it was found
 * (text, handwriting, PDF), shows the passage with the match emphasised and opens its page.
 *
 * @param open false while it only is still to be seen on its way out
 * @param anew start a new search with the keyboard open; [onAnew] is told when that is done
 */
@Composable
fun SearchScreen(
    onOpenDocument: (docId: String, pageId: String?, query: String?) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    open: Boolean = true,
    anew: Boolean = false,
    onAnew: () -> Unit = {},
) {
    val app = LocalAppContainer.current
    val vm: SearchViewModel = viewModel(factory = SearchViewModel.factory(app))
    remember(vm, open) { vm.apply { if (open) enter() } }
    val chrome = LocalShellChrome.current
    val query by vm.query.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    val recents by vm.recents.collectAsStateWithLifecycle()
    val folderNames by vm.folderNames.collectAsStateWithLifecycle()
    val modelStatus by vm.modelStatus.collectAsStateWithLifecycle()
    val indexing by vm.indexingEnabled.collectAsStateWithLifecycle()
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val window = LocalWindowInfo.current

    LaunchedEffect(open) {
        if (!open) return@LaunchedEffect
        vm.refreshModel()
        if (vm.query.value.isEmpty()) {
            runCatching { focus.requestFocus() }
            // Coming back before it was gone, the field still has the focus, but no keyboard.
            keyboard?.show()
        }
    }
    LaunchedEffect(anew) {
        if (!anew) return@LaunchedEffect
        vm.setQuery("")
        // At a cold start the system opens no keyboard before the window has the focus.
        withTimeoutOrNull(2_000) { snapshotFlow { window.isWindowFocused }.first { it } }
        runCatching { focus.requestFocus() }
        keyboard?.show()
        onAnew()
    }
    val lifecycle = LocalLifecycleOwner.current
    LaunchedEffect(vm, lifecycle) { lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { vm.keepComplete() } }
    val openHit: (String, String?) -> Unit = { docId, pageId ->
        vm.commit()
        // A page is opened for the words on it, a document for its name.
        onOpenDocument(docId, pageId, if (pageId != null) query else null)
    }

    // Leaving is the end of this search. Opening a result is not leaving: back from the document
    // shows the results again.
    val leave = {
        vm.leave()
        keyboard?.hide()
        onBack()
    }
    BackHandler(enabled = open, onBack = leave)

    Column(modifier.fillMaxSize().imePadding()) {
        PaneHeaderRow(
            navigation = { HeaderButton(R.drawable.ms_arrow_back, stringResource(R.string.action_back), leave) },
            title = {
                SearchField(
                    query = query,
                    onQuery = vm::setQuery,
                    onSearch = {
                        vm.commit()
                        keyboard?.hide()
                    },
                    modifier = Modifier
                        .widthIn(max = MaxWidth)
                        .fillMaxWidth()
                        .focusRequester(focus)
                        .onPreviewKeyEvent { event ->
                            when {
                                event.type != KeyEventType.KeyDown -> false
                                event.key == Key.Escape && query.isNotEmpty() -> {
                                    vm.setQuery("")
                                    true
                                }
                                event.key == Key.DirectionDown -> focusManager.moveFocus(FocusDirection.Down)
                                else -> false
                            }
                        },
                )
            },
        )
        val below = when {
            query.isBlank() -> Below.IDLE
            // The first results are on their way: show nothing rather than a premature "nothing found".
            state.groups.isEmpty() && !state.settled -> Below.WAITING
            state.groups.isEmpty() -> Below.NOTHING
            // While typing on, the previous results stay until the new ones arrive.
            else -> Below.RESULTS
        }
        StepContent(Found(below, query.trim(), state), contentKey = { it.below }) { found ->
            when (found.below) {
                Below.IDLE -> Idle(
                    recents = recents,
                    showModelHint = indexing,
                    modelStatus = modelStatus,
                    onRecent = vm::setQuery,
                    onRemoveRecent = vm::removeRecent,
                    onClearRecents = vm::clearRecents,
                    onDownloadModel = vm::downloadModel,
                )
                Below.WAITING -> DelayedLoading(Modifier.fillMaxSize())
                Below.NOTHING -> Column(Modifier.padding(horizontal = chrome.contentPadding).toPaneEnd(chrome, MaxWidth).fillMaxSize()) {
                    // Handwriting that was never read cannot be found: say so instead of "not there".
                    if (indexing && modelStatus != HwrModelStatus.READY) {
                        Spacer(Modifier.height(16.dp))
                        ModelHint(modelStatus, vm::downloadModel)
                    }
                    Box(Modifier.fillMaxSize().padding(bottom = 64.dp), Alignment.Center) {
                        EmptyState(
                            icon = R.drawable.ms_search,
                            title = stringResource(R.string.search_none_title),
                            message = stringResource(R.string.search_none_text, found.query),
                        )
                    }
                }
                Below.RESULTS -> Results(found.state, folderNames, openHit)
            }
        }
    }
}

/** Of the field and everything under it. */
private val MaxWidth = 760.dp

/** What is below the field. */
private enum class Below { IDLE, WAITING, NOTHING, RESULTS }

/** [below] with all it shows, so that it stays the same while the next one takes its place. */
private data class Found(val below: Below, val query: String, val state: SearchUiState)

/** As tall as the buttons beside it (a plain `TextField` is taller), so the header keeps its height. */
@Composable
private fun SearchField(query: String, onQuery: (String) -> Unit, onSearch: () -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val style = MaterialTheme.typography.titleMedium
    BasicTextField(
        value = query,
        onValueChange = onQuery,
        modifier = modifier.height(48.dp),
        singleLine = true,
        textStyle = style.copy(color = scheme.onSurface),
        cursorBrush = SolidColor(scheme.primary),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { onSearch() }),
        interactionSource = interaction,
    ) { field ->
        TextFieldDefaults.DecorationBox(
            value = query,
            innerTextField = field,
            enabled = true,
            singleLine = true,
            visualTransformation = VisualTransformation.None,
            interactionSource = interaction,
            placeholder = { Text(stringResource(R.string.search_hint), style = style, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingIcon = { BnIcon(R.drawable.ms_search, null, Modifier.padding(start = 4.dp).size(22.dp)) },
            trailingIcon = if (query.isNotEmpty()) {
                { BnIconButton(R.drawable.ms_close, stringResource(R.string.search_clear), { onQuery("") }) }
            } else {
                null
            },
            shape = CircleShape,
            colors = TextFieldDefaults.colors(
                focusedContainerColor = BnTheme.card,
                unfocusedContainerColor = BnTheme.card,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
                focusedLeadingIconColor = scheme.onSurface,
                unfocusedLeadingIconColor = scheme.onSurfaceVariant,
            ),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        )
    }
}

// ---------------------------------------------------------------------------------------------
// Before typing
// ---------------------------------------------------------------------------------------------

@Composable
private fun Idle(
    recents: List<String>,
    showModelHint: Boolean,
    modelStatus: HwrModelStatus,
    onRecent: (String) -> Unit,
    onRemoveRecent: (String) -> Unit,
    onClearRecents: () -> Unit,
    onDownloadModel: () -> Unit,
) {
    val chrome = LocalShellChrome.current
    val scheme = MaterialTheme.colorScheme
    val hint = showModelHint && modelStatus != HwrModelStatus.READY
    Column(Modifier.padding(horizontal = chrome.contentPadding).toPaneEnd(chrome, MaxWidth).fillMaxSize()) {
        if (hint) {
            Spacer(Modifier.height(16.dp))
            ModelHint(modelStatus, onDownloadModel)
        }
        if (recents.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            BnSectionHeader(
                stringResource(R.string.search_recent),
                action = {
                    TextButton(onClick = onClearRecents, shapes = ButtonDefaults.shapes()) {
                        Text(stringResource(R.string.search_recent_clear), color = scheme.onSurfaceVariant)
                    }
                },
            )
            Spacer(Modifier.height(4.dp))
            BnListGroup {
                recents.forEach { recent ->
                    BnListRow(
                        headline = recent,
                        icon = R.drawable.ms_history,
                        onClick = { onRecent(recent) },
                        trailing = {
                            BnIconButton(
                                R.drawable.ms_close,
                                stringResource(R.string.search_recent_remove),
                                { onRemoveRecent(recent) },
                                tint = scheme.onSurfaceVariant,
                                size = 40.dp,
                                iconSize = 18.dp,
                            )
                        },
                    )
                }
            }
        } else if (!hint) {
            Box(Modifier.fillMaxSize().padding(bottom = 64.dp), Alignment.Center) {
                EmptyState(
                    icon = R.drawable.ms_search,
                    title = stringResource(R.string.search_idle_title),
                    message = stringResource(R.string.search_idle_text),
                )
            }
        }
    }
}

/** Quiet offer to load the handwriting model so handwritten notes become searchable. */
@Composable
private fun ModelHint(status: HwrModelStatus, onDownload: () -> Unit) {
    BnListGroup {
        BnListRow(
            headline = stringResource(R.string.search_model_title),
            supporting = stringResource(
                when (status) {
                    HwrModelStatus.DOWNLOADING -> R.string.search_model_downloading
                    HwrModelStatus.FAILED -> R.string.search_model_failed
                    else -> R.string.search_model_text
                },
            ),
            icon = R.drawable.ms_draw,
            trailing = {
                if (status == HwrModelStatus.DOWNLOADING) {
                    LoadingIndicator(Modifier.size(36.dp), color = MaterialTheme.colorScheme.onSurface)
                } else {
                    FilledTonalButton(onClick = onDownload, shapes = ButtonDefaults.shapes()) {
                        Text(stringResource(if (status == HwrModelStatus.FAILED) R.string.search_model_retry else R.string.search_model_download))
                    }
                }
            },
        )
    }
}

// ---------------------------------------------------------------------------------------------
// Results
// ---------------------------------------------------------------------------------------------

private const val COLLAPSED_HITS = 4

@Composable
private fun Results(state: SearchUiState, folderNames: Map<String, String>, onOpen: (String, String?) -> Unit) {
    val chrome = LocalShellChrome.current
    LazyColumn(
        Modifier.fillMaxSize().overhanging(chrome),
        contentPadding = PaddingValues(start = chrome.contentPadding, end = chrome.contentPadding + chrome.overhang, top = 16.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "summary") {
            Text(
                stringResource(
                    R.string.search_summary,
                    pluralStringResource(R.plurals.search_hits, state.hitCount, state.hitCount),
                    pluralStringResource(R.plurals.library_document_count, state.groups.size, state.groups.size),
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp),
            )
        }
        items(state.groups, key = { it.document.id }) { group ->
            GroupCard(group, folderNames[group.document.folderId], onOpen, moving().toPaneEnd(chrome, MaxWidth))
        }
    }
}

@Composable
private fun GroupCard(group: SearchGroup, folderName: String?, onOpen: (String, String?) -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val doc = group.document
    var showAll by rememberSaveable(doc.id) { mutableStateOf(false) }
    val hits = if (showAll) group.hits else group.hits.take(COLLAPSED_HITS)
    BnListGroup(modifier) {
        // The document itself; opens at its last position.
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(6.dp))
                .background(BnTheme.card)
                .clickable { onOpen(doc.id, null) }
                .heightIn(min = 64.dp)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DocumentPreview(doc, Modifier.size(width = 68.dp, height = 48.dp), radius = 8.dp, widthPx = 240)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    group.titleSnippet?.let { highlighted(it) } ?: AnnotatedString(doc.title),
                    style = if (group.titleSnippet != null) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleSmallEmphasized,
                    color = scheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    listOfNotNull(
                        typeLabel(doc.type),
                        folderName,
                        if (group.titleSnippet != null) stringResource(R.string.search_kind_title) else null,
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        hits.forEach { pageHit -> HitRow(pageHit) { onOpen(doc.id, pageHit.hit.pageId.ifEmpty { null }) } }
        if (group.hits.size > COLLAPSED_HITS && !showAll) {
            val more = group.hits.size - COLLAPSED_HITS
            BnListRow(
                headline = pluralStringResource(R.plurals.search_more_hits, more, more),
                icon = R.drawable.ms_expand_more,
                onClick = { showAll = true },
            )
        }
    }
}

@Composable
private fun HitRow(pageHit: PageHit, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val hit = pageHit.hit
    val kind = stringResource(
        when (hit.kind) {
            SearchKind.HANDWRITING -> R.string.search_kind_handwriting
            SearchKind.PDF -> R.string.search_kind_pdf
            else -> R.string.search_kind_text
        },
    )
    val label = if (hit.pageIndex >= 0) stringResource(R.string.search_hit_label, kind, hit.pageIndex + 1) else kind
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .background(BnTheme.card)
            .clickable(onClick = onClick)
            .heightIn(min = 64.dp)
            .padding(start = 16.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant, maxLines = 1)
            Spacer(Modifier.height(2.dp))
            Text(
                highlighted(hit.snippet),
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        val page = pageHit.page
        if (page != null) {
            Spacer(Modifier.width(16.dp))
            val shape = RoundedCornerShape(8.dp)
            val shadow = Color.Black.copy(alpha = 0.08f)
            PageThumbnail(
                page,
                Modifier.size(width = 62.dp, height = 44.dp).shadow(1.dp, shape, ambientColor = shadow, spotColor = shadow).clip(shape),
                widthPx = 240,
            )
        }
    }
}

/** The snippet with its matches in ink colour and semibold; the rest stays quiet. */
@Composable
private fun highlighted(raw: String): AnnotatedString {
    val ink = MaterialTheme.colorScheme.onSurface
    return remember(raw, ink) {
        val snippet = SearchLogic.parseSnippet(raw)
        buildAnnotatedString {
            append(snippet.text)
            snippet.highlights.forEach { range ->
                addStyle(SpanStyle(color = ink, fontWeight = FontWeight.SemiBold), range.first, range.last + 1)
            }
        }
    }
}
