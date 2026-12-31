package de.finnbusse.betternotes.feature.settings

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.finnbusse.betternotes.BuildConfig
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.core.model.ThemeMode
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.core.ui.components.BnListRow
import de.finnbusse.betternotes.feature.handwriting.HwrModelStatus
import de.finnbusse.betternotes.feature.library.SettingsPage
import de.finnbusse.betternotes.feature.library.components.ActionBelow
import de.finnbusse.betternotes.feature.paper.chosen
import de.finnbusse.betternotes.feature.paper.rememberPaperWords
import de.finnbusse.betternotes.feature.settings.backup.AutoBackupError
import de.finnbusse.betternotes.feature.settings.backup.AutoBackupState
import de.finnbusse.betternotes.feature.settings.backup.CopyProblem
import de.finnbusse.betternotes.feature.settings.backup.ServerBackupStatus
import de.finnbusse.betternotes.feature.settings.backup.TabletCopyStatus
import de.finnbusse.betternotes.feature.widget.canPinWidgets

/** What the menu says about each page, so that one often need not open it. */
internal class MenuWords(val pen: String, val paper: String, val handwriting: String, val look: String, val data: String, val dataNeedsUser: Boolean)

/**
 * The first level of the settings: few points, each with what applies now in small. [shown] is the page that stands
 * beside the menu; null where each page takes its place. The point "Debugging" is there when it [isDebugging]; holding
 * the version for a while asks for it ([onDebugging]).
 */
