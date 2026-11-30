package de.finnbusse.betternotes

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.core.ui.components.BnPane
import de.finnbusse.betternotes.core.ui.theme.BnPalette
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.screenshot
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class ThemeScreenshotTest {
    @Test
    fun engineLoads() {
        assertEquals(NativeEngine.ABI, NativeEngine.abiVersion())
    }

    @Test
    fun themeLight() = screenshot("theme_light") { ThemeSample() }

    @Test
    fun themeDark() = screenshot("theme_dark", dark = true) { ThemeSample() }
}

@Composable
private fun ThemeSample() {
    BnPane(Modifier.fillMaxSize().padding(16.dp)) {
        Column(Modifier.padding(32.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("Guten Abend, Finn", style = BnTheme.type.heroSerif)
            Text("Headline large emphasized", style = MaterialTheme.typography.headlineLargeEmphasized)
            Text("Title large · Google Sans Flex 0123456789", style = MaterialTheme.typography.titleLarge)
            Text(
                "Body large — Notizhefte, Whiteboards und PDFs an einem ruhigen Ort.",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text("128", style = BnTheme.type.numeral)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = {}) { Text("Neues Heft") }
                FilledTonalButton(onClick = {}) { Text("Importieren") }
                OutlinedButton(onClick = {}) { Text("Abbrechen") }
                BnIcon(R.drawable.ms_ink_pen, null)
                BnIcon(R.drawable.ms_ink_highlighter_fill, null, tint = MaterialTheme.colorScheme.primary)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                repeat(BnPalette.size) { index ->
                    val tone = BnPalette.tone(index)
                    Box(Modifier.size(72.dp, 48.dp).background(tone.container, RoundedCornerShape(16.dp)), Alignment.Center) {
                        Box(Modifier.size(16.dp).background(tone.accent, CircleShape))
                    }
                }
            }
        }
    }
}
