package de.finnbusse.betternotes.feature.editor.chrome

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.v2.runAndroidComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.activity.ComponentActivity
import com.github.takahirom.roborazzi.captureRoboImage
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.data.paper
import de.finnbusse.betternotes.core.model.PaperPattern
import de.finnbusse.betternotes.testing.TestApp
import org.junit.Assert.assertTrue
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.SearchHit
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.data.db.SearchKind
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.PenStyle
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.core.model.ToolbarAnchor
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.editor.EditorController
import de.finnbusse.betternotes.feature.editor.EditorScaffold
import de.finnbusse.betternotes.feature.editor.SelectionInfo
import de.finnbusse.betternotes.feature.editor.TextEditInfo
import de.finnbusse.betternotes.feature.pdf.ExportFormat
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.screenshot
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** In-memory controller pre-populated with a document, so the chrome has something to show. */
internal open class FakeEditorController(
    document: DocumentEntity?,
    pages: List<PageEntity>,
    page: Int = 2,
    tool: Tool = Tool.PEN,
    selection: SelectionInfo? = null,
    textEdit: TextEditInfo? = null,
    cropping: Boolean = false,
    penStyle: PenStyle? = null,
    pageText: Boolean = false,
) : EditorController() {
    override val hasPageText: kotlinx.coroutines.flow.StateFlow<Boolean> = kotlinx.coroutines.flow.MutableStateFlow(pageText)

    init {
        mutableDocument.value = document
        mutablePages.value = pages
        mutableCurrentPage.value = page.coerceAtMost((pages.size - 1).coerceAtLeast(0))
        mutableCanUndo.value = true
        mutableSelection.value = selection
        mutableTextEdit.value = textEdit
        mutableCropping.value = cropping
        updateTools { it.copy(active = tool, penStyle = penStyle ?: it.penStyle) }
    }
}

/** A seeded library: three open notebooks, the first with 24 pages: empty ones, or those that were [written], with a table of [contents] of the PDF among them. */
internal class EditorFixture(val container: AppContainer = testContainer(), written: List<WrittenPage>? = null, contents: Boolean = false) {
    val document: DocumentEntity
    val pages: List<PageEntity>

    init {
        val created = runBlocking {
            val main = container.library.createDocument(DocumentType.NOTEBOOK, "Analysis II")
            if (written != null) container.write(main.id, written, contents) else {
                repeat(23) { container.pages.addPage(main.id) }
                val all = container.pages.getPages(main.id)
                listOf(1, 4, 9).forEach { container.pages.setBookmarked(all[it].id, true) }
                container.pages.updatePaper(listOf(all[3].id)) { it.paper().with(PaperPattern.SQUARED).copy(paperColor = PaperColors.IVORY) }
                container.pages.updatePaper(listOf(all[5].id)) { it.paper().with(PaperPattern.DOTTED).copy(paperColor = PaperColors.SLATE) }
            }
            val second = container.library.createDocument(DocumentType.NOTEBOOK, "Biologie LK")
            val third = container.library.createDocument(DocumentType.WHITEBOARD, "Ideen")
            listOf(main, second, third).forEach { container.library.openTab(it.id) }
            main
        }
        document = runBlocking { container.library.getDocument(created.id)!! }
        pages = runBlocking { container.pages.getPages(created.id) }
    }

    fun controller(
        tool: Tool = Tool.PEN,
        selection: SelectionInfo? = null,
        textEdit: TextEditInfo? = null,
        cropping: Boolean = false,
        penStyle: PenStyle? = null,
        pageText: Boolean = false,
    ) = FakeEditorController(document, pages, tool = tool, selection = selection, textEdit = textEdit, cropping = cropping, penStyle = penStyle, pageText = pageText)
}

