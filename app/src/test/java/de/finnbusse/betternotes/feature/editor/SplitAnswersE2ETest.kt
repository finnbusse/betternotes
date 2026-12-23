package de.finnbusse.betternotes.feature.editor

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.data.db.SearchKind
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.feature.editor.canvas.CanvasHostView
import de.finnbusse.betternotes.feature.editor.canvas.configure
import de.finnbusse.betternotes.feature.editor.canvas.waitUntil
import de.finnbusse.betternotes.feature.pdf.PdfFixtures
import de.finnbusse.betternotes.testing.Devices
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Whatever is asked in one of two notebooks side by side is answered in that notebook, also when
 * the other one became active meanwhile.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
internal class SplitAnswersE2ETest : SplitViewTestBase() {

    /** System pickers that stay open until the test answers. */
    private class Pickers : ActivityResultRegistry(), ActivityResultRegistryOwner {
        val asked = ArrayDeque<Int>()
        override val activityResultRegistry: ActivityResultRegistry get() = this
        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
            asked += requestCode
        }
    }

    private val pickers = Pickers()

    private fun showWithPickers(split: SplitViewState) = show(split) {
        CompositionLocalProvider(LocalActivityResultRegistryOwner provides pickers) {
            EditorScreen(a.id, null, onBack = {}, onSwitchDocument = { switched += it }, onOpenInNewWindow = {}, split = split)
        }
    }

    private fun answer(uri: Uri) {
        compose.runOnUiThread { pickers.dispatchResult(pickers.asked.removeFirst(), uri) }
        compose.waitForIdle()
    }

    private fun click(description: Int) {
        compose.onNodeWithContentDescription(text(description)).performClick()
        compose.waitForIdle()
    }

    private fun pagesOf(id: String) = runBlocking { app.pages.getPages(id).map { it.id } }

    private fun images(view: CanvasHostView) = NativeEngine.pageElementCount(view.controller.slots[0].engine!!.handle, NativeEngine.KIND_IMAGE)

    /** The pages selected in the panel belong to the notebook they were selected in. */
    @Test
    fun theSelectionInThePagePanelStaysWithItsNotebook() {
        setUp()
        runBlocking { repeat(2) { app.pages.addPage(a.id); app.pages.addPage(b.id) } }
        // The wide panel has room for every action.
        configure(app, { it.copy(pagePanelExpanded = true) })
        val split = SplitViewState(b.id, secondActive = false)
        show(split)
        click(R.string.editor_pages)
        click(R.string.editor_pages_select)
        for (page in listOf("1", "2")) compose.onNodeWithText(page).performClick()
        compose.waitForIdle()
        val two = compose.activity.resources.getQuantityString(R.plurals.editor_pages_selected, 2, 2)
        assertEquals(1, compose.onAllNodesWithText(two).fetchSemanticsNodes().size)
        assertEquals(1, compose.onAllNodesWithContentDescription(text(R.string.action_delete)).fetchSemanticsNodes().size)

        // On to the other notebook: its panel starts with nothing selected and nothing to delete.
        write(right(), line(300f))
        waitUntil(message = "right active") { compose.waitForIdle(); split.secondActive }
        assertEquals(0, compose.onAllNodesWithText(two).fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithContentDescription(text(R.string.action_delete)).fetchSemanticsNodes().size)
        assertEquals(3, pagesOf(a.id).size)
        assertEquals(3, pagesOf(b.id).size)

        // Deleting there takes a page of that notebook only.
        val before = pagesOf(a.id)
        val gone = pagesOf(b.id)[2]
        click(R.string.editor_pages_select)
        compose.onNodeWithText("3").performClick()
        compose.waitForIdle()
        click(R.string.action_delete)
        compose.onNode(hasText(text(R.string.action_delete)) and hasAnyAncestor(isDialog())).performClick()
        waitUntil(message = "page deleted") { compose.waitForIdle(); gone !in pagesOf(b.id) }
        assertEquals(2, pagesOf(b.id).size)
        assertEquals(before, pagesOf(a.id))
    }

    @Test
    fun aPhotoGoesIntoTheNotebookThatAskedForIt() {
        setUp()
        val split = SplitViewState(b.id, secondActive = false)
        showWithPickers(split)
        click(R.string.editor_insert)
        compose.onNodeWithText(text(R.string.editor_insert_photo)).performClick()
        compose.waitForIdle()
        assertEquals(1, pickers.asked.size)
        // While the picker opens, the hand is already writing in the other notebook.
        write(right(), line(300f))
        waitUntil(message = "right active") { compose.waitForIdle(); split.secondActive }

        answer(Uri.fromFile(photo()))
        waitUntil(message = "photo on the left page") { compose.waitForIdle(); images(left()) == 1 }
        assertEquals(0, images(right()))
        // It arrives selected, so its notebook is the active one.
        assertFalse(split.secondActive)
        waitUntil(message = "photo selected") { left().controller.selection.value != null }
    }

    @Test
    fun aPdfGoesIntoTheNotebookThatAskedForIt() {
        setUp()
        runBlocking { app.pages.addPage(a.id) }
        val split = SplitViewState(b.id, secondActive = false)
        showWithPickers(split)
        val before = pagesOf(a.id)
        click(R.string.editor_insert)
        compose.onNodeWithText(text(R.string.editor_insert_pdf)).performClick()
        compose.waitForIdle()
        write(right(), line(300f))
        waitUntil(message = "right active") { compose.waitForIdle(); split.secondActive }
        val otherPage = right().controller.currentPageIndex.value

        answer(Uri.fromFile(PdfFixtures.copy("fixture.pdf")))
        waitUntil(20_000, message = "pages in the left notebook") { compose.waitForIdle(); left().controller.pages.value.size == before.size + 4 }
        assertEquals(1, pagesOf(b.id).size)
        // After the page it was asked on, and only that notebook moves there.
        val after = pagesOf(a.id)
        assertEquals(before, listOf(after.first(), after.last()))
        waitUntil(20_000, message = "left shows the first PDF page") { compose.waitForIdle(); left().controller.currentPageIndex.value == 1 }
        assertEquals(otherPage, right().controller.currentPageIndex.value)
        assertTrue(split.secondActive)
    }

    @Test
    fun aPdfPickedInThePagePanelGoesIntoTheNotebookThatAskedForIt() {
        setUp()
        val split = SplitViewState(b.id, secondActive = false)
        showWithPickers(split)
        click(R.string.editor_pages)
        click(R.string.editor_pages_add)
        compose.onNodeWithText(text(R.string.editor_pages_add_pdf)).performClick()
        compose.waitForIdle()
        write(right(), line(300f))
        waitUntil(message = "right active") { compose.waitForIdle(); split.secondActive }

        answer(Uri.fromFile(PdfFixtures.copy("fixture.pdf")))
        waitUntil(20_000, message = "pages in the left notebook") { compose.waitForIdle(); left().controller.pages.value.size == 5 }
        assertEquals(1, pagesOf(b.id).size)
    }

    /** Hits of one notebook are never offered for the other. */
    @Test
    fun findShowsTheHitsOfTheActiveNotebook() {
        setUp()
        runBlocking {
            app.search.setPageText(a.id, app.pages.getFirstPage(a.id)!!.id, SearchKind.TEXT, "Drehmoment links")
            app.search.setPageText(b.id, app.pages.getFirstPage(b.id)!!.id, SearchKind.TEXT, "Drehmoment rechts")
        }
        val split = SplitViewState(b.id, secondActive = false)
        show(split)
        click(R.string.action_more)
        compose.onNodeWithText(text(R.string.editor_menu_find)).performClick()
        compose.waitForIdle()
        compose.onNode(hasSetTextAction()).performTextInput("Drehmoment")
        fun shown(words: String) = compose.onAllNodes(hasText(words, substring = true)).fetchSemanticsNodes().isNotEmpty()
        waitUntil(message = "left hit") { compose.mainClock.advanceTimeBy(100); compose.waitForIdle(); shown("Drehmoment links") }

        compose.mainClock.autoAdvance = false
        write(right(), line(300f))
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        assertTrue(split.secondActive)
        // Not even for the moment the search takes.
        assertFalse(shown("Drehmoment links"))
        compose.mainClock.autoAdvance = true
        waitUntil(message = "right hit") { compose.mainClock.advanceTimeBy(100); compose.waitForIdle(); shown("Drehmoment rechts") }
        assertFalse(shown("Drehmoment links"))
    }

    private fun photo(): File {
        val file = File(compose.activity.cacheDir, "photo.png")
        val bitmap = Bitmap.createBitmap(300, 200, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF3366CC.toInt()) }
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return file
    }
}
