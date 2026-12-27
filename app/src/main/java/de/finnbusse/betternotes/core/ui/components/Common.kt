package de.finnbusse.betternotes.core.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SnackbarVisuals
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import de.finnbusse.betternotes.core.ui.layoutBy
import de.finnbusse.betternotes.core.ui.theme.BnDimens
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import kotlinx.coroutines.delay

/** Material Symbols icon from `res/drawable/ms_*.xml` (add new ones with `scripts/icon <name>`). */
@Composable
fun BnIcon(
    @DrawableRes id: Int,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
) {
    Icon(painterResource(id), contentDescription, modifier, tint)
}

/** The large rounded surface that carries a screen's main content on top of the backdrop. */
@Composable
fun BnPane(
    modifier: Modifier = Modifier,
    color: Color = BnTheme.pane,
    content: @Composable () -> Unit,
) {
    Surface(modifier = modifier, shape = RoundedCornerShape(BnDimens.paneRadius), color = color, content = content)
}

/**
 * Calm empty state: serif headline, one supporting sentence and an optional action. Under a
 * sheet header that already shows the serif, pass `MaterialTheme.typography.titleMediumEmphasized`
 * as [titleStyle] (the serif appears at most once per view).
 */
@Composable
fun EmptyState(
    @DrawableRes icon: Int,
    title: String,
    message: String,
    modifier: Modifier = Modifier,
    titleStyle: TextStyle = BnTheme.type.headlineSerif,
    action: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier = modifier.padding(32.dp).widthIn(max = 420.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        // Decoration, not an action: never the ink colour.
        BnIcon(icon, null, Modifier.size(40.dp), MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(20.dp))
        Text(title, style = titleStyle, color = MaterialTheme.colorScheme.onSurface, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(message, style = MaterialTheme.typography.bodyLarge.copy(lineBreak = LineBreak.Heading), color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        if (action != null) {
            Spacer(Modifier.height(24.dp))
            action()
        }
    }
}

/** Shows nothing for the first 300ms, then a neutral [LoadingIndicator] (for content that is still loading). */
@Composable
fun DelayedLoading(modifier: Modifier = Modifier) {
    var show by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(300)
        show = true
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        if (show) LoadingIndicator(color = MaterialTheme.colorScheme.onSurface)
    }
}

/**
 * The short messages of the app, soft 20dp corners. In the dark they are a floating surface like the
 * bars of the editor, with the action in the colour actions have there; in the light they are dark.
 */
@Composable
fun BnSnackbarHost(state: SnackbarHostState, modifier: Modifier = Modifier) {
    SnackbarHost(state, modifier) { data ->
        val scheme = MaterialTheme.colorScheme
        if (!BnTheme.isDark) {
            Snackbar(data, Modifier.coversCanvas(8.dp), shape = MessageShape, actionColor = scheme.inversePrimary)
            return@SnackbarHost
        }
        BnFloatingSurface(Modifier.padding(MessageMargin), shape = MessageShape) {
            Snackbar(
                data,
                Modifier.insideHairline(),
                shape = RectangleShape,
                containerColor = BnTheme.floating,
                contentColor = scheme.onSurface,
                actionColor = scheme.primary,
                dismissActionContentColor = scheme.onSurfaceVariant,
            )
        }
    }
}

/** A message that has its time even when something else has to be said in between ([makeWay]). */
abstract class StandingMessage(override val message: String) : SnackbarVisuals {
    override val withDismissAction get() = false
    internal var wasPushedAside = false
}

/** One that offers something back. */
private class StandingOffer(message: String, override val actionLabel: String) : StandingMessage(message) {
    override val duration get() = SnackbarDuration.Short
}

/** Says [message] and offers [action]: true when somebody wanted that. What pushes it aside ([makeWay]) only comes before it. */
suspend fun SnackbarHostState.offer(message: String, action: String): Boolean = offer(StandingOffer(message, action))

/** Says [message]: true when somebody wanted what it offers. */
suspend fun SnackbarHostState.offer(message: StandingMessage): Boolean {
    while (true) {
        message.wasPushedAside = false
        if (showSnackbar(message) == SnackbarResult.ActionPerformed) return true
        if (!message.wasPushedAside) return false
    }
}

/** The message that is there goes at once, for one about what has just happened. */
fun SnackbarHostState.makeWay() {
    val shown = currentSnackbarData ?: return
    (shown.visuals as? StandingMessage)?.wasPushedAside = true
    shown.dismiss()
}

/** As [makeWay], when the one that is there comes back afterwards. */
fun SnackbarHostState.interrupt() {
    if (currentSnackbarData?.visuals is StandingMessage) makeWay()
}

private val MessageShape = RoundedCornerShape(20.dp)

/** What a [Snackbar] keeps free around itself. */
private val MessageMargin = 12.dp

/** Margin, corners and shadow are those of the surface around it: what is in that ends at its hairline. */
private fun Modifier.insideHairline(): Modifier {
    val hairline = 1.dp
    return padding(hairline).clip(RoundedCornerShape(20.dp - hairline)).layoutBy("insideHairline") { measurable, constraints ->
        val margin = MessageMargin.roundToPx() + hairline.roundToPx()
        val message = measurable.measure(constraints.offset(margin * 2, margin * 2))
        layout(message.width - margin * 2, message.height - margin * 2) { message.place(-margin, -margin) }
    }
}