/** Stand-in for the real canvas: a white ruled page on the backdrop, where the canvas would draw it. */
@Composable
internal fun PagePlaceholder(modifier: Modifier, padding: PaddingValues) {
    Box(modifier.background(BnTheme.backdrop).padding(top = padding.calculateTopPadding() - 8.dp), Alignment.TopCenter) {
        Box(
            Modifier
                .fillMaxHeight(1.2f)
                .aspectRatio(0.707f)
                .shadow(3.dp, RoundedCornerShape(4.dp), ambientColor = Color.Black.copy(alpha = 0.12f), spotColor = Color.Black.copy(alpha = 0.12f))
                .background(Color.White),
        ) {
            Column(Modifier.padding(top = 56.dp), verticalArrangement = Arrangement.spacedBy(27.dp)) {
                repeat(40) { Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0xFFD8DCE6))) }
            }
        }
    }
}

@Composable
private fun Editor(
    fixture: EditorFixture,
    controller: EditorController = fixture.controller(),
    chrome: EditorChromeState = EditorChromeState(),
    anchor: ToolbarAnchor = ToolbarAnchor.BOTTOM,
) {
    EditorScaffold(
        docId = fixture.document.id,
        controller = controller,
        onBack = {},
        onSwitchDocument = {},
        chrome = chrome,
        dockState = ToolbarDockState(anchor),
        canvas = { modifier, padding -> PagePlaceholder(modifier, padding) },
    )
}

private fun editorShot(
    name: String,
    dark: Boolean = false,
    tool: Tool = Tool.PEN,
    anchor: ToolbarAnchor = ToolbarAnchor.BOTTOM,
    selection: SelectionInfo? = null,
    textEdit: TextEditInfo? = null,
    cropping: Boolean = false,
    penStyle: PenStyle? = null,
    pageText: Boolean = false,
    /** A string (text or content description) the image must show, e.g. in the popover under test. */
    expect: Int? = null,
    chrome: EditorChromeState.() -> Unit = {},
) {
    val fixture = EditorFixture()
    val state = EditorChromeState().apply(chrome)
    // Popovers grow in with a spring and are placed from measured anchors: let the clock run
    // until they have settled, then capture the whole composition.
    @OptIn(ExperimentalTestApi::class)
    runAndroidComposeUiTest<ComponentActivity> {
        setContent {
            TestApp(fixture.container, dark) {
                Editor(fixture, fixture.controller(tool, selection, textEdit, cropping, penStyle, pageText), state, anchor)
            }
        }
        repeat(4) {
            mainClock.advanceTimeBy(500)
            waitForIdle()
        }
        if (expect != null) {
            val label = activity!!.getString(expect)
            val shown = onAllNodes(hasText(label, substring = false) or hasContentDescription(label), useUnmergedTree = true).fetchSemanticsNodes()
            assertTrue("\"$label\" is shown in $name", shown.isNotEmpty())
        }
        onRoot().captureRoboImage("build/outputs/roborazzi/$name.png")
    }
}

