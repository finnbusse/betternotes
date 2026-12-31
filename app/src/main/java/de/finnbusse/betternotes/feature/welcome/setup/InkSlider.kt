package de.finnbusse.betternotes.feature.welcome.setup

import androidx.compose.animation.core.animate
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.feature.library.components.rememberHaptics
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * The slider of Material in its medium size, from 0 to 1 with a place for each of [names]. [onChange] says the [value] live, as fine
 * as the finger moves; let go, the handle springs to the nearest name and [onDone] says which.
 */
@Composable
internal fun InkSlider(label: String, names: List<String>, value: () -> Float, onChange: (Float) -> Unit, onDone: (Int) -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val haptics = rememberHaptics()
    val scope = rememberCoroutineScope()
    val spring = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
    val last = names.lastIndex
    fun nearest(at: Float) = (at * last).roundToInt().coerceIn(0, last)

    val state = remember { SliderState(value()) }
    val touches = remember { MutableInteractionSource() }
    val isPulled by touches.collectIsDraggedAsState()
    val gliding = remember { arrayOfNulls<Job>(1) }
    var hand by remember { mutableFloatStateOf(value()) }
    var name by remember { mutableIntStateOf(nearest(value())) }

    fun say(at: Float) {
        state.value = at
        onChange(at)
        val now = nearest(at)
        if (now != name) {
            name = now
            haptics.tick()
        }
    }

    fun rest(at: Int) {
        onDone(at)
        gliding[0]?.cancel()
        gliding[0] = scope.launch { animate(state.value, at / last.toFloat(), animationSpec = spring) { now, _ -> say(now.coerceIn(0f, 1f)) } }
    }

    Column(modifier) {
        Slider(
            state = state,
            onValueChange = {
                hand = it
                // Only touched, it glides there from where it is.
                if (isPulled) {
                    gliding[0]?.cancel()
                    say(it)
                }
            },
            onValueChangeFinished = { rest(nearest(hand)) },
            interactionSource = touches,
            thumb = { SliderDefaults.Thumb(touches, thumbSize = DpSize(4.dp, HANDLE)) },
            track = {
                SliderDefaults.Track(
                    state, trackCornerSize = CORNER, drawStopIndicator = null,
                    modifier = Modifier.height(TRACK).drawWithContent {
                        drawContent()
                        val inset = CORNER.toPx()
                        val gone = size.width * state.value
                        for (i in 0..last) {
                            val x = inset + (size.width - inset * 2f) * i / last
                            // the handle stands on its place
                            if (abs(size.width * i / last - gone) < inset * 1.5f) continue
                            drawCircle(if (x < gone) scheme.onPrimary else scheme.onSecondaryContainer, 2.dp.toPx(), Offset(x, center.y))
                        }
                    },
                )
            },
            modifier = Modifier.focusProperties { canFocus = false }.clearAndSetSemantics {
                contentDescription = label
                stateDescription = names[name]
                progressBarRangeInfo = ProgressBarRangeInfo(name / last.toFloat(), 0f..1f, last - 1)
                setProgress {
                    rest(nearest(it))
                    true
                }
            },
        )
        Names(names, name, Modifier.padding(top = 4.dp))
    }
}

/** The names under their places; the first one begins with the track and the last one ends with it. */
@Composable
private fun Names(names: List<String>, now: Int, modifier: Modifier) {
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
        modifier = modifier.fillMaxWidth().clearAndSetSemantics {},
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

/** The medium size of Material's slider. */
private val TRACK = 40.dp
private val HANDLE = 52.dp
private val CORNER = 12.dp
