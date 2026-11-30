package de.finnbusse.betternotes.feature.editor.chrome

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.selection.toggleable
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

/** Shared measurements and colours of the editor's floating chrome. */
internal object ChromeDefaults {
    /** Distance between the window edge and floating chrome. */
    val Margin = 16.dp
    val CompactMargin = 8.dp

    /** Gap between neighbouring floating surfaces. */
    val Gap = 8.dp

    /** Height of the top pills. */
    val PillHeight = 56.dp

    /** Height of dense contextual pills (selection bar, page indicator). */
    val DensePillHeight = 48.dp

    /** Shadow that lets chrome read above paper of any colour (Material level 3). */
    val Elevation = 6.dp

    val PopoverShape = RoundedCornerShape(28.dp)
    val CardShape = RoundedCornerShape(20.dp)

    /** Fill of every floating surface. */
    val containerColor: Color
        @Composable get() = if (BnTheme.isDark) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surfaceBright

    /** Fill of cards and wells inside a floating surface. */
    val wellColor: Color
        @Composable get() = if (BnTheme.isDark) MaterialTheme.colorScheme.surfaceContainerHighest else MaterialTheme.colorScheme.surfaceContainer
}

/** Side on which tooltips of the surrounding chrome group open (away from the screen edge). */
internal val LocalTipPosition = compositionLocalOf { TooltipAnchorPosition.Above }

/** A floating, softly shadowed surface. Swallows touches so they never reach the canvas below. */
@Composable
internal fun ChromeSurface(
    modifier: Modifier = Modifier,
    shape: Shape = CircleShape,
    color: Color = ChromeDefaults.containerColor,
    elevation: Dp = ChromeDefaults.Elevation,
    content: @Composable () -> Unit,
) {
    Surface(
        modifier = modifier,
        shape = shape,
        color = color,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shadowElevation = elevation,
        content = content,
    )
}

/** Plain tooltip around [content]; every icon-only control of the chrome is wrapped in one. */
@Composable
internal fun Tip(
    text: String,
    modifier: Modifier = Modifier,
    position: TooltipAnchorPosition = LocalTipPosition.current,
    content: @Composable () -> Unit,
) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(position),
        tooltip = { PlainTooltip { Text(text) } },
        state = rememberTooltipState(),
        modifier = modifier,
        content = content,
    )
}

/** Standard icon button of the chrome: tooltip, content description, pressed shape morph. */
@Composable
internal fun ChromeIconButton(
    @DrawableRes icon: Int,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = Color.Unspecified,
    iconSize: Dp = 24.dp,
    interactionSource: MutableInteractionSource? = null,
) {
    Tip(label) {
        IconButton(
            onClick = onClick,
            shapes = IconButtonDefaults.shapes(),
            modifier = modifier,
            enabled = enabled,
            interactionSource = interactionSource,
        ) {
            BnIcon(icon, label, Modifier.size(iconSize), if (tint.isSpecified && enabled) tint else LocalContentColor.current)
        }
    }
}

/**
 * Icon button that repeats [onClick] while it is held down (undo / redo). A short tap fires once.
 */
@Composable
internal fun RepeatingIconButton(
    @DrawableRes icon: Int,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val currentOnClick by rememberUpdatedState(onClick)
    val currentEnabled by rememberUpdatedState(enabled)
    var repeated by remember { mutableStateOf(false) }
    LaunchedEffect(interactionSource) {
        interactionSource.interactions.collectLatest { interaction ->
            if (interaction is PressInteraction.Press) {
                repeated = false
                delay(RepeatInitialDelayMs)
                while (currentEnabled) {
                    repeated = true
                    currentOnClick()
                    delay(RepeatIntervalMs)
                }
            }
        }
    }
    ChromeIconButton(
        icon = icon,
        label = label,
        onClick = { if (!repeated) onClick() },
        modifier = modifier,
        enabled = enabled,
        interactionSource = interactionSource,
    )
}

private const val RepeatInitialDelayMs = 420L
private const val RepeatIntervalMs = 110L

/**
 * Toggle icon button: transparent and round while off, filled with [checkedColor] and morphed to
 * a soft square while on. Used for tools and mode switches.
 */
@Composable
internal fun ChromeToggleIconButton(
    checked: Boolean,
    onClick: () -> Unit,
    @DrawableRes icon: Int,
    label: String,
    modifier: Modifier = Modifier,
    @DrawableRes checkedIcon: Int = icon,
    enabled: Boolean = true,
    checkedColor: Color = MaterialTheme.colorScheme.primary,
    checkedContentColor: Color = MaterialTheme.colorScheme.onPrimary,
    iconSize: Dp = 24.dp,
) {
    Tip(label) {
        FilledIconToggleButton(
            checked = checked,
            onCheckedChange = { onClick() },
            shapes = IconButtonDefaults.toggleableShapes(),
            modifier = modifier,
            enabled = enabled,
            colors = IconButtonDefaults.filledIconToggleButtonColors(
                containerColor = Color.Transparent,
                contentColor = LocalContentColor.current,
                disabledContainerColor = Color.Transparent,
                checkedContainerColor = checkedColor,
                checkedContentColor = checkedContentColor,
            ),
        ) {
            BnIcon(if (checked) checkedIcon else icon, label, Modifier.size(iconSize))
        }
    }
}

/** Quiet separator inside pills: space plus a short tonal tick, never a full-height hairline. */
@Composable
internal fun PillSeparator(vertical: Boolean = false) {
    val color = MaterialTheme.colorScheme.outlineVariant
    if (vertical) {
        Box(Modifier.padding(vertical = 6.dp).size(width = 20.dp, height = 2.dp).clip(CircleShape).background(color))
    } else {
        Box(Modifier.padding(horizontal = 6.dp).size(width = 2.dp, height = 20.dp).clip(CircleShape).background(color))
    }
}

/** Small caption above a group of controls inside popovers and sheets. */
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
            .heightIn(min = 56.dp)
            .padding(horizontal = 4.dp, vertical = 8.dp),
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
        Switch(checked = checked, onCheckedChange = null, modifier = Modifier.semantics { role = Role.Switch })
    }
}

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
