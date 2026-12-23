package de.finnbusse.betternotes.feature.handwriting

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.PageStore
import kotlin.random.Random
import kotlinx.coroutines.delay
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
 * two seconds recognised 1572 lines for that, read 216 pages and woke the processor 432 times
 * apart from the saves.
 */
@RunWith(AndroidJUnit4::class)
class LessonSimulationTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun aLessonCostsEveryLineOnce() = runTest {
        val rig = IndexerRig(testScheduler, folder.root)
        rig.notebook("d", *Array(12) { "p$it" })
        rig.presence.shown()
        rig.indexer.start()
        // The empty pages of the notebook are known before the lesson begins.
        delay(5 * 60_000)
        val readsBefore = rig.reads.size
        assertEquals(12, readsBefore)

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
            delay(random.nextLong(3_000, 60_000))
            if (written % 14 == 0) {
                page++
                rig.presence.touched()
                open.show(page, page) { "p$it" }
            }
        }
        val wakes = rig.watched.moments.count { it >= begin && it !in saves }
        println("lesson: written=$written pages=${page + 1} recognized=${rig.backend.lines.size} reads=${rig.reads.size - readsBefore} wakes=$wakes")
        assertEquals("nothing is recognised beside the pen", 0, rig.backend.lines.size)
        assertEquals(readsBefore, rig.reads.size)
        assertTrue("$wakes wake-ups", wakes <= 30)

        // The bell rings: the notebook is closed.
        open.close()
        delay(10 * 60_000)
        println("lesson, notebook closed: recognized=${rig.backend.lines.size} reads=${rig.reads.size - readsBefore}")
        assertEquals("every line once", written, rig.backend.lines.size)
        assertEquals("every page once", page + 1, rig.reads.size - readsBefore)
        assertEquals(14, rig.handwriting("p0")!!.lines().size)
        rig.close()
    }
}
