package de.finnbusse.betternotes.feature.editor.chrome

import androidx.annotation.DrawableRes
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ButtonGroup
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.core.ui.components.BnIcon

/** One choice of a [ConnectedChoice] group. */
internal data class Choice<T>(
    val value: T,
    val label: String,
    @DrawableRes val icon: Int? = null,
    @DrawableRes val selectedIcon: Int? = icon,
)

/**
 * Single-select connected button group (Material 3 Expressive): the buttons share one row, the
 * selected one becomes fully round with a neutral darker tone and an emphasized label, and the
 * pressed button widens against its neighbours. Selection stays neutral so the ink colour is
 * left to the one main action of the surface.
 */
@Composable
internal fun <T> ConnectedChoice(
    choices: List<Choice<T>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = rememberChromeHaptics()
    val scheme = MaterialTheme.colorScheme
    val colors = ToggleButtonDefaults.colors(
        containerColor = ChromeDefaults.wellColor,
        contentColor = scheme.onSurfaceVariant,
        checkedContainerColor = ChromeDefaults.wellSelectedColor,
        checkedContentColor = scheme.onSurface,
    )
    ButtonGroup(
        overflowIndicator = {},
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
    ) {
        choices.forEachIndexed { index, choice ->
            customItem(
                buttonGroupContent = {
                    val interactionSource = remember { MutableInteractionSource() }
                    val checked = choice.value == selected
                    ToggleButton(
                        checked = checked,
                        onCheckedChange = {
                            if (!checked) {
                                haptics.tick()
                                onSelect(choice.value)
                            }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .animateWidth(interactionSource)
                            .semantics { role = Role.RadioButton },
                        shapes = when (index) {
                            0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                            choices.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                            else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                        },
                        colors = colors,
                        // several choices share the row on a narrow popover or a phone: give the labels the room
                        contentPadding = PaddingValues(horizontal = if (choices.size >= 3) 4.dp else 10.dp),
                        interactionSource = interactionSource,
                    ) {
                        val icon = if (checked) choice.selectedIcon else choice.icon
                        if (icon != null) {
                            BnIcon(icon, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                        }
                        Text(
                            choice.label,
                            style = if (checked) MaterialTheme.typography.labelLargeEmphasized else MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                menuContent = {},
            )
        }
    }
}
