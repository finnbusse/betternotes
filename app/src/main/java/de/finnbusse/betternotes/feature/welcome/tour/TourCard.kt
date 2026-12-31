package de.finnbusse.betternotes.feature.welcome.tour

import android.graphics.Paint
import android.graphics.Path
import android.view.accessibility.AccessibilityManager
import androidx.annotation.StringRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.ui.StepContent
import de.finnbusse.betternotes.core.ui.components.BnFloatingSurface
import de.finnbusse.betternotes.feature.editor.chrome.FloatingVisibility
import de.finnbusse.betternotes.feature.news.stage.Writing
import de.finnbusse.betternotes.feature.news.stage.mix
import de.finnbusse.betternotes.feature.welcome.lander.HandText
import kotlin.math.PI
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/** What the card says at one moment: it keeps that while it goes. */
private data class CardWords(val says: TourRun.Says, val move: TourMove?, val byButton: Boolean, val at: Int, val step: Int, val of: Int, val done: Int) {
    val isEnd: Boolean get() = says == TourRun.Says.END || move == null

    @get:StringRes
    val title: Int
        get() = when {
            says == TourRun.Says.END || move == null -> R.string.tour_end
            byButton -> R.string.tour_page_button
            else -> move.title
        }

    @get:StringRes
    val text: Int get() = if (says == TourRun.Says.END || move == null) R.string.tour_end_text else move.text

    @get:StringRes
    val praise: Int get() = Praise[step % Praise.size]
}

private val Praise = intArrayOf(R.string.tour_good_1, R.string.tour_good_2, R.string.tour_good_3, R.string.tour_good_4)

/**
 * The card that says which move comes next. It has two places and is never on its way between them: below the page, and [onTop] while a
 * page is pulled up, which comes where the card would lie. While somebody types ([isTyping]) the keyboard has its place. [onGraph]
 * begins a graph, and [onClose] ends the tour. In a low window ([isLow]) the card is one line.
 */