@Composable
internal fun SettingsMenu(
    words: MenuWords,
    shown: SettingsPage?,
    isDebugging: Boolean,
    onPage: (SettingsPage) -> Unit,
    onDebugging: () -> Unit,
    onWidgets: () -> Unit,
    onIntro: () -> Unit,
    onLicenses: () -> Unit,
) {
    @Composable
    fun point(page: SettingsPage, title: Int, says: String, @DrawableRes icon: Int, @DrawableRes filled: Int, needsUser: Boolean = false, modifier: Modifier = Modifier) = BnListRow(
        headline = stringResource(title),
        modifier = if (shown == null) modifier else modifier.semantics { selected = page == shown },
        supporting = says,
        icon = icon,
        selectedIcon = filled,
        selected = page == shown,
        onClick = { onPage(page) },
        trailing = if (shown != null && !needsUser) {
            null
        } else {
            {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (needsUser) BnIcon(R.drawable.ms_error, null, Modifier.size(20.dp), MaterialTheme.colorScheme.error)
                    if (shown == null) BnIcon(R.drawable.ms_chevron_right, null, Modifier.size(20.dp), MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
    )
    Group(first = true) {
        point(SettingsPage.PEN, R.string.settings_input, words.pen, R.drawable.ms_stylus, R.drawable.ms_stylus_fill)
        point(SettingsPage.PAPER, R.string.settings_paper, words.paper, R.drawable.ms_description, R.drawable.ms_description_fill)
        point(SettingsPage.HANDWRITING, R.string.settings_handwriting_short, words.handwriting, R.drawable.ms_signature, R.drawable.ms_signature_fill)
    }
    Group {
        point(SettingsPage.LOOK, R.string.settings_appearance, words.look, R.drawable.ms_palette, R.drawable.ms_palette_fill)
        if (canPinWidgets()) {
            BnListRow(
                headline = stringResource(R.string.settings_widgets),
                supporting = stringResource(R.string.settings_widgets_text),
                icon = R.drawable.ms_widgets,
                onClick = onWidgets,
            )
        }
        point(SettingsPage.DATA, R.string.settings_data, words.data, R.drawable.ms_backup, R.drawable.ms_backup_fill, words.dataNeedsUser)
    }
    Group {
        point(SettingsPage.NEWS, R.string.news_title, stringResource(R.string.settings_version, BuildConfig.VERSION_NAME), R.drawable.ms_redeem, R.drawable.ms_redeem_fill, modifier = Modifier.onHeld(onDebugging))
        BnListRow(
            headline = stringResource(R.string.settings_intro),
            supporting = stringResource(R.string.settings_intro_text),
            icon = R.drawable.ms_school,
            onClick = onIntro,
        )
        if (isDebugging) point(SettingsPage.DEBUGGING, R.string.debugging_title, stringResource(R.string.debugging_text), R.drawable.ms_bug_report, R.drawable.ms_bug_report_fill)
    }
    Spacer(Modifier.height(12.dp))
    ActionBelow(stringResource(R.string.settings_licenses), onLicenses, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun menuWords(
    settings: AppSettings,
    language: String,
    model: HwrModelStatus,
    folder: AutoBackupState,
    server: ServerBackupStatus,
    copy: TabletCopyStatus,
): MenuWords {
    val asking = backupThatAsks(folder, server, copy)
    return MenuWords(
        pen = stringResource(if (settings.fingersDraw) R.string.settings_pen_and_finger else R.string.settings_pen_only),
        paper = paperSummary(settings),
        handwriting = when (model) {
            HwrModelStatus.READY -> language
            HwrModelStatus.DOWNLOADING -> stringResource(R.string.settings_hwr_loading_short, language)
            else -> stringResource(R.string.settings_hwr_missing_short, language)
        },
        look = stringResource(
            R.string.settings_look_summary,
            stringResource(if (settings.themeMode == ThemeMode.SYSTEM) R.string.settings_look_system else settings.themeMode.label),
            if (accentIsDynamic(settings)) stringResource(R.string.settings_look_wallpaper) else stringResource(settings.accent.label),
        ),
        data = if (asking != null) stringResource(R.string.settings_backup_asks, stringResource(asking)) else lastBackup(folder, server, copy),
        dataNeedsUser = asking != null,
    )
}

/** When something was backed up by itself for the last time, wherever to. */
@Composable
private fun lastBackup(folder: AutoBackupState, server: ServerBackupStatus, copy: TabletCopyStatus): String {
    val copies = copy.enabled && copy.allowed
    val serves = server.config.configured && server.config.enabled
    val last = listOfNotNull(
        copy.lastSuccessAt.takeIf { copies },
        folder.lastSuccessAt.takeIf { folder.enabled },
        server.lastSuccessAt.takeIf { serves },
    ).maxOrNull()
    return when {
        last != null -> stringResource(R.string.settings_backup_last, dayAndTime(last))
        copies || folder.enabled || serves -> stringResource(R.string.settings_backup_none_yet)
        else -> stringResource(R.string.settings_backup_none)
    }
}

/**
 * The backup that does not go on without the user, by its name; null when all is well or will be at the next attempt
 * by itself. The menu says it, so that nobody has to look for it on the page behind.
 */
internal fun backupThatAsks(folder: AutoBackupState, server: ServerBackupStatus, copy: TabletCopyStatus): Int? = when {
    server.config.configured && (server.passwordUnreadable || server.config.enabled && (server.missing > 0 || server.problem != null && server.problem !in PassingProblems)) ->
        R.string.settings_server_backup
    folder.enabled && folder.lastError == AutoBackupError.FOLDER_UNAVAILABLE -> R.string.settings_folder_backup
    copy.enabled && (!copy.allowed || copy.missing > 0 || copy.problem == CopyProblem.SPACE) -> R.string.copy_title
    else -> null
}

/** "Liniert mit Rand, 9 mm, A4", or the name of an own paper. */
@Composable
private fun paperSummary(settings: AppSettings): String {
    val own by LocalAppContainer.current.ownPapers.papers.collectAsStateWithLifecycle()
    val words = rememberPaperWords()
    val paper = settings.paper
    return own.firstOrNull { it.id == paper.own?.paper }?.name ?: words.summary(paper.copy(own = null).chosen())
}
