package de.finnbusse.betternotes.feature.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.ui.SheetHost
import de.finnbusse.betternotes.core.ui.StepContent
import de.finnbusse.betternotes.feature.library.LibraryNavigator
import de.finnbusse.betternotes.feature.library.LibrarySection
import de.finnbusse.betternotes.feature.library.SettingsPage
import de.finnbusse.betternotes.feature.library.components.LocalShellChrome
import de.finnbusse.betternotes.feature.library.components.PaneHeader
import de.finnbusse.betternotes.feature.library.goodnotes.GoodNotesImportSheet
import de.finnbusse.betternotes.feature.news.NewsScreen
import de.finnbusse.betternotes.feature.settings.backup.BackupManager
import de.finnbusse.betternotes.feature.widget.WidgetsSheet
import de.finnbusse.betternotes.feature.widget.rememberWidgetPlacing

/** What the settings do in a sheet: one task that is done and closed again. Everything else has its place on a page. */
internal enum class SettingsSheet { LANGUAGE, LICENSES, REPLACED, TABLET_COPY, FOLDER_BACKUP, SERVER_BACKUP, GOODNOTES, WIDGETS }

/** From this width of the pane on the menu stays in sight beside the page that it opens. */
private val SideBySideFrom = 840.dp

/** The menu there, without the room around it. */
private val MenuWidth = 320.dp

/**
 * The settings: a menu of few points, and behind each a short page ([SettingsPage]). On a tablet both stand beside each
 * other, elsewhere the page takes the place of the menu. Which page is open is in [nav]; changes apply at once.
 */
@Composable
fun SettingsScreen(
    nav: LibraryNavigator = rememberSaveable(saver = LibraryNavigator.Saver) { LibraryNavigator(LibrarySection.SETTINGS) },
    restoreFrom: Uri? = null,
    onRestoreHandled: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val app = LocalAppContainer.current
    val vm: SettingsViewModel = viewModel(factory = SettingsViewModel.factory(app))
    val settings by vm.settings.collectAsStateWithLifecycle()
    val modelStatus by vm.modelStatus.collectAsStateWithLifecycle()
    val modelProblem by vm.modelProblem.collectAsStateWithLifecycle()
    val storage by vm.storage.collectAsStateWithLifecycle()
    // Survives a turn of the tablet: a sheet may be in the middle of bringing notebooks back.
    var sheet by rememberSaveable { mutableStateOf<SettingsSheet?>(null) }
    val placeWidget = rememberWidgetPlacing()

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
    val language = vm.languages.firstOrNull { it.tag == settings.handwritingLanguage }?.displayName ?: settings.handwritingLanguage

    val menu: @Composable (SettingsPage?) -> Unit = { shown ->
        Column(Modifier.fillMaxSize()) {
            PaneHeader(title = stringResource(R.string.library_nav_settings))
            ScrollingPage {
                SettingsMenu(
                    menuWords(settings, language, modelStatus, autoBackup, serverBackup, tabletCopy),
                    shown,
                    isDebugging = settings.showsDebugging,
                    onPage = nav::openSettings,
                    onDebugging = { vm.update { it.copy(showsDebugging = true) } },
                    onWidgets = { sheet = SettingsSheet.WIDGETS },
                    onIntro = app.welcome::again,
                    onLicenses = { sheet = SettingsSheet.LICENSES },
                )
            }
        }
    }
    val page: @Composable (SettingsPage, (() -> Unit)?) -> Unit = { page, onBack ->
        when (page) {
            SettingsPage.PEN -> PenPage(settings, vm::update, onBack)
            SettingsPage.PAPER -> PaperPage(settings, vm::update, onBack)
            SettingsPage.HANDWRITING -> HandwritingPage(settings, vm::update, language, modelStatus, modelProblem, vm::downloadModel, vm::deleteModel, { sheet = SettingsSheet.LANGUAGE }, onBack)
            SettingsPage.LOOK -> LookPage(settings, vm::update, onBack)
            SettingsPage.DATA -> DataPage(
                autoBackup, serverBackup, tabletCopy, replaced, storage,
                onSheet = { sheet = it },
                onExport = { runCatching { exportPicker.launch(vm.suggestedBackupName()) } },
                onImport = {
                    // Opening the picker sends the app to the background: no automatic backup then.
                    vm.holdOffAutoBackup(true)
                    runCatching { importPicker.launch(arrayOf(BackupManager.MIME_TYPE, "application/octet-stream")) }
                        .onFailure { vm.holdOffAutoBackup(false) }
                },
                onBack = onBack,
            )
            SettingsPage.NEWS -> NewsScreen(
                onBack,
                onDebugging = {
                    vm.update { it.copy(showsDebugging = true) }
                    nav.openSettings(SettingsPage.DEBUGGING)
                },
            )
            SettingsPage.DEBUGGING -> DebuggingPage(
                onHide = {
                    vm.update { it.copy(showsDebugging = false) }
                    nav.openSettings(null)
                },
                onBack = onBack,
            )
        }
    }

    val chrome = LocalShellChrome.current
    // Coming back, a level stands where it was left.
    val places = rememberSaveableStateHolder()
    BoxWithConstraints(modifier.fillMaxSize()) {
        val sideBySide = maxWidth >= SideBySideFrom
        SideEffect { nav.settingsSideBySide = sideBySide }
        if (sideBySide) {
            val shown = nav.settingsPage ?: SettingsPage.entries.first()
            Row {
                // Only the page reaches the end of the pane.
                CompositionLocalProvider(LocalShellChrome provides chrome.copy(paneAhead = { 0 }, overhang = 0.dp)) {
                    Column(Modifier.width(chrome.contentPadding + MenuWidth + chrome.contentPadding)) { places.SaveableStateProvider("menu") { menu(shown) } }
                }
                StepContent(shown, Modifier.weight(1f)) { shows -> places.SaveableStateProvider(shows.name) { page(shows, null) } }
            }
        } else {
            StepContent(nav.settingsPage, depth = { if (it == null) 0 else 1 }) { shows ->
                places.SaveableStateProvider(shows?.name ?: "menu") {
                    if (shows == null) menu(null) else page(shows) { nav.openSettings(null) }
                }
            }
        }
    }

    SheetHost(sheet, which = { it }) { shown ->
        when (shown) {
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
            SettingsSheet.WIDGETS -> WidgetsSheet(placeWidget) { sheet = null }
        }
    }
    BackupDialogs(vm)
}