private val strokesSelection = SelectionInfo("p", 3, NativeEngine.KIND_STROKE, Rect(430f, 330f, 760f, 470f))

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class EditorChromeScreenshotTest {
    @Test
    fun editorLight() = editorShot("editor_tablet_light")

    @Test
    fun editorDark() = editorShot("editor_tablet_dark", dark = true)

    @Test
    fun penOptions() = editorShot("editor_pen_options") { popover = ChromePopover.ToolOptions(Tool.PEN) }

    @Test
    fun penOptionsDark() = editorShot("editor_pen_options_dark", dark = true) { popover = ChromePopover.ToolOptions(Tool.PEN) }

    @Test
    fun colorPicker() = editorShot("editor_color_picker") { popover = ChromePopover.ToolOptions(Tool.PEN, editColor = 1) }

    @Test
    fun highlighterOptions() = editorShot("editor_highlighter_options", tool = Tool.HIGHLIGHTER, expect = R.string.editor_highlighter_straighten_hint) { popover = ChromePopover.ToolOptions(Tool.HIGHLIGHTER) }

    @Test
    fun eraserOptions() = editorShot("editor_eraser_options", tool = Tool.ERASER) { popover = ChromePopover.ToolOptions(Tool.ERASER) }

    @Test
    fun shapeOptions() = editorShot("editor_shape_options", tool = Tool.SHAPE, anchor = ToolbarAnchor.TOP) { popover = ChromePopover.ToolOptions(Tool.SHAPE) }

    @Test
    fun laserOptions() = editorShot("editor_laser_options", tool = Tool.LASER) { popover = ChromePopover.ToolOptions(Tool.LASER) }

    @Test
    fun insertMenu() = editorShot("editor_insert_menu") { popover = ChromePopover.Insert }

    @Test
    fun overflowMenu() = editorShot("editor_overflow") { popover = ChromePopover.Overflow(Rect(1214f, 22f, 1258f, 66f)) }

    @Test
    fun overflowMenuDark() = editorShot("editor_overflow_dark", dark = true) { popover = ChromePopover.Overflow(Rect(1214f, 22f, 1258f, 66f)) }

    @Test
    fun contextMenu() = editorShot("editor_context_menu") { popover = ChromePopover.Context(Offset(520f, 360f), Offset(520f, 360f), false) }

    @Test
    fun selectionBar() = editorShot("editor_selection", tool = Tool.LASSO, selection = strokesSelection)

    @Test
    fun selectionBarDark() = editorShot("editor_selection_dark", dark = true, tool = Tool.LASSO, selection = strokesSelection)

    @Test
    fun selectionMore() = editorShot("editor_selection_more", tool = Tool.LASSO, selection = strokesSelection) {
        popover = ChromePopover.SelectionMore(Rect(730f, 264f, 774f, 308f))
    }

    @Test
    fun cropBar() = editorShot(
        "editor_crop",
        tool = Tool.LASSO,
        selection = SelectionInfo("p", 1, NativeEngine.KIND_IMAGE, Rect(430f, 330f, 760f, 520f), singleImageId = 7),
        cropping = true,
    )

    @Test
    fun textFormat() = editorShot(
        "editor_text_format",
        tool = Tool.TEXT,
        textEdit = TextEditInfo("p", 1, Rect(420f, 380f, 820f, 460f), bold = true, list = 1, fontSize = 16f),
    )

    @Test
    fun textFormatDark() = editorShot(
        "editor_text_format_dark",
        dark = true,
        tool = Tool.TEXT,
        textEdit = TextEditInfo("p", 1, Rect(420f, 380f, 820f, 460f), italic = true, background = StickyColors.first()),
    )

    @Test
    fun verticalDock() = editorShot("editor_dock_end", anchor = ToolbarAnchor.END)

    @Test
    fun verticalDockStartOptions() = editorShot("editor_dock_start_options", anchor = ToolbarAnchor.START) { popover = ChromePopover.ToolOptions(Tool.PEN) }

    @Test
    fun topDock() = editorShot("editor_dock_top", anchor = ToolbarAnchor.TOP, tool = Tool.ERASER)

    @Test
    fun collapsed() = editorShot("editor_collapsed") { toolbarCollapsed = true }

    @Test
    fun focusMode() = editorShot("editor_focus") { focusMode = true }

    @Test
    fun stylusHint() = editorShot("editor_stylus_hint") { stylusHint = true }

    @Test
    fun toolStrips() = listOf(Tool.HIGHLIGHTER, Tool.ERASER, Tool.LASSO, Tool.SHAPE, Tool.TEXT, Tool.LASER).forEach {
        editorShot("editor_strip_${it.name.lowercase()}", tool = it)
    }

    @Test
    @Config(qualifiers = Devices.TABLET_PORTRAIT)
    fun portrait() = editorShot("editor_portrait")

    @Test
    @Config(qualifiers = Devices.SPLIT)
    fun split() = editorShot("editor_split")

    @Test
    @Config(qualifiers = Devices.SPLIT)
    fun splitDark() = editorShot("editor_split_dark", dark = true, tool = Tool.HIGHLIGHTER)

    @Test
    @Config(qualifiers = Devices.PHONE)
    fun phone() = editorShot("editor_phone")

    @Test
    @Config(qualifiers = Devices.PHONE)
    fun phonePenOptions() = editorShot("editor_phone_pen_options") { popover = ChromePopover.ToolOptions(Tool.PEN) }

    // German copy is longer: check the tightest places with it.
    @Test
    @Config(qualifiers = "de-" + Devices.TABLET)
    fun germanShapeOptions() = editorShot("editor_de_shape_options", tool = Tool.SHAPE) { popover = ChromePopover.ToolOptions(Tool.SHAPE) }

    @Test
    @Config(qualifiers = "de-" + Devices.TABLET)
    fun germanHighlighterOptions() = editorShot("editor_de_highlighter_options", tool = Tool.HIGHLIGHTER, expect = R.string.editor_highlighter_straighten_hint) {
        popover = ChromePopover.ToolOptions(Tool.HIGHLIGHTER)
    }

    @Test
    @Config(qualifiers = "de-" + Devices.TABLET)
    fun germanTextMenu() = editorShot(
        "editor_de_text_list",
        dark = true,
        tool = Tool.TEXT,
        textEdit = TextEditInfo("p", 1, Rect(420f, 380f, 820f, 460f), list = 1),
    ) { popover = ChromePopover.TextMenu(TextMenuKind.LIST, Rect(752f, 312f, 796f, 356f)) }

    @Test
    @Config(qualifiers = "de-" + Devices.PHONE)
    fun germanPhoneOverflow() = editorShot("editor_de_phone_overflow") { popover = ChromePopover.Overflow(Rect(708f, 28f, 796f, 116f)) }

    @Test
    @Config(qualifiers = "de-" + Devices.PHONE)
    fun germanPhoneInsert() = editorShot("editor_de_phone_insert", dark = true) { popover = ChromePopover.Insert }

    @Test
    @Config(qualifiers = Devices.PHONE)
    fun phoneSelection() = editorShot("editor_phone_selection", tool = Tool.LASSO, selection = SelectionInfo("p", 3, NativeEngine.KIND_STROKE, Rect(200f, 700f, 700f, 900f)))
}

