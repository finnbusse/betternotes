package de.finnbusse.betternotes.feature.editor.chrome

import android.graphics.RectF
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.data.SearchHit
import de.finnbusse.betternotes.core.data.db.SearchKind
import de.finnbusse.betternotes.core.ui.components.BnFloatingSurface
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.core.ui.components.BnIconButton
import de.finnbusse.betternotes.core.ui.components.FieldPlaceholder
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.editor.EditorController
import de.finnbusse.betternotes.feature.handwriting.paced
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** A snippet without its hit markers plus the character ranges that matched. */
internal data class ParsedSnippet(val text: String, val hits: List<IntRange>)

/** Strips `SearchHit.HIT_START` / `HIT_END` from [snippet] and records where the hits were. */
internal fun parseSnippet(snippet: String): ParsedSnippet {
    val text = StringBuilder(snippet.length)
    val hits = ArrayList<IntRange>()
    var start = -1
    for (char in snippet) {
        when (char) {
            SearchHit.HIT_START -> start = text.length
            SearchHit.HIT_END -> {
                if (start in 0 until text.length) hits += start until text.length
                start = -1
            }
            else -> text.append(if (char == '\n') ' ' else char)
        }
    }
    return ParsedSnippet(text.toString(), hits)
}

/** One word box of `SearchIndexEntity.regions` (page coordinates, pt). */
@Serializable
internal data class WordRegion(val s: String = "", val l: Float = 0f, val t: Float = 0f, val r: Float = 0f, val b: Float = 0f)

private val RegionJson = Json { ignoreUnknownKeys = true; isLenient = true }
/** Hits that keep coming in refresh the list this often at most. */
private const val REFRESH_MS = 250L
private val WordSplit = Regex("[^\\p{L}\\p{N}]+")

/**
 * The word boxes of [regionsJson] that match [query] the way the full text search does (every
 * query word is a case-insensitive prefix). Empty for missing or malformed JSON.
 */
internal fun matchingRegions(regionsJson: String?, query: String): List<WordRegion> {
    if (regionsJson.isNullOrBlank()) return emptyList()
    val terms = query.split(WordSplit).filter { it.isNotBlank() }.map { it.lowercase() }
    if (terms.isEmpty()) return emptyList()
    val regions = runCatching { RegionJson.decodeFromString<List<WordRegion>>(regionsJson) }.getOrElse { return emptyList() }
    return regions.filter { region ->
        region.s.lowercase().split(WordSplit).any { word -> word.isNotEmpty() && terms.any { word.startsWith(it) } }
    }
}

/** Goes to [hit]: whoever marks its words goes there as well, that is one move and not two that disagree. */
internal fun EditorController.show(hit: SearchHit, query: String) {
    val regions = matchingRegions(hit.regions, query).map { RectF(it.l, it.t, it.r, it.b) }
    if (regions.isNotEmpty()) flashRegions(hit.pageId, regions) else scrollToPage(hit.pageIndex)
}

/**
 * "Find in notebook": a search field pill with the hits below it. Tapping a hit jumps to its
 * page; the caller flashes the matching words.
 */
@Composable
internal fun FindPanel(
    docId: String,
    onClose: () -> Unit,
    onOpenHit: (SearchHit, query: String) -> Unit,
    modifier: Modifier = Modifier,
    initialQuery: String = "",
    /** On a phone the list would lie over the page it just jumped to: it folds until the words change or the field is tapped. */
    foldOnHit: Boolean = false,
) {
    val app = LocalAppContainer.current
    val search = app.search
    val lifecycle = LocalLifecycleOwner.current
    var query by remember { mutableStateOf(initialQuery) }
    // Hits belong to one notebook; the words stay when the other pane becomes the active one.
    var hits by remember(docId) { mutableStateOf<List<SearchHit>?>(null) }
    LaunchedEffect(query, docId) {
        if (query.isBlank()) {
            hits = null
        } else {
            delay(180)
            // Again whenever the index caught up with a page that was not in it yet.
            app.indexer.revision.paced(REFRESH_MS).collect {
                hits = runCatching { search.search(query, docId).filter { it.pageIndex >= 0 } }.getOrDefault(emptyList())
            }
        }
    }
    LaunchedEffect(docId, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            snapshotFlow { query }.conflate().collect { app.indexer.catchUp(docId) }
        }
    }
    var folded by remember { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    FindPanelContent(
        query = query,
        onQueryChange = {
            query = it
            folded = false
        },
        hits = hits,
        onClose = onClose,
        onOpenHit = {
            keyboard?.hide()
            folded = foldOnHit
            onOpenHit(it, query)
        },
        modifier = modifier,
        folded = folded,
        onUnfold = { folded = false },
    )
}