@Composable
internal fun TourCard(
    tour: TourHost, onTop: Boolean, isNarrow: Boolean, isLow: Boolean, isTyping: Boolean, modifier: Modifier, strength: () -> Float,
    onGraph: () -> Unit, onClose: () -> Unit,
) {
    val run = tour.run
    // The last one goes with what it said.
    val last = remember { arrayOfNulls<CardWords>(1) }
    val now by remember(tour, run, onTop, isTyping) {
        derivedStateOf {
            if (run == null || isTyping || !tour.isShown) return@derivedStateOf null
            val words = CardWords(run.says, run.asked, tour.pageByButton && run.move == TourMove.PAGE, run.at, run.stepAt, run.stepCount, run.done)
            words.takeIf { (it.move == TourMove.PAGE) == onTop }
        }
    }
    now?.let { last[0] = it }
    val words = last[0]
    FloatingVisibility(now != null, modifier, origin = if (onTop) Alignment.TopCenter else Alignment.BottomCenter) {
        if (words != null) Card(
            tour, words, isNarrow, isLow, onGraph, onClose,
            Modifier.graphicsLayer { alpha = strength() }.onGloballyPositioned { if (onTop) tour.topCard = it.boundsInRoot() else tour.card = it.boundsInRoot() },
        )
    }
    DisposableEffect(now != null) { onDispose { if (onTop) tour.topCard = Rect.Zero else tour.card = Rect.Zero } }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Card(tour: TourHost, words: CardWords, isNarrow: Boolean, isLow: Boolean, onGraph: () -> Unit, onClose: () -> Unit, modifier: Modifier) {
    val isEnd = words.isEnd
    val hears = rememberIsRead()
    val buttons = @Composable {
        if (isEnd) {
            Button(onClose, ButtonDefaults.shapes()) { Text(stringResource(R.string.tour_end_close)) }
        } else {
            if (hears) TextButton(tour::pass, ButtonDefaults.shapes()) { Text(stringResource(R.string.welcome_next)) }
            TextButton(onClose, ButtonDefaults.shapes()) {
                Text(stringResource(R.string.tour_skip), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    val says = @Composable { place: Modifier ->
        StepContent(words, place, depth = { it.at }, contentKey = { listOf(it.says, it.title) }, sized = true) { mine ->
            if (mine.says == TourRun.Says.GOOD) Praised(stringResource(mine.praise), isLow) else Asked(tour, mine, isLow, onGraph)
        }
    }
    BnFloatingSurface(
        modifier.withoutPalm { tour.isDrawing }.semantics { liveRegion = LiveRegionMode.Polite },
        shape = RoundedCornerShape(28.dp),
    ) {
        if (isNarrow && !isLow) {
            Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 4.dp, bottom = 16.dp)) {
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Tally(words)
                    Spacer(Modifier.weight(1f))
                    if (!isEnd) buttons()
                }
                says(Modifier.fillMaxWidth().padding(end = 12.dp))
                if (isEnd) Box(Modifier.align(Alignment.End).padding(top = 8.dp, end = 8.dp)) { buttons() }
            }
        } else {
            Row(
                Modifier.widthIn(max = if (isLow) 760.dp else 600.dp).fillMaxWidth()
                    .padding(start = 24.dp, end = if (isEnd) 16.dp else 12.dp, top = if (isLow) 4.dp else 14.dp, bottom = if (isLow) 4.dp else 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Tally(words)
                says(Modifier.weight(1f).padding(horizontal = 20.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) { buttons() }
            }
        }
    }
}

/** The move, one quiet sentence about it, and for a graph the two ways to one. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Asked(tour: TourHost, words: CardWords, isLow: Boolean, onGraph: () -> Unit) {
    val title = @Composable { Text(stringResource(words.title), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMediumEmphasized) }
    val ways = @Composable {
        Button(tour::drawExample, ButtonDefaults.shapes()) { Text(stringResource(R.string.tour_graph_example)) }
        TextButton(onGraph, ButtonDefaults.shapes()) { Text(stringResource(R.string.tour_graph_own)) }
    }
    val isGraph = words.move == TourMove.GRAPH && !words.isEnd
    if (isLow) {
        FlowRow(Modifier.fillMaxWidth().heightIn(min = 48.dp), Arrangement.spacedBy(8.dp), Arrangement.Center, itemVerticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.padding(end = 8.dp)) { title() }
            if (isGraph) ways()
        }
        return
    }
    Column(Modifier.fillMaxWidth().heightIn(min = 52.dp), Arrangement.spacedBy(2.dp, Alignment.CenterVertically)) {
        title()
        Text(stringResource(words.text), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        if (isGraph) FlowRow(Modifier.padding(top = 8.dp), Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) { ways() }
    }
}

/** The answer of the card, written by hand, with a tick in front of it. */
@Composable
private fun Praised(word: String, isLow: Boolean) {
    val written = remember { Animatable(0f) }
    val spec = MaterialTheme.motionScheme.slowEffectsSpec<Float>()
    LaunchedEffect(Unit) { written.animateTo(1f, spec) }
    val ink = MaterialTheme.colorScheme.primary
    Row(Modifier.heightIn(min = if (isLow) 48.dp else 52.dp).clearAndSetSemantics { contentDescription = word }, verticalAlignment = Alignment.CenterVertically) {
        val tick = remember { TickLine }
        Spacer(Modifier.size(26.dp, 24.dp).drawBehind { drawInk(tick, (written.value * 2.4f).coerceAtMost(1f), ink) })
        Spacer(Modifier.width(10.dp))
        HandText(word, size = 30.sp, thick = 1.15f, color = { ink }, upTo = { ((written.value - .3f) / .7f).coerceIn(0f, 1f) })
    }
}

/**
 * How far one is, counted as on paper: a stroke for each step, and the fifth goes across. What is done is written in ink, what is to
 * come is there faintly, and the one that comes next a little less so.
 */
@Composable
private fun Tally(words: CardWords) {
    val progress = stringResource(R.string.tour_progress, (words.step + 1).coerceAtMost(words.of), words.of)
    val written by animateFloatAsState(words.done.toFloat(), MaterialTheme.motionScheme.slowEffectsSpec(), label = "tally")
    val ink = MaterialTheme.colorScheme.primary
    val faint = MaterialTheme.colorScheme.onSurfaceVariant
    Spacer(
        Modifier.size(TallyWidth.dp, 28.dp).semantics { contentDescription = progress }.drawBehind {
            for (i in 0 until words.of) {
                val line = if (i == 4) AcrossLine else UprightLines[i % UprightLines.size]
                val there = (written - i).coerceIn(0f, 1f)
                if (there < 1f) drawInk(line, 1f, faint.copy(alpha = if (i == words.step) .5f else .22f))
                drawInk(line, there, ink)
            }
        },
    )
}

private const val TallyWidth = 44

/** A line of ink in a space of 1 x 1: `x, y` and how wide it is there, for [n] pieces of the way. */
private class InkLine(private val of: (Float) -> Triple<Float, Float, Float>) {
    private var line: Writing.Stroke? = null
    private var width = 0f
    private var height = 0f

    /** It as large as [w] x [h] px, with [thick] px for a width of 1. */
    fun sized(w: Float, h: Float, thick: Float): Writing.Stroke {
        line?.let { if (width == w && height == h) return it }
        width = w
        height = h
        val n = 24
        val x = FloatArray(n + 1)
        val y = FloatArray(n + 1)
        val wide = FloatArray(n + 1)
        val at = FloatArray(n + 1)
        for (i in 0..n) {
            val (px, py, t) = of(i / n.toFloat())
            x[i] = px * w
            y[i] = py * h
            wide[i] = t * thick
            at[i] = if (i == 0) 0f else at[i - 1] + hypot(x[i] - x[i - 1], y[i] - y[i - 1])
        }
        for (i in 0..n) at[i] /= at[n].coerceAtLeast(1e-3f)
        return Writing.Stroke(x, y, wide, at).also { line = it }
    }
}

/** Four strokes as a hand puts them side by side: none like the other. */
private val UprightLines = listOf(floatArrayOf(.13f, .06f, .09f, .95f), floatArrayOf(.36f, .11f, .33f, .98f), floatArrayOf(.60f, .03f, .55f, .92f), floatArrayOf(.83f, .09f, .79f, .97f)).map { (x0, y0, x1, y1) ->
    InkLine { u -> Triple(mix(x0, x1, u) + .02f * sin(PI.toFloat() * u), mix(y0, y1, u), 1f - .35f * u) }
}
private val AcrossLine = InkLine { u -> Triple(mix(-.02f, 1f, u), mix(.80f, .20f, u) + .05f * sin(2f * PI.toFloat() * u), 1f - .3f * u) }
private val TickLine = InkLine { u ->
    if (u < .32f) {
        val v = u / .32f
        Triple(mix(.04f, .34f, v), mix(.52f, .92f, v * v * .35f + v * .65f), 1.1f)
    } else {
        val v = (u - .32f) / .68f
        Triple(mix(.34f, .98f, v), mix(.92f, .06f, v) + .07f * sin(PI.toFloat() * v), 1.1f - .45f * v)
    }
}

private val inkPaint = Paint(Paint.ANTI_ALIAS_FLAG)
private val inkPath = Path()

private fun DrawScope.drawInk(line: InkLine, upTo: Float, color: Color) {
    if (upTo <= 0f) return
    val stroke = line.sized(size.width, size.height, 3.1f * density)
    inkPaint.color = color.toArgb()
    drawIntoCanvas {
        if (upTo >= 1f) {
            it.nativeCanvas.drawPath(stroke.whole, inkPaint)
        } else {
            inkPath.rewind()
            stroke.into(inkPath, upTo)
            it.nativeCanvas.drawPath(inkPath, inkPaint)
        }
    }
}

/** The hand that holds the pen rests on whatever is below: while [writes] says so it presses nothing here. */
private fun Modifier.withoutPalm(writes: () -> Boolean): Modifier = pointerInput(writes) {
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (writes()) for (change in event.changes) if (change.type == PointerType.Touch) change.consume()
        }
    }
}

/** Somebody hears the screen instead of looking at it. */
@Composable
private fun rememberIsRead(): Boolean {
    val manager = LocalContext.current.getSystemService(AccessibilityManager::class.java) ?: return false
    var isOn by remember(manager) { mutableStateOf(manager.isTouchExplorationEnabled) }
    DisposableEffect(manager) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { isOn = it }
        manager.addTouchExplorationStateChangeListener(listener)
        onDispose { manager.removeTouchExplorationStateChangeListener(listener) }
    }
    return isOn
}

/** What comes from below in the same place stays above [card] (px of the root) while that is there: read only while placing. */
internal fun Modifier.above(card: () -> Rect, gap: Dp): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    layout(placeable.width, placeable.height) {
        val top = coordinates?.positionInRoot()?.y ?: 0f
        val it = card()
        val over = if (it.isEmpty || top > it.bottom) 0f else top + placeable.height + gap.toPx() - it.top
        placeable.place(0, -over.coerceAtLeast(0f).roundToInt())
    }
}
