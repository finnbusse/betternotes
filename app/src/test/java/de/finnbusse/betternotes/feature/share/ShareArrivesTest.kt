package de.finnbusse.betternotes.feature.share

import android.content.Intent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.finnbusse.betternotes.MainActivity
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.render.BoxItem
import de.finnbusse.betternotes.feature.widget.WidgetTestLibrary
import de.finnbusse.betternotes.testing.RealInk
import de.finnbusse.betternotes.testing.waitFor
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What was shared in the notebook it went to: seen, said, and taken back. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w800dp-h1280dp-port-mdpi")
class ShareArrivesTest : ShareTestBase() {
    private fun open(docId: String): ActivityScenario<MainActivity> = ActivityScenario.launch(MainActivity.open(context, docId, null))

    private fun ActivityScenario<MainActivity>.hand(intent: Intent) =
        onActivity { InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(it, intent) }

    /** Shares a worksheet of four pages with the notebook named [title], and returns what the app is opened with. */
    private fun shareWith(title: String): Intent = share(pdf("Blatt.pdf")).use {
        waitForText("Wohin?")
        tap(title)
        opened()
    }

    private fun elements(docId: String, page: Int, kinds: Int = NativeEngine.KIND_ALL): Int = runBlocking {
        app.pageStore.withPage(docId, pages(docId)[page].id) { NativeEngine.pageElementCount(it.handle, kinds) }
    }

    /** Where the pictures on the only page of [docId] lie, in pt. */
    private fun images(docId: String): List<Rect> = runBlocking {
        val json = app.pageStore.withPage(docId, pages(docId).single().id) { NativeEngine.elementsJson(it.handle, NativeEngine.KIND_IMAGE) }
        BoxItem.parse(json).map { Rect(it.bounds[0], it.bounds[1], it.bounds[2], it.bounds[3]) }
    }

    @Test
    fun theNotebookOpensAtTheNewPagesAndUndoTakesThemOutAgain() {
        val maths = library.add("Analysis II", 5, pages = 3, last = 1, ink = WidgetTestLibrary::integrals)
        val before = pages(maths).map { it.id }
        val intent = shareWith("Analysis II")
        ActivityScenario.launch<MainActivity>(intent).use { activity ->
            activity.waitForEditor(maths, page = 2)
            waitForText("4 Seiten eingefügt")
            assertEquals(7, pages(maths).size)
            tap("Rückgängig")
            compose.waitFor("the notebook as before") { pages(maths).map { it.id } == before }
            settle()
            assertEquals(1, activity.canvases().single().controller.currentPageIndex.value.coerceAtMost(1))
        }
    }

    @Test
    fun aPageThatWasWrittenOnSinceStays() {
        val maths = library.add("Analysis II", 5, pages = 3, last = 1)
        val before = pages(maths).map { it.id }
        ActivityScenario.launch<MainActivity>(shareWith("Analysis II")).use { activity ->
            activity.waitForEditor(maths, page = 2)
            waitForText("4 Seiten eingefügt")
            val second = pages(maths)[3].id
            // Not saved yet, as the pen has just left the page.
            activity.onActivity {
                val page = app.pageStore.acquire(maths, second)
                WidgetTestLibrary.freeFall(WidgetTestLibrary.Pen(page.handle))
                app.pageStore.markChanged(page, 0)
                app.pageStore.release(page)
            }
            tap("Rückgängig")
            waitForText("Die beschriebene Seite bleibt.")
            assertEquals(before.take(2) + second + before.drop(2), pages(maths).map { it.id })
            assertTrue(elements(maths, 2) > 0)
        }
    }

    @Test
    fun aNotebookThatIsOpenStaysAsItIsAndTurnsToThePage() {
        val maths = library.add("Analysis II", 5, pages = 3)
        open(maths).use { activity ->
            activity.waitForEditor(maths)
            val canvas = activity.canvases().single()
            activity.hand(shareWith("Analysis II"))
            activity.waitForEditor(maths, page = 1)
            // Everything that could be undone there still can.
            assertTrue(activity.canvases().single() === canvas)
            waitForText("4 Seiten eingefügt")
            assertEquals(7, canvas.controller.pages.value.size)
        }
    }

