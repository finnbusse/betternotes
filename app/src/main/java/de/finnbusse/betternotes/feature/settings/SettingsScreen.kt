package de.finnbusse.betternotes.feature.settings

import android.net.Uri
import android.os.Build
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.finnbusse.betternotes.BuildConfig
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.model.AccentColor
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.core.model.PaperSize
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.StylusButtonAction
import de.finnbusse.betternotes.core.model.ThemeMode
import de.finnbusse.betternotes.core.ui.SheetHost
import de.finnbusse.betternotes.core.ui.components.BnListGroup
import de.finnbusse.betternotes.feature.library.goodnotes.GoodNotesImportSheet
import de.finnbusse.betternotes.core.ui.components.BnListRow
import de.finnbusse.betternotes.core.ui.components.BnSectionHeader
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.core.ui.theme.brandColorScheme
import de.finnbusse.betternotes.feature.handwriting.HwrModelStatus
import de.finnbusse.betternotes.feature.library.components.LocalShellChrome
import de.finnbusse.betternotes.feature.library.components.PaneHeader
import de.finnbusse.betternotes.feature.library.components.Swatch
import de.finnbusse.betternotes.feature.library.components.TextInputDialog
import de.finnbusse.betternotes.feature.library.components.overhanging
import de.finnbusse.betternotes.feature.library.components.rememberHaptics
import de.finnbusse.betternotes.feature.library.components.toPaneEnd
import de.finnbusse.betternotes.feature.library.create.ChoiceRow
import de.finnbusse.betternotes.feature.measure.MeasuringSheet
import de.finnbusse.betternotes.feature.settings.backup.AutoBackupError
import de.finnbusse.betternotes.feature.settings.backup.AutoBackupState
import de.finnbusse.betternotes.feature.settings.backup.BackupManager
import de.finnbusse.betternotes.feature.widget.WidgetChooser
import de.finnbusse.betternotes.feature.widget.WidgetKind
import de.finnbusse.betternotes.feature.widget.WidgetsSheet
import de.finnbusse.betternotes.feature.widget.rememberWidgetPlacing
import de.finnbusse.betternotes.feature.widget.canPinWidgets
import kotlin.math.roundToInt

private enum class SettingsSheet { PAPER, LANGUAGE, LICENSES, REPLACED, TABLET_COPY, FOLDER_BACKUP, SERVER_BACKUP, GOODNOTES, WIDGETS, WIDGET_NOTEBOOK, WIDGET_FOLDER, MEASURING }

