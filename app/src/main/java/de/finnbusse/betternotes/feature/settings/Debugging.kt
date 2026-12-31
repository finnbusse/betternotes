package de.finnbusse.betternotes.feature.settings

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.ui.SheetHost
import de.finnbusse.betternotes.core.ui.components.BnListRow
import de.finnbusse.betternotes.feature.library.components.rememberHaptics
import de.finnbusse.betternotes.feature.measure.MeasuringSheet

/**
 * What nobody needs who only writes: the first steps of the app from the beginning, and the measuring page. It is there once the number
 * of the version was held, and until [onHide].
 */
@Composable
internal fun DebuggingPage(onSetup: () -> Unit, onHide: () -> Unit, onBack: (() -> Unit)?) = Column(Modifier.fillMaxSize()) {
    var measures by rememberSaveable { mutableStateOf(false) }
    PageHeader(stringResource(R.string.debugging_title), onBack)
    ScrollingPage {
        Group(first = true) {
            BnListRow(
                headline = stringResource(R.string.debugging_setup),
                supporting = stringResource(R.string.debugging_setup_text),
                supportingMaxLines = 4,
                icon = R.drawable.ms_replay,
                onClick = onSetup,
            )
        }
        Group {
            BnListRow(headline = stringResource(R.string.measure_title), supporting = stringResource(R.string.debugging_measure_text), icon = R.drawable.ms_speed, onClick = { measures = true })
        }
        Group {
            BnListRow(headline = stringResource(R.string.debugging_hide), icon = R.drawable.ms_visibility_off, onClick = onHide)
        }
    }
    SheetHost(Unit.takeIf { measures }) { MeasuringSheet { measures = false } }
}

/** A finger rests here for [HoldTime]: [act]. Lifting it then is not a tap any more, and until then nothing shows that this does something. */
internal fun Modifier.onHeld(act: () -> Unit): Modifier = composed {
    val haptics = rememberHaptics()
    val now by rememberUpdatedState(act)
    pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val gone = withTimeoutOrNull(HoldTime) {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val finger = event.changes.firstOrNull { it.id == down.id }
                    val rests = finger != null && finger.pressed && event.changes.size == 1 && (finger.position - down.position).getDistance() <= viewConfiguration.touchSlop
                    if (!rests) break
                }
            }
            if (gone != null) return@awaitEachGesture
            haptics.confirm()
            now()
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                event.changes.forEach { it.consume() }
            } while (event.changes.any { it.pressed })
        }
    }
}

private const val HoldTime = 3_000L