@Composable
internal fun FindPanelContent(
    query: String,
    onQueryChange: (String) -> Unit,
    hits: List<SearchHit>?,
    onClose: () -> Unit,
    onOpenHit: (SearchHit) -> Unit,
    modifier: Modifier = Modifier,
    autoFocus: Boolean = true,
    /** The hits are put away; "show hits" brings them back. */
    folded: Boolean = false,
    onUnfold: () -> Unit = {},
) {
    val focus = remember { FocusRequester() }
    val scheme = MaterialTheme.colorScheme
    if (autoFocus) LaunchedEffect(Unit) { focus.requestFocus() }
    BnFloatingSurface(modifier.widthIn(max = 380.dp).fillMaxWidth(), shape = RoundedCornerShape(28.dp)) {
        Column(Modifier.animateContentSize(MaterialTheme.motionScheme.slowEffectsSpec())) {
            Row(Modifier.height(56.dp).padding(start = 18.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                BnIcon(R.drawable.ms_search, null, Modifier.size(22.dp), scheme.onSurfaceVariant)
                Spacer(Modifier.width(12.dp))
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    modifier = Modifier.weight(1f).focusRequester(focus),
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = scheme.onSurface),
                    cursorBrush = SolidColor(scheme.primary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    // The hint is part of the field: that is how it is read out while it is empty.
                    decorationBox = { field ->
                        Box(contentAlignment = Alignment.CenterStart) {
                            if (query.isEmpty()) {
                                FieldPlaceholder(stringResource(R.string.editor_find_hint), MaterialTheme.typography.bodyLarge, scheme.onSurfaceVariant)
                            }
                            field()
                        }
                    },
                )
                BnIconButton(R.drawable.ms_close, stringResource(R.string.action_close), onClose)
            }
            when {
                hits == null -> Unit
                folded && hits.isNotEmpty() -> Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clickable(onClick = onUnfold)
                        .padding(horizontal = 20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        pluralStringResource(R.plurals.editor_find_hits, hits.size, hits.size),
                        style = MaterialTheme.typography.labelLarge,
                        color = scheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    BnIcon(R.drawable.ms_keyboard_arrow_down, null, Modifier.size(20.dp), scheme.onSurfaceVariant)
                }
                hits.isEmpty() -> Text(
                    stringResource(R.string.editor_find_none),
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
                )
                else -> LazyColumn(
                    modifier = Modifier.heightIn(max = 360.dp).padding(horizontal = 8.dp).clip(RoundedCornerShape(20.dp)),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    contentPadding = PaddingValues(bottom = 8.dp),
                ) {
                    items(hits) { hit -> HitRow(hit, onClick = { onOpenHit(hit) }) }
                }
            }
        }
    }
}

@Composable
private fun HitRow(hit: SearchHit, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val kind = stringResource(
        when (hit.kind) {
            SearchKind.HANDWRITING -> R.string.editor_find_kind_handwriting
            SearchKind.PDF -> R.string.editor_find_kind_pdf
            else -> R.string.editor_find_kind_text
        },
    )
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .background(ChromeDefaults.wellColor)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            (hit.pageIndex + 1).toString(),
            style = BnTheme.type.numeral.copy(fontSize = 15.sp, lineHeight = 20.sp),
            color = scheme.onSurface,
            modifier = Modifier.widthIn(min = 28.dp),
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                snippetText(hit.snippet, scheme.onSurface),
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(kind, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
        }
    }
}

/** The snippet with its hits in [ink] and semibold, as in the search of the library; the rest stays quiet. */
internal fun snippetText(snippet: String, ink: Color): AnnotatedString {
    val parsed = parseSnippet(snippet)
    return buildAnnotatedString {
        var cursor = 0
        parsed.hits.forEach { range ->
            if (range.first > cursor) append(parsed.text.substring(cursor, range.first))
            withStyle(SpanStyle(color = ink, fontWeight = FontWeight.SemiBold)) {
                append(parsed.text.substring(range.first, range.last + 1))
            }
            cursor = range.last + 1
        }
        if (cursor < parsed.text.length) append(parsed.text.substring(cursor))
    }
}
