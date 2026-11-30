package de.finnbusse.betternotes

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.model.AccentColor
import de.finnbusse.betternotes.core.ui.components.BnChip
import de.finnbusse.betternotes.core.ui.components.BnFloatingSurface
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.core.ui.components.BnIconButton
import de.finnbusse.betternotes.core.ui.components.BnListGroup
import de.finnbusse.betternotes.core.ui.components.BnListRow
import de.finnbusse.betternotes.core.ui.components.BnPane
import de.finnbusse.betternotes.core.ui.components.BnSectionHeader
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.testContainer
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Living reference of the BetterNotes look ("ink & paper"): renders the design kit as
 * `build/outputs/roborazzi/design_specimen_{light,dark,accent}.png`. Every screen should look
 * like it belongs next to this image.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class DesignSpecimenTest {
    @Test
    fun light() = capture("design_specimen_light", dark = false, AccentColor.INK)

    @Test
    fun dark() = capture("design_specimen_dark", dark = true, AccentColor.INK)

    @Test
    fun accent() = capture("design_specimen_accent", dark = false, AccentColor.OCEAN)

    private fun capture(name: String, dark: Boolean, accent: AccentColor) {
        val container = testContainer()
        captureRoboImage("build/outputs/roborazzi/$name.png") {
            TestApp(container, dark, accent) { Specimen() }
        }
    }
}

