package de.finnbusse.betternotes.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import de.finnbusse.betternotes.feature.settings.backup.CopyProblem
import de.finnbusse.betternotes.feature.settings.backup.RemoteArchive
import de.finnbusse.betternotes.feature.settings.backup.RemoteDocument
import de.finnbusse.betternotes.feature.settings.backup.RemoteIndex
import de.finnbusse.betternotes.feature.settings.backup.ReplacedLibrary
import de.finnbusse.betternotes.feature.settings.backup.ReplacedPlan
import de.finnbusse.betternotes.feature.settings.backup.TabletCopyStatus
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.screenshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Calendar

/** Settings › Data: the copy on this tablet in all its states, its sheet, and the way back to a replaced library. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-" + Devices.TABLET)
class TabletCopyScreenshotTest {
    private val today = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 14)
        set(Calendar.MINUTE, 32)
    }.timeInMillis
    private val last = 1_796_029_200_000L
    private val good = TabletCopyStatus(lastSuccessAt = today, notebooks = 23, copied = 23, bytes = 1_240_000_000, verified = true)
    private val replaced = ReplacedLibrary("a", last, 23, 1_100_000_000)

    private fun index(notebooks: Int, at: Long) = RemoteIndex(
        createdAt = at,
        library = RemoteArchive("library-a.zip", "a", 4_000),
        documents = List(notebooks) { RemoteDocument("$it", "Heft $it", size = 12_400_000, archive = "$it-a.zip") },
    )

    private fun shot(name: String, dark: Boolean = false, content: @Composable () -> Unit) = screenshot(name, dark = dark) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(24.dp).widthIn(max = 1200.dp).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) { content() }
    }

    /** A sheet page as it sits in the sheet. */
    @Composable
    private fun Page(title: String, content: @Composable () -> Unit) {
        Column(Modifier.widthIn(max = 560.dp).fillMaxWidth().background(BnTheme.pane, RoundedCornerShape(28.dp)).padding(24.dp)) {
            Text(title, style = BnTheme.type.headlineSerif, color = MaterialTheme.colorScheme.onSurface)
            Spacer(Modifier.height(16.dp))
            content()
        }
    }

    @Composable
    private fun Rows() {
        BnSectionHeader("Daten")
        BnListGroup {
            ReplacedLibraryRow(listOf(replaced)) {}
            TabletCopyRow(good) {}
        }
        for (status in listOf(
            TabletCopyStatus(),
            good.copy(running = true),
            good.copy(enabled = false),
            good.copy(problem = CopyProblem.SPACE, copied = 19),
            good.copy(missing = 4),
            good.copy(waiting = listOf("Analysis II")),
        )) BnListGroup { TabletCopyRow(status) {} }
    }

    @Composable
    private fun Overview(status: TabletCopyStatus) = Page("Kopie auf diesem Gerät") { TabletCopyOverview(status, {}, {}, {}, {}) }

    @Composable
    private fun Pages() {
        Row(horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(24.dp)) {
                Overview(good)
                Page("Frühere Bibliothek") { ReplacedLibraryList(listOf(replaced), {}, {}) }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(24.dp)) {
                Page("Hefte zurückholen") { NothingFound(CopyRestoreState.Nothing(picked = true)) }
                Page("Hefte zurückholen") { CopyChoices(listOf(index(23, last), index(4, last - 90 * 86_400_000L)), {}) {} }
            }
        }
    }

    @Test
    fun rows() = shot("settings_copy_rows") { Rows() }

    @Test
    fun rowsDark() = shot("settings_copy_rows_dark", dark = true) { Rows() }

    @Test
    fun pages() = shot("settings_copy_pages") { Pages() }

    @Test
    fun pagesDark() = shot("settings_copy_pages_dark", dark = true) { Pages() }

    @Test
    @Config(qualifiers = "de-" + Devices.PHONE)
    fun overviewPhone() = shot("settings_copy_phone") { Overview(good) }

    /** Android 8 and 9 before the user allowed it. */
    @Test
    @Config(qualifiers = "de-" + Devices.PHONE)
    fun notAllowedPhone() = shot("settings_copy_not_allowed_phone") { Overview(TabletCopyStatus(enabled = false, allowed = false)) }

    @Test
    @Config(qualifiers = "en-" + Devices.PHONE)
    fun englishPhone() = shot("settings_en_copy_phone") {
        Page("Copy on this device") { TabletCopyOverview(good.copy(missing = 1), {}, {}, {}, {}) }
    }

    @Test
    fun theRowSaysInPlainWordsHowTheCopyIsDoing() {
        val said = ArrayList<String>()
        screenshot("settings_copy_words") {
            said += tabletCopyStatus(good)
            said += tabletCopyStatus(good.copy(verified = false, lastSuccessAt = today - 86_400_000L))
            said += tabletCopyStatus(good.copy(problem = CopyProblem.SPACE, copied = 19))
            said += restoreConfirmText("3. Okt.", 5, ReplacedPlan.KEPT)
            said += restoreConfirmText("3. Okt.", 5, ReplacedPlan.NO_ROOM)
        }
        assertEquals("Zuletzt heute, 14:32 · 23\u00A0Hefte, geprüft", said[0])
        assertEquals("Zuletzt gestern, 14:32 · 23\u00A0Hefte", said[1])
        assertTrue(said[2], "zu wenig Platz" in said[2] && "19 von 23" in said[2])
        assertTrue(said[3], "Das Backup vom 3. Okt. mit 5\u00A0Heften ersetzt alles" in said[3])
        assertTrue(said[3], "30\u00A0Tage" in said[3] && "„Frühere Bibliothek“" in said[3])
        assertTrue(said[4], "nicht zurückholen" in said[4])
    }
}
