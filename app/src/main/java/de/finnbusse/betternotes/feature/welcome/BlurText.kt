package de.finnbusse.betternotes.feature.welcome

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.animate
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import kotlin.math.roundToInt

/**
 * Words that go over into others where they are: the old ones blur and are gone, the new ones come out of the same blur. [room] are
 * the words that may come later: there is room for the tallest of them from the beginning, and nothing below moves.
 */
@Composable
internal fun BlurText(
    text: AnnotatedString,
    style: TextStyle,
    modifier: Modifier = Modifier,
    color: Color = LocalContentColor.current,
    align: Alignment.Horizontal = Alignment.CenterHorizontally,
    maxLines: Int = Int.MAX_VALUE,
    room: List<AnnotatedString> = emptyList(),
) {
    val over = remember { Over(text) }
    over.show(text)
    val spec = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    LaunchedEffect(over.now) { over.run(spec) }
    val measurer = rememberTextMeasurer()
    val said = if (align == Alignment.CenterHorizontally) TextAlign.Center else TextAlign.Start
    Layout(
        content = {
            Text(over.now, Modifier.layoutId(NEW).graphicsLayer { comes(((over.u - .35f) / .65f).coerceIn(0f, 1f)) }, color, textAlign = said, maxLines = maxLines, style = style)
            over.old?.let { old ->
                Text(
                    old, Modifier.layoutId(OLD).clearAndSetSemantics {}.graphicsLayer { comes((1f - over.u / .4f).coerceIn(0f, 1f)) },
                    color, textAlign = said, maxLines = maxLines, style = style,
                )
            }
        },
        modifier = modifier,
    ) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val new = measurables.first { it.layoutId == NEW }.measure(loose)
        val old = measurables.firstOrNull { it.layoutId == OLD }?.measure(loose)
        val tallest = room.maxOfOrNull { measurer.measure(it, style, maxLines = maxLines, constraints = loose).size.height } ?: 0
        // What holds the words takes their size on the way, not at once.
        val u = if (old == null) 1f else over.u.coerceIn(0f, 1f)
        fun between(from: Int, to: Int) = (from + (to - from) * u).roundToInt()
        val width = constraints.constrainWidth(between(old?.width ?: 0, new.width))
        val height = constraints.constrainHeight(maxOf(tallest, between(old?.height ?: 0, new.height)))
        layout(width, height) {
            old?.place(align.align(old.width, width, layoutDirection), 0)
            new.place(align.align(new.width, width, layoutDirection), 0)
        }
    }
}

/** The same for plain words. */
@Composable
internal fun BlurText(
    text: String, style: TextStyle, modifier: Modifier = Modifier, color: Color = LocalContentColor.current,
    align: Alignment.Horizontal = Alignment.CenterHorizontally, maxLines: Int = Int.MAX_VALUE,
) = BlurText(remember(text) { AnnotatedString(text) }, style, modifier, color, align, maxLines)

/** Out of a blur of [dp], as much as it is [here]. */
internal fun GraphicsLayerScope.comes(here: Float, dp: Float = 10f) {
    alpha = here
    val px = (1f - here) * dp * density
    // Less than that is not seen, and costs as much.
    renderEffect = if (px > LEAST_BLUR && here > 0f) BlurEffect(px, px, TileMode.Decal) else null
}

private const val LEAST_BLUR = 2.7f

/** What is said now and what was said before it, and how far the one has gone over into the other. */
@Stable
private class Over(first: AnnotatedString) {
    var now by mutableStateOf(first)
        private set
    var old by mutableStateOf<AnnotatedString?>(null)
        private set
    var u by mutableFloatStateOf(1f)
        private set

    fun show(text: AnnotatedString) {
        if (text == now) return
        // Those that were not seen yet leave no trace.
        if (old == null || u > .5f) old = now
        now = text
        u = 0f
    }

    suspend fun run(spec: FiniteAnimationSpec<Float>) {
        if (old == null) return
        animate(0f, 1f, animationSpec = spec) { value, _ -> u = value }
        old = null
    }
}

private const val NEW = "new"
private const val OLD = "old"
