package de.finnbusse.betternotes.feature.editor.chrome

import androidx.annotation.DrawableRes
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ButtonGroup
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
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
 * selected one is filled and fully round, and the pressed button widens against its neighbours.
 *
 * @param showLabels false renders icon-only buttons (each choice then needs an icon); the label
 *   stays the content description and tooltip
 */
@Composable
internal fun <T> ConnectedChoice(
    choices: List<Choice<T>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    showLabels: Boolean = true,
) {
    val haptics = rememberChromeHaptics()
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
                    val itemModifier = Modifier.weight(1f).animateWidth(interactionSource)
                    val button: @Composable (Modifier) -> Unit = { buttonModifier ->
                        ToggleButton(
                            checked = checked,
                            onCheckedChange = {
                                if (!checked) {
                                    haptics.tick()
                                    onSelect(choice.value)
                                }
                            },
                            modifier = buttonModifier.semantics {
                                role = Role.RadioButton
                                if (!showLabels) contentDescription = choice.label
                            },
                            shapes = when (index) {
                                0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                                choices.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                                else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                            },
                            contentPadding = PaddingValues(horizontal = if (showLabels) 12.dp else 4.dp),
                            interactionSource = interactionSource,
                        ) {
                            val icon = if (checked) choice.selectedIcon else choice.icon
                            if (icon != null) {
                                BnIcon(icon, null, Modifier.size(ToggleButtonDefaults.IconSize))
                                if (showLabels) Spacer(Modifier.width(ToggleButtonDefaults.IconSpacing))
                            }
                            if (showLabels) {
                                Text(choice.label, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    if (showLabels) {
                        button(itemModifier)
                    } else {
                        Tip(choice.label, itemModifier) { button(Modifier.fillMaxWidth()) }
                    }
                },
                menuContent = {},
            )
        }
    }
}
