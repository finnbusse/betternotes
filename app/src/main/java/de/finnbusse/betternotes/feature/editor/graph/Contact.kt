package de.finnbusse.betternotes.feature.editor.graph

import android.view.MotionEvent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.motionEventSpy
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext

/** How wide the last contact was: Compose keeps that to itself. */
internal class ContactWidth {
    var pxPerMm = 1f
    var millimetres = 0f
        private set

    fun look(event: MotionEvent) {
        val at = when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> event.actionIndex
            MotionEvent.ACTION_MOVE -> if (event.pointerCount == 1) 0 else return
            else -> return
        }
        millimetres = event.getTouchMajor(at) / pxPerMm
    }
}

@Composable
internal fun rememberContactWidth(): ContactWidth {
    val touch = remember { ContactWidth() }
    touch.pxPerMm = LocalContext.current.resources.displayMetrics.xdpi / 25.4f
    return touch
}

/**
 * A hand that rests here does nothing: it is taken before anything below sees it. While the pen is over
 * the glass a finger has to be quick, too: what stays longer than a tap was not meant.
 *
 * @param pen where the pen is, asked at every touch
 * @param rejectsPalms the setting of the app, asked at every touch
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun Modifier.onlyMeant(pen: () -> PenNear, rejectsPalms: () -> Boolean): Modifier {
    val touch = rememberContactWidth()
    val penNow by rememberUpdatedState(pen)
    val rejects by rememberUpdatedState(rejectsPalms)
    return motionEventSpy(touch::look).pointerInput(touch) {
        val taken = HashSet<PointerId>()
        val quick = HashMap<PointerId, Long>()
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                for (change in event.changes) {
                    val isFinger = change.type == PointerType.Touch
                    if (change.pressed && !change.previousPressed) {
                        taken -= change.id
                        quick -= change.id
                        when (TouchSense.of(isFinger, touch.millimetres, penNow(), rejects())) {
                            TouchSense.KEY -> Unit
                            TouchSense.PERHAPS -> quick[change.id] = change.uptimeMillis
                            TouchSense.HAND -> taken += change.id
                        }
                    } else if (isFinger && change.pressed && event.changes.size == 1 && rejects()) {
                        // a palm often begins small
                        if (touch.millimetres > if (change.id in quick) TouchSense.FINGERTIP_MM else TouchSense.PALM_MM) taken += change.id
                    }
                    if (quick[change.id]?.let { change.uptimeMillis - it >= TouchSense.SHORT_MS } == true) taken += change.id
                    if (change.id in taken) change.consume()
                }
            }
        }
    }
}