    @Test
    fun itAlsoArrivesFromTheLibraryAndInAnotherNotebook() {
        val maths = library.add("Analysis II", 5, pages = 2)
        val physics = library.add("Physik", 6, pages = 2, last = 1)
        ActivityScenario.launch(MainActivity::class.java).use { activity ->
            compose.waitFor("the library") { isShown("Neues Notizheft") }
            activity.hand(shareWith("Analysis II"))
            activity.waitForEditor(maths, page = 1)
            waitForText("4 Seiten eingefügt")
            share(pdf("Blatt.pdf")).use {
                tap("Anderes Heft …")
                waitForText("Zuletzt geöffnet")
                tap("Physik")
                activity.hand(opened())
            }
            activity.waitForEditor(physics, page = 2)
            // It is said once and not again in the next notebook.
            waitForText("4 Seiten eingefügt")
        }
        assertEquals(6, pages(maths).size)
        assertEquals(6, pages(physics).size)
    }

    @Test
    fun itAlsoArrivesWhileTheSettingsAreOpen() {
        val maths = library.add("Analysis II", 5, pages = 2)
        ActivityScenario.launch(MainActivity::class.java).use { activity ->
            compose.waitFor("the library") { isShown("Neues Notizheft") }
            val settings = (hasText("Einstellungen") or hasContentDescription("Einstellungen")) and hasClickAction()
            compose.onAllNodes(settings).onFirst().performClick()
            waitForText("Darstellung")
            activity.hand(shareWith("Analysis II"))
            activity.waitForEditor(maths, page = 1)
            waitForText("4 Seiten eingefügt")
        }
        assertEquals(6, pages(maths).size)
    }

    @Test
    @Config(qualifiers = LYING)
    fun ofTwoNotebooksSideBySideTheRightOneGetsIt() {
        val physics = library.add("Physik", 5)
        val maths = library.add("Mathe", 6, pages = 3)
        runBlocking { app.library.openTab(physics); app.library.openTab(maths) }
        open(physics).use { activity ->
            activity.waitForEditor(physics)
            val tab = hasText("Mathe") and hasClickAction()
            compose.waitFor("the tab") { compose.onAllNodes(tab).fetchSemanticsNodes().isNotEmpty() }
            compose.onAllNodes(tab).onFirst().performTouchInput { longClick() }
            tap("Nebeneinander öffnen")
            compose.waitFor("both") { activity.canvases().map { it.controller.docId } == listOf(physics, maths) }
            settle()
            val both = activity.canvases()
            activity.hand(shareWith("Mathe"))
            activity.waitForEditor(maths, page = 1)
            waitForText("4 Seiten eingefügt")
            assertEquals("both stay as they are", both, activity.canvases())
            assertEquals(0, both[0].controller.currentPageIndex.value)
        }
        assertEquals(1, pages(physics).size)
    }

    @Test
    fun aPictureOnAPageIsOneStepThere() {
        val maths = library.add("Analysis II", 5, pages = 3, last = 1, ink = WidgetTestLibrary::integrals)
        val written = elements(maths, 1)
        val intent = share(picture("IMG_1.jpg", 1200, 900), type = "image/jpeg").use {
            tap("Auf Seite 2 legen")
            opened()
        }
        assertEquals("nothing is on the page before it is looked at", written, elements(maths, 1))
        ActivityScenario.launch<MainActivity>(intent).use { activity ->
            activity.waitForEditor(maths, page = 1)
            compose.waitFor("the picture") { elements(maths, 1, NativeEngine.KIND_IMAGE) == 1 }
            assertEquals(3, pages(maths).size)
            waitUntilNothingIsStaged()
            settle()
            activity.onActivity { activity.canvases().single().controller.undo() }
            compose.waitFor("the page as before") { elements(maths, 1) == written }
        }
    }

