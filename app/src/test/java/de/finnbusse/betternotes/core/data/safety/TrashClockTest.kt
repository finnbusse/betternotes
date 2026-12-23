package de.finnbusse.betternotes.core.data.safety

import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PaperTemplate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** A document is deleted from the trash for the time that has passed, not for what the date says. */
class TrashClockTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val day = TrashClock.DAY_MS
    private val file by lazy { File(folder.root, "clock.json") }

    /** What the tablet says: the date, the time since it was switched on, and the number of that start. */
    private var date = 1_700_000_000_000L
    private var running = 3 * day
    private var boot = 41

    private fun clock() = TrashClock(file, wall = { date }, sinceBoot = { running }, boot = { boot })

    private fun trashed(id: String, at: Long = date) = DocumentEntity(
        id = id, folderId = null, type = DocumentType.NOTEBOOK, title = id, coverColor = 0, createdAt = 1, modifiedAt = 1, lastOpenedAt = null,
        trashedAt = at, defaultTemplate = PaperTemplate.BLANK, defaultSpacing = 0f, defaultWidth = 1f, defaultHeight = 1f,
    )

    /** The process ended in between: only the file is left. */
    private fun days(vararg trash: DocumentEntity): Map<String, Int> = runBlocking { clock().days(trash.toList()) }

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
        file.writeText(file.readText().replaceFirst("a", "b"))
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
        boot = 0
        val doc = trashed("a")
        days(doc)
        pass(4 * day)
        assertEquals(4, days(doc)["a"])
        // A restart is recognised by the counter that begins again ...
        running = 1_000
        date += 9 * day
        assertEquals(5, days(doc)["a"])
        // ... or by a beginning that does not fit, when the counter has passed the old value meanwhile.
        running = 50 * day
        date += 60 * day
        assertEquals(6, days(doc)["a"])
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
