package de.finnbusse.betternotes.feature.editor.chrome.rows

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.feature.editor.chrome.SwitchRow

/**
 * The row of the shapes popover that lays the set square on the page and takes it away. [onChange]
 * is called with true and closes the popover in the same frame, because what was asked for now lies
 * on the page; with false the popover stays open. The haptic is the one of the switch.
 */
@Composable
internal fun SetSquareRow(isOn: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    SwitchRow(
        title = stringResource(R.string.set_square),
        checked = isOn,
        onCheckedChange = onChange,
        modifier = modifier,
        supporting = stringResource(R.string.set_square_text),
        icon = R.drawable.ic_set_square,
    )
}
