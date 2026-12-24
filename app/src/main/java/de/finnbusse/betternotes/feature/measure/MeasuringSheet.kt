package de.finnbusse.betternotes.feature.measure

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.core.ui.components.BnListGroup
import de.finnbusse.betternotes.core.ui.components.BnListRow
import de.finnbusse.betternotes.core.ui.components.BnListRowGap
import de.finnbusse.betternotes.core.ui.components.BnListRowPadding
import de.finnbusse.betternotes.core.ui.components.BnSectionHeader
import de.finnbusse.betternotes.feature.library.components.LibrarySheet
import de.finnbusse.betternotes.feature.library.components.rememberHaptics

/**
 * How the app does on this tablet, in numbers: one switch, what was measured, and a button that
 * shares it as text. The numbers are those of the moment the page was opened or the switch was
 * used; a page that kept them up to date would measure itself.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun MeasuringSheet(onDismiss: () -> Unit) {
    val measuring = LocalAppContainer.current.measuring
    val context = LocalContext.current
    val activity = LocalActivity.current
    val haptics = rememberHaptics()
    val isOn by measuring.isOn.collectAsStateWithLifecycle()
    val words = remember(context) { MeasuredText(context) }
    var sections by remember { mutableStateOf(emptyList<Section>()) }
    LaunchedEffect(isOn, words) { sections = measuring.measurement?.let(words::sections).orEmpty() }
    val toggle = { on: Boolean ->
        haptics.toggle(on)
        if (on && activity != null) measuring.start(activity) else measuring.stop()
    }

    LibrarySheet(stringResource(R.string.measure_title), onDismiss) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            BnListGroup {
                BnListRow(
                    headline = stringResource(R.string.measure_switch),
                    supporting = stringResource(R.string.measure_switch_text),
                    onClick = { toggle(!isOn) },
                    supportingMaxLines = Int.MAX_VALUE,
                    trailing = { Switch(checked = isOn, onCheckedChange = toggle) },
                )
            }
            for (section in sections) {
                Spacer(Modifier.height(20.dp))
                BnSectionHeader(section.title)
                Spacer(Modifier.height(4.dp))
                BnListGroup {
                    for (line in section.lines) Measured(line)
                }
            }
            if (sections.isNotEmpty()) {
                Spacer(Modifier.height(20.dp))
                Button(
                    onClick = { measuring.measurement?.let { share(context, words.share(it, refreshRate(activity))) } },
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.align(Alignment.End),
                ) {
                    BnIcon(R.drawable.ms_ios_share, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.measure_share))
                }
            }
        }
    }
}

/** A name with its number at the end; below the name where a phone with large text has no room for both. */
@Composable
private fun Measured(line: Line) = BoxWithConstraints {
    val numbers = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum")
    val measurer = rememberTextMeasurer()
    val texts = measurer.measure(line.what, MaterialTheme.typography.titleSmall).size.width + measurer.measure(line.value, numbers).size.width
    val isRoom = texts <= with(LocalDensity.current) { constraints.maxWidth - BnListRowPadding.roundToPx() * 2 - BnListRowGap.roundToPx() }
    BnListRow(
        headline = line.what,
        supporting = if (isRoom) line.note else listOfNotNull(line.value, line.note).joinToString("\n"),
        headlineMaxLines = Int.MAX_VALUE,
        supportingMaxLines = Int.MAX_VALUE,
        trailing = if (isRoom) ({ Text(line.value, style = numbers, color = MaterialTheme.colorScheme.onSurfaceVariant) }) else null,
    )
}

@Suppress("DEPRECATION")
private fun refreshRate(activity: Activity?): Float = activity?.windowManager?.defaultDisplay?.refreshRate ?: 0f

/** The system asks where to; the app itself sends nothing. */
private fun share(context: Context, text: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    try {
        context.startActivity(Intent.createChooser(send, null))
    } catch (e: ActivityNotFoundException) {
        // A tablet without anything that takes text has nowhere to share to.
    }
}
