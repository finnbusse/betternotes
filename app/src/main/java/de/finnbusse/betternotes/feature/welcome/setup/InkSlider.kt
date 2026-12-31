package de.finnbusse.betternotes.feature.welcome.setup

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.library.components.rememberHaptics
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * A track of ink from 0 to 1 with a place for each of [names]. [value] is read while drawing, and [onChange] says it live, as fine as
 * the finger moves; let go, the knob springs to the nearest name and [onDone] says which. While it is held it is glass.
 */
@Composable
internal fun InkSlider(label: String, names: List<String>, value: () -> Float, onChange: (Float) -> Unit, onDone: (Int) -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val haptics = rememberHaptics()
    val scope = rememberCoroutineScope()
    val motion = MaterialTheme.motionScheme
    val last = names.lastIndex
    fun nearest(at: Float) = (at * last).roundToInt().coerceIn(0, last)

    var isHeld by remember { mutableStateOf(false) }
    val glass = remember { Animatable(0f) }
    LaunchedEffect(isHeld) { glass.animateTo(if (isHeld) 1f else 0f, motion.fastSpatialSpec()) }
    val change by rememberUpdatedState(onChange)
    val done by rememberUpdatedState(onDone)
    val gliding = remember { arrayOfNulls<Job>(1) }
    var name by remember { mutableStateOf(nearest(value())) }

    fun say(at: Float) {
        change(at)
        val now = nearest(at)
        if (now != name) {
            name = now
            haptics.tick()
        }
    }

    fun rest(at: Int) {
        done(at)
        gliding[0]?.cancel()
        gliding[0] = scope.launch { animate(value(), at / last.toFloat(), animationSpec = motion.fastSpatialSpec()) { now, _ -> say(now.coerceIn(0f, 1f)) } }
    }

    val ground = answerGround
    val dark = BnTheme.isDark
    Column(modifier) {
        Canvas(
            Modifier.fillMaxWidth().height(48.dp)
                .pointerInput(last) {
                    val inset = KNOB.toPx() / 2f
                    val way = size.width - inset * 2f
                    awaitEachGesture {
                        val first = awaitFirstDown()
                        // It takes the shape of glass before one knows what the finger wants.
                        isHeld = true
                        try {
                            var far = 0f
                            val begun = awaitHorizontalTouchSlopOrCancellation(first.id) { it, over ->
                                it.consume()
                                far = over
                            }
                            if (begun == null) {
                                // Only touched: it goes to what lies there.
                                if (currentEvent.changes.none { it.pressed } && currentEvent.changes.none { it.isConsumed }) rest(nearest((first.position.x - inset) / way))
                                return@awaitEachGesture
                            }
                            gliding[0]?.cancel()
                            // Gripped at the knob it stays where the finger has it; anywhere else it comes there first.
                            val at = (first.position.x - inset) / way
                            var hand = if (abs(at - value()) * way < 28.dp.toPx()) value() else at
                            hand += far / way
                            say(hand.coerceIn(0f, 1f))
                            horizontalDrag(begun.id) {
                                hand += it.positionChange().x / way
                                it.consume()
                                say(hand.coerceIn(0f, 1f))
                            }
                            rest(nearest(value()))
                        } finally {
                            isHeld = false
                        }
                    }
                }
                .semantics {
                    contentDescription = label
                    stateDescription = names[name]
                    progressBarRangeInfo = ProgressBarRangeInfo(name / last.toFloat(), 0f..1f, last - 1)
                    setProgress {
                        rest(nearest(it))
                        true
                    }
                },
        ) {
            val inset = KNOB.toPx() / 2f
            val at = inset + (size.width - inset * 2f) * value()
            track(ground, scheme.primary, at)
            for (i in 0..last) {
                val x = inset + (size.width - inset * 2f) * i / last
                drawCircle(if (x < at) scheme.onPrimary.copy(alpha = .5f) else scheme.outline.copy(alpha = .7f), 1.5.dp.toPx(), Offset(x, center.y))
            }
            knob(at, glass.value, scheme.primary, ground, dark)
        }
        Names(names, name)
    }
}

