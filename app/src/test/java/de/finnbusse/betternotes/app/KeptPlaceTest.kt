package de.finnbusse.betternotes.app

import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.ElementJson
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.ToolbarAnchor
import de.finnbusse.betternotes.feature.editor.canvas.ViewStateJson
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A notebook opens with its page exactly where it was left, also when the page panel was opened or closed
 * in another one meanwhile: then the page stands where it would have gone with the panel beside it.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1707dp-h971dp-land-hdpi")
class KeptPlaceTest : PageFlightTestBase(motion = 1f) {
    private val controller get() = host()!!.controller
    private lateinit var long: String

    private fun openLibrary(toolbar: ToolbarAnchor) {
        open()
        runBlocking {
            app.settings.update { it.copy(toolbarAnchor = toolbar, pagePanelOpen = false) }
            long = app.library.createDocument(DocumentType.NOTEBOOK, LONG, spec = PageSpec(595f, 842f, PaperTemplate.RULED, 0xFFFFFFFF.toInt())).id
            repeat(7) { app.pages.addPage(long) }
        }
        settleUntil("the notebook in the library") { shown(LONG) }
        settle()
    }

    private fun openEditor(name: String) {
        tap(name)
        settle()
        settleUntil("the notebook") { host()?.controller?.let { it.isOpened && it.slots[it.viewport.centerPage()].engine != null } == true }
        settle()
    }

    private fun leave() {
        back()
        settle()
        assertEquals("in the library", null, host())
    }

    private fun panel() {
        compose.onAllNodesWithContentDescription("Seiten").onFirst().performClick()
        settle()
    }

    /** The panel is opened or closed while another notebook lies there. */
    private fun panelElsewhere() {
        openEditor(OTHER)
        panel()
        leave()
    }

    /** Where the page in the middle lies: its number and its upper edge in the window (px). */
    private fun place(): Pair<Int, Float> = controller.run { currentPageIndex.value to toScreenY(slots[currentPageIndex.value], 0f) }

    private fun assertPlace(message: String, expected: Pair<Int, Float>) {
        assertEquals(message, expected.first, place().first)
        assertEquals(message, expected.second, place().second, 1f)
    }

    private fun goTo(page: Int, further: Float) {
        compose.runOnUiThread {
            controller.scrollToPage(page, animate = false)
            controller.viewport.panBy(0f, -further)
            controller.onViewportChanged()
        }
        settle()
    }

    private fun staysWhereItWas(toolbar: ToolbarAnchor) {
        openLibrary(toolbar)
        for ((page, further) in listOf(3 to 420f, 0 to 0f)) {
            openEditor(LONG)
            goTo(page, further)
            val alone = place()
            panel()
            val beside = place()
            panel()
            assertPlace("the panel gives the room back, page $page", alone)
            repeat(2) {
                leave()
                openEditor(LONG)
                assertPlace("opened again, page $page, round $it", alone)
                leave()
                panelElsewhere()
                openEditor(LONG)
                assertPlace("with the panel, page $page, round $it", beside)
                leave()
                panelElsewhere()
                openEditor(LONG)
                assertPlace("without it, page $page, round $it", alone)
            }
            leave()
        }
    }

    @Test
    fun withTheToolbarAtTheTop() = staysWhereItWas(ToolbarAnchor.TOP)

    @Test
    fun withTheToolbarAtTheBottom() = staysWhereItWas(ToolbarAnchor.BOTTOM)

    /** A place without the key `m` was measured in the middle of what the bars leave free. */
    @Test
    fun aPlaceStoredAsBeforeIsReadAsBefore() {
        openLibrary(ToolbarAnchor.TOP)
        val old = """{"p":3,"x":297.5,"y":500.0,"z":1.0}"""
        assertEquals(ViewStateJson(3, 297.5f, 500f, 1f), ElementJson.decodeFromString<ViewStateJson>(old))
        runBlocking { app.library.setViewState(long, 3, old) }
        openEditor(LONG)
        val vp = controller.viewport
        assertTrue("the bar takes room", vp.padTop > vp.padBottom)
        assertEquals(500f, vp.docY(vp.focusY) - vp.layout.top(3), 0.5f)
    }

    private companion object {
        const val LONG = "Physik LK"
    }
}
