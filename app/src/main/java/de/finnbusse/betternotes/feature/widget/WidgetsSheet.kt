package de.finnbusse.betternotes.feature.widget

import android.view.View
import android.widget.FrameLayout
import android.widget.RemoteViews
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.ui.theme.BnDimens
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.library.components.LibrarySheet
import kotlinx.coroutines.launch

/** Whether the launcher takes widgets from the app. */
@Composable
internal fun canPinWidgets(): Boolean {
    val widgets = LocalAppContainer.current.widgets
    return remember(widgets) { widgets.canPin() }
}

/** The widgets there are, drawn with the user's own notebooks; a tap brings one to the home screen. */
@Composable
internal fun WidgetsSheet(onDismiss: () -> Unit) {
    val widgets = LocalAppContainer.current.widgets
    val scope = rememberCoroutineScope()
    var asked by rememberSaveable { mutableStateOf<WidgetKind?>(null) }
    var placing by remember { mutableStateOf(false) }
    fun place(kind: WidgetKind, source: WidgetSource?) {
        if (placing) return
        placing = true
        scope.launch { widgets.pin(kind, source) }.invokeOnCompletion { placing = false }
    }
    when (val kind = asked) {
        null -> LibrarySheet(stringResource(R.string.widget_add), onDismiss, toTheEdge = true) {
            // Which notebook or folder is a question; everything else is there at once.
            Gallery { if (it == WidgetKind.NOTEBOOK || it == WidgetKind.FOLDER) asked = it else place(it, it.source) }
        }
        else -> WidgetChooser(kind, null, onChoose = { place(kind, it) }, onDismiss = { asked = null }, foldersOnly = kind == WidgetKind.FOLDER, onGone = { asked = null })
    }
}

@Composable
private fun Gallery(onPick: (WidgetKind) -> Unit) {
    val widgets = LocalAppContainer.current.widgets
    val examples by produceState<Map<WidgetKind, WidgetSource?>?>(null) { value = widgets.examples() }
    BoxWithConstraints(Modifier.verticalScroll(rememberScrollState()).padding(bottom = sheetFoot())) {
        // Two small ones side by side are as wide as a wide one: two wide ones fit on a tablet.
        val columns = if (maxWidth >= 560.dp) 4 else 2
        val column = (maxWidth - GAP * (columns - 1)) / columns
        val kinds = examples?.keys ?: WidgetKind.entries
        Column(Modifier.graphicsLayer { alpha = if (examples == null) 0f else 1f }, verticalArrangement = Arrangement.spacedBy(GAP)) {
            for (row in rows(kinds, columns)) {
                Row(Modifier.height(row.maxOf { it.size.height }.dp * SCALE + 72.dp), horizontalArrangement = Arrangement.spacedBy(GAP)) {
                    for ((kind, size, span) in row) {
                        Tile(kind, size, examples, Modifier.width(column * span + GAP * (span - 1)).fillMaxHeight()) { onPick(kind) }
                    }
                }
            }
        }
    }
}

/** A widget in the gallery, over [span] columns. */
private data class Exhibit(val kind: WidgetKind, val size: WidgetSize, val span: Int)

/** The kinds in rows of [columns]. */
private fun rows(kinds: Collection<WidgetKind>, columns: Int): List<List<Exhibit>> {
    val exhibits = kinds.map { kind ->
        // The notebook and the folder share a row; without a folder the notebook has it alone.
        when (kind) {
            WidgetKind.NOTEBOOK -> Exhibit(kind, SMALL, if (WidgetKind.FOLDER in kinds) 1 else 2)
            WidgetKind.FOLDER -> Exhibit(kind, SMALL, 1)
            else -> Exhibit(kind, kind.usualSize, 2)
        }
    }
    val rows = ArrayList<ArrayList<Exhibit>>()
    for (exhibit in exhibits) {
        val last = rows.lastOrNull()
        if (last != null && last.sumOf { it.span } + exhibit.span <= columns) last += exhibit else rows += arrayListOf(exhibit)
    }
    return rows
}

@Composable
private fun Tile(kind: WidgetKind, size: WidgetSize, examples: Map<WidgetKind, WidgetSource?>?, modifier: Modifier, onClick: () -> Unit) {
    val widgets = LocalAppContainer.current.widgets
    val context = LocalContext.current
    val views by produceState<RemoteViews?>(null, examples, size) {
        value = when {
            examples == null -> null
            // Nothing of one's own to show yet: samples, as in the launcher's list.
            examples[WidgetKind.NOTEBOOK] == null -> RemoteViews(context.packageName, kind.sample)
            else -> widgets.preview(kind, examples[kind], size)
        }
    }
    Column(
        modifier
            .clip(RoundedCornerShape(BnDimens.cardRadius))
            .background(BnTheme.backdrop)
            .clickable(onClickLabel = stringResource(R.string.widget_add), role = Role.Button, onClick = onClick)
            .padding(top = 16.dp, start = 12.dp, end = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.weight(1f), Alignment.Center) {
            Crossfade(views, label = "widget") { drawn -> if (drawn != null) Picture(drawn, size) }
        }
        Box(Modifier.height(40.dp), Alignment.Center) {
            Text(stringResource(kind.title), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** What the launcher would show, made smaller. */
@Composable
private fun Picture(views: RemoteViews, size: WidgetSize) {
    Box(Modifier.size(size.width.dp * SCALE, size.height.dp * SCALE), Alignment.Center) {
        // Light and dark are resolved when it is inflated.
        key(views, LocalConfiguration.current.uiMode) {
            AndroidView(
                factory = { context ->
                    FrameLayout(context).apply {
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                        addView(views.apply(context, this), FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
                    }
                },
                modifier = Modifier.requiredSize(size.width.dp, size.height.dp).graphicsLayer(scaleX = SCALE, scaleY = SCALE),
            )
        }
    }
}

private val GAP = 12.dp
private const val SCALE = 0.64f
private val SMALL = WidgetSize(176, 196)
