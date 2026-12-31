package de.finnbusse.betternotes.feature.settings

import androidx.annotation.DrawableRes
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.AccentColor
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.core.ui.components.BnListGroup
import de.finnbusse.betternotes.core.ui.components.BnListRow
import de.finnbusse.betternotes.core.ui.components.BnSectionHeader
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.core.ui.theme.brandColorScheme
import de.finnbusse.betternotes.feature.editor.chrome.PressurePreview
import de.finnbusse.betternotes.feature.handwriting.HwrModelProblem
import de.finnbusse.betternotes.feature.handwriting.HwrModelStatus
import de.finnbusse.betternotes.feature.library.components.Swatch
import de.finnbusse.betternotes.feature.library.components.SwatchInset
import de.finnbusse.betternotes.feature.library.components.rememberHaptics
import de.finnbusse.betternotes.feature.settings.backup.AutoBackupError
import de.finnbusse.betternotes.feature.settings.backup.AutoBackupState
import kotlin.math.roundToInt

// What the pages of the settings are built from.

/** Rows that belong together; [title] only where a page has several kinds of them. */
@Composable
internal fun Group(title: Int? = null, first: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    if (!first) Spacer(Modifier.height(20.dp))
    if (title != null) {
        BnSectionHeader(stringResource(title))
        Spacer(Modifier.height(4.dp))
    }
    BnListGroup(content = content)
}

/** The handwriting model: whether it is there, what is in its way, and the button for it. */
@Composable
internal fun ModelRow(status: HwrModelStatus, problem: HwrModelProblem, onDownload: () -> Unit, onDelete: () -> Unit) {
    BnListRow(
        headline = stringResource(R.string.settings_hwr_model),
        supporting = stringResource(
            when (status) {
                HwrModelStatus.MISSING -> R.string.settings_hwr_missing
                HwrModelStatus.DOWNLOADING -> R.string.settings_hwr_downloading
                HwrModelStatus.READY -> R.string.settings_hwr_ready
                HwrModelStatus.FAILED -> when (problem) {
                    HwrModelProblem.OFFLINE -> R.string.settings_hwr_offline
                    HwrModelProblem.STORAGE -> R.string.settings_hwr_storage
                    HwrModelProblem.UNKNOWN -> R.string.settings_hwr_failed
                }
            },
        ),
        supportingMaxLines = Int.MAX_VALUE,
        icon = R.drawable.ms_download,
        trailingMayDrop = true,
        trailing = {
            when (status) {
                HwrModelStatus.DOWNLOADING -> LoadingIndicator(Modifier.size(36.dp), color = MaterialTheme.colorScheme.onSurface)
                HwrModelStatus.READY -> TextButton(onClick = onDelete, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.settings_hwr_delete), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                else -> FilledTonalButton(onClick = onDownload, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(if (status == HwrModelStatus.FAILED) R.string.search_model_retry else R.string.search_model_download))
                }
            }
        },
    )
}

/** A row that is a switch as a whole: a tap anywhere turns it, and one name and one state are read out. */
@Composable
internal fun SwitchRow(
    headline: String,
    supporting: String,
    checked: Boolean,
    supportingMaxLines: Int = 2,
    @DrawableRes icon: Int? = null,
    keepsIconPlace: Boolean = false,
    onChange: (Boolean) -> Unit,
) {
    val haptics = rememberHaptics()
    // The switch moves under the finger wherever on the row that is.
    val touches = remember { MutableInteractionSource() }
    BnListRow(
        headline = headline,
        modifier = Modifier.clip(RoundedCornerShape(6.dp)).toggleable(checked, touches, LocalIndication.current, role = Role.Switch) {
            haptics.toggle(it)
            onChange(it)
        },
        // A phone has less room for the words than they need in German.
        headlineMaxLines = 2,
        supporting = supporting,
        supportingMaxLines = supportingMaxLines,
        icon = icon,
        keepsIconPlace = keepsIconPlace,
        trailing = { Switch(checked, onCheckedChange = null, Modifier.minimumInteractiveComponentSize(), interactionSource = touches) },
    )
}

