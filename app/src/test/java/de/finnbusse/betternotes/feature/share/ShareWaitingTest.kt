package de.finnbusse.betternotes.feature.share

import android.content.Intent
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.MainActivity
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.feature.editor.canvas.waitUntil
import de.finnbusse.betternotes.testing.waitFor
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** Pictures that go on a page wait for an editor to lay them there. Whatever happens meanwhile, none is lost and none doubled. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w800dp-h1280dp-port-mdpi")
class ShareWaitingTest : ShareTestBase() {
    private fun photo(name: String = "tafel.jpg") = picture(name, 400, 300)

    /** Shares a photo, has it laid on the first page, and returns what the app is opened with. */
    private fun layOnTheFirstPage(name: String = "tafel.jpg"): Intent = share(photo(name), type = "image/jpeg").use {
        tap("Auf Seite 1 legen")
        opened()
    }

    /** Opens the notebook and waits until [count] pictures lie on its first page, and no more. */
    private fun assertLaid(docId: String, count: Int, intent: Intent = MainActivity.open(context, docId, null)) = ActivityScenario.launch<MainActivity>(intent).use { activity ->
        activity.waitForEditor(docId, page = 0)
        compose.waitFor("the pictures") { images(docId) >= count }
        settle(30)
        assertEquals(count, images(docId))
        assertFalse(isShown("Dieses Bild konnte nicht eingefügt werden."))
        waitUntil(20_000, "no picture left over") { staged().all { it == "page" } }
    }

    @Test
    fun twoInARowBothArrive() {
        val maths = library.add("Analysis II", 5)
        layOnTheFirstPage("a.jpg")
        assertLaid(maths, 2, layOnTheFirstPage("b.jpg"))
        waitUntilNothingIsStaged()
    }

    @Test
    fun anAppThatTakesItsTimeLosesNothing() {
        val maths = library.add("Analysis II", 5)
        val intent = layOnTheFirstPage()
        ShadowLooper.idleMainLooper(61, TimeUnit.SECONDS)
        assertLaid(maths, 1, intent)
    }

    @Test
    fun whoGoesHomeRightAfterTheChoiceFindsItOnThePage() {
        val maths = library.add("Analysis II", 5)
        val hold = CountDownLatch(1).also { OtherApp.hold = it }
        share(photo(), type = "image/jpeg").use { sheet ->
            tap("Auf Seite 1 legen")
            letPass(500)
            sheet.moveToState(Lifecycle.State.CREATED)
            hold.countDown()
            letEnd(40)
            noneOpened()
            assertLaid(maths, 1)
            // Back in the other app the sheet goes on to the notebook, and brings nothing a second time.
            sheet.moveToState(Lifecycle.State.STARTED)
            opened()
        }
        letEnd()
        assertLaid(maths, 1)
    }

    /** The other app was swept out of the recent ones, with the sheet over it. */
    @Test
    fun whoSweepsTheOtherAppAwayFindsItOnThePage() {
        val maths = library.add("Analysis II", 5)
        val hold = CountDownLatch(1).also { OtherApp.hold = it }
        share(photo(), type = "image/jpeg").use { sheet ->
            tap("Auf Seite 1 legen")
            letPass(500)
            sheet.moveToState(Lifecycle.State.CREATED)
            hold.countDown()
            letEnd(40)
            sheet.onActivity { it.finish() }
        }
        letEnd()
        assertLaid(maths, 1)
    }

    @Test
    fun theNextProcessLaysItThere() {
        val maths = library.add("Analysis II", 5)
        layOnTheFirstPage()
        letEnd()
        IncomingShare.forgetAll()
        assertLaid(maths, 1)
        // And the one after that knows it is done.
        IncomingShare.forgetAll()
        assertLaid(maths, 1)
    }

    /** The process ended while the sheet lay over the other app, out of sight. */
    @Test
    fun aSheetThatComesBackLaterDoesNotAskAgain() {
        val maths = library.add("Analysis II", 5)
        val hold = CountDownLatch(1).also { OtherApp.hold = it }
        share(photo(), type = "image/jpeg").use { sheet ->
            tap("Auf Seite 1 legen")
            letPass(500)
            sheet.moveToState(Lifecycle.State.CREATED)
            hold.countDown()
            letEnd(40)
            IncomingShare.forgetAll()
            assertLaid(maths, 1)
            IncomingShare.forgetAll()
            sheet.recreate()
            sheet.moveToState(Lifecycle.State.STARTED)
            // Without a tap.
            opened()
        }
        letEnd()
        assertLaid(maths, 1)
        waitUntilNothingIsStaged()
    }

    /** They are one thing: what is done next with one of them is done with all. */
    @Test
    fun severalOnABoardAreSelectedTogether() {
        val board = library.add("Ideen", 5, DocumentType.WHITEBOARD)
        val intent = share(photo("a.jpg"), photo("b.jpg"), photo("c.jpg"), type = "image/*").use {
            tap("Ideen")
            opened()
        }
        ActivityScenario.launch<MainActivity>(intent).use { activity ->
            activity.waitForEditor(board)
            compose.waitFor("the pictures") { images(board) == 3 }
            settle()
            assertEquals(3, activity.canvases().single().controller.selection.value?.count)
        }
    }

    @Test
    fun aPageThatIsGoneIsSaid() {
        val maths = library.add("Analysis II", 5, pages = 2)
        val intent = layOnTheFirstPage()
        runBlocking { app.pages.deletePages(maths, listOf(pages(maths).first().id)) }
        ActivityScenario.launch<MainActivity>(intent).use { activity ->
            activity.waitForEditor(maths)
            waitForText("Dieses Bild konnte nicht eingefügt werden.")
            assertEquals(0, images(maths))
        }
        waitUntilNothingIsStaged()
    }
}
