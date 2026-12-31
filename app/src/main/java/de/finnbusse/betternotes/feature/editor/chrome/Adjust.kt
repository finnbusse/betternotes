package de.finnbusse.betternotes.feature.editor.chrome

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.ui.StepContent
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.core.ui.components.BnIconButton
import de.finnbusse.betternotes.core.ui.untouched
import kotlinx.coroutines.delay

// In front what one does, behind it what one sets: the last row of a menu or of the window of a tool leads to a
// second page in the same window. There is no third one (docs/DESIGN.md, "The kit").

/**
 * The row that leads on. [title] is the name of the page behind it, too; [now] says in small what applies at the moment.
 */
@Composable
internal fun AdjustRow(title: String, now: String?, onClick: () -> Unit, modifier: Modifier = Modifier, @DrawableRes icon: Int = R.drawable.ms_tune) = MenuRow(
    title,
    modifier,
    supporting = now,
    icon = icon,
    onClick = onClick,
    trailing = { BnIcon(R.drawable.ms_chevron_right, null, Modifier.size(20.dp), MaterialTheme.colorScheme.onSurfaceVariant) },
)

/**
 * The front of a menu or of the window of a tool ([page] is null) and the pages behind it, each as large as what it shows.
 *
 * Back goes to the front; from there it belongs to whoever opened the window. The second of two quick taps means
 * nothing, on either way: what has come lies where something else was tapped.
 */
@Composable
internal fun <P : Any> AdjustSteps(page: P?, onBack: () -> Unit, modifier: Modifier = Modifier, content: @Composable (P?) -> Unit) {
    BackHandler(enabled = page != null, onBack = onBack)
    val doubleTap = LocalViewConfiguration.current.doubleTapTimeoutMillis
    var seen by remember { mutableStateOf(page) }
    LaunchedEffect(page) {
        if (seen != page) delay(doubleTap)
        seen = page
    }
    StepContent(page, modifier.untouched(seen != page), depth = { if (it == null) 0 else 1 }, sized = true, content = content)
}

/**
 * One page behind an [AdjustRow]: the way back, its name, and under it [content] in groups (`BnListGroup`), applied at
 * once and without a "Done". What has no room scrolls under the name, so the height has to have an end: in a menu that
 * has none of its own [modifier] brings it, together with the width.
 */
@Composable
internal fun AdjustPage(title: String, onBack: () -> Unit, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    // One thing after the other, though the menu may lie over a toolbar whose tools are as high up as its first line.
    Column(modifier.semantics { paneTitle = title; isTraversalGroup = true }) {
        Row(Modifier.padding(start = HeadInset), verticalAlignment = Alignment.CenterVertically) {
            BnIconButton(R.drawable.ms_arrow_back, stringResource(R.string.action_back), onBack)
            Spacer(Modifier.width(HeadInset))
            Text(
                title,
                Modifier.semantics { heading() },
                MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.titleMediumEmphasized,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        val scroll = rememberScrollState()
        Column(
            Modifier.padding(top = 4.dp).fadesWhereItGoesOn(scroll).verticalScroll(scroll),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = content,
        )
    }
}

/** So the arrow stands over the icons of the rows, and the name over their words. */
private val HeadInset = 5.dp

/** What [scroll] has beyond an edge goes softly there, and nothing fades where nothing follows. */
private fun Modifier.fadesWhereItGoesOn(scroll: ScrollState): Modifier = this
    .graphicsLayer { compositingStrategy = if (scroll.maxValue > 0) CompositingStrategy.Offscreen else CompositingStrategy.Auto }
    .drawWithContent {
        drawContent()
        val fade = PageFade.toPx().coerceAtMost(size.height / 3f)
        fun edge(hidden: Int, top: Float, outer: Float, inner: Float) {
            val shown = 1f - (hidden / fade).coerceIn(0f, 1f)
            if (shown < 1f) drawRect(
                Brush.verticalGradient(listOf(Color.Black.copy(alpha = shown), Color.Black), outer, inner),
                Offset(0f, top),
                Size(size.width, fade),
                blendMode = BlendMode.DstIn,
            )
        }
        edge(scroll.value, 0f, 0f, fade)
        edge(scroll.maxValue - scroll.value, size.height - fade, size.height, size.height - fade)
    }

private val PageFade = 16.dp
