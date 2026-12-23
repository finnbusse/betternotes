package de.finnbusse.betternotes.core.data.safety

import de.finnbusse.betternotes.core.data.RetentionClock
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** A document is deleted from the trash for the time that has passed ([RetentionClock]), not for what the date says. */
class TrashClockTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val day = 24 * 60 * 60 * 1000L
    private val file by lazy { File(folder.root, "clock.json") }

    /** What the tablet says: the date, the time since it was switched on, and the number of that start. */
    private var date = 1_700_000_000_000L
    private var running = 3 * day
    private var boot = 41

    private class Trashed(val id: String, val at: Long)

    private fun trashed(id: String, at: Long = date) = Trashed(id, at).also { days() }

    /** The full days each has been there, by the date and by the clock. The process ended in between: only the file is left. */
    private fun days(vararg trash: Trashed): Map<String, Int> {
        val clock = RetentionClock(file, wall = { date }, uptime = { running }, boot = { boot }).also { it.observe() }
        return trash.associate { it.id to (minOf(date - it.at, clock.age(it.at)).coerceAtLeast(0) / day).toInt() }
    }

    private fun pass(ms: Long) {
        date += ms
        running += ms
    }

    private fun restart(offFor: Long) {
        boot++
        date += offFor
        running = 60_000
    }

    @Test
    fun daysOfUseCount() {
        val doc = trashed("a")
        assertEquals(mapOf("a" to 0), days(doc))
        repeat(29) { pass(day); days(doc) }
        assertEquals(29, days(doc)["a"])
        pass(day - 1)
        assertEquals("not a moment early", 29, days(doc)["a"])
        pass(1)
        assertEquals(30, days(doc)["a"])
    }

    @Test
    fun aDateFarAheadCountsNothing() {
        val doc = trashed("a")
        days(doc)
        date += 400 * day
        assertEquals(0, days(doc)["a"])
        // Even when the tablet is switched off and on with it: a restart adds a day at most.
        restart(offFor = 400 * day)
        assertEquals(1, days(doc)["a"])
    }

    @Test
    fun aDateThatGoesBackKeepsEverything() {
        val doc = trashed("a")
        days(doc)
        pass(20 * day)
        assertEquals(20, days(doc)["a"])
        // An empty battery: the tablet starts in 1970.
        boot++
        date = 5_000
        running = 5_000
        assertEquals(0, days(doc)["a"])
        // The date comes back with the network; nothing that was counted is lost.
        date = 1_700_000_000_000L + 21 * day
        running += 60_000
        assertEquals(20, days(doc)["a"])
    }

    @Test
    fun aDeletionInTheFutureNeverExpires() {
        val doc = trashed("a", at = date + 1_000 * day)
        days(doc)
        pass(100 * day)
        assertEquals(0, days(doc)["a"])
    }

    @Test
    fun whatTheClockDoesNotKnowStartsAnew() {
        // Trashed a year ago with a version of the app that had no such clock.
        val doc = trashed("a", at = date - 365 * day)
        assertEquals(0, days(doc)["a"])
        pass(10 * day)
        assertEquals(10, days(doc)["a"])
        // Its file is damaged: everything stays another 30 days.
        file.writeText(file.readText().replaceFirst("wall", "hall"))
        assertEquals(0, days(doc)["a"])
    }

    @Test
    fun whoeverComesBackIntoTheTrashStartsAnew() {
        val first = trashed("a")
        days(first)
        pass(25 * day)
        assertEquals(25, days(first)["a"])
        days()
        val again = trashed("a")
        days(again)
        pass(6 * day)
        assertEquals(6, days(again)["a"])
        // Also when nobody looked while it was out of the trash.
        val third = trashed("a", at = date + 1)
        assertEquals(0, days(third)["a"])
    }

    @Test
    fun aTabletThatDoesNotNumberItsStartsIsCountedCarefully() {
        boot = -1
        val doc = trashed("a")
        days(doc)
        pass(4 * day)
        assertEquals(4, days(doc)["a"])
        // A restart is recognised by the counter that begins again ...
        running = 1_000
        date += 9 * day
        assertEquals(5, days(doc)["a"])
        // ... and when that has passed the old value meanwhile, it says itself how much time that was at least.
        running = 50 * day
        date += 60 * day
        assertEquals(5 + 49, days(doc)["a"])
    }

    @Test
    fun lookingAgainWritesNothing() {
        val doc = trashed("a")
        days(doc)
        val written = file.lastModified()
        file.setLastModified(written - 10_000)
        repeat(5) { pass(60_000); days(doc) }
        assertEquals(written - 10_000, file.lastModified())
        pass(day)
        days(doc)
        assertEquals("but the days are kept", true, file.lastModified() > written - 10_000)
    }
}
