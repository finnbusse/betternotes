package de.finnbusse.betternotes.feature.welcome.setup

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.animate
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import de.finnbusse.betternotes.feature.welcome.WelcomePlace
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Where one is between the pages: [at] is the number of a [WelcomePlace], or between two of them while a finger or a spring moves the
 * pages. Read [at] only while laying out and drawing.
 */
@Stable
internal class SetupWalk(place: WelcomePlace) {
    var at by mutableFloatStateOf(place.ordinal.toFloat())
        private set
    private var speed = 0f
    private var moving: Job? = null

    /** A finger holds the pages. */
    var isHeld by mutableStateOf(false)
        private set
    private var pulled = 0f

    /** The pages that are seen now. */
    val seen: List<WelcomePlace> by derivedStateOf {
        (floor(at).toInt()..ceil(at).toInt()).filter { it in FIRST..LAST && abs(it - at) < GONE }.map { WelcomePlace.entries[it] }
    }

    /** Lets the pages glide to [place], as fast as they are. */
    fun glide(place: WelcomePlace, scope: CoroutineScope, spec: FiniteAnimationSpec<Float>) {
        if (isHeld) return
        moving?.cancel()
        moving = scope.launch {
            animate(at, place.ordinal.toFloat(), speed, spec) { value, velocity ->
                at = value
                speed = velocity
            }
            speed = 0f
        }
    }

    /** Is somebody still on the way to [place]? */
    fun isAt(place: WelcomePlace): Boolean = !isHeld && abs(at - place.ordinal) < .004f

    private fun hold() {
        moving?.cancel()
        isHeld = true
        pulled = at
        speed = 0f
    }

    private fun pull(by: Float) {
        pulled += by
        at = if (pulled < FIRST) FIRST - band(FIRST - pulled) else if (pulled > LAST) LAST + band(pulled - LAST) else pulled
    }

    /** The place the pages would go to when they are let go now, [speed] pages a second. */
    private fun letGo(from: WelcomePlace, speed: Float): WelcomePlace {
        isHeld = false
        this.speed = speed
        val by = at - from.ordinal
        val to = when {
            speed < -FLING && by < 0f -> -1
            speed > FLING && by > 0f -> 1
            abs(speed) > FLING -> 0
            else -> by.roundToInt().coerceIn(-1, 1).let { if (it == 0 && abs(by) > .36f) (if (by < 0f) -1 else 1) else it }
        }
        return WelcomePlace.entries[(from.ordinal + to).coerceIn(FIRST, LAST)]
    }

    /**
     * A finger that moves sideways, alone, moves the pages, 1:1; at the first and at the last one it feels a band. [isTaken]: something
     * else is done with the finger there. [stride]: px from one page to the next. [onRest] says where it let them go.
     */
    fun swiped(place: () -> WelcomePlace, stride: Float, isTaken: (Offset) -> Boolean, onRest: (WelcomePlace) -> Unit): Modifier = Modifier.pointerInput(this, stride) {
        awaitEachGesture {
            val first = awaitFirstDown(requireUnconsumed = false)
            if (isTaken(first.position)) return@awaitEachGesture
            val tracker = VelocityTracker()
            tracker.addPosition(first.uptimeMillis, first.position)
            val begun = sideways(first) ?: return@awaitEachGesture
            val over = (begun.position.x - first.position.x).let { it - sign(it) * viewConfiguration.touchSlop }
            val from = place()
            hold()
            var speed = 0f
            try {
                pull(-over / stride)
                tracker.addPosition(begun.uptimeMillis, begun.position)
                val isDone = horizontalDrag(begun.id) {
                    tracker.addPosition(it.uptimeMillis, it.position)
                    pull(-it.positionChange().x / stride)
                    it.consume()
                }
                if (isDone) speed = -tracker.calculateVelocity().x / stride
            } finally {
                onRest(letGo(from, speed))
            }
        }
    }

    /**
     * The finger that came down [first], as soon as it has moved sideways. Null when that becomes something else: it goes up, somebody
     * wants it, or it is not alone any more. Then it is the hand that lies beside the notebook while one signs, also afterwards.
     */
    private suspend fun AwaitPointerEventScope.sideways(first: PointerInputChange): PointerInputChange? {
        while (true) {
            val event = awaitPointerEvent()
            val change = event.changes.singleOrNull()?.takeIf { it.id == first.id && it.pressed && !it.isConsumed } ?: return null
            if (abs(change.position.x - first.position.x) >= viewConfiguration.touchSlop) return change.also { it.consume() }
            // What lies around it may want the finger as well.
            awaitPointerEvent(PointerEventPass.Final)
            if (change.isConsumed) return null
        }
    }

    companion object {
        private val FIRST = WelcomePlace.NAME.ordinal
        private val LAST = WelcomePlace.READY.ordinal

        /** So far from its place a page is not seen any more. */
        const val GONE = .88f

        /** Pages a second: a flick, not a move. */
        private const val FLING = .9f

        /** What a pull of [by] beyond the end moves: less and less, never more than a fifth of a page. */
        private fun band(by: Float): Float = .2f * (1f - 1f / (by * 2.4f + 1f))
    }
}