/** A row of the group that carries a label and a control below it. */
@Composable
internal fun Block(label: String, trailing: String? = null, supporting: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .background(BnTheme.card)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
            if (trailing != null) Text(trailing, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (supporting != null) {
            Spacer(Modifier.height(2.dp))
            Text(supporting, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(10.dp))
        content()
    }
}

/** How much the pressure of the pen counts, with a stroke that shows it while one is still sliding. */
@Composable
internal fun PressureBlock(value: Float, paper: Int, ink: Int, onChange: (Float) -> Unit) {
    // Local while dragging, written when the finger lifts: no settings write per frame.
    var local by remember(value) { mutableFloatStateOf(value) }
    Block(stringResource(R.string.settings_pressure), trailing = "${(local * 100).roundToInt()}\u00A0%") {
        PressurePreview({ local }, ink, Modifier.fillMaxWidth().height(80.dp), paper)
        Slider(value = local, onValueChange = { local = it }, onValueChangeFinished = { onChange(local) }, valueRange = 0f..1f)
    }
}

/**
 * Accent swatches; the whole app is their preview. A line says what the accent
 * colours and, while dynamic colour decides it, why the swatches cannot be chosen.
 */
@Composable
internal fun AccentBlock(settings: AppSettings, enabled: Boolean, onSelect: (AccentColor) -> Unit) {
    val dark = BnTheme.isDark
    val haptics = rememberHaptics()
    Block(
        stringResource(R.string.settings_accent),
        trailing = stringResource(accent(settings, enabled)),
        supporting = stringResource(if (enabled) R.string.settings_accent_text else R.string.settings_accent_dynamic_text),
    ) {
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Row(Modifier.offset(x = -SwatchInset)) {
                AccentColor.entries.forEach { accent ->
                    Swatch(
                        color = brandColorScheme(accent, dark).primary,
                        selected = enabled && settings.accent == accent,
                        label = stringResource(accent.label),
                        enabled = enabled,
                        onClick = {
                            haptics.tick()
                            onSelect(accent)
                        },
                    )
                }
            }
        }
    }
}

/**
 * Settings › Backup & data: the switch for automatic backups with the outcome of the last one, and the
 * folder they go to. A folder that became unavailable shows quietly, with the way to fix it.
 */
@Composable
internal fun AutoBackupRows(state: AutoBackupState, onToggle: (Boolean) -> Unit, onChooseFolder: () -> Unit) {
    SwitchRow(
        headline = stringResource(R.string.settings_auto_backup),
        supporting = folderBackupStatus(state),
        checked = state.enabled,
        // Which notebooks a backup lacks must be readable in full.
        supportingMaxLines = if (state.incomplete.isNotEmpty()) 4 else 2,
        icon = R.drawable.ms_history,
        onChange = onToggle,
    )
    if (state.enabled) {
        val unavailable = state.lastError == AutoBackupError.FOLDER_UNAVAILABLE
        BnListRow(
            headline = stringResource(R.string.settings_auto_backup_folder),
            supporting = state.folderName ?: stringResource(R.string.settings_auto_backup_folder_none),
            icon = if (unavailable) R.drawable.ms_folder_off else R.drawable.ms_folder,
            onClick = onChooseFolder,
        )
    }
}

private fun accent(settings: AppSettings, enabled: Boolean): Int = if (enabled) settings.accent.label else R.string.settings_accent_wallpaper

internal val AccentColor.label: Int
    get() = when (this) {
        AccentColor.INK -> R.string.settings_accent_ink
        AccentColor.CLAY -> R.string.settings_accent_clay
        AccentColor.INDIGO -> R.string.settings_accent_indigo
        AccentColor.FOREST -> R.string.settings_accent_forest
        AccentColor.PLUM -> R.string.settings_accent_plum
        AccentColor.OCEAN -> R.string.settings_accent_ocean
    }