/** The track: what lies before the knob is ink. Lines get thicker towards the bold end, as those of the pen do. */
private fun DrawScope.track(ground: Color, ink: Color, at: Float, thick: Float = 1f) {
    val h = 10.dp.toPx() * thick
    val round = CornerRadius(h / 2f)
    drawRoundRect(ground, Offset(0f, center.y - h / 2f), Size(size.width, h), round)
    drawRoundRect(ink, Offset(0f, center.y - h / 2f), Size(at, h), round)
}

/** The knob, a drop of ink; held ([glass] 1) it is larger and clear, and what lies under it is seen larger in it. */
private fun DrawScope.knob(at: Float, glass: Float, ink: Color, ground: Color, dark: Boolean) {
    val clear = glass.coerceIn(0f, 1f)
    val w = lerp(KNOB.toPx(), 52.dp.toPx(), glass)
    val h = lerp(26.dp.toPx(), 36.dp.toPx(), glass)
    val rect = Rect(Offset(at - w / 2f, center.y - h / 2f), Size(w, h))
    val round = CornerRadius(h / 2f)
    // a soft shadow, as far as it is glass
    for (i in 3 downTo 1) {
        val more = i * 1.6.dp.toPx()
        drawRoundRect(
            Color.Black.copy(alpha = (if (dark) .16f else .045f) * clear), Offset(rect.left - more, rect.top - more + 2.dp.toPx()), Size(w + more * 2, h + more * 2), CornerRadius(h / 2f + more),
        )
    }
    if (clear > 0f) {
        val pane = Path().apply { addRoundRect(RoundRect(rect, round)) }
        clipPath(pane) {
            drawRect(if (dark) Color(0xFF26241F) else Color(0xFFF6F4EF), rect.topLeft, rect.size, alpha = clear)
            track(ground, ink, at, 1.55f)
            drawRect(
                Brush.verticalGradient(
                    0f to Color.White.copy(alpha = if (dark) .20f else .75f), .42f to Color.White.copy(alpha = .02f), 1f to Color.White.copy(alpha = if (dark) .08f else .35f),
                    startY = rect.top, endY = rect.bottom,
                ),
                rect.topLeft, rect.size, alpha = clear,
            )
        }
        val line = 1.25.dp.toPx()
        drawRoundRect(
            Brush.verticalGradient(
                listOf(Color.White.copy(alpha = if (dark) .55f else 1f), if (dark) Color.White.copy(alpha = .14f) else Color.Black.copy(alpha = .14f)), startY = rect.top, endY = rect.bottom,
            ),
            rect.topLeft + Offset(line / 2f, line / 2f), Size(w - line, h - line), round, clear, Stroke(line),
        )
    }
    if (clear < 1f) drawRoundRect(ink, rect.topLeft, rect.size, round, alpha = 1f - clear)
}

/** The names under their places; the first one begins with the track and the last one ends with it. */
@Composable
private fun Names(names: List<String>, now: Int) {
    val scheme = MaterialTheme.colorScheme
    Layout(
        content = {
            names.forEachIndexed { i, name ->
                Text(
                    name, color = if (i == now) scheme.onSurface else scheme.onSurfaceVariant,
                    style = if (i == now) MaterialTheme.typography.labelLargeEmphasized else MaterialTheme.typography.labelLarge, maxLines = 1,
                )
            }
        },
        modifier = Modifier.fillMaxWidth().clearAndSetSemantics {},
    ) { measurables, constraints ->
        val placed = measurables.map { it.measure(Constraints(maxWidth = constraints.maxWidth / names.size)) }
        val width = constraints.maxWidth
        layout(width, placed.maxOf { it.height }) {
            placed.forEachIndexed { i, it ->
                it.place(((width - it.width) * i / names.lastIndex.toFloat()).roundToInt(), 0)
            }
        }
    }
}

private val KNOB = 34.dp
