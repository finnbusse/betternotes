package de.finnbusse.betternotes.feature.editor.chrome

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.app.LocalAppContainer
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Shared measurements of the editor's floating chrome (see the design specimen's tool pill). */
internal object ChromeDefaults {
    /** Distance between the window edge and floating chrome. */
    val Margin = 16.dp
    val CompactMargin = 8.dp

    /** Gap between neighbouring floating surfaces. */
    val Gap = 8.dp

    /** Inner padding of pills around their 44dp buttons. */
    val PillPadding = 6.dp
    val ButtonSize = 44.dp

    /** Height of a pill holding standard buttons. */
    val PillHeight = ButtonSize + PillPadding * 2

    val PopoverShape = RoundedCornerShape(28.dp)
    val CardShape = RoundedCornerShape(20.dp)
}

/** The one separator the design allows: a hairline between groups inside the tool pill. */
@Composable
internal fun Hairline(vertical: Boolean = false) {
    val color = MaterialTheme.colorScheme.outlineVariant
    if (vertical) {
        Box(Modifier.padding(vertical = 6.dp).size(width = 24.dp, height = 1.dp).background(color))
    } else {
        Box(Modifier.padding(horizontal = 6.dp).size(width = 1.dp, height = 24.dp).background(color))
    }
}

/** Small caption above a group of controls inside popovers. */
@Composable
internal fun SectionLabel(text: String, modifier: Modifier = Modifier, trailing: (@Composable RowScope.() -> Unit)? = null) {
    Row(modifier.fillMaxWidth().heightIn(min = 24.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (trailing != null) trailing()
    }
}

/** A full-width row with a title, optional supporting line and a switch; the whole row toggles. */
@Composable
internal fun SwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    supporting: String? = null,
) {
    val haptics = rememberChromeHaptics()
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = {
                    haptics.toggle(it)
                    onCheckedChange(it)
                },
            )
            .heightIn(min = 48.dp)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
            if (supporting != null) {
                Spacer(Modifier.height(2.dp))
                Text(supporting, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.width(16.dp))
        Switch(checked = checked, onCheckedChange = null)
    }
}

/**
 * Repeats [onRepeat] while the element is held down (undo / redo). A short tap is left to the
 * element's own click handling; after a repeat the release is swallowed so it does not click again.
 */
internal fun Modifier.repeatOnHold(enabled: Boolean, onRepeat: () -> Unit): Modifier = composed {
    val currentOnRepeat by rememberUpdatedState(onRepeat)
    val currentEnabled by rememberUpdatedState(enabled)
    pointerInput(Unit) {
        coroutineScope {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                var repeated = false
                val job = launch {
                    delay(RepeatInitialDelayMs)
                    while (currentEnabled) {
                        repeated = true
                        currentOnRepeat()
                        delay(RepeatIntervalMs)
                    }
                }
                val up = waitForUpOrCancellation(PointerEventPass.Initial)
                job.cancel()
                if (repeated) up?.consume()
            }
        }
    }
}

private const val RepeatInitialDelayMs = 420L
private const val RepeatIntervalMs = 110L

/** Haptic vocabulary of the chrome; silent when the user switched haptics off. */
@Stable
internal class ChromeHaptics(private val haptic: HapticFeedback, private val enabled: () -> Boolean) {
    /** Light tick: a value crossed a detent or a swatch was chosen. */
    fun tick() = perform(HapticFeedbackType.SegmentTick)

    /** A dragged surface reached a snap target. */
    fun snap() = perform(HapticFeedbackType.GestureThresholdActivate)

    fun toggle(on: Boolean) = perform(if (on) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)

    fun confirm() = perform(HapticFeedbackType.Confirm)

    fun longPress() = perform(HapticFeedbackType.LongPress)

    private fun perform(type: HapticFeedbackType) {
        if (enabled()) haptic.performHapticFeedback(type)
    }
}

@Composable
internal fun rememberChromeHaptics(): ChromeHaptics {
    val haptic = LocalHapticFeedback.current
    val settings = LocalAppContainer.current.settings
    return remember(haptic, settings) { ChromeHaptics(haptic) { settings.settings.value.hapticFeedback } }
}
