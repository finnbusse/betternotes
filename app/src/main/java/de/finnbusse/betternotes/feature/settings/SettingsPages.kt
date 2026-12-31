package de.finnbusse.betternotes.feature.settings

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperStandards
import de.finnbusse.betternotes.core.model.ScrollMode
import de.finnbusse.betternotes.core.model.StylusButtonAction
import de.finnbusse.betternotes.core.ui.StepContent
import de.finnbusse.betternotes.core.ui.components.BnListRow
import de.finnbusse.betternotes.feature.handwriting.HwrModelProblem
import de.finnbusse.betternotes.feature.handwriting.HwrModelStatus
import de.finnbusse.betternotes.feature.library.components.FieldLabel
import de.finnbusse.betternotes.feature.library.components.HeaderButton
import de.finnbusse.betternotes.feature.library.components.LocalShellChrome
import de.finnbusse.betternotes.feature.library.components.PaneHeader
import de.finnbusse.betternotes.feature.library.components.TextInputDialog
import de.finnbusse.betternotes.feature.library.components.overhanging
import de.finnbusse.betternotes.feature.library.components.toPaneEnd
import de.finnbusse.betternotes.feature.library.create.ChoiceRow
import de.finnbusse.betternotes.feature.paper.OwnColour
import de.finnbusse.betternotes.feature.paper.PaperSettings
import de.finnbusse.betternotes.feature.paper.available
import de.finnbusse.betternotes.feature.paper.chosen
import de.finnbusse.betternotes.feature.settings.backup.AutoBackupState
import de.finnbusse.betternotes.feature.settings.backup.ReplacedLibrary
import de.finnbusse.betternotes.feature.settings.backup.ServerBackupStatus
import de.finnbusse.betternotes.feature.settings.backup.TabletCopyStatus

/** Wider than this no text of the settings goes. */
private val PageWidth = 720.dp

/** The head of a page of the settings. Without [onBack] the menu stands beside it. */
@Composable
internal fun PageHeader(title: String, onBack: (() -> Unit)?) = PaneHeader(
    title = title,
    navigation = onBack?.let { back -> { HeaderButton(R.drawable.ms_arrow_back, stringResource(R.string.action_back), back) } },
)

/** A level of the settings that scrolls under its head. */
@Composable
internal fun ScrollingPage(content: @Composable ColumnScope.() -> Unit) {
    val chrome = LocalShellChrome.current
    Column(
        Modifier
            .fillMaxSize()
            .overhanging(chrome)
            .verticalScroll(rememberScrollState())
            .padding(start = chrome.contentPadding, end = chrome.contentPadding + chrome.overhang, top = 4.dp, bottom = 40.dp)
            .toPaneEnd(chrome, max = PageWidth),
        content = content,
    )
}

@Composable
internal fun PenPage(settings: AppSettings, update: ((AppSettings) -> AppSettings) -> Unit, onBack: (() -> Unit)?) = Column(Modifier.fillMaxSize()) {
    PageHeader(stringResource(R.string.settings_input), onBack)
    ScrollingPage {
        Group(R.string.settings_pen, first = true) {
            val paper = settings.paper.chosen().paperColor
            PressureBlock(settings.pressureSensitivity, paper, if (PaperColors.isDark(paper)) LightInk else DarkInk) { value -> update { it.copy(pressureSensitivity = value) } }
            Block(stringResource(R.string.settings_stylus_button)) {
                ChoiceRow(
                    options = listOf(
                        StylusButtonAction.ERASER to stringResource(R.string.settings_stylus_eraser),
                        StylusButtonAction.LASSO to stringResource(R.string.settings_stylus_lasso),
                        StylusButtonAction.NONE to stringResource(R.string.settings_stylus_none),
                    ),
                    selected = settings.stylusButtonAction,
                    onSelect = { action -> update { it.copy(stylusButtonAction = action) } },
                    onCard = true,
                )
            }
            SwitchRow(stringResource(R.string.settings_prediction), stringResource(R.string.settings_prediction_text), settings.motionPrediction) { on -> update { it.copy(motionPrediction = on) } }
        }
        Group(R.string.settings_hand) {
            SwitchRow(stringResource(R.string.settings_finger), stringResource(R.string.settings_finger_text), settings.fingersDraw) { on -> update { it.withFingersDrawing(on) } }
            SwitchRow(stringResource(R.string.settings_palm), stringResource(R.string.settings_palm_text), settings.palmRejection) { on -> update { it.copy(palmRejection = on) } }
        }
        Group(R.string.settings_writing) {
            SwitchRow(stringResource(R.string.settings_adapt_ink), stringResource(R.string.settings_adapt_ink_text), settings.adaptInk) { on -> update { it.copy(adaptInk = on) } }
            SwitchRow(stringResource(R.string.settings_haptics), stringResource(R.string.settings_haptics_text), settings.hapticFeedback) { on -> update { it.copy(hapticFeedback = on) } }
            SwitchRow(stringResource(R.string.settings_keep_on), stringResource(R.string.settings_keep_on_text), settings.keepScreenOn) { on -> update { it.copy(keepScreenOn = on) } }
        }
    }
}