/** Sheet contents in a stand-in sheet frame (the real sheets are separate windows). */
@Composable
private fun SheetFrame(maxHeightFraction: Float = 0.86f, content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.32f)), Alignment.BottomCenter) {
        Box(
            Modifier
                .widthIn(max = 640.dp)
                .fillMaxWidth()
                .fillMaxHeight(maxHeightFraction)
                .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                .background(BnTheme.pane)
                .padding(top = 20.dp),
        ) { content() }
    }
}

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class EditorSheetsScreenshotTest {
    private fun sheetShot(name: String, dark: Boolean = false, fraction: Float = 0.86f, written: List<WrittenPage>? = null, content: @Composable (EditorFixture) -> Unit) {
        val fixture = EditorFixture(written = written)
        screenshot(name, fixture.container, dark) { SheetFrame(fraction) { content(fixture) } }
    }

    @Test
    fun pages() = sheetShot("sheet_pages", written = WrittenPage.mixed) { PageOverviewContent(it.document.id, it.pages, 2, {}, {}) }

    @Test
    fun pagesDark() = sheetShot("sheet_pages_dark", dark = true, written = WrittenPage.mixed) { PageOverviewContent(it.document.id, it.pages, 2, {}, {}) }

    @Test
    fun pagesSelecting() = sheetShot("sheet_pages_selecting", written = WrittenPage.mixed) { fixture ->
        PageOverviewContent(fixture.document.id, fixture.pages, 2, {}, {}, initialSelection = setOf(fixture.pages[1].id, fixture.pages[3].id, fixture.pages[4].id))
    }

    @Test
    @Config(qualifiers = Devices.PHONE)
    fun pagesPhone() = sheetShot("sheet_pages_phone", written = WrittenPage.mixed) { PageOverviewContent(it.document.id, it.pages, 2, {}, {}) }

    @Test
    fun paper() = sheetShot("sheet_paper") {
        PaperPanel("Papier", PageSpec(595f, 842f, PaperTemplate.RULED, PaperColors.WHITE), showSize = true, confirmLabel = "Anwenden", onBack = null, onConfirm = {})
    }

    @Test
    fun paperDark() = sheetShot("sheet_paper_dark", dark = true) {
        PaperPanel("Neue Seite", PageSpec(842f, 595f, PaperTemplate.GRID, PaperColors.IVORY), showSize = true, confirmLabel = "Seite hinzufügen", onBack = {}, onConfirm = {})
    }

    @Test
    @Config(qualifiers = Devices.PHONE)
    fun paperPhone() = sheetShot("sheet_paper_phone", fraction = 0.92f) {
        PaperPanel("Papier", PageSpec(595f, 842f, PaperTemplate.DOTTED, PaperColors.MINT), showSize = true, confirmLabel = "Anwenden", onBack = null, onConfirm = {})
    }

    @Test
    @Config(qualifiers = "de-" + Devices.PHONE)
    fun germanPagesPhone() = sheetShot("sheet_de_pages_phone", dark = true, written = WrittenPage.mixed) { PageOverviewContent(it.document.id, it.pages, 2, {}, {}) }

    @Test
    @Config(qualifiers = "de-" + Devices.TABLET)
    fun germanExport() = sheetShot("sheet_de_export", fraction = 0.6f) {
        ExportContent(ExportStage.Options, ExportFormat.PDF, {}, ExportRange.SELECTION, {}, true, {}, 24, 3, {}, {}, {}, {}, {})
    }

    @Test
    fun stickers() = sheetShot("sheet_stickers") { StickerSheetContent({}) }

    @Test
    fun stickersDark() = sheetShot("sheet_stickers_dark", dark = true) { StickerSheetContent({}, initialCategory = 3) }

    @Test
    fun stickersAll() = (0 until StickerCatalog.categories.size).forEach { index ->
        sheetShot("sheet_stickers_$index", fraction = 0.6f) { StickerSheetContent({}, initialCategory = index) }
    }

    @Test
    fun stickersOwnEmpty() = sheetShot("sheet_stickers_own", fraction = 0.6f) { StickerSheetContent({}, initialCategory = StickerCatalog.categories.size) }

    // Inspection mode keeps the wavy indicator still; an endless animation would stall the capture.
    private fun exportShot(name: String, stage: ExportStage, dark: Boolean = false) = sheetShot(name, dark, fraction = 0.6f) {
        CompositionLocalProvider(LocalInspectionMode provides true) {
            ExportContent(stage, ExportFormat.PDF, {}, ExportRange.ALL, {}, true, {}, 24, 3, {}, {}, {}, {}, {})
        }
    }

    @Test
    fun exportOptions() = exportShot("sheet_export_options", ExportStage.Options)

    @Test
    fun exportOptionsDark() = exportShot("sheet_export_options_dark", ExportStage.Options, dark = true)

    @Test
    fun exportRunning() = exportShot("sheet_export_running", ExportStage.Running(0.42f))

    @Test
    fun exportFailed() = exportShot("sheet_export_failed", ExportStage.Failed(null))

    @Test
    fun find() {
        val fixture = EditorFixture()
        val hits = listOf(
            SearchHit(fixture.document, fixture.pages[2].id, 2, SearchKind.HANDWRITING, "Die ${SearchHit.HIT_START}Ableitung${SearchHit.HIT_END} von f an der Stelle x₀ ist der Grenzwert des Differenzenquotienten", null),
            SearchHit(fixture.document, fixture.pages[6].id, 6, SearchKind.TEXT, "Kettenregel: äußere ${SearchHit.HIT_START}Ableitung${SearchHit.HIT_END} mal innere ${SearchHit.HIT_START}Ableitung${SearchHit.HIT_END}", null),
            SearchHit(fixture.document, fixture.pages[11].id, 11, SearchKind.PDF, "Tabelle der ${SearchHit.HIT_START}Ableitungen${SearchHit.HIT_END} elementarer Funktionen", null),
        )
        listOf(false, true).forEach { dark ->
            screenshot(if (dark) "find_dark" else "find_light", fixture.container, dark) {
                Box(Modifier.fillMaxSize()) {
                    PagePlaceholder(Modifier.fillMaxSize(), PaddingValues(top = 80.dp))
                    Column(Modifier.align(Alignment.TopEnd).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        FindPanelContent("Ableitung", {}, hits, {}, {}, autoFocus = false)
                        FindPanelContent("Quantenphysik", {}, emptyList(), {}, {}, autoFocus = false)
                        CompositionLocalProvider(LocalInspectionMode provides true) {
                            NoticePill("Handschrift wird gelesen …", busy = true)
                        }
                    }
                }
            }
        }
    }
}

