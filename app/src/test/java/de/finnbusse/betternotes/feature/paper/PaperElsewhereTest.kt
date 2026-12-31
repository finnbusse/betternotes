package de.finnbusse.betternotes.feature.paper

import android.graphics.Bitmap
import android.graphics.RectF
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.data.paper
import de.finnbusse.betternotes.core.model.OwnPaper
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperPattern
import de.finnbusse.betternotes.core.model.PaperStandards
import de.finnbusse.betternotes.core.model.pattern
import de.finnbusse.betternotes.core.ui.components.BnFloatingSurface
import de.finnbusse.betternotes.core.ui.components.BnPane
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.editor.chrome.EditorFixture
import de.finnbusse.betternotes.feature.editor.chrome.PaperPanel
import de.finnbusse.betternotes.feature.editor.chrome.PaperSheet
import de.finnbusse.betternotes.feature.pdf.PdfLink
import de.finnbusse.betternotes.feature.pdf.PdfPageSource
import de.finnbusse.betternotes.feature.settings.PaperPage
import de.finnbusse.betternotes.testing.TestApp
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The same settings where the standards are set and on the pages of a notebook. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = PHONE)
class PaperElsewhereTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val fixture = EditorFixture()
    private val app get() = fixture.container
    private val stage by lazy { PaperStage(compose, app) }
    private val standards get() = app.settings.settings.value.paper

    @Before
    fun fresh() = runBlocking { app.settings.update { it.withPaper(PaperStandards()) } }

    private fun show(dark: Boolean = false, content: @Composable () -> Unit) {
        compose.setContent { TestApp(app, dark) { Wallpaper(dark, dark, content) } }
        stage.settle()
    }

    private fun settings(dark: Boolean = false) = show(dark) {
        val settings by app.settings.settings.collectAsState()
        BnPane(Modifier.fillMaxSize()) { PaperPage(settings, { change -> runBlocking { app.settings.update(change) } }, onBack = {}) }
    }

    /** Each pattern keeps its own distance: both are there when one comes back to them. */
    @Test
    fun theStandardsAreSetHere() {
        settings(dark = true)
        stage.keep("einstellungen-handy")
        stage.tap("Kariert")
        stage.tap("7\u00A0mm")
        stage.tap("Cornell")
        stage.tap("11\u00A0mm")
        assertEquals("11", standards.distance(PaperPattern.CORNELL).let { "%.0f".format(it / 72 * 25.4) })
        assertEquals("7", standards.distance(PaperPattern.SQUARED).let { "%.0f".format(it / 72 * 25.4) })
        stage.tap("Kariert")
        assertTrue(stage.chosen("7\u00A0mm"))
        stage.tap("Dunkel")
        stage.tap("Schwarz")
        assertEquals(PaperColors.INK, standards.chosen().paperColor)
        stage.tap("Horizontal")
        stage.keep("einstellungen-handy-unten")
    }

    @Test
    @Config(qualifiers = LARGE_TABLET)
    fun theStandardsOnATablet() {
        settings()
        stage.keep("einstellungen-tablet")
    }

    private var applied: Pair<List<String>, PageSpec>? = null
    private var all = false

    private fun pages(dark: Boolean = false) = show(dark) {
        PaperSheet(fixture.pages, 2, allPages = false, onDismiss = {}) { ids, spec, _, every ->
            applied = ids to spec
            all = every
        }
    }

    @Test
    fun thisPageOrAll() {
        pages(dark = true)
        stage.keep("im-heft-handy")
        stage.tap("Kariert")
        stage.tap("Anwenden")
        assertEquals(listOf(fixture.pages[2].id), applied!!.first)
        assertEquals(PaperPattern.SQUARED, applied!!.second.template.pattern)
        stage.tap("Alle 24 Seiten, auch neue")
        stage.keep("im-heft-alle-handy")
        stage.tap("Anwenden")
        assertEquals(fixture.pages.map { it.id } to true, applied!!.first to all)
    }

    @Test
    @Config(qualifiers = LARGE_TABLET)
    fun onATablet() {
        pages()
        stage.keep("im-heft-tablet")
    }

    /** What a page has is what is shown, also where the standards are others. */
    @Test
    fun aPageKeepsWhatItHas() {
        val before = fixture.pages[2].paper()
        pages()
        stage.tap("Anwenden")
        assertEquals(before, applied!!.second)
    }

    /** A letter paper that was taken out of the collection is still on its pages, and is seen there as they have it. */
    @Test
    fun aPaperThatIsOnlyInTheNotebook() {
        app.withPapers(PapersInMemory())
        val asked = ArrayList<Triple<String, String, Int>>()
        app.put("pdfSource", object : PdfPageSource {
            override suspend fun render(docId: String, asset: String, pageIndex: Int, region: RectF, dst: Bitmap): Boolean {
                asked += Triple(docId, asset, pageIndex)
                dst.eraseColor(0xFF1F5E9C.toInt())
                return true
            }

            override suspend fun links(docId: String, asset: String, pageIndex: Int) = emptyList<PdfLink>()
            override fun release(docId: String) = Unit
        })
        val id = "0123456789abcdef0123456789abcdef"
        val page = fixture.pages[2].copy(pdfAsset = OwnPaper.asset(id), pdfPageIndex = 1)
        show(dark = true) { PaperSheet(listOf(page), 0, allPages = false, onDismiss = {}) { ids, spec, _, _ -> applied = ids to spec } }
        assertTrue(stage.shown("Eigenes Papier"))
        assertEquals(setOf(Triple(page.docId, OwnPaper.asset(id), 1)), asked.toSet())
        stage.keep("im-heft-papier-entfernt")
        stage.tap("Anwenden")
        assertEquals("it stays on it", page.paper().own, applied!!.second.own)
    }

    @Test
    @Config(qualifiers = LARGE_TABLET)
    fun besideThePages() = beside(dark = false, "seitenleiste")

    @Test
    @Config(qualifiers = LARGE_TABLET)
    fun besideThePagesDark() = beside(dark = true, "seitenleiste-dunkel")

    private fun beside(dark: Boolean, name: String) {
        show(dark) {
            Box(Modifier.fillMaxSize().padding(16.dp)) {
                BnFloatingSurface(Modifier.width(300.dp).fillMaxHeight(), shape = RoundedCornerShape(28.dp)) {
                    PaperPanel(
                        "Papier für 3 Seiten", fixture.pages[3].paper(), showSize = false, confirmLabel = "Anwenden", onBack = {}, onConfirm = {},
                        modifier = Modifier.padding(top = 4.dp), foot = 4.dp, ground = BnTheme.floating, margin = 16.dp,
                    )
                }
            }
        }
        stage.keep(name)
        val title = ArrayList<TextLayoutResult>()
        compose.onNodeWithText("Papier für 3 Seiten").performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(title) }
        assertFalse("the title is whole", title.single().isLineEllipsized(0))
    }
}
