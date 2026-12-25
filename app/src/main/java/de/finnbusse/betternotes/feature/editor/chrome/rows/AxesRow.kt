package de.finnbusse.betternotes.feature.editor.chrome.rows

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.feature.editor.chrome.rememberChromeHaptics

/**
 * "Koordinatensystem" among the options of the shapes tool: a row like those with a switch, with a
 * plus at its end, because axes are added and not switched on.
 */
@Composable
internal fun AxesRow(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val haptics = rememberChromeHaptics()
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable(role = Role.Button) {
                haptics.tick()
                onClick()
            }
            .heightIn(min = 48.dp)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BnIcon(R.drawable.ic_axes_curve, null, Modifier.size(22.dp), scheme.onSurface)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.graph_axes_title), style = MaterialTheme.typography.bodyLarge.copy(hyphens = Hyphens.Auto), color = scheme.onSurface)
            Spacer(Modifier.height(2.dp))
            Text(stringResource(R.string.graph_axes_text), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(16.dp))
        // the plus stands below the middle of the switches of its neighbours
        Box(Modifier.width(SwitchWidth), contentAlignment = Alignment.Center) {
            BnIcon(R.drawable.ms_add, null, Modifier.size(22.dp), scheme.onSurfaceVariant)
        }
    }
}

private val SwitchWidth = 52.dp
