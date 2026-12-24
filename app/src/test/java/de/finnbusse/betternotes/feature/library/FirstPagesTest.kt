package de.finnbusse.betternotes.feature.library

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.ui.DocumentThumbnail
import de.finnbusse.betternotes.feature.editor.canvas.waitUntil
import de.finnbusse.betternotes.testing.RealInk
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.WatchedDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The little pictures of the notebooks: one question to the database for all of them, and no empty card for one that was seen. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-w1280dp-h800dp-land-mdpi")
class FirstPagesTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val database = WatchedDatabase()
    private lateinit var app: AppContainer

    private fun notebook(title: String): String = runBlocking {
        app.library.createDocument(DocumentType.NOTEBOOK, title, spec = PageSpec(595f, 842f, PaperTemplate.BLANK, PaperColors.WHITE)).id
    }

    private fun settle() = repeat(10) {
        compose.waitForIdle()
        Thread.sleep(10)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun threeHundredNotebooksAreOneQuestion() {
        app = database.container()
        val ids = List(300) { notebook("Heft %03d".format(it)) }
        database.forget()
        compose.setContent {
            TestApp(app) { LibraryShell(LibraryNavigator(LibrarySection.NOTES), onOpenDocument = { _, _ -> }) }
        }
        waitUntil(message = "the notebooks") { compose.waitForIdle(); compose.onAllNodesWithText("Heft 299").fetchSemanticsNodes().isNotEmpty() }
        for (i in 0 until 300 step 5) {
            compose.onNode(hasScrollToIndexAction()).performScrollToIndex(i)
            settle()
        }
        compose.onNodeWithText("Heft 000").assertIsDisplayed()
        assertEquals(1, database.queries(PAGES))

        // A page is saved behind them: one more, whatever is on the screen.
        val page = runBlocking { app.pages.getFirstPage(ids[0])!! }
        database.forget()
        runBlocking { app.db.documentDao().touchWithPage(ids[0], page.id, app.db.pageDao(), 1) }
        settle()
        assertEquals(1, database.queries(PAGES))
    }

    @Test
    fun aNotebookSeenBeforeHasItsPictureInTheFirstFrame() {
        app = database.container()
        val id = notebook("Mechanik")
        val page = runBlocking { app.pages.getFirstPage(id)!! }
        RealInk.fill(app, id, page.id)
        var shown by mutableStateOf(true)
        compose.setContent {
            TestApp(app) { if (shown) DocumentThumbnail(id, Modifier.size(400.dp)) }
        }
        waitUntil(message = "the picture") { compose.waitForIdle(); inkOnScreen() }
        shown = false
        settle()
        assertTrue(!inkOnScreen())
        compose.mainClock.autoAdvance = false
        shown = true
        Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeByFrame()
        assertTrue("the first frame shows the picture", inkOnScreen())
    }

    @Test
    fun itIsThePageTheNotebookBeginsWith() {
        app = database.container()
        val ids = List(3) { notebook("Heft $it") }
        val (first, expected) = runBlocking {
            repeat(3) { app.pages.addPage(ids[1]) }
            // The last page of one is its first now, and one has no page left.
            app.pages.movePage(ids[1], 3, 0)
            app.pages.deletePages(ids[2], app.pages.getPages(ids[2]).map { it.id })
            app.pages.observeFirstPages().first() to ids.mapNotNull { app.pages.getFirstPage(it) }.associateBy { it.docId }
        }
        assertEquals(expected, first)
        assertEquals(setOf(ids[0], ids[1]), first.keys)
    }

    private fun inkOnScreen(): Boolean {
        val view = compose.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        val pixels = IntArray(400 * 400)
        bitmap.getPixels(pixels, 0, 400, 0, 0, 400, 400)
        bitmap.recycle()
        return pixels.count { Color.luminance(it) < 0.3f } > 100
    }

    private companion object {
        const val PAGES = "FROM pages"
    }
}
