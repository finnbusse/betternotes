package de.finnbusse.betternotes.core.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** A wrong date must not empty the trash (`docs/DATA-SAFETY.md`, "Deleted pages and recordings"). */
class RetentionClockTest {
    @get:Rule
    val dir = TemporaryFolder()

    private var wall = 1_800_000_000_000L
    private var uptime = 5 * HOUR
    private var boot = 7
    private val file by lazy { File(dir.root, "clock.json") }

    /** The clock as a new process sees it. */
    private fun clock() = RetentionClock(file, { wall }, { uptime }, { boot }).also { it.observe() }

    private fun pass(ms: Long) {
        wall += ms
        uptime += ms
    }

    private fun restart(offMs: Long) {
        wall += offMs
        uptime = 1 * MINUTE
        boot++
    }

    /** The first start after an update with a wrong date must not make everything in the trash look old. */
    @Test
    fun whatTheClockDoesNotKnowStartsAnew() {
        val stamp = wall - 400 * DAY
        assertEquals("nobody looked at the time yet", 0, RetentionClock(file, { wall }, { uptime }, { boot }).age(stamp))
        assertEquals(0, clock().age(stamp))
        pass(3 * DAY)
        assertEquals(3 * DAY, clock().age(stamp))
        file.writeText("not a clock")
        assertEquals(0, clock().age(stamp))
        pass(30 * DAY)
        assertEquals("but its time comes", 30 * DAY, clock().age(stamp))
    }

    @Test
    fun aLibraryThatWasExchangedBringsItsOwnTime() {
        val clock = clock()
        val stamp = wall
        pass(29 * DAY)
        clock.observe()
        file.delete()
        clock.reload()
        clock.observe()
        assertEquals(0, clock.age(stamp))
    }

    @Test
    fun ordinaryTimePasses() {
        clock()
        val stamp = wall
        repeat(10) {
            pass(16 * HOUR)
            clock()
            restart(8 * HOUR)
            clock()
        }
        assertEquals((10 * DAY).toDouble(), clock().age(stamp).toDouble(), HOUR.toDouble())
    }

    @Test
    fun aDateSetToNextYearDoesNotMakeTheTrashOld() {
        clock()
        val stamp = wall
        pass(2 * DAY)
        wall += 365 * DAY
        assertEquals(2 * DAY, clock().age(stamp))
        // Nor does it after the wrong date was there for a while, and the tablet was restarted with it.
        pass(DAY)
        clock()
        restart(HOUR)
        assertEquals((3 * DAY).toDouble(), clock().age(stamp).toDouble(), 2.0 * HOUR)
        // Something deleted with the wrong date counts from its deletion as well.
        val wrong = wall
        pass(DAY)
        assertEquals(DAY, clock().age(wrong))
        // And the right date again.
        wall -= 365 * DAY
        assertEquals((4 * DAY).toDouble(), clock().age(stamp).toDouble(), 2.0 * HOUR)
        assertEquals(DAY, clock().age(wrong))
    }

    @Test
    fun aDateThatJumpsWhileTheTabletIsOffCountsAFewDaysAtMost() {
        clock()
        val stamp = wall
        restart(365 * DAY)
        val age = clock().age(stamp)
        assertTrue("$age", age <= RetentionClock.RESTART_CREDIT_MS)
        // The time it is switched on is believed whatever the date said before.
        pass(29 * DAY)
        assertTrue(clock().age(stamp) >= 29 * DAY)
    }

    @Test
    fun aDateBeforeTheDeletionIsNotNegativeTime() {
        clock()
        val stamp = wall
        wall -= 4000 * DAY
        assertEquals(0, clock().age(stamp))
        pass(31 * DAY)
        assertEquals(31 * DAY, clock().age(stamp))
    }

    private companion object {
        const val MINUTE = 60_000L
        const val HOUR = 60 * MINUTE
        const val DAY = 24 * HOUR
    }
}
