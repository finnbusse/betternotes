package de.finnbusse.betternotes.feature.editor

import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.feature.editor.canvas.waitUntil
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.TestApp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A split view on a window that is narrow for a while (a tablet turned upright) behaves as on a wide one. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
internal class SplitNarrowE2ETest : SplitViewTestBase() {
    private val wide = 1280.dp
    private val narrow = 800.dp
    private var width by mutableStateOf<Dp>(800.dp)
    private var route by mutableStateOf("")
    private lateinit var split: SplitViewState

    /** The editor as the app hosts it: the route follows the document switched to. */
    private fun open(secondActive: Boolean, hitPage: String? = null) {
        split = SplitViewState(b.id, secondActive = secondActive)
        route = a.id
        width = narrow
        compose.setContent {
            TestApp(app) {
                key(route) {
                    EditorScreen(
                        route,
                        hitPage.takeIf { route == a.id },
                        onBack = {},
                        onSwitchDocument = { switched += it; route = it },
                        onOpenInNewWindow = {},
                        modifier = Modifier.requiredWidth(width),
                        split = split,
                    )
                }
            }
        }
        waitForCanvases(1)
    }

    private fun turn(to: Dp, canvases: Int) {
        width = to
        waitForCanvases(canvases)
    }

    private fun shown() = canvases().map { it.controller.docId }

    private fun tabs() = runBlocking { app.library.observeTabs().first().map { it.docId } }

    private fun closeActiveTab() {
        val before = tabs().size
        compose.onNodeWithContentDescription(text(R.string.editor_tab_close)).performClick()
        waitUntil(message = "tab closed") { compose.waitForIdle(); tabs().size == before - 1 }
        compose.waitForIdle()
    }

    private fun tapTab(title: String) {
        compose.onNode(hasText(title) and hasClickAction()).performClick()
        compose.waitForIdle()
    }

    @Test
    fun closingTheSecondTabEndsTheSplit() {
        setUp()
        open(secondActive = true)
        assertEquals(listOf(b.id), shown())
        closeActiveTab()
        waitForCanvases(1)
        assertEquals(listOf(a.id), shown())
        assertNull(split.secondDocId)
        // The notebook whose tab was closed does not come back beside the other one.
        turn(wide, 1)
        assertEquals(listOf(a.id), shown())
        assertEquals(emptyList<String>(), switched)
    }

    @Test
    fun closingTheFirstTabEndsTheSplitToo() {
        setUp()
        open(secondActive = false)
        assertEquals(listOf(a.id), shown())
        closeActiveTab()
        waitUntil(message = "second notebook alone") { compose.waitForIdle(); shown() == listOf(b.id) }
        assertNull(split.secondDocId)
        assertEquals(listOf(b.id), switched)
        turn(wide, 1)
        assertEquals(listOf(b.id), shown())
    }

    @Test
    fun switchingTabsKeepsBothForTheWideWindow() {
        setUp()
        open(secondActive = true)
        tapTab("Mechanik")
        waitForCanvases(1)
        assertEquals(listOf(a.id), shown())
        assertFalse(split.secondActive)
        turn(wide, 2)
        assertEquals(listOf(a.id, b.id), shown())
    }

    /** The page of a search hit is shown when its notebook opens; from then on the notebook returns to where the user was. */
    @Test
    fun theSearchHitIsUsedOnce() {
        setUp()
        val pages = runBlocking {
            repeat(4) { app.pages.addPage(a.id) }
            app.pages.getPages(a.id).map { it.id }
        }
        open(secondActive = false, hitPage = pages[2])
        fun page() = canvases().first().controller.currentPageIndex.value
        waitUntil(message = "the hit is shown") { compose.waitForIdle(); page() == 2 }

        compose.runOnUiThread { left().controller.scrollToPage(4, animate = false) }
        waitUntil(message = "scrolled on") { compose.waitForIdle(); page() == 4 }
        fun saved() = runBlocking { app.library.getDocument(a.id)!!.lastPageIndex }
        tapTab("Vokabeln")
        waitForCanvases(1)
        assertEquals(listOf(b.id), shown())
        waitUntil(message = "place saved") { saved() == 4 }
        tapTab("Mechanik")
        waitForCanvases(1)
        assertEquals(listOf(a.id), shown())
        waitUntil(message = "restored") { compose.waitForIdle(); page() != 0 }
        assertEquals(4, page())

        // Upright with the other notebook active, then wide: the left pane is created again.
        tapTab("Vokabeln")
        waitForCanvases(1)
        turn(wide, 2)
        assertEquals(listOf(a.id, b.id), shown())
        waitUntil(message = "restored") { compose.waitForIdle(); page() != 0 }
        assertEquals(4, page())
    }

    /** A tab closed from its menu while the other notebook is the active one: it stays closed. */
    @Test
    fun closingTheOtherTabDoesNotBringItBack() {
        setUp()
        open(secondActive = true)
        turn(wide, 2)
        for (round in 1..3) {
            // Whichever of the two is faster, the tab's row or the new composition.
            compose.onNode(hasText("Mechanik") and hasClickAction()).performTouchInput { longClick() }
            compose.waitForIdle()
            compose.onNode(hasText(text(R.string.editor_tab_close)) and hasClickAction()).performClick()
            waitUntil(message = "second notebook alone") { compose.waitForIdle(); shown() == listOf(b.id) && route == b.id }
            repeat(10) { compose.waitForIdle(); Thread.sleep(20) }
            assertEquals(listOf(b.id), tabs())
            if (round == 3) break
            runBlocking { app.library.openTab(a.id) }
            compose.runOnUiThread { route = a.id; split.open(b.id) }
            waitForCanvases(2)
        }
    }

    @Test
    fun whatWasWrittenCanStillBeUndoneAfterTheWindowNarrowed() {
        setUp()
        open(secondActive = true)
        turn(wide, 2)
        write(right(), line(300f))
        waitUntil(message = "stroke") { count(right()) == 1 }
        turn(narrow, 1)
        assertEquals(listOf(b.id), shown())
        assertTrue(left().controller.canUndo.value)
        compose.runOnUiThread { left().controller.undo() }
        waitUntil(message = "undone") { count(left()) == 0 }
        turn(wide, 2)
        assertEquals(listOf(a.id, b.id), shown())
        assertTrue(right().controller.canRedo.value)
        // And the pen still writes there.
        write(right(), line(400f))
        waitUntil(message = "stroke after turning") { count(right()) == 1 }
    }
}