    @Test
    fun aPictureLiesWhereNothingIsWritten() {
        // Written in the middle, where a picture would come to lie otherwise; below there is room for it.
        val maths = library.add("Analysis II", 5)
        RealInk.fill(app, maths, pages(maths).single().id) { page -> for (y in 300..480 step 20) RealInk.scribble(page, NativeEngine.BRUSH_FOUNTAIN, -0x1000000, 1.5f, 40f, 555f, y.toFloat()) }
        val intent = share(picture("IMG_1.jpg", 1200, 900), type = "image/jpeg").use {
            tap("Auf Seite 1 legen")
            opened()
        }
        ActivityScenario.launch<MainActivity>(intent).use { activity ->
            activity.waitForEditor(maths, page = 0)
            compose.waitFor("the picture") { elements(maths, 0, NativeEngine.KIND_IMAGE) == 1 }
            val picture = images(maths).single()
            assertTrue("$picture", picture.left >= 0 && picture.right <= 595 && picture.top > 485 && picture.bottom <= 842)
        }
    }

    /** Shares three pictures with the whiteboard [board] and returns where they lie. */
    private fun threeOn(board: String, look: (CanvasEditorController) -> Unit = {}): List<Rect> {
        val intent = share(*Array(3) { picture("$it.jpg", 400, 300) }, type = "image/*").use {
            tap("Ideen")
            opened()
        }
        ActivityScenario.launch<MainActivity>(intent).use { activity ->
            activity.waitForEditor(board)
            compose.waitFor("the pictures") { elements(board, 0, NativeEngine.KIND_IMAGE) == 3 }
            waitUntilNothingIsStaged()
            look(activity.canvases().single().controller)
            return images(board)
        }
    }

    private fun assertApart(all: List<Rect>) = all.forEachIndexed { i, one -> all.drop(i + 1).forEach { assertFalse("$one, $it", one.overlaps(it)) } }

    @Test
    fun severalPicturesLieInRowsOnAnEmptyWhiteboard() {
        val (first, second, third) = threeOn(library.add("Ideen", 5, DocumentType.WHITEBOARD)).also(::assertApart)
        assertTrue("$first, $second", second.left > first.right && second.top == first.top)
        assertTrue("$first, $third", third.top > first.bottom && third.left == first.left)
    }

    @Test
    @Config(qualifiers = LYING)
    fun onAWhiteboardWithSomethingOnItTheyLieBesideThat() {
        val board = library.add("Ideen", 5, DocumentType.WHITEBOARD)
        val drawing = Rect(-150f, -60f, 150f, 60f)
        val page = pages(board).single().id
        RealInk.fill(app, board, page) { for (y in -50..50 step 20) RealInk.scribble(it, NativeEngine.BRUSH_FOUNTAIN, -0x1000000, 1.5f, -140f, 140f, y.toFloat()) }
        val pictures = threeOn(board) { canvas ->
            val slot = canvas.slots.single()
            assertTrue("it is in view", canvas.toScreenX(slot, drawing.left) > 0 && canvas.toScreenX(slot, drawing.right) < canvas.viewport.width && canvas.toScreenY(slot, drawing.top) > 0 && canvas.toScreenY(slot, drawing.bottom) < canvas.viewport.height)
        }
        assertApart(pictures + drawing)
    }

    @Test
    fun whatWasLeftOutIsSaid() {
        val maths = library.add("Analysis II", 5)
        val intent = share(pdf("Zeugnis.pdf", fixture = "locked.pdf"), pdf("Blatt.pdf")).use {
            tap("Analysis II")
            opened()
        }
        ActivityScenario.launch<MainActivity>(intent).use { activity ->
            activity.waitForEditor(maths, page = 1)
            waitForText(context.getString(R.string.editor_pdf_failed_password))
        }
    }

    @Test
    fun aNewNotebookIsJustOpen() {
        val intent = share(pdf("Blatt 7.pdf")).use {
            tap("Neues Notizheft")
            opened()
        }
        val made = documents().single()
        ActivityScenario.launch<MainActivity>(intent).use { activity ->
            activity.waitForEditor(made.id, page = 0)
            settle(30)
            assertTrue("it is deleted like any other", !isShown("Rückgängig"))
        }
    }
}