@Composable
private fun Specimen() {
    val scheme = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    Box(Modifier.fillMaxSize().background(BnTheme.backdrop)) {
        Row(Modifier.fillMaxSize().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            // Navigation column: quiet, sits directly on the backdrop.
            Column(Modifier.width(232.dp).fillMaxHeight().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("BetterNotes", style = BnTheme.type.titleSerif, color = scheme.onSurface, modifier = Modifier.padding(start = 16.dp, bottom = 12.dp))
                NavItem(R.drawable.ms_home_fill, "Start", selected = true)
                NavItem(R.drawable.ms_note_stack, "Notizen", selected = false)
                NavItem(R.drawable.ms_star, "Favoriten", selected = false)
                NavItem(R.drawable.ms_search, "Suche", selected = false)
                Spacer(Modifier.height(16.dp))
                Text("Ordner", style = type.labelMedium, color = scheme.onSurfaceVariant, modifier = Modifier.padding(start = 16.dp, bottom = 4.dp))
                NavItem(R.drawable.ms_folder, "Mathematik", selected = false)
                NavItem(R.drawable.ms_folder, "Biologie", selected = false)
                Spacer(Modifier.weight(1f))
                NavItem(R.drawable.ms_settings, "Einstellungen", selected = false)
            }
            // Content pane.
            BnPane(Modifier.weight(1f).fillMaxHeight()) {
                Column(Modifier.padding(horizontal = 32.dp, vertical = 28.dp)) {
                    Text("Guten Abend, Finn", style = BnTheme.type.heroSerif, color = scheme.onSurface)
                    Spacer(Modifier.height(6.dp))
                    Text("Drei Hefte warten auf dich.", style = type.bodyLarge, color = scheme.onSurfaceVariant)
                    Spacer(Modifier.height(20.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {}, shapes = ButtonDefaults.shapes()) {
                            BnIcon(R.drawable.ms_add, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Neues Notizheft")
                        }
                        FilledTonalButton(onClick = {}, shapes = ButtonDefaults.shapes()) { Text("Whiteboard") }
                        FilledTonalButton(onClick = {}, shapes = ButtonDefaults.shapes()) { Text("PDF importieren") }
                    }
                    Spacer(Modifier.height(20.dp))
                    BnSectionHeader("Weiterarbeiten")
                    Spacer(Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        DocCard("Analysis II", "Heute · 24 Seiten", Modifier.weight(1f))
                        DocCard("Biologie LK", "Gestern · 12 Seiten", Modifier.weight(1f))
                        DocCard("Skript Physik", "Mo. · PDF · 86 Seiten", Modifier.weight(1f))
                        DocCard("Ideen", "Sa. · Whiteboard", Modifier.weight(1f))
                    }
                    Spacer(Modifier.height(20.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        BnChip("Alle", selected = true, onClick = {})
                        BnChip("Notizhefte", selected = false, onClick = {})
                        BnChip("Whiteboards", selected = false, onClick = {})
                        BnChip("PDFs", selected = false, onClick = {})
                    }
                    Spacer(Modifier.height(16.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        BnListGroup(Modifier.weight(1f)) {
                            BnListRow("Mathematik", icon = R.drawable.ms_folder, trailing = { Count("6") })
                            BnListRow("Biologie", icon = R.drawable.ms_folder, selectedIcon = R.drawable.ms_folder_fill, selected = true, trailing = { Count("9") })
                            BnListRow("Favoriten", icon = R.drawable.ms_star, trailing = { Count("12") })
                        }
                        BnListGroup(Modifier.weight(1f)) {
                            BnListRow("Nur Stift schreibt", supporting = "Finger verschieben und zoomen", trailing = { Switch(checked = true, onCheckedChange = {}) })
                            BnListRow("Handballenerkennung", supporting = "Auflegen ohne Kleckse", trailing = { Switch(checked = false, onCheckedChange = {}) })
                        }
                    }
                }
            }
        }
        // Floating chrome.
        Row(Modifier.align(Alignment.BottomCenter).padding(bottom = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            BnFloatingSurface {
                Row(Modifier.padding(6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    BnIconButton(R.drawable.ms_ink_pen, "Stift", {}, selected = true, selectedIcon = R.drawable.ms_ink_pen_fill)
                    BnIconButton(R.drawable.ms_ink_highlighter, "Textmarker", {})
                    BnIconButton(R.drawable.ms_ink_eraser, "Radierer", {})
                    BnIconButton(R.drawable.ms_lasso_select, "Lasso", {})
                    BnIconButton(R.drawable.ms_shapes, "Formen", {})
                    BnIconButton(R.drawable.ms_title, "Text", {})
                    Box(Modifier.padding(horizontal = 6.dp).width(1.dp).height(24.dp).background(scheme.outlineVariant))
                    listOf(0xFF1F1F1F, 0xFF1B4FD8, 0xFFD9483B).forEachIndexed { index, argb ->
                        Box(Modifier.size(44.dp), Alignment.Center) {
                            if (index == 0) Box(Modifier.size(32.dp).background(scheme.outlineVariant, CircleShape))
                            Box(Modifier.size(if (index == 0) 26.dp else 22.dp).background(BnTheme.floating, CircleShape))
                            Box(Modifier.size(22.dp).background(Color(argb), CircleShape))
                        }
                    }
                }
            }
            BnFloatingSurface {
                Row(Modifier.padding(6.dp)) {
                    BnIconButton(R.drawable.ms_undo, "Rückgängig", {})
                    BnIconButton(R.drawable.ms_redo, "Wiederholen", {}, enabled = false)
                }
            }
        }
    }
}

@Composable
private fun NavItem(icon: Int, label: String, selected: Boolean) {
    val scheme = MaterialTheme.colorScheme
    Surface(shape = CircleShape, color = if (selected) BnTheme.pane else Color.Transparent, modifier = Modifier.fillMaxWidth().height(48.dp)) {
        Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            BnIcon(icon, null, Modifier.size(22.dp), if (selected) scheme.onSurface else scheme.onSurfaceVariant)
            Spacer(Modifier.width(14.dp))
            Text(label, style = if (selected) MaterialTheme.typography.labelLargeEmphasized else MaterialTheme.typography.labelLarge, color = if (selected) scheme.onSurface else scheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun DocCard(title: String, meta: String, modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    Column(modifier.clip(RoundedCornerShape(20.dp)).background(BnTheme.card).padding(10.dp)) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(1.45f)
                .shadow(1.dp, RoundedCornerShape(12.dp), ambientColor = Color.Black.copy(alpha = 0.08f), spotColor = Color.Black.copy(alpha = 0.08f))
                .clip(RoundedCornerShape(12.dp)).background(Color.White),
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                repeat(5) { Box(Modifier.fillMaxWidth(if (it == 4) 0.5f else 1f).height(1.dp).background(Color(0xFFD8DCE6))) }
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(title, style = MaterialTheme.typography.titleSmallEmphasized, color = scheme.onSurface, modifier = Modifier.padding(horizontal = 4.dp))
        Text(meta, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 4.dp))
        Spacer(Modifier.height(2.dp))
    }
}

@Composable
private fun Count(text: String) {
    Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