private const val DarkInk = 0xFF1C1B19.toInt()
private const val LightInk = 0xFFF3F0EA.toInt()

/** The paper new notebooks begin with: the settings every paper has, and the direction in which its pages are turned. */
@Composable
internal fun PaperPage(settings: AppSettings, update: ((AppSettings) -> AppSettings) -> Unit, onBack: (() -> Unit)?) {
    var colouring by rememberSaveable { mutableStateOf(false) }
    val papers = LocalAppContainer.current.ownPapers
    // What is shown is what the next notebook gets.
    val paper = settings.paper.available(papers::has)
    val onChange = { changed: PaperStandards -> update { it.withPaper(changed) } }
    val place = Modifier.padding(horizontal = LocalShellChrome.current.contentPadding).widthIn(max = PageWidth)
    BackHandler(colouring) { colouring = false }
    Column(Modifier.fillMaxSize()) {
        PageHeader(stringResource(if (colouring) R.string.paper_own_colour else R.string.settings_paper_default), if (colouring) ({ colouring = false }) else onBack)
        StepContent(colouring, Modifier.weight(1f), depth = { if (it) 1 else 0 }) { picking ->
            if (picking) {
                OwnColour(paper, onChange, place.padding(top = 4.dp))
            } else {
                PaperSettings(paper, onChange, { colouring = true }, place.fillMaxSize().padding(top = 4.dp)) {
                    FieldLabel(stringResource(R.string.settings_scroll))
                    ChoiceRow(
                        options = listOf(
                            ScrollMode.VERTICAL to stringResource(R.string.settings_scroll_vertical),
                            ScrollMode.HORIZONTAL to stringResource(R.string.settings_scroll_horizontal),
                        ),
                        selected = settings.defaultScrollMode,
                        onSelect = { mode -> update { it.copy(defaultScrollMode = mode) } },
                        modifier = Modifier.padding(bottom = 24.dp),
                    )
                }
            }
        }
    }
}

@Composable
internal fun HandwritingPage(
    settings: AppSettings,
    update: ((AppSettings) -> AppSettings) -> Unit,
    language: String,
    status: HwrModelStatus,
    problem: HwrModelProblem,
    onDownload: () -> Unit,
    onDelete: () -> Unit,
    onLanguage: () -> Unit,
    onBack: (() -> Unit)?,
) = Column(Modifier.fillMaxSize()) {
    PageHeader(stringResource(R.string.settings_handwriting), onBack)
    ScrollingPage {
        Group(first = true) {
            BnListRow(headline = stringResource(R.string.settings_hwr_language), supporting = language, icon = R.drawable.ms_language, onClick = onLanguage)
            ModelRow(status, problem, onDownload, onDelete)
        }
        Group {
            SwitchRow(stringResource(R.string.settings_hwr_index), stringResource(R.string.settings_hwr_index_text), settings.handwritingIndexing, icon = R.drawable.ms_search) { on -> update { it.copy(handwritingIndexing = on) } }
        }
    }
}

