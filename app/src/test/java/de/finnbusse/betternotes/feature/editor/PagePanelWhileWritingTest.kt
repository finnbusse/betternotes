package de.finnbusse.betternotes.feature.editor

import android.graphics.Bitmap
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.data.paper
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.editor.render.PageRasterizer
import de.finnbusse.betternotes.feature.editor.render.RenderOptions
import de.finnbusse.betternotes.testing.Devices
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * The page panel next to a page somebody writes on. Each picture is the whole page drawn anew,
 * compressed, and the folder of the notebook read for its older ones.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
internal class PagePanelWhileWritingTest : SplitViewTestBase() {
    /** The versions drawn, in their order. */
    private val drawn = ConcurrentLinkedQueue<Long>()

    /** The pages they are of. */
    private val drawnPages = ConcurrentLinkedQueue<String>()

    @Before
    fun setUp() {
        setUp(ink = true)
        val real = app.rasterizer
        val watched = object : PageRasterizer by real {
            override suspend fun render(page: PageEntity, widthPx: Int, options: RenderOptions): Bitmap {
                drawnPages += page.id
                drawn += page.thumbVersion
                return real.render(page, widthPx, options)
            }
        }
        AppContainer::class.java.getDeclaredField("rasterizer\$delegate").apply { isAccessible = true }.set(app, lazyOf(watched))
        show(SplitViewState())
        compose.onNodeWithContentDescription(text(R.string.editor_pages)).performClick()
        pass(1_000)
        waitUntil(message = "the first picture") { drawn.size == 1 }
        drawn.clear()
        drawnPages.clear()
        pass(3_000)
    }

    private val page: PageEntity get() = pageAt(0)

    private fun pageAt(index: Int): PageEntity = left().controller.pages.value[index]

    /** The clocks go on, with a little real time for the threads that draw. */
    private fun pass(ms: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        compose.mainClock.advanceTimeBy(ms)
        repeat(5) {
            compose.waitForIdle()
            Thread.sleep(4)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    /**
     * A line at the height [y] (of the first page), a frame for every sample: a stroke is seen while
     * it is written. It takes 0.8 s.
     */
    private fun writeLine(y: Float) = write(left(), line(y).filterIndexed { i, _ -> i % 2 == 0 }) {
        shadowOf(Looper.getMainLooper()).idle()
        compose.mainClock.advanceTimeByFrame()
    }

    private fun save(index: Int = 0) {
        val version = pageAt(index).thumbVersion
        runBlocking { app.pageStore.flushAll() }
        waitUntil(message = "saved") { pageAt(index).thumbVersion > version }
    }

    @Test
    fun eightSavesWhileWritingAreOnePicture() {
        repeat(8) { i ->
            writeLine(100f + 10f * i)
            save()
            pass(700)
        }
        assertEquals("nothing is drawn while the pen is at work", emptyList<Long>(), drawn.toList())
        // The pen rests: the page as it is now, once.
        pass(2_000)
        waitUntil(message = "the picture") { drawn.isNotEmpty() }
        pass(3_000)
        assertEquals(listOf(page.thumbVersion), drawn.toList())
    }

    /** Somebody writes on and on: the picture of the page follows, though not each of the saves. */
    @Test
    fun aPageThatIsWrittenOnForLongIsSeenFromTimeToTime() {
        repeat(27) { i ->
            writeLine(100f + 10f * i)
            save()
            pass(700)
        }
        // 27 saves in 40 s
        assertEquals("$drawn", 2, drawn.size)
    }

    /** What the pen has left is not below one's hand any more. */
    @Test
    fun theFinishedPageHasItsPictureWhileTheNextOneIsWritten() {
        runBlocking { app.pages.addPage(a.id) }
        waitUntil(message = "two pages") { left().controller.pages.value.size == 2 }
        pass(3_000)
        drawnPages.clear()
        writeLine(100f)
        writeLine(130f)
        save()
        left().controller.scrollToPage(1, animate = false)
        pass(400)
        val slots = left().controller.slots
        val below = left().controller.run { pageTop(slots[1]) - pageTop(slots[0]) }
        repeat(4) { i ->
            writeLine(100f + 10f * i + below)
            save(1)
            pass(500)
            waitUntil(message = "the picture of the first page, after ${i + 1} lines on the second") { drawnPages.toList() == listOf(page.id) }
        }
        pass(2_000)
        waitUntil(message = "the second one, once the pen rests") { drawnPages.toList() == listOf(page.id, pageAt(1).id) }
    }

    @Test
    fun whatIsNotWrittenShowsAtOnce() {
        writeLine(100f)
        save()
        // A new page while the pen is only just up.
        runBlocking { app.pages.addPage(a.id) }
        waitUntil(message = "two pages") { left().controller.pages.value.size == 2 }
        pass(50)
        compose.onNodeWithText("2").assertIsDisplayed()
        assertEquals("the page below the hand waits as before", emptyList<String>(), drawnPages.filter { it == page.id })

        // With a resting pen a change is there with its save.
        pass(3_000)
        drawn.clear()
        left().controller.undo()
        save()
        pass(50)
        waitUntil(message = "the picture without the line") { drawn.toList() == listOf(page.thumbVersion) }

        // Another paper, and the pen has just written.
        writeLine(130f)
        drawn.clear()
        runBlocking { app.pages.updatePaper(listOf(page.id), a.id) { it.paper().copy(template = PaperTemplate.DOTTED) } }
        waitUntil(message = "the new paper") { page.template == PaperTemplate.DOTTED }
        pass(50)
        waitUntil(message = "the picture with dots") { page.thumbVersion in drawn }
    }
}