/** Einstellungen: grouped, segmented rows bound to `SettingsRepository`; changes apply at once. */
@Composable
fun SettingsScreen(restoreFrom: Uri? = null, onRestoreHandled: () -> Unit = {}, modifier: Modifier = Modifier) {
    val app = LocalAppContainer.current
    val vm: SettingsViewModel = viewModel(factory = SettingsViewModel.factory(app))
    val settings by vm.settings.collectAsStateWithLifecycle()
    val modelStatus by vm.modelStatus.collectAsStateWithLifecycle()
    val storage by vm.storage.collectAsStateWithLifecycle()
    val chrome = LocalShellChrome.current
    val context = LocalContext.current
    // Survives a turn of the tablet: a sheet may be in the middle of bringing notebooks back.
    var sheet by rememberSaveable { mutableStateOf<SettingsSheet?>(null) }
    val placeWidget = rememberWidgetPlacing()
    var editingName by remember { mutableStateOf(false) }

    val exportPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(BackupManager.MIME_TYPE)) { uri ->
        if (uri != null) vm.exportBackup(uri)
    }
    val importPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        vm.holdOffAutoBackup(false)
        if (uri != null) vm.inspectBackup(uri)
    }
    val autoBackup by vm.autoBackup.collectAsStateWithLifecycle()
    val serverBackup by app.serverBackup.status.collectAsStateWithLifecycle()
    val tabletCopy by app.tabletCopy.status.collectAsStateWithLifecycle()
    val replaced by vm.replaced.collectAsStateWithLifecycle()
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) vm.setAutoBackupFolder(uri)
    }
    val chooseFolder = { runCatching { folderPicker.launch(autoBackup.folderUri?.let(Uri::parse)) } }
    LaunchedEffect(Unit) { vm.refresh() }
    // A backup picked with the library's import button: it is described and confirmed here.
    LaunchedEffect(restoreFrom) {
        if (restoreFrom != null) {
            vm.inspectBackup(restoreFrom)
            onRestoreHandled()
        }
    }

    Column(modifier.fillMaxSize()) {
        PaneHeader(title = stringResource(R.string.library_nav_settings))
        Column(
            Modifier
                .fillMaxSize()
                .overhanging(chrome)
                .verticalScroll(rememberScrollState())
                .padding(start = chrome.contentPadding, end = chrome.contentPadding + chrome.overhang, bottom = 40.dp)
                .toPaneEnd(chrome, max = 720.dp),
        ) {
            Group(R.string.settings_appearance, first = true) {
                Block(stringResource(R.string.settings_theme)) {
                    ChoiceRow(
                        options = listOf(
                            ThemeMode.SYSTEM to stringResource(R.string.settings_theme_system),
                            ThemeMode.LIGHT to stringResource(R.string.settings_theme_light),
                            ThemeMode.DARK to stringResource(R.string.settings_theme_dark),
                        ),
                        selected = settings.themeMode,
                        onSelect = { mode -> vm.update { it.copy(themeMode = mode) } },
                        onCard = true,
                    )
                }
                val dynamicAvailable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                if (dynamicAvailable) {
                    SwitchRow(R.string.settings_dynamic, R.string.settings_dynamic_text, settings.dynamicColor) { on -> vm.update { it.copy(dynamicColor = on) } }
                }
                AccentBlock(settings, enabled = !(dynamicAvailable && settings.dynamicColor)) { accent -> vm.update { it.copy(accent = accent) } }
            }

            Group(R.string.settings_input) {
                SwitchRow(R.string.settings_finger, R.string.settings_finger_text, settings.fingersDraw) { on -> vm.update { it.withFingersDrawing(on) } }
                SwitchRow(R.string.settings_palm, R.string.settings_palm_text, settings.palmRejection) { on -> vm.update { it.copy(palmRejection = on) } }
                Block(stringResource(R.string.settings_stylus_button)) {
                    ChoiceRow(
                        options = listOf(
                            StylusButtonAction.ERASER to stringResource(R.string.settings_stylus_eraser),
                            StylusButtonAction.LASSO to stringResource(R.string.settings_stylus_lasso),
                            StylusButtonAction.NONE to stringResource(R.string.settings_stylus_none),
                        ),
                        selected = settings.stylusButtonAction,
                        onSelect = { action -> vm.update { it.copy(stylusButtonAction = action) } },
                        onCard = true,
                    )
                }
                PressureBlock(settings.pressureSensitivity) { value -> vm.update { it.copy(pressureSensitivity = value) } }
                SwitchRow(R.string.settings_adapt_ink, R.string.settings_adapt_ink_text, settings.adaptInk) { on -> vm.update { it.copy(adaptInk = on) } }
                SwitchRow(R.string.settings_prediction, R.string.settings_prediction_text, settings.motionPrediction) { on -> vm.update { it.copy(motionPrediction = on) } }
                SwitchRow(R.string.settings_haptics, R.string.settings_haptics_text, settings.hapticFeedback) { on -> vm.update { it.copy(hapticFeedback = on) } }
                SwitchRow(R.string.settings_keep_on, R.string.settings_keep_on_text, settings.keepScreenOn) { on -> vm.update { it.copy(keepScreenOn = on) } }
            }

            Group(R.string.settings_paper) {
                BnListRow(
                    headline = stringResource(R.string.settings_paper_default),
                    supporting = paperSummary(settings),
                    icon = R.drawable.ms_description,
                    onClick = { sheet = SettingsSheet.PAPER },
                )
            }

            Group(R.string.settings_handwriting) {
                val language = vm.languages.firstOrNull { it.tag == settings.handwritingLanguage }?.displayName ?: settings.handwritingLanguage
                BnListRow(
                    headline = stringResource(R.string.settings_hwr_language),
                    supporting = language,
                    icon = R.drawable.ms_language,
                    onClick = { sheet = SettingsSheet.LANGUAGE },
                )
                BnListRow(
                    headline = stringResource(R.string.settings_hwr_model),
                    supporting = stringResource(
                        when (modelStatus) {
                            HwrModelStatus.MISSING -> R.string.settings_hwr_missing
                            HwrModelStatus.DOWNLOADING -> R.string.settings_hwr_downloading
                            HwrModelStatus.READY -> R.string.settings_hwr_ready
                            HwrModelStatus.FAILED -> R.string.settings_hwr_failed
                        },
                    ),
                    icon = R.drawable.ms_download,
                    trailing = {
                        when (modelStatus) {
                            HwrModelStatus.DOWNLOADING -> LoadingIndicator(Modifier.size(36.dp), color = MaterialTheme.colorScheme.onSurface)
                            HwrModelStatus.READY -> TextButton(onClick = vm::deleteModel, shapes = ButtonDefaults.shapes()) {
                                Text(stringResource(R.string.settings_hwr_delete), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            else -> FilledTonalButton(onClick = vm::downloadModel, shapes = ButtonDefaults.shapes()) {
                                Text(stringResource(if (modelStatus == HwrModelStatus.FAILED) R.string.search_model_retry else R.string.search_model_download))
                            }
                        }
                    },
                )
                SwitchRow(R.string.settings_hwr_index, R.string.settings_hwr_index_text, settings.handwritingIndexing) { on -> vm.update { it.copy(handwritingIndexing = on) } }
            }

            Group(R.string.settings_personal) {
                BnListRow(
                    headline = stringResource(R.string.settings_name),
                    supporting = settings.displayName.ifBlank { stringResource(R.string.settings_name_text) },
                    icon = R.drawable.ms_person,
                    onClick = { editingName = true },
                )
                if (canPinWidgets()) {
                    BnListRow(
                        headline = stringResource(R.string.settings_widgets),
                        supporting = stringResource(R.string.settings_widgets_text),
                        icon = R.drawable.ms_widgets,
                        onClick = { sheet = SettingsSheet.WIDGETS },
                    )
                }
            }

            Group(R.string.settings_data) {
                BnListRow(
                    headline = stringResource(R.string.settings_backup_export),
                    supporting = stringResource(R.string.settings_backup_export_text),
                    icon = R.drawable.ms_backup,
                    onClick = { runCatching { exportPicker.launch(vm.suggestedBackupName()) } },
                )
                BnListRow(
                    headline = stringResource(R.string.settings_backup_import),
                    supporting = stringResource(R.string.settings_backup_import_text),
                    icon = R.drawable.ms_unarchive,
                    onClick = {
                        // Opening the picker sends the app to the background: no automatic backup then.
                        vm.holdOffAutoBackup(true)
                        runCatching { importPicker.launch(arrayOf(BackupManager.MIME_TYPE, "application/octet-stream")) }
                            .onFailure { vm.holdOffAutoBackup(false) }
                    },
                )
                ReplacedLibraryRow(replaced) { sheet = SettingsSheet.REPLACED }
                TabletCopyRow(tabletCopy) { sheet = SettingsSheet.TABLET_COPY }
                BackupDestinationRows(
                    folder = autoBackup,
                    server = serverBackup,
                    onFolder = { sheet = SettingsSheet.FOLDER_BACKUP },
                    onServer = { sheet = SettingsSheet.SERVER_BACKUP },
                )
                BnListRow(
                    headline = stringResource(R.string.library_goodnotes_entry),
                    supporting = stringResource(R.string.settings_goodnotes_text),
                    icon = R.drawable.ms_move_to_inbox,
                    onClick = { sheet = SettingsSheet.GOODNOTES },
                )
                BnListRow(
                    headline = stringResource(R.string.settings_storage),
                    supporting = storage?.let {
                        val used = stringResource(R.string.settings_storage_used, Formatter.formatShortFileSize(context, it))
                        if (tabletCopy.bytes > 0) stringResource(R.string.copy_storage, used, Formatter.formatShortFileSize(context, tabletCopy.bytes)) else used
                    } ?: stringResource(R.string.settings_storage_measuring),
                    icon = R.drawable.ms_inventory_2,
                )
            }

            Group(R.string.settings_about) {
                BnListRow(
                    headline = stringResource(R.string.app_name),
                    supporting = stringResource(R.string.settings_version, BuildConfig.VERSION_NAME),
                    icon = R.drawable.ms_info,
                    modifier = Modifier.onSevenTaps { sheet = SettingsSheet.MEASURING },
                )
                BnListRow(
                    headline = stringResource(R.string.settings_licenses),
                    supporting = stringResource(R.string.settings_licenses_text),
                    icon = R.drawable.ms_article,
                    onClick = { sheet = SettingsSheet.LICENSES },
                )
            }
        }
    }

    SheetHost(sheet, which = { it }) { shown ->
        when (shown) {
            SettingsSheet.PAPER -> DefaultPaperSheet(settings, vm::update) { sheet = null }
            SettingsSheet.LANGUAGE -> LanguageSheet(vm.languages, settings.handwritingLanguage, { tag -> vm.update { it.copy(handwritingLanguage = tag) } }) { sheet = null }
            SettingsSheet.LICENSES -> LicensesSheet { sheet = null }
            SettingsSheet.REPLACED -> ReplacedLibrarySheet(
                replaced,
                onRestore = {
                    sheet = null
                    vm.restoreReplaced(it)
                },
                onDelete = vm::deleteReplaced,
            ) { sheet = null }
            SettingsSheet.TABLET_COPY -> TabletCopySheet(onUseFolder = { sheet = SettingsSheet.FOLDER_BACKUP }) { sheet = null }
            SettingsSheet.FOLDER_BACKUP -> FolderBackupSheet(
                state = autoBackup,
                onToggle = { on -> if (on && autoBackup.folderUri == null) chooseFolder() else vm.setAutoBackupEnabled(on) },
                onChooseFolder = { chooseFolder() },
            ) { sheet = null }
            SettingsSheet.SERVER_BACKUP -> ServerBackupSheet(onDismiss = { sheet = null })
            SettingsSheet.GOODNOTES -> GoodNotesImportSheet(onDismiss = { sheet = null })
            SettingsSheet.WIDGETS -> WidgetsSheet(
                // Which notebook or folder is a question; everything else is there at once.
                onPick = { kind, source ->
                    when (kind) {
                        WidgetKind.NOTEBOOK -> sheet = SettingsSheet.WIDGET_NOTEBOOK
                        WidgetKind.FOLDER -> sheet = SettingsSheet.WIDGET_FOLDER
                        else -> placeWidget(kind, source)
                    }
                },
            ) { sheet = null }
            SettingsSheet.WIDGET_NOTEBOOK, SettingsSheet.WIDGET_FOLDER -> {
                val kind = if (shown == SettingsSheet.WIDGET_FOLDER) WidgetKind.FOLDER else WidgetKind.NOTEBOOK
                val back = { sheet = SettingsSheet.WIDGETS }
                WidgetChooser(kind, null, onChoose = { placeWidget(kind, it) }, onDismiss = back, foldersOnly = kind == WidgetKind.FOLDER, onGone = back)
            }
            SettingsSheet.MEASURING -> MeasuringSheet { sheet = null }
        }
    }
    if (editingName) {
        TextInputDialog(
            title = stringResource(R.string.settings_name),
            initial = settings.displayName,
            placeholder = stringResource(R.string.settings_name_hint),
            confirmLabel = stringResource(R.string.action_save),
            onDismiss = { editingName = false },
            onConfirm = { name ->
                vm.update { it.copy(displayName = name) }
                editingName = false
            },
            allowEmpty = true,
        )
    }
    BackupDialogs(vm)
}

// ---------------------------------------------------------------------------------------------
// Building blocks
// ---------------------------------------------------------------------------------------------

/** Seven taps, none more than a second after the last one. Nothing shows that they do something. */
private fun Modifier.onSevenTaps(act: () -> Unit): Modifier = pointerInput(Unit) {
    var taps = 0
    var last = 0L
    awaitEachGesture {
        val down = awaitFirstDown()
        val up = waitForUpOrCancellation() ?: return@awaitEachGesture
        taps = if (down.uptimeMillis - last <= 1_000) taps + 1 else 1
        last = up.uptimeMillis
        if (taps == 7) {
            taps = 0
            act()
        }
    }
}

@Composable
private fun Group(title: Int, first: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    Spacer(Modifier.height(if (first) 4.dp else 20.dp))
    BnSectionHeader(stringResource(title))
    Spacer(Modifier.height(4.dp))
    BnListGroup(content = content)
}

@Composable
private fun SwitchRow(headline: Int, supporting: Int, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    val haptics = rememberHaptics()
    val toggle = { value: Boolean ->
        haptics.toggle(value)
        onChange(value)
    }
    BnListRow(
        headline = stringResource(headline),
        supporting = stringResource(supporting),
        onClick = if (enabled) ({ toggle(!checked) }) else null,
        trailing = { Switch(checked = checked, onCheckedChange = toggle, enabled = enabled) },
    )
}

/** A row of the group that carries a label and a control below it. */
@Composable
private fun Block(label: String, trailing: String? = null, supporting: String? = null, content: @Composable ColumnScope.() -> Unit) {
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

@Composable
private fun PressureBlock(value: Float, onChange: (Float) -> Unit) {
    // Local while dragging, written when the finger lifts: no settings write per frame.
    var local by remember(value) { mutableFloatStateOf(value) }
    Block(stringResource(R.string.settings_pressure), trailing = "${(local * 100).roundToInt()} %") {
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
            Row {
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
 * Settings › Data: the switch for automatic backups with the outcome of the last one, and the
 * folder they go to. A folder that became unavailable shows quietly, with the way to fix it.
 */
@Composable
internal fun AutoBackupRows(state: AutoBackupState, onToggle: (Boolean) -> Unit, onChooseFolder: () -> Unit) {
    val haptics = rememberHaptics()
    val context = LocalContext.current
    val toggle = { value: Boolean ->
        haptics.toggle(value)
        onToggle(value)
    }
    fun date(time: Long): String = DateUtils.formatDateTime(
        context,
        time,
        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH,
    )
    val status = when {
        !state.enabled -> stringResource(R.string.settings_auto_backup_off)
        state.running -> stringResource(R.string.settings_auto_backup_running)
        state.lastError == AutoBackupError.FOLDER_UNAVAILABLE -> stringResource(R.string.settings_auto_backup_folder_gone)
        state.lastError == AutoBackupError.WRITE_FAILED -> stringResource(R.string.settings_auto_backup_failed, date(state.lastAttemptAt ?: 0L))
        state.lastSuccessAt != null && state.incomplete.isNotEmpty() ->
            stringResource(R.string.settings_auto_backup_incomplete, date(state.lastSuccessAt), titleList(state.incomplete))
        state.lastSuccessAt != null -> stringResource(R.string.settings_auto_backup_last, date(state.lastSuccessAt))
        else -> stringResource(R.string.settings_auto_backup_pending)
    }
    BnListRow(
        headline = stringResource(R.string.settings_auto_backup),
        supporting = status,
        // Which notebooks a backup lacks must be readable in full.
        supportingMaxLines = if (state.incomplete.isNotEmpty()) 4 else 2,
        icon = R.drawable.ms_history,
        onClick = { toggle(!state.enabled) },
        trailing = { Switch(checked = state.enabled, onCheckedChange = toggle) },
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

private val AccentColor.label: Int
    get() = when (this) {
        AccentColor.INK -> R.string.settings_accent_ink
        AccentColor.CLAY -> R.string.settings_accent_clay
        AccentColor.INDIGO -> R.string.settings_accent_indigo
        AccentColor.FOREST -> R.string.settings_accent_forest
        AccentColor.PLUM -> R.string.settings_accent_plum
        AccentColor.OCEAN -> R.string.settings_accent_ocean
    }

@Composable
private fun paperSummary(settings: AppSettings): String = listOf(
    stringResource(settings.defaultTemplate.label),
    stringResource(settings.defaultPaperSize.label),
    stringResource(if (settings.defaultLandscape) R.string.settings_paper_landscape else R.string.settings_paper_portrait),
).joinToString(" · ")

internal val PaperTemplate.label: Int
    get() = when (this) {
        PaperTemplate.BLANK -> R.string.template_blank
        PaperTemplate.RULED -> R.string.template_ruled
        PaperTemplate.RULED_MARGIN -> R.string.template_ruled_margin
        PaperTemplate.GRID -> R.string.template_grid
        PaperTemplate.GRID_MARGIN -> R.string.template_grid_margin
        PaperTemplate.DOTTED -> R.string.template_dotted
        PaperTemplate.CORNELL -> R.string.template_cornell
        PaperTemplate.GRAPH_MM -> R.string.template_graph_mm
        PaperTemplate.ISOMETRIC -> R.string.template_isometric
        PaperTemplate.MUSIC -> R.string.template_music
    }

internal val PaperSize.label: Int
    get() = when (this) {
        PaperSize.A4 -> R.string.settings_size_a4
        PaperSize.A5 -> R.string.settings_size_a5
        PaperSize.A3 -> R.string.settings_size_a3
        PaperSize.LETTER -> R.string.settings_size_letter
        PaperSize.TABLET -> R.string.settings_size_tablet
        PaperSize.SQUARE -> R.string.settings_size_square
    }
