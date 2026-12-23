package de.finnbusse.betternotes.feature.editor

import android.graphics.RectF
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.data.NewPage
import de.finnbusse.betternotes.core.data.db.SearchKind
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.testing.Devices
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A notebook opened from a search hit shows the page of the hit and marks the words on it. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
internal class SearchHitTest : SplitViewTestBase() {
    @Before
    fun prepare() = setUp()

    private fun written(): String = runBlocking {
        val page = app.pages.addPages(a.id, 1, listOf(NewPage(PageSpec(595f, 842f, PaperTemplate.RULED, PaperColors.WHITE)))).single()
        app.search.setPageText(
            a.id, page.id, SearchKind.HANDWRITING, "Grenzwert einer Folge",
            """[{"s":"Grenzwert","l":60,"t":100,"r":160,"b":120},{"s":"Folge","l":200,"t":100,"r":260,"b":120}]""",
        )
        page.id
    }

    @Test
    fun theNotebookOpensAtThePageOfTheHit() {
        val page = written()
        show(SplitViewState()) { EditorScreen(a.id, page, onBack = {}, onSwitchDocument = {}, onOpenInNewWindow = {}, markedWords = "grenz") }
        assertEquals(1, left().controller.currentPageIndex.value)
        assertTrue("the marks end by themselves", left().controller.flashes.isEmpty())
    }

    @Test
    fun onlyTheWordsThatWereSearchedForAreMarked() {
        val page = written()
        val marked = ArrayList<Pair<String, List<RectF>>>()
        val controller = object : EditorController() {
            override fun flashRegions(pageId: String, regions: List<RectF>) {
                marked += pageId to regions
            }
        }
        runBlocking {
            controller.markWords(app.search, a.id, page, "grenz")
            controller.markWords(app.search, a.id, page, "Integral")
        }
        assertEquals(listOf(page to listOf(RectF(60f, 100f, 160f, 120f))), marked)
    }
}