@Composable
internal fun LookPage(settings: AppSettings, update: ((AppSettings) -> AppSettings) -> Unit, onBack: (() -> Unit)?) {
    var naming by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        PageHeader(stringResource(R.string.settings_appearance), onBack)
        ScrollingPage {
            ThemeChoice(settings) { mode -> update { it.copy(themeMode = mode) } }
            Group(R.string.settings_colours) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    SwitchRow(stringResource(R.string.settings_dynamic), stringResource(R.string.settings_dynamic_text), settings.dynamicColor) { on -> update { it.copy(dynamicColor = on) } }
                }
                AccentBlock(settings, enabled = !accentIsDynamic(settings)) { accent -> update { it.copy(accent = accent) } }
            }
            Group(R.string.library_nav_home) {
                BnListRow(
                    headline = stringResource(R.string.settings_name),
                    supporting = settings.displayName.ifBlank { stringResource(R.string.settings_name_text) },
                    onClick = { naming = true },
                )
            }
        }
    }
    if (naming) {
        TextInputDialog(
            title = stringResource(R.string.settings_name),
            initial = settings.displayName,
            placeholder = stringResource(R.string.settings_name_hint),
            confirmLabel = stringResource(R.string.action_save),
            onDismiss = { naming = false },
            onConfirm = { name ->
                update { it.copy(displayName = name) }
                naming = false
            },
            allowEmpty = true,
        )
    }
}

/** Whether the wallpaper decides about the accent, and not the user. */
internal fun accentIsDynamic(settings: AppSettings) = settings.dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

/** Where the notebooks are safe: by themselves, in a file of one's own, and from another app. */
@Composable
internal fun DataPage(
    folder: AutoBackupState,
    server: ServerBackupStatus,
    copy: TabletCopyStatus,
    replaced: List<ReplacedLibrary>,
    storage: Long?,
    onSheet: (SettingsSheet) -> Unit,
    onExport: () -> Unit,
    onImport: () -> Unit,
    onBack: (() -> Unit)?,
) = Column(Modifier.fillMaxSize()) {
    PageHeader(stringResource(R.string.settings_data), onBack)
    ScrollingPage {
        val context = LocalContext.current
        Group(R.string.settings_backup_automatic, first = true) {
            TabletCopyRow(copy) { onSheet(SettingsSheet.TABLET_COPY) }
            BackupDestinationRows(folder, server, onFolder = { onSheet(SettingsSheet.FOLDER_BACKUP) }, onServer = { onSheet(SettingsSheet.SERVER_BACKUP) })
        }
        Group(R.string.settings_backup_by_hand) {
            BnListRow(
                headline = stringResource(R.string.settings_backup_export),
                supporting = stringResource(R.string.settings_backup_export_text),
                icon = R.drawable.ms_backup,
                onClick = onExport,
            )
            BnListRow(
                headline = stringResource(R.string.settings_backup_import),
                supporting = stringResource(R.string.settings_backup_import_text),
                icon = R.drawable.ms_unarchive,
                onClick = onImport,
            )
            ReplacedLibraryRow(replaced) { onSheet(SettingsSheet.REPLACED) }
        }
        Group {
            BnListRow(
                headline = stringResource(R.string.library_goodnotes_entry),
                supporting = stringResource(R.string.settings_goodnotes_text),
                icon = R.drawable.ms_move_to_inbox,
                onClick = { onSheet(SettingsSheet.GOODNOTES) },
            )
            BnListRow(
                headline = stringResource(R.string.settings_storage),
                supporting = storage?.let {
                    val used = stringResource(R.string.settings_storage_used, dataSize(context, it))
                    if (copy.bytes > 0) stringResource(R.string.copy_storage, used, dataSize(context, copy.bytes)) else used
                } ?: stringResource(R.string.settings_storage_measuring),
                icon = R.drawable.ms_inventory_2,
            )
        }
    }
}
