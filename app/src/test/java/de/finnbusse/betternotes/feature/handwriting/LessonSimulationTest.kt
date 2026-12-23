package de.finnbusse.betternotes.feature.handwriting

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.PageStore
import kotlin.random.Random
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/**
 * What indexing costs in a lesson of 45 minutes: 54 lines on four pages, each written in 20
 * seconds, with pauses of 3 to 60 seconds in between. The indexer that worked in every pause of
 * two seconds recognised 1572 lines for that, read 216 pages and woke the processor 464 times
 * apart from the saves and the recognition itself.
 */
@RunWith(AndroidJUnit4::class)
class LessonSimulationTest {
    @get:Rule
    val folder = TemporaryFolder()

    private class Lesson(val written: Int, val pages: Int, val reads: Int, val lines: Int, val wakes: Int)

    /** Gives the lesson; the tablet is covered for a moment after every [coverEvery] lines. The notebook is closed at the end. */
    private suspend fun TestScope.lesson(rig: IndexerRig, coverEvery: Int): Lesson {
        rig.notebook("d", *Array(10) { "p$it" })
        rig.presence.shown()
        rig.indexer.start()
        // The empty pages of the notebook are known before the lesson begins.
        delay(5 * 60_000)
        assertEquals(10, rig.reads.size)
        rig.reads.clear()

        val open = rig.presence.open("d")
        val saves = HashSet<Long>()
        val random = Random(45)
        val begin = testScheduler.currentTime
        var written = 0
        var page = 0
        open.show(0, 0) { "p$it" }
        while (testScheduler.currentTime - begin < 45 * 60_000L) {
            // One line: about 20 s of writing, saved every five seconds and when the pen rests.
            val before = rig.ink["p$page"].orEmpty()
            repeat(4) { part ->
                repeat(5) {
                    rig.presence.touched()
                    delay(PageStore.SAVE_MAX_WAIT_MS / 5)
                }
                rig.ink["p$page"] = before + IndexerRig.line(written, strokes = part + 1)
                saves += testScheduler.currentTime
                rig.save("d", "p$page")
            }
            written++
            val pause = random.nextLong(3_000, 60_000)
            if (written % coverEvery == 0) {
                rig.presence.hidden()
                delay(pause)
                rig.presence.shown()
            } else {
                delay(pause)
            }
            if (written % 14 == 0) {
                page++
                rig.presence.touched()
                open.show(page, page) { "p$it" }
            }
        }
        val wakes = rig.watched.moments.count { it >= begin && it !in saves }
        val lesson = Lesson(written, page + 1, rig.reads.size, rig.backend.lines.size, wakes)
        open.close()
        delay(10 * 60_000)
        for (p in 0..page) {
            assertEquals("page $p", rig.ink["p$p"].orEmpty().size, rig.handwriting("p$p").orEmpty().lines().count { it.isNotEmpty() })
        }
        return lesson
    }

    @Test
    fun aLessonCostsEveryLineOnce() = runTest {
        val rig = IndexerRig(testScheduler, folder.root)
        val lesson = lesson(rig, coverEvery = Int.MAX_VALUE)
        assertEquals(54, lesson.written)
        assertEquals("nothing is recognised beside the pen", 0, lesson.lines)
        assertEquals(0, lesson.reads)
        assertTrue("${lesson.wakes} wake-ups", lesson.wakes <= 30)

        // The bell rang and the notebook was closed.
        assertEquals("every line once", lesson.written, rig.backend.lines.size)
        assertEquals("every page once", lesson.pages, rig.reads.size)
        rig.close()
    }

    @Test
    fun coveringTheTabletNowAndThenCostsNoLineTwice() = runTest {
        val rig = IndexerRig(testScheduler, folder.root)
        val lesson = lesson(rig, coverEvery = 11)
        assertTrue("used while it was covered", lesson.lines > 0)
        assertTrue("${lesson.reads} pages read", lesson.reads <= 8)
        assertEquals("every line once", lesson.written, rig.backend.lines.size)
        rig.close()
    }
}
