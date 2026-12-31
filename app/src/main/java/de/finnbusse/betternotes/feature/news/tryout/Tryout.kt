package de.finnbusse.betternotes.feature.news.tryout

import android.animation.ValueAnimator
import android.util.Log
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.feature.news.COMES
import de.finnbusse.betternotes.feature.news.stage.Pictures
import de.finnbusse.betternotes.feature.news.stage.Props
import de.finnbusse.betternotes.feature.news.stage.Words
import de.finnbusse.betternotes.feature.news.stageColors
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Lets one try the feature [id] ([Tryouts]) in the room of its picture: a hand of glass shows it once, then one does it oneself.
 * A touch that begins on the thing belongs to it, every other one goes on to whoever is around. It draws only while something moves
 * and it is [playing]; where animations are switched off it is the finished picture, which one can touch all the same.
 *
 * @param make a new try-out by its name; null when there is none
 * @param onCatch something has caught under the finger of the one who tries it
 * @param onBroken it cannot be shown, for whatever reason: something else has to be
 */
@Composable
internal fun Tryout(
    id: String, modifier: Modifier = Modifier, playing: Boolean = true, make: (String) -> Trial? = Tryouts::of, onCatch: () -> Unit = {},
    onBroken: (String) -> Unit = {},
) {
    BoxWithConstraints(modifier.clipToBounds()) {
        val width = constraints.maxWidth.toFloat()
        val height = constraints.maxHeight.toFloat()
        if (width <= 0f || height <= 0f || !constraints.hasBoundedWidth || !constraints.hasBoundedHeight) return@BoxWithConstraints
        val density = LocalDensity.current.density
        val context = LocalContext.current
        val configuration = LocalConfiguration.current
        val colors = stageColors()
        val key = colors.text * 31 + colors.accent
        val hint = stringResource(R.string.film_print_your_turn)
        val catches by rememberUpdatedState(onCatch)
        val breaks by rememberUpdatedState(onBroken)
        val ground = remember(key) { Color(Glow.ground(colors)) }
        val held = remember(width, height, density, configuration, key) { Held() }
        // Read while drawing only: a new frame composes nothing.
        var frame by remember { mutableIntStateOf(0) }
        val seen = remember(held) { Animatable(0f) }
        LaunchedEffect(held, id) {
            held.guarded({ breaks(id) }) {
                val place = held.place ?: withContext(Dispatchers.Default) {
                    val pictures = Pictures(context, colors, Glow.unitOf(width, height, density))
                    pictures[Props.fingertip]
                    Place(Glow(pictures, width, height, density), Words(hint))
                }
                val trial = checkNotNull(make(id)) { "no try-out for $id" }
                withContext(Dispatchers.Default) {
                    trial.fit(place.glow.wide / 2f, place.glow.high / 2f)
                    trial.prepare(place.glow)
                }
                place.show(trial, isStill = !moves())
                trial.onCatch = { if (place.player?.isShowing == false) catches() }
                held.place = place
                held.wake()
                frame++
                if (seen.value < 1f) seen.animateTo(1f, tween(COMES))
            }
        }
        val lifecycle = LocalLifecycleOwner.current
        LaunchedEffect(held, playing, lifecycle) {
            if (playing) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                held.guarded({ breaks(id) }) {
                    if (moves()) while (true) {
                        var last = 0L
                        while (held.place?.isMoving == true) withFrameNanos { now ->
                            held.place?.advance(if (last == 0L) 0f else ((now - last) / 1e9f).coerceIn(0f, .05f))
                            last = now
                            frame++
                        }
                        // Nothing moves, so nothing is drawn: until somebody touches it, or the hand comes again.
                        val patience = held.place?.player?.patience ?: Long.MAX_VALUE
                        withTimeoutOrNull(patience) { held.touches.receive() } ?: held.place?.showAgain()
                    }
                }
            }
        }
        val touch = Modifier.pointerInput(held) {
            fun touched(what: Place.() -> Boolean): Boolean {
                val place = held.place ?: return false
                var isMine = false
                held.tried({ breaks(id) }) {
                    isMine = place.what()
                    if (isMine) {
                        held.wake()
                        frame++
                    }
                }
                return isMine
            }
            awaitEachGesture {
                val first = awaitFirstDown(requireUnconsumed = true)
                val unit = held.place?.glow?.unit ?: return@awaitEachGesture
                fun x(at: Offset) = (at.x - width / 2f) / unit
                fun y(at: Offset) = (at.y - height / 2f) / unit
                if (!touched { down(x(first.position), y(first.position)) }) return@awaitEachGesture
                first.consume()
                var isMeant = false
                try {
                    while (true) {
                        val change = awaitPointerEvent().changes.firstOrNull { it.id == first.id } ?: break
                        if (change.isConsumed) break
                        touched {
                            for (past in change.historical) move(x(past.position), y(past.position))
                            move(x(change.position), y(change.position))
                            true
                        }
                        change.consume()
                        if (!change.pressed) {
                            isMeant = true
                            break
                        }
                    }
                } finally {
                    touched {
                        up(isMeant)
                        if (!moves()) settle()
                        true
                    }
                }
            }
        }
        // Until it can be drawn one sees what is below it, not a dark surface.
        Canvas(Modifier.fillMaxSize().then(touch).graphicsLayer { alpha = seen.value }) {
            if (frame < 0) return@Canvas
            val place = held.place ?: return@Canvas
            drawRect(ground)
            drawIntoCanvas {
                val canvas = it.nativeCanvas
                val before = canvas.save()
                held.tried({ breaks(id) }) { place.draw(canvas) }
                canvas.restoreToCount(before)
            }
        }
    }
}

/** What is there of a try-out for one size of its room, and the guard round it: it is decoration, so nothing that goes wrong in it may end the app. */
private class Held {
    var place: Place? = null
    val touches = Channel<Unit>(Channel.CONFLATED)

    fun wake() {
        touches.trySend(Unit)
    }

    inline fun tried(onBroken: () -> Unit, what: () -> Unit) {
        try {
            what()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // errors too: a picture there is no room for must not end the app either
            Log.w("BnNews", "a try-out cannot be shown", e)
            place = null
            onBroken()
        }
    }

    suspend inline fun guarded(onBroken: () -> Unit, what: () -> Unit) = tried(onBroken, what)
}

/** Movements are not switched off in the system. */
private fun moves(): Boolean = ValueAnimator.areAnimatorsEnabled()
