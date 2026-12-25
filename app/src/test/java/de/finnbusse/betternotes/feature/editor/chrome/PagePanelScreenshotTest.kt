package de.finnbusse.betternotes.feature.editor.chrome

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.v2.runAndroidComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import de.finnbusse.betternotes.core.data.NewPage
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.ToolbarAnchor
import de.finnbusse.betternotes.core.ui.components.BnFloatingSurface
import de.finnbusse.betternotes.feature.editor.EditorScaffold
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.screenshot
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Stand-in canvas that honours the content padding at both sides, so the room the panel takes shows. */
@Composable
private fun PaddedPage(modifier: Modifier, padding: PaddingValues) {
    Box(modifier.background(de.finnbusse.betternotes.core.ui.theme.BnTheme.backdrop).padding(padding), Alignment.TopCenter) {
        Box(
            Modifier
                .fillMaxHeight(1.2f)
                .aspectRatio(0.707f)
                .shadow(3.dp, RoundedCornerShape(4.dp), ambientColor = Color.Black.copy(alpha = 0.12f), spotColor = Color.Black.copy(alpha = 0.12f))
                .background(Color.White),
        )
    }
}

/** The editor with the page panel open; settles all springs before the capture. */
@OptIn(ExperimentalTestApi::class)
private fun panelShot(name: String, expanded: Boolean, dark: Boolean = false, anchor: ToolbarAnchor = ToolbarAnchor.BOTTOM) {
    val fixture = EditorFixture(written = WrittenPage.mixed)
    runBlocking { fixture.container.settings.update { it.copy(pagePanelExpanded = expanded) } }
    val chrome = EditorChromeState().apply { pagePanelOpen = true }
    runAndroidComposeUiTest<ComponentActivity> {
        setContent {
            TestApp(fixture.container, dark) {
                EditorScaffold(
                    docId = fixture.document.id,
                    controller = fixture.controller(),
                    onBack = {},
                    onSwitchDocument = {},
                    chrome = chrome,
                    dockState = ToolbarDockState(anchor),
                    canvas = { modifier, padding -> PaddedPage(modifier, padding) },
                )
            }
        }
        repeat(4) {
            mainClock.advanceTimeBy(500)
            waitForIdle()
        }
        onRoot().captureRoboImage("build/outputs/roborazzi/$name.png")
    }
}

