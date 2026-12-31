package de.finnbusse.betternotes.feature.welcome.setup

import android.os.Build
import android.view.InputDevice
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import de.finnbusse.betternotes.feature.welcome.SignedLine
import de.finnbusse.betternotes.feature.welcome.WelcomeState
import kotlin.math.hypot

/**
 * One writes on the first page with whatever one holds. A pen goes before a hand: as soon as one touches the page, what the hand did
 * there is taken back, and afterwards the hand may rest on it. Nothing is composed for a point.
 */
internal fun Modifier.signs(play: BookPlay, state: WelcomeState): Modifier = pointerInput(play, state) {
    val writer = BookWriter(play, state)
    awaitEachGesture {
        try {
            do {
                val event = awaitPointerEvent()
                event.changes.forEach(writer::take)
            } while (event.changes.any { it.pressed })
        } finally {
            writer.stop()
        }
    }
}

/** Follows one pointer and makes a [SignedLine] of it. */
private class BookWriter(private val play: BookPlay, private val state: WelcomeState) {
    private var pointer: PointerId? = null
    private var isPen = false
    private var began = 0L
    private var points = FloatArray(4 * 256)
    private var n = 0

    /** When a pen was last on the page. */
    private var penAt = -PEN_RESTS

    fun take(change: PointerInputChange) {
        val pen = change.type == PointerType.Stylus || change.type == PointerType.Eraser
        if (change.changedToDown()) down(change, pen)
        if (change.id != pointer) {
            // a hand on the page beside the pen moves nothing else either
            if (pointer != null) change.consume()
            return
        }
        change.consume()
        if (pen) penAt = change.uptimeMillis
        val pressure = if (pen && change.pressure > 0f) change.pressure.coerceIn(0f, 1f) else NO_PRESSURE
        if (change.pressed) {
            // what came since the last event, with a pressure in between
            val before = if (n > 0) points[(n - 1) * 4 + 2] else pressure
            val history = change.historical
            history.forEachIndexed { i, past ->
                add(past.position.x, past.position.y, before + (pressure - before) * (i + 1) / (history.size + 1), past.uptimeMillis)
            }
            add(change.position.x, change.position.y, pressure, change.uptimeMillis)
            play.ink()
        } else {
            // where it left the page it presses no more: that is the end of the line, and no point of its own
            keep()
        }
    }

    private fun down(change: PointerInputChange, pen: Boolean) {
        if (change.isConsumed) return
        if (pointer != null) {
            if (!pen || isPen) return
            play.end(null)
            pointer = null
        }
        val rests = !pen && change.type == PointerType.Touch && (change.uptimeMillis - penAt < PEN_RESTS || state.usesPen == true && state.signed.isNotEmpty())
        if (rests || play.onPage(play.left + change.position.x, play.top + change.position.y) == null) return
        pointer = change.id
        isPen = pen
        began = change.uptimeMillis
        n = 0
        play.begin(signatureWidthOf(state.thickness))
        if (pen) state.usesPen = true
    }

    private fun add(x: Float, y: Float, pressure: Float, at: Long) {
        // beside the page the pen writes on the desk: nothing stays of that
        val on = play.onPage(play.left + x, play.top + y) ?: return
        val time = (at - began).coerceAtLeast(0L).toFloat()
        if (n > 0) {
            val o = (n - 1) * 4
            if (hypot(on[0] - points[o], on[1] - points[o + 1]) < CLOSE && pressure - points[o + 2] < .05f) return
        }
        if (points.size < (n + 1) * 4) points = points.copyOf(points.size * 2)
        val o = n * 4
        points[o] = on[0]
        points[o + 1] = on[1]
        points[o + 2] = pressure
        points[o + 3] = time
        n++
        play.line?.add(on[0], on[1], pressure, time)
    }

    private fun keep() {
        pointer = null
        if (n == 0) return play.end(null)
        val line = SignedLine(points.copyOf(n * 4))
        play.end(line)
        state.signed += line
        if (!isPen) state.usesPen = false
    }

    /** The touch was taken away, or the page is gone. */
    fun stop() {
        if (pointer == null) return
        pointer = null
        play.end(null)
    }

    private companion object {
        /** What a finger and a mouse press with. */
        const val NO_PRESSURE = .5f

        /** ms after the pen in which a hand on the page is only a hand. */
        const val PEN_RESTS = 700L

        /** Points closer than this (pt) say nothing new. */
        const val CLOSE = .12f
    }
}

/** While one signs, every point of the pen comes at once and not first with the next picture. */
@Composable
internal fun PointsAtOnce() {
    val view = LocalView.current
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
    DisposableEffect(view) {
        view.requestUnbufferedDispatch(InputDevice.SOURCE_STYLUS)
        onDispose { view.requestUnbufferedDispatch(InputDevice.SOURCE_CLASS_NONE) }
    }
}
