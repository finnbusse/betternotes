package de.finnbusse.betternotes.feature.editor.chrome

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.core.model.ToolbarAnchor
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.editor.EditorScaffold
import de.finnbusse.betternotes.feature.pdf.ExportFormat
import de.finnbusse.betternotes.feature.pdf.TocEntry
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.screenshot
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A lecture script's table of contents, as an imported PDF would provide it. */
private val SampleContents = listOf(
    TocEntry("Einleitung", 0, 0),
    TocEntry("1 Folgen und Reihen", 0, 1),
    TocEntry("1.1 Konvergenz", 1, 1),
    TocEntry("1.2 Cauchy-Folgen", 1, 3),
    TocEntry("Beispiel: geometrische Reihe", 2, 4),
    TocEntry("2 Stetigkeit", 0, 6),
    TocEntry("2.1 Zwischenwertsatz", 1, 8),
    TocEntry("2.2 Gleichmäßige Stetigkeit und Lipschitz-Bedingung", 1, 11),
    TocEntry("3 Differentialrechnung", 0, 14),
    TocEntry("3.1 Mittelwertsatz", 1, 16),
    TocEntry("Anhang", 0, 22),
)

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class EverydayScreenshotTest {
    private fun editorShot(name: String, dark: Boolean = false, tool: Tool = Tool.PEN, chrome: EditorChromeState.() -> Unit = {}) {
        val fixture = EditorFixture()
        val state = EditorChromeState().apply(chrome)
        screenshot(name, fixture.container, dark) {
            EditorScaffold(
                docId = fixture.document.id,
                controller = fixture.controller(tool),
                onBack = {},
                onSwitchDocument = {},
                onOpenInNewWindow = {},
                chrome = state,
                dockState = ToolbarDockState(ToolbarAnchor.BOTTOM),
                canvas = { modifier, padding -> PagePlaceholder(modifier, padding) },
            )
        }
    }

    @Composable
    private fun Sheet(fraction: Float = 0.86f, content: @Composable () -> Unit) {
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.32f)), Alignment.BottomCenter) {
            Box(
                Modifier
                    .widthIn(max = 640.dp)
                    .fillMaxWidth()
                    .fillMaxHeight(fraction)
                    .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                    .background(BnTheme.pane)
                    .padding(top = 20.dp),
            ) { content() }
        }
    }

    private fun sheetShot(name: String, dark: Boolean = false, fraction: Float = 0.86f, content: @Composable (EditorFixture) -> Unit) {
        val fixture = EditorFixture()
        screenshot(name, fixture.container, dark) { Sheet(fraction) { content(fixture) } }
    }

    // ------------------------------------------------------------------ read mode

    @Test
    fun readMode() = editorShot("editor_read_mode", tool = Tool.PAN) { toolBeforeReading = Tool.PEN }

    @Test
    fun readModeDark() = editorShot("editor_read_mode_dark", dark = true, tool = Tool.PAN) { toolBeforeReading = Tool.PEN }

    @Test
    @Config(qualifiers = "de-" + Devices.PHONE)
    fun readModePhone() = editorShot("editor_de_read_mode_phone", tool = Tool.PAN) { toolBeforeReading = Tool.HIGHLIGHTER }

    @Test
    fun overflowReading() = editorShot("editor_overflow_reading", tool = Tool.PAN) {
        toolBeforeReading = Tool.PEN
        popover = ChromePopover.Overflow(androidx.compose.ui.geometry.Rect(1214f, 22f, 1258f, 66f))
    }

    @Test
    @Config(qualifiers = "de-" + Devices.PHONE)
    fun phoneTabsDark() = editorShot("editor_de_phone_tabs_dark", dark = true)

    // ------------------------------------------------------------------ contents

    @Test
    fun pagesWithContents() = sheetShot("sheet_pages_contents_chip") {
        PageOverviewContent(it.document.id, it.pages, 2, {}, {}, contents = SampleContents)
    }

    @Test
    fun contents() = sheetShot("sheet_contents") {
        PageOverviewContent(it.document.id, it.pages, 5, {}, {}, contents = SampleContents, initialContents = true)
    }

    @Test
    fun contentsDark() = sheetShot("sheet_contents_dark", dark = true) {
        PageOverviewContent(it.document.id, it.pages, 9, {}, {}, contents = SampleContents, initialContents = true)
    }

    @Test
    @Config(qualifiers = "de-" + Devices.PHONE)
    fun contentsPhone() = sheetShot("sheet_de_contents_phone", fraction = 0.92f) {
        PageOverviewContent(it.document.id, it.pages, 16, {}, {}, contents = SampleContents, initialContents = true)
    }

    @Test
    @Config(qualifiers = "de-" + Devices.PHONE)
    fun pagesWithContentsPhone() = sheetShot("sheet_de_pages_contents_phone", dark = true) {
        PageOverviewContent(it.document.id, it.pages, 2, {}, {}, contents = SampleContents)
    }

    // ------------------------------------------------------------------ print

    private fun exportShot(name: String, range: ExportRange, dark: Boolean = false, format: ExportFormat = ExportFormat.PDF, paper: Boolean = true, today: Int = 0, selected: Int = 0, file: String = "Analysis II", fraction: Float = 0.64f) =
        sheetShot(name, dark, fraction) {
            ExportContent(ExportStage.Options, format, {}, range, {}, paper, {}, 24, selected, {}, {}, {}, {}, {}, todayCount = today, name = TextFieldValue(file), suggestion = file)
        }

    @Test
    fun exportWithPrint() = exportShot("sheet_export_print", ExportRange.ALL)

    @Test
    fun exportWithPrintDark() = exportShot("sheet_export_print_dark", ExportRange.CURRENT, dark = true, format = ExportFormat.PNG)

    @Test
    @Config(qualifiers = "de-" + Devices.PHONE)
    fun exportWithPrintPhone() = exportShot("sheet_de_export_print_phone", ExportRange.SELECTION, paper = false, selected = 3, fraction = 0.57f)

    @Test
    @Config(qualifiers = "de-" + Devices.TABLET)
    fun exportToday() = exportShot("sheet_de_export_today", ExportRange.TODAY, today = 3, file = "Analysis II 23.12.")

    @Test
    @Config(qualifiers = "de-" + Devices.TABLET)
    fun exportTodayDark() = exportShot("sheet_de_export_today_dark", ExportRange.TODAY, dark = true, today = 3, file = "Analysis II 23.12.")

    @Test
    @Config(qualifiers = "de-" + Devices.PHONE)
    fun exportTodayPhone() = exportShot("sheet_de_export_today_phone", ExportRange.TODAY, today = 3, file = "Analysis II 23.12.", fraction = 0.57f)

    /** The longer language and a long name on the narrowest phone. */
    @Test
    @Config(qualifiers = "de-w360dp-h640dp-port-xhdpi")
    fun exportTodaySmallPhone() = exportShot("sheet_de_export_today_small_phone", ExportRange.TODAY, today = 12, file = "Erdkunde: Plattentektonik und Vulkane 23.12.", fraction = 0.82f)

    @Test
    @Config(qualifiers = "de-w360dp-h640dp-port-xhdpi")
    fun exportSelectionSmallPhone() = exportShot("sheet_de_export_selection_small_phone", ExportRange.SELECTION, selected = 14, fraction = 0.82f)

    @Test
    @Config(qualifiers = Devices.PHONE)
    fun exportTodayEnglish() = exportShot("sheet_export_today_phone", ExportRange.TODAY, dark = true, today = 3, file = "Analysis II Dec 23", fraction = 0.57f)
}