/** The panel's content alone, in a panel frame at the end edge (for states the editor cannot be put in). */
@Composable
private fun PanelFrame(expanded: Boolean, content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().padding(16.dp), Alignment.CenterEnd) {
        BnFloatingSurface(Modifier.width(pagePanelWidth(expanded, 1280.dp)).fillMaxHeight(), shape = ChromeDefaults.PopoverShape) { content() }
    }
}

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class PagePanelScreenshotTest {
    @Test
    fun narrow() = panelShot("panel_pages_narrow", expanded = false)

    @Test
    fun narrowToolbarAtTheEnd() = panelShot("panel_pages_narrow_dock_end", expanded = false, anchor = ToolbarAnchor.END)

    @Test
    fun expandedDark() = panelShot("panel_pages_expanded_dark", expanded = true, dark = true)

    @Test
    @Config(qualifiers = "de-" + Devices.TABLET)
    fun germanExpanded() = panelShot("panel_de_pages_expanded", expanded = true)

    @Test
    @Config(qualifiers = "de-" + Devices.TABLET)
    fun germanNarrowSelecting() {
        val fixture = EditorFixture(written = WrittenPage.mixed)
        screenshot("panel_de_pages_narrow_selecting", fixture.container) {
            PanelFrame(expanded = false) {
                PageOverviewContent(
                    fixture.document.id, fixture.pages, 2, {}, {},
                    initialSelection = setOf(fixture.pages[1].id, fixture.pages[2].id),
                    layout = OverviewLayout.Panel(expanded = false) {},
                )
            }
        }
    }

    @Test
    @Config(qualifiers = "de-" + Devices.TABLET)
    fun germanExpandedSelectingDark() {
        val fixture = EditorFixture(written = WrittenPage.mixed)
        screenshot("panel_de_pages_expanded_selecting_dark", fixture.container, dark = true) {
            PanelFrame(expanded = true) {
                PageOverviewContent(
                    fixture.document.id, fixture.pages, 4, {}, {},
                    initialSelection = setOf(fixture.pages[4].id, fixture.pages[5].id, fixture.pages[9].id),
                    layout = OverviewLayout.Panel(expanded = true) {},
                )
            }
        }
    }

    /** Two notebooks in sight: below the title stands whose pages these are, and the title does not move for it. */
    @Test
    @Config(qualifiers = "de-" + Devices.TABLET)
    fun germanWithTheNameOfTheNotebook() {
        for (expanded in listOf(false, true)) for (selecting in listOf(false, true)) {
            val fixture = EditorFixture(written = WrittenPage.mixed)
            screenshot("panel_de_pages_named_${if (expanded) "wide" else "narrow"}${if (selecting) "_selecting" else ""}", fixture.container, dark = true) {
                PanelFrame(expanded) {
                    PageOverviewContent(
                        fixture.document.id, fixture.pages, 2, {}, {},
                        initialSelection = if (selecting) setOf(fixture.pages[1].id, fixture.pages[2].id) else null,
                        layout = OverviewLayout.Panel(expanded) {},
                        name = "Vokabeln Englisch, Unit 4",
                    )
                }
            }
        }
    }

    @Test
    @Config(qualifiers = "de-" + Devices.PHONE)
    fun germanPhoneSheetSelecting() {
        val fixture = EditorFixture(written = WrittenPage.mixed)
        screenshot("sheet_de_pages_phone_selecting", fixture.container) {
            Box(Modifier.fillMaxSize().background(de.finnbusse.betternotes.core.ui.theme.BnTheme.pane).padding(top = 20.dp)) {
                PageOverviewContent(fixture.document.id, fixture.pages, 2, {}, {}, initialSelection = setOf(fixture.pages[1].id))
            }
        }
    }

    @Test
    fun notebookPicker() {
        val fixture = EditorFixture()
        val (documents, folders) = pickerLibrary(fixture)
        screenshot("picker_notebooks", fixture.container) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.32f)), Alignment.Center) {
                NotebookPicker(3, move = true, documents, folders, fixture.document.id, {}, {})
            }
        }
    }

    @Test
    @Config(qualifiers = "de-" + Devices.TABLET)
    fun germanNotebookPickerDark() {
        val fixture = EditorFixture()
        val (documents, folders) = pickerLibrary(fixture)
        screenshot("picker_de_notebooks_dark", fixture.container, dark = true) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.32f)), Alignment.Center) {
                NotebookPicker(1, move = false, documents, folders, fixture.document.id, {}, {})
            }
        }
    }

    private fun pickerLibrary(fixture: EditorFixture) = runBlocking {
        val library = fixture.container.library
        val school = library.createFolder("Schule")
        val physics = library.createFolder("Physik", parentId = school.id)
        val mechanics = library.createDocument(DocumentType.NOTEBOOK, "Mechanik")
        library.moveDocuments(listOf(mechanics.id), physics.id)
        val latin = library.createDocument(DocumentType.NOTEBOOK, "Latein")
        library.moveDocuments(listOf(latin.id), school.id)
        library.createDocument(DocumentType.NOTEBOOK, "Tagebuch")
        val documents = library.getAllDocumentsForTest()
        documents.filter { it.title == "Biologie LK" || it.title == "Mechanik" }.forEach { library.markOpened(it.id) }
        library.getAllDocumentsForTest() to listOf(school, physics)
    }
}

private suspend fun de.finnbusse.betternotes.core.data.LibraryRepository.getAllDocumentsForTest() = observeDocuments().first()

/** Long notebooks: the panel keeps the current page in view as the document scrolls. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class PagePanelTrackingTest {
    @OptIn(ExperimentalTestApi::class)
    @Test
    fun currentPageOfALongNotebookStaysInView() {
        val fixture = EditorFixture()
        val pages = runBlocking {
            val doc = fixture.container.library.createDocument(DocumentType.NOTEBOOK, "Lang")
            val spec = PageSpec(595f, 842f, PaperTemplate.RULED, 0xFFFFFFFF.toInt())
            fixture.container.pages.addPages(doc.id, 1, List(519) { NewPage(spec) })
            fixture.container.pages.getPages(doc.id)
        }
        assertEquals(520, pages.size)
        var current by mutableIntStateOf(0)
        runAndroidComposeUiTest<ComponentActivity> {
            setContent {
                TestApp(fixture.container) {
                    PanelFrame(expanded = false) {
                        PageOverviewContent(pages[0].docId, pages, current, {}, {}, layout = OverviewLayout.Panel(expanded = false) {})
                    }
                }
            }
            waitForIdle()
            onNodeWithText("1").assertIsDisplayed()
            for (target in listOf(300, 301, 517, 12)) {
                current = target
                waitForIdle()
                onNodeWithText((target + 1).toString()).assertIsDisplayed()
            }
        }
    }
}
