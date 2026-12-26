package de.finnbusse.betternotes.feature.widget

import android.view.View
import android.widget.FrameLayout
import android.widget.RemoteViews
import androidx.compose.foundation.ScrollState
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
import de.finnbusse.betternotes.core.ui.StepContent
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

/** Brings a widget to the home screen. One after the other: while the launcher is asked for one, there is no second. */
@Composable
internal fun rememberWidgetPlacing(): (WidgetKind, WidgetSource?) -> Unit {
    val widgets = LocalAppContainer.current.widgets
    val scope = rememberCoroutineScope()
    var placing by remember { mutableStateOf(false) }
    return { kind, source ->
        if (!placing) {
            placing = true
            scope.launch { widgets.pin(kind, source) }.invokeOnCompletion { placing = false }
        }
    }
}

/** The widgets there are, drawn with the user's own notebooks. One tap places one; for a notebook or a folder it is asked which. */
@Composable
internal fun WidgetsSheet(onPlace: (WidgetKind, WidgetSource?) -> Unit, onDismiss: () -> Unit) {
    val widgets = LocalAppContainer.current.widgets
    var asking by rememberSaveable { mutableStateOf<WidgetKind?>(null) }
    // Back from the question the gallery stands as it was.
    val examples by produceState<Map<WidgetKind, WidgetSource?>?>(null) { value = widgets.examples() }
    val scroll = rememberScrollState()
    LibrarySheet(
        stringResource(asking?.let { question(it, foldersOnly = true) } ?: R.string.widget_add),
        onDismiss,
        toTheEdge = true,
        onBack = if (asking == null) null else ({ asking = null }),
    ) {
        StepContent(asking, Modifier.weight(1f, fill = false), depth = { if (it == null) 0 else 1 }) { kind ->
            if (kind == null) {
                Gallery(examples, scroll) { if (it == WidgetKind.NOTEBOOK || it == WidgetKind.FOLDER) asking = it else onPlace(it, it.source) }
            } else {
                Column(Modifier.fillMaxWidth()) {
                    WidgetChoice(kind, current = null, foldersOnly = true) {
                        onPlace(kind, it)
                        asking = null
                    }
                }
            }
        }
    }
}

@Composable
private fun Gallery(examples: Map<WidgetKind, WidgetSource?>?, scroll: ScrollState, onPick: (WidgetKind) -> Unit) {
    BoxWithConstraints(Modifier.verticalScroll(scroll).padding(bottom = sheetFoot())) {
        val columns = if (maxWidth >= 560.dp) 2 else 1
        val column = (maxWidth - GAP * (columns - 1)) / columns
        val kinds = examples?.keys ?: WidgetKind.entries
        Column(Modifier.graphicsLayer { alpha = if (examples == null) 0f else 1f }, verticalArrangement = Arrangement.spacedBy(GAP)) {
            for (row in kinds.chunked(columns)) {
                Row(Modifier.height(row.maxOf { it.usualSize.height }.dp * SCALE + 72.dp), horizontalArrangement = Arrangement.spacedBy(GAP)) {
                    for (kind in row) Tile(kind, examples, Modifier.width(column).fillMaxHeight()) { onPick(kind) }
                }
            }
        }
    }
}

@Composable
private fun Tile(kind: WidgetKind, examples: Map<WidgetKind, WidgetSource?>?, modifier: Modifier, onClick: () -> Unit) {
    val widgets = LocalAppContainer.current.widgets
    val context = LocalContext.current
    val views by produceState<RemoteViews?>(null, examples) {
        value = when {
            examples == null -> null
            // Nothing of one's own to show yet: samples, as in the launcher's list.
            examples[WidgetKind.NOTEBOOK] == null -> RemoteViews(context.packageName, kind.sample)
            else -> widgets.preview(kind, examples[kind], kind.usualSize)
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
            StepContent(views) { drawn -> if (drawn != null) Picture(drawn, kind.usualSize) }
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