/** The 1.1 additions to the chrome: pencil, page text and the font previews. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class EditorChrome11ScreenshotTest {
    private val pageTextEdit = TextEditInfo("p", 1, Rect(120f, 160f, 1100f, 1500f), fontSize = 12f, pageText = true)
    private val fontAnchor = Rect(820f, 92f, 864f, 136f)

    @Test
    fun pencilOptions() = editorShot("editor_pencil_options", expect = R.string.editor_pen_pencil, penStyle = PenStyle.PENCIL) { popover = ChromePopover.ToolOptions(Tool.PEN) }

    @Test
    fun pencilOptionsDark() = editorShot("editor_pencil_options_dark", dark = true, expect = R.string.editor_pen_pencil, penStyle = PenStyle.PENCIL) { popover = ChromePopover.ToolOptions(Tool.PEN) }

    @Test
    fun pageTextFormat() = editorShot("editor_page_text_format", expect = R.string.editor_text_bold, tool = Tool.TEXT, textEdit = pageTextEdit)

    @Test
    fun pageTextFormatDark() = editorShot("editor_page_text_format_dark", dark = true, expect = R.string.editor_text_bold, tool = Tool.TEXT, textEdit = pageTextEdit)

    @Test
    fun fontMenu() = editorShot("editor_text_fonts", expect = R.string.editor_text_font_serif, tool = Tool.TEXT, textEdit = pageTextEdit) {
        popover = ChromePopover.TextMenu(TextMenuKind.FONT, fontAnchor)
    }

    @Test
    fun fontMenuDark() = editorShot("editor_text_fonts_dark", dark = true, expect = R.string.editor_text_font_serif, tool = Tool.TEXT, textEdit = pageTextEdit) {
        popover = ChromePopover.TextMenu(TextMenuKind.FONT, fontAnchor)
    }

    @Test
    fun insertMenu() = editorShot("editor_insert_menu_11", expect = R.string.editor_insert_page_text) { popover = ChromePopover.Insert }

    @Test
    fun overflowWithPageText() = editorShot("editor_overflow_page_text", pageText = true) { popover = ChromePopover.Overflow(Rect(1214f, 22f, 1258f, 66f)) }

    @Test
    @Config(qualifiers = Devices.PHONE)
    fun phonePencilOptions() = editorShot("editor_phone_pencil_options", expect = R.string.editor_pen_pencil, penStyle = PenStyle.PENCIL) { popover = ChromePopover.ToolOptions(Tool.PEN) }

    @Test
    @Config(qualifiers = "de-" + Devices.PHONE)
    fun germanPhonePencilOptionsDark() = editorShot("editor_de_phone_pencil_options_dark", dark = true, expect = R.string.editor_pen_pencil, penStyle = PenStyle.PENCIL) {
        popover = ChromePopover.ToolOptions(Tool.PEN)
    }

    @Test
    @Config(qualifiers = Devices.PHONE)
    fun phonePageTextFormat() = editorShot("editor_phone_page_text_format", expect = R.string.editor_text_bold, tool = Tool.TEXT, textEdit = pageTextEdit.copy(bounds = Rect(40f, 120f, 760f, 900f)))

    @Test
    @Config(qualifiers = "de-" + Devices.PHONE)
    fun germanPhoneFontMenuDark() = editorShot(
        "editor_de_phone_text_fonts_dark",
        dark = true,
        expect = R.string.editor_text_font_serif,
        tool = Tool.TEXT,
        textEdit = pageTextEdit.copy(bounds = Rect(40f, 120f, 760f, 900f)),
    ) { popover = ChromePopover.TextMenu(TextMenuKind.FONT, Rect(500f, 300f, 544f, 344f)) }
}
