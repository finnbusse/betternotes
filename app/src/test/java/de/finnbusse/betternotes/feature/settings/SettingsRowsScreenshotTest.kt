package de.finnbusse.betternotes.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.model.AccentColor
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.core.ui.components.BnListGroup
import de.finnbusse.betternotes.core.ui.components.BnSectionHeader
import de.finnbusse.betternotes.feature.settings.backup.AutoBackupError
import de.finnbusse.betternotes.feature.settings.backup.AutoBackupState
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.screenshot
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The new rows of Settings › Appearance and › Data in all their states. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class SettingsRowsScreenshotTest {
    private val folder = "content://com.android.externalstorage.documents/tree/primary%3ABackups"
    private val last = 1_796_029_200_000L

    private fun shot(name: String, dark: Boolean = false) = screenshot(name, dark = dark) {
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(32.dp)
                .widthIn(max = 720.dp)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            BnSectionHeader("Accent")
            BnListGroup { AccentBlock(AppSettings(accent = AccentColor.CLAY), enabled = true) {} }
            BnListGroup { AccentBlock(AppSettings(accent = AccentColor.CLAY), enabled = false) {} }
            BnSectionHeader("Data")
            BnListGroup { AutoBackupRows(AutoBackupState(), {}, {}) }
            BnListGroup { AutoBackupRows(AutoBackupState(enabled = true, folderUri = folder, folderName = "Backups"), {}, {}) }
            BnListGroup {
                AutoBackupRows(AutoBackupState(enabled = true, folderUri = folder, folderName = "Backups", lastSuccessAt = last, lastFingerprint = "x"), {}, {})
            }
            BnListGroup {
                AutoBackupRows(
                    AutoBackupState(enabled = true, folderUri = folder, folderName = "Backups", lastSuccessAt = last, incomplete = listOf("Mathe", "Physik", "Bio", "Chemie", "Latein")),
                    {},
                    {},
                )
            }
            BnListGroup {
                AutoBackupRows(
                    AutoBackupState(enabled = true, folderUri = folder, folderName = "Backups", lastSuccessAt = last, lastAttemptAt = last, lastError = AutoBackupError.FOLDER_UNAVAILABLE),
                    {},
                    {},
                )
            }
            BnListGroup {
                AutoBackupRows(
                    AutoBackupState(enabled = true, folderUri = folder, folderName = "Backups", lastAttemptAt = last, lastError = AutoBackupError.WRITE_FAILED),
                    {},
                    {},
                )
            }
        }
    }

    @Test
    fun rows() = shot("settings_rows")

    @Test
    fun rowsDark() = shot("settings_rows_dark", dark = true)

    @Test
    @Config(qualifiers = "de-" + Devices.PHONE)
    fun rowsPhone() = shot("settings_de_rows_phone")

    @Test
    @Config(qualifiers = "de-" + Devices.PHONE)
    fun rowsPhoneDark() = shot("settings_de_rows_phone_dark", dark = true)
}
