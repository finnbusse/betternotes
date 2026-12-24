package de.finnbusse.betternotes.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.ui.components.BnListGroup
import de.finnbusse.betternotes.core.ui.components.BnSectionHeader
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.settings.backup.AutoBackupState
import de.finnbusse.betternotes.feature.settings.backup.RemoteArchive
import de.finnbusse.betternotes.feature.settings.backup.RemoteBackup
import de.finnbusse.betternotes.feature.settings.backup.RemoteDocument
import de.finnbusse.betternotes.feature.settings.backup.RemoteIndex
import de.finnbusse.betternotes.feature.settings.backup.RemoteVersion
import de.finnbusse.betternotes.feature.settings.backup.ServerBackupStatus
import de.finnbusse.betternotes.feature.settings.backup.ServerConfig
import de.finnbusse.betternotes.feature.settings.backup.ServerProblem
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.screenshot
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Settings › Data with both backup destinations, and the pages of the server backup sheet. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class ServerBackupScreenshotTest {
    private val last = 1_796_029_200_000L
    private val folder = AutoBackupState(enabled = true, folderUri = "content://x/tree/primary%3ABackups", folderName = "Backups", lastSuccessAt = last)
    private val iserv = ServerConfig(address = "https://webdav.gymnasium-musterstadt.de/", user = "m.mustermann", folder = "Files/BetterNotes-Backup", passwordData = "x", enabled = true)
    private val ok = ServerBackupStatus(config = iserv, lastSuccessAt = last, documents = 24, bytes = 182_000_000)

    private val remote = RemoteBackup(
        RemoteIndex(
            writeId = "w",
            createdAt = last,
            library = RemoteArchive("library-a.zip", "a", 4_000),
            documents = listOf(
                RemoteDocument("1", "Analysis II", modifiedAt = last, size = 12_400_000, archive = "1-a.zip", previous = "1-b.zip", previousSize = 12_100_000, previousModifiedAt = last - 86_400_000),
                RemoteDocument("2", "Geschichte – Weimarer Republik", modifiedAt = last - 3 * 86_400_000L, size = 3_200_000, archive = "2-a.zip"),
                RemoteDocument("3", "Physik Mechanik", modifiedAt = last - 9 * 86_400_000L, size = 48_000_000, archive = "3-a.zip"),
                RemoteDocument("4", "Vokabeln Englisch Unit 4", modifiedAt = last - 12 * 86_400_000L, size = 1_100_000, archive = "4-a.zip", trashed = true),
                RemoteDocument("5", "Chemie Protokolle", modifiedAt = last - 2 * 86_400_000L, size = 7_300_000, archive = "5-a.zip", deleted = true, deletedAt = last - 86_400_000L),
            ),
        ),
    )

    /** Two tablets wrote in it: the version of the other one is kept next to the usual two. */
    private val conflicted = remote.index.documents.first().copy(
        kept = listOf(RemoteVersion("1-c.zip", "c", 11_800_000, last - 5 * 86_400_000L, keptSince = last)),
    )

    private fun shot(name: String, dark: Boolean = false, content: @Composable () -> Unit) = screenshot(name, dark = dark) {
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(32.dp)
                .widthIn(max = 1200.dp)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) { content() }
    }

    /** A sheet page as it sits in the sheet: pane-coloured, sheet padding, serif title. */
    @Composable
    private fun Page(title: String, content: @Composable () -> Unit) {
        Column(
            Modifier
                .widthIn(max = 560.dp)
                .fillMaxWidth()
                .background(BnTheme.pane, RoundedCornerShape(28.dp))
                .padding(24.dp),
        ) {
            Text(title, style = BnTheme.type.headlineSerif, color = MaterialTheme.colorScheme.onSurface)
            Spacer(Modifier.height(16.dp))
            content()
        }
    }

    @Composable
    private fun DataRows() {
        BnSectionHeader("Data")
        BnListGroup { BackupDestinationRows(AutoBackupState(), ServerBackupStatus(), {}, {}) }
        BnListGroup { BackupDestinationRows(folder, ok, {}, {}) }
        BnListGroup { BackupDestinationRows(folder.copy(running = true), ok.copy(running = true, progress = 0.4f), {}, {}) }
        BnListGroup { BackupDestinationRows(folder, ok.copy(problem = ServerProblem.QUOTA), {}, {}) }
        BnListGroup { BackupDestinationRows(folder, ok.copy(passwordUnreadable = true), {}, {}) }
        BnListGroup { BackupDestinationRows(folder.copy(incomplete = listOf("Analysis II")), ok.copy(damaged = listOf("Analysis II")), {}, {}) }
        BnListGroup { BackupDestinationRows(folder, ok.copy(waiting = listOf("Analysis II", "Physik Mechanik", "Chemie")), {}, {}) }
    }

    /** What the server backup asks, the restore list with notebooks that are gone here, and the versions of one. */
    @Composable
    private fun Questions() {
        Row(horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(24.dp)) {
                Page("Backup to a server") { ServerOverview(ok.copy(missing = 12), {}, {}, {}, {}, {}) }
                Page("Analysis II") { VersionList(conflicted) {} }
            }
            Column(Modifier.weight(1f)) {
                Page("Restore from the server") { ServerRestoreContent(ServerRestoreState.Ready(remote), {}, {}, { _, _ -> }, {}, {}) }
            }
        }
    }

    @Composable
    private fun Pages() {
        Row(horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(24.dp)) {
                Page("Backup to a server") { ServerOverview(ok, {}, {}, {}, {}, {}) }
                Page("Backup to a folder") { FolderBackupContent(folder, {}, {}) }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(24.dp)) {
                Page("Server") {
                    ServerAccountForm(
                        form = AccountForm(iserv = true, domain = "gymnasium-musterstadt.de", user = "m.mustermann", password = "secret"),
                        onFormChange = {},
                        explain = false,
                        passwordStored = true,
                        test = ConnectionTestState.Result(ServerProblem.WRONG_PASSWORD),
                    )
                }
                Page("Restore from the server") {
                    ServerRestoreContent(ServerRestoreState.Ready(remote), {}, {}, { _, _ -> }, {}, {})
                }
            }
        }
    }

    @Test
    fun dataRows() = shot("settings_backup_rows") { DataRows() }

    @Test
    fun dataRowsDark() = shot("settings_backup_rows_dark", dark = true) { DataRows() }

    @Test
    @Config(qualifiers = "de-" + Devices.PHONE)
    fun dataRowsPhoneGerman() = shot("settings_de_backup_rows_phone") { DataRows() }

    @Test
    fun serverPages() = shot("settings_server_pages") { Pages() }

    @Test
    fun serverPagesDark() = shot("settings_server_pages_dark", dark = true) { Pages() }

    @Test
    fun serverQuestions() = shot("settings_server_questions") { Questions() }

    @Test
    fun serverQuestionsDark() = shot("settings_server_questions_dark", dark = true) { Questions() }

    @Test
    @Config(qualifiers = "de-" + Devices.PHONE)
    fun serverIndexLostPhoneGerman() = shot("settings_de_server_index_lost_phone") {
        Page("Backup auf einen Server") { ServerOverview(ok.copy(problem = ServerProblem.INDEX_LOST), {}, {}, {}, {}, {}) }
    }

    @Test
    @Config(qualifiers = "de-" + Devices.PHONE)
    fun serverMissingPhoneGerman() = shot("settings_de_server_missing_phone") {
        Page("Backup auf einen Server") { ServerOverview(ok.copy(missing = 12), {}, {}, {}, {}, {}) }
    }

    @Test
    @Config(qualifiers = "de-" + Devices.PHONE)
    fun serverRestoreListPhoneGerman() = shot("settings_de_server_restore_phone") {
        Page("Analysis II") { VersionList(conflicted) {} }
        Page("Vom Server wiederherstellen") { ServerRestoreContent(ServerRestoreState.Ready(remote), {}, {}, { _, _ -> }, {}, {}) }
    }

    @Test
    @Config(qualifiers = "de-" + Devices.PHONE)
    fun serverPagesPhoneGerman() = shot("settings_de_server_pages_phone") {
        Page("Backup auf einen Server") { ServerOverview(ok.copy(problem = ServerProblem.OTHER_DEVICE), {}, {}, {}, {}, {}) }
        Page("Server") {
            ServerAccountForm(AccountForm(iserv = false, address = "https://cloud.example.org/remote.php/dav/files/mustermann/", user = "mustermann"), {}, explain = true, passwordStored = false, test = ConnectionTestState.Idle)
        }
    }

    @Test
    @Config(qualifiers = "de-" + Devices.PHONE)
    fun serverAccountAndRestorePhoneGerman() = shot("settings_de_server_account_phone") {
        // The server-type choice and the restore list must fit a phone in German.
        Page("Server") {
            ServerAccountForm(AccountForm(iserv = false, address = "https://cloud.example.org/remote.php/dav/files/mustermann/", user = "mustermann"), {}, explain = false, passwordStored = false, test = ConnectionTestState.Idle)
        }
        Page("Vom Server wiederherstellen") { ServerRestoreContent(ServerRestoreState.Ready(remote), {}, {}, { _, _ -> }, {}, {}) }
    }
}
