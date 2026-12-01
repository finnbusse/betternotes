package de.finnbusse.betternotes.feature.editor.chrome

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.data.db.RecordingEntity
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.editor.EditorController
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HardeningLogicTest {
    private fun rec(id: String, start: Long, duration: Long, docId: String = "d1") =
        RecordingEntity(id, docId, null, id, "$id.m4a", start, duration)

    @Test
    fun tappingInkOfAnotherRecordingSeeksIntoThatRecording() = runBlocking {
        val playing = rec("a", 0, 1_000)
        val other = rec("b", 4_000, 2_000)
        val target = replaySeekTarget(playing, 5_000, "d1") { listOf(playing, other) }
        assertEquals(ReplaySeekTarget(other, 1_000), target)
        assertEquals(ReplaySeekTarget(playing, 400), replaySeekTarget(playing, 400, "d1") { listOf(playing, other) })
        assertNull(replaySeekTarget(playing, 3_000, "d1") { listOf(playing, other) })
        assertNull(replaySeekTarget(null, 5_000, "d1") { listOf(rec("c", 4_000, 2_000, docId = "d2")) })
    }

    private class ListController : EditorController() {
        val scrolled = mutableListOf<Int>()
        fun publish(list: List<PageEntity>) {
            mutablePages.value = list
        }
        override fun scrollToPage(index: Int, animate: Boolean) {
            scrolled += index
        }
    }

    private fun page(id: String, position: Int) =
        PageEntity(id, "d1", position, 595f, 842f, PaperTemplate.RULED, -1, 25f, createdAt = 1, modifiedAt = 1)

    @Test
    fun scrollsToANewPageOnlyOnceItIsInThePageList() = runBlocking {
        val controller = ListController()
        controller.publish(listOf(page("p1", 0), page("p2", 1)))
        val scrolling = async(start = CoroutineStart.UNDISPATCHED) { controller.scrollToPageId("new") }
        // The insert has not reached the controller yet: no scroll to the old last page.
        assertEquals(emptyList<Int>(), controller.scrolled)
        controller.publish(listOf(page("p1", 0), page("p2", 1), page("new", 2)))
        assertTrue(scrolling.await())
        assertEquals(listOf(2), controller.scrolled)
        assertFalse(controller.scrollToPageId("missing", timeoutMs = 50))
    }

    @Test
    fun defaultPaperKeepsTheChosenLineSpacing() {
        val settings = AppSettings(defaultTemplate = PaperTemplate.RULED)
        val wider = settings.defaultPageSpec().spacing + 8f
        val changed = settings.withDefaultPaper(settings.defaultPageSpec().copy(spacing = wider))
        assertEquals(wider, changed.defaultPageSpec().spacing, 0.001f)

        // Another template starts with its own default spacing.
        val grid = changed.withDefaultPaper(changed.defaultPageSpec().copy(template = PaperTemplate.GRID, spacing = wider))
        assertEquals(PaperTemplate.GRID.defaultSpacing, grid.defaultPageSpec().spacing, 0.001f)
    }
}
