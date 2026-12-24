package de.finnbusse.betternotes.feature.settings

import de.finnbusse.betternotes.feature.settings.backup.RemoteArchive
import de.finnbusse.betternotes.feature.settings.backup.RemoteDocument
import de.finnbusse.betternotes.feature.settings.backup.RemoteIndex
import de.finnbusse.betternotes.feature.settings.backup.ServerMerge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** The rules by which versions of a notebook stay on the server, without a server. */
class ServerMergeTest {
    private val day = 24L * 60 * 60 * 1000
    private val retention = ServerMerge.RETENTION_MS

    private fun version(archive: String, modifiedAt: Long, id: String = "n") =
        RemoteDocument(id = id, title = id, modifiedAt = modifiedAt, fingerprint = archive, size = 1, archive = archive)

    private val RemoteDocument.keptNames get() = kept.map { it.archive }.toSet()

    @Test
    fun anUpdateMovesTheVersionBeforeToPrevious() {
        val second = ServerMerge.notebook(version("a", 1), version("b", 2), base = "a", ownIndex = true, now = 0)
        val third = ServerMerge.notebook(second, version("c", 3), base = "b", ownIndex = true, now = 0)
        assertEquals("c" to "b", third.archive to third.previous)
        assertTrue(third.kept.isEmpty())
    }

    @Test
    fun aConflictKeepsBothAndTheNewerOneIsCurrent() {
        val theirs = version("theirs", 5).copy(previous = "older", previousSize = 1)
        val lost = ServerMerge.notebook(theirs, version("mine", 3), base = "older", ownIndex = false, now = 0)
        assertEquals("theirs", lost.archive)
        assertEquals(setOf("theirs", "older", "mine"), lost.keptNames)
        val won = ServerMerge.notebook(theirs, version("mine", 9), base = "older", ownIndex = false, now = 0)
        assertEquals("mine" to "theirs", won.archive to won.previous)
        assertEquals(setOf("theirs", "older", "mine"), won.keptNames)
    }

    @Test
    fun writingOnAfterALostConflictWinsEvenWhenTheOtherClockWasAhead() {
        // The other tablet's clock is a year ahead.
        val theirs = version("theirs", 365 * day)
        var entry = ServerMerge.notebook(theirs, version("m0", day), base = null, ownIndex = false, now = 0)
        assertEquals("theirs", entry.archive)
        // Nothing written since: it stays as it is, however often this device syncs.
        repeat(3) { entry = ServerMerge.notebook(entry, version("m0", day), base = "m0", ownIndex = true, now = it.toLong()) }
        assertEquals("theirs", entry.archive)
        // The user writes on here: that is the newest state there is.
        var base = "m0"
        for (i in 1..20) {
            entry = ServerMerge.notebook(entry, version("m$i", day + i), base, ownIndex = true, now = i.toLong())
            base = "m$i"
            assertEquals("m$i", entry.archive)
        }
        // And the kept versions do not grow with every sync.
        assertEquals(setOf("theirs", "m0", "m1"), entry.keptNames)
    }

    @Test
    fun keptVersionsLeaveAfterTheRetentionTimeOfTheServer() {
        val mine = version("mine", 9)
        val entry = ServerMerge.notebook(version("theirs", 5), mine, base = null, ownIndex = false, now = null)
        fun later(entry: RemoteDocument, now: Long?) = ServerMerge.notebook(entry, mine, base = "mine", ownIndex = true, now = now)
        // No server time known: nothing leaves, and the time starts when there is one.
        val started = later(later(entry, null), 100 * day)
        assertEquals(setOf("theirs", "mine"), started.keptNames)
        assertEquals(2, later(started, 100 * day + retention - 1).kept.size)
        assertTrue(later(started, 100 * day + retention).kept.isEmpty())
        // A server clock that jumps back does no harm.
        assertEquals(2, later(started, 0).kept.size)
    }

    @Test
    fun whatHoldsADamagedPageIsKeptUntilTheNotebookIsWholeAgain() {
        fun damaged(archive: String, at: Long) = version(archive, at).copy(damaged = listOf("p1.bnp"))
        var entry = ServerMerge.notebook(version("good", 1), damaged("d0", 2), base = "good", ownIndex = true, now = 0)
        for (i in 1..12) entry = ServerMerge.notebook(entry, damaged("d$i", 2L + i), base = "d${i - 1}", ownIndex = true, now = i * 10 * day)
        assertEquals(setOf("good"), entry.keptNames)
        // Started over or restored: from now on the retention time runs.
        entry = ServerMerge.notebook(entry, version("whole", 20), base = "d12", ownIndex = true, now = 121 * day)
        assertEquals(setOf("good"), entry.keptNames)
        entry = ServerMerge.notebook(entry, version("whole", 20), base = "whole", ownIndex = true, now = 121 * day + retention)
        assertTrue(entry.kept.isEmpty())
    }

    @Test
    fun onlyNotebooksThisDeviceHadInExactlyThatVersionCountAsDeleted() {
        val before = listOf(version("a1", 1, "a"), version("b2", 1, "b"), version("c1", 1, "c"), version("d1", 1, "d"), version("e1", 1, "e"))
        val result = ServerMerge.elsewhere(before, local = setOf("d", "e"), base = mapOf("a" to "a1", "b" to "b1"), asked = emptySet(), confirmed = emptySet(), now = 7)
        assertEquals(setOf("a"), result.documents.filter { it.deleted }.map { it.id }.toSet())
        assertEquals(7L, result.documents.first { it.id == "a" }.deletedAt)
        assertEquals(setOf("a", "b", "c"), result.documents.map { it.id }.toSet())
        assertTrue(result.asked.isEmpty())
    }

    @Test
    fun manyMissingNotebooksStayUntouchedUntilTheUserAnswers() {
        val ids = (1..4).map { "n$it" }
        val before = ids.map { version("$it-1", 1, it) } + version("t-1", 1, "t").copy(trashed = true)
        val base = before.associate { it.id to it.archive }
        val asked = ServerMerge.elsewhere(before, setOf("n4"), base, emptySet(), emptySet(), now = 1)
        assertEquals(setOf("n1", "n2", "n3"), asked.asked)
        // It was in the trash: no question about that one.
        assertEquals(setOf("t"), asked.documents.filter { it.deleted }.map { it.id }.toSet())
        // Many new notebooks later they are no longer the majority, but still not answered.
        val more = asked.documents + (1..20).map { version("x$it-1", 1, "x$it") }
        val still = ServerMerge.elsewhere(more, (1..20).map { "x$it" }.toSet() + "n4", base, asked.asked, emptySet(), now = 2)
        assertEquals(setOf("n1", "n2", "n3"), still.asked)
        val confirmed = ServerMerge.elsewhere(more, setOf("n4"), base, emptySet(), asked.asked, now = 3)
        assertTrue(confirmed.asked.isEmpty())
        assertTrue(confirmed.documents.filter { it.id in asked.asked }.all { it.deleted })
    }

    @Test
    fun missingNotebooksAreMeasuredByWhatThisDeviceHad() {
        // Five of this device, eight of another one; the database was lost.
        val before = (1..5).map { version("a$it-1", 1, "a$it") } + (1..8).map { version("b$it-1", 1, "b$it") }
        val base = (1..5).associate { "a$it" to "a$it-1" }
        fun asked(local: Set<String>, confirmed: Set<String> = emptySet()) = ServerMerge.elsewhere(before, local, base, emptySet(), confirmed, now = 1).asked
        assertEquals(base.keys, asked(setOf("new")))
        assertEquals(setOf("a1", "a2", "a3"), asked(setOf("a4", "a5")))
        assertTrue(asked(setOf("a3", "a4", "a5")).isEmpty())
        assertTrue(asked(setOf("new"), confirmed = base.keys).isEmpty())
        // The only notebook this device had.
        assertEquals(setOf("n"), ServerMerge.elsewhere(before + version("n1", 1), setOf("new"), mapOf("n" to "n1"), emptySet(), emptySet(), now = 1).asked)
    }

    @Test
    fun onlyWritingMakesAnOlderCopyTheCurrentOne() {
        val theirs = version("theirs", 9)
        var entry = ServerMerge.notebook(theirs, version("m0", 3), base = "older", ownIndex = false, now = 0)
        // A favourite, a tag, another folder: new archives, but nobody wrote anything.
        for (i in 1..4) entry = ServerMerge.notebook(entry, version("m$i", 3), base = "m${i - 1}", ownIndex = true, now = i.toLong())
        assertEquals("theirs", entry.archive)
        assertTrue("m4" in entry.keptNames)
        assertEquals("m5", ServerMerge.notebook(entry, version("m5", 4), base = "m4", ownIndex = true, now = 5).archive)
    }

    @Test
    fun aClockThatJumpsStartsEveryRetentionTimeAnew() {
        val kept = version("a", 1).copy(kept = listOf(version("old", 0).current.copy(keptSince = 5 * day)))
        val gone = version("g", 1, "g").copy(deleted = true, deletedAt = 5 * day)
        val index = RemoteIndex(createdAt = 100 * day, serverTime = 5 * day, documents = listOf(kept, gone))
        // The server's clock was right again 400 days later, two days passed.
        val jumped = ServerMerge.onClock(index, now = 405 * day, deviceNow = 102 * day)
        assertEquals(405 * day, jumped.serverTime)
        assertEquals(405 * day, jumped.documents[0].kept.single().keptSince)
        assertEquals(405 * day, jumped.documents[1].deletedAt)
        // Both went on by 40 days: the times stay, also when the server tells none.
        assertEquals(index.copy(serverTime = 45 * day), ServerMerge.onClock(index, now = 45 * day, deviceNow = 140 * day))
        assertEquals(index.copy(serverTime = 45 * day), ServerMerge.onClock(index, now = null, deviceNow = 140 * day))
        // An index of an older app version does not say when it was written.
        assertEquals(45 * day, ServerMerge.onClock(index.copy(serverTime = null), now = 45 * day, deviceNow = 140 * day).documents[1].deletedAt)
    }

    @Test
    fun aDeletedNotebookLeavesWithItsKeptVersions() {
        val kept = ServerMerge.notebook(version("theirs", 5), version("mine", 9), base = null, ownIndex = false, now = 20 * day)
        val other = version("o1", 1, "o")
        fun later(entry: RemoteDocument, now: Long) =
            ServerMerge.elsewhere(listOf(entry, other), setOf("o"), mapOf("n" to "mine", "o" to "o1"), emptySet(), emptySet(), now).documents.singleOrNull()
        val deleted = later(kept, 21 * day)!!
        assertTrue(deleted.deleted)
        assertEquals(2, later(deleted, 49 * day)!!.kept.size)
        assertNull(later(later(deleted, 50 * day)!!, 51 * day))
    }

    @Test
    fun archivesWithoutAnIndexEntryAreAllKept() {
        val found = listOf(version("a1", 1, "a"), version("a3", 3, "a"), version("a2", 2, "a"), version("b1", 1, "b"), version("c1", 4, "c").copy(trashed = true))
        val index = RemoteIndex(documents = listOf(version("b2", 2, "b")), library = RemoteArchive("l2", "l2", 1))
        val adopted = ServerMerge.adopt(index, found, listOf(RemoteArchive("l1", "l1", 1)), now = 5)
        val byId = adopted.documents.associateBy { it.id }
        assertEquals("a3" to setOf("a1", "a2"), byId.getValue("a").let { it.archive to it.keptNames })
        assertEquals("b2" to setOf("b1"), byId.getValue("b").let { it.archive to it.keptNames })
        assertTrue(byId.getValue("c").let { it.deleted && it.deletedAt == 5L && !it.trashed })
        assertEquals("l2" to listOf("l1"), adopted.library.let { it.archive to it.kept.map { v -> v.archive } })
        // Taken out of the trash again: the same time, but uploaded later.
        val back = ServerMerge.adopt(RemoteIndex(), listOf(version("d2", 1, "d"), version("d1", 1, "d").copy(trashed = true)), emptyList(), now = 5)
        assertEquals("d2" to false, back.documents.single().let { it.archive to it.deleted })
        assertEquals("l3", ServerMerge.adopt(RemoteIndex(), found, listOf(RemoteArchive("l3", "l3", 1)), now = 5).library.archive)
        assertEquals(setOf("a1", "a2", "a3", "b1", "b2", "c1", "l1", "l2"), adopted.archives)
        // Written after the version the index names: the newest one there is, whoever deleted the notebook.
        val known = version("e1", 1, "e").copy(previous = "e0", previousSize = 1, deleted = true, deletedAt = 1)
        val newer = ServerMerge.adopt(RemoteIndex(documents = listOf(known)), listOf(version("e3", 3, "e"), version("e2", 2, "e")), emptyList(), now = 5).documents.single()
        assertEquals("e3" to "e1", newer.archive to newer.previous)
        assertFalse(newer.deleted)
        assertEquals(setOf("e0", "e1", "e2"), newer.keptNames)
    }

    @Test
    fun anotherDevicesLibraryPartIsKept() {
        val merged = ServerMerge.library(RemoteArchive("theirs", "t", 1, previous = "older"), RemoteArchive("mine", "m", 1), base = null, now = 0)
        assertEquals("mine" to "theirs", merged.archive to merged.previous)
        assertEquals(setOf("theirs", "older"), merged.kept.map { it.archive }.toSet())
        val next = ServerMerge.library(merged, RemoteArchive("mine2", "m2", 1), base = "mine", now = retention - 1)
        assertEquals("mine" to 2, next.previous to next.kept.size)
        assertTrue(ServerMerge.library(next, RemoteArchive("mine2", "m2", 1), base = "mine2", now = retention).kept.isEmpty())
    }

    /**
     * Two tablets write, delete, restore old states and take turns on one folder. Whatever they
     * do: a version one of them wrote is never gone while it is what a device last held of the
     * notebook, unless that device replaced it itself or 30 days passed.
     */
    @Test
    fun noVersionIsReplacedWithoutATrace() {
        repeat(300) { seed ->
            val random = Random(seed)
            class Tablet(val name: String) {
                var local: RemoteDocument? = null
                var base: String? = null
                var wroteLast = false
            }
            val tablets = listOf(Tablet("x"), Tablet("y"))
            var entry: RemoteDocument? = null
            var now = 0L
            var counter = 0
            // Versions that must be restorable until the given server time.
            val owed = HashMap<String, Long>()
            repeat(60) {
                val tablet = tablets.random(random)
                now += random.nextLong(0, 6 * day)
                when (random.nextInt(5)) {
                    // Clocks of the tablets are off by up to 40 days.
                    0, 1 -> tablet.local = version("${tablet.name}${counter++}", now + random.nextLong(-40, 40) * day)
                    2 -> entry?.takeIf { !it.deleted }?.let { // restored from the server
                        tablet.local = version(it.archive, it.modifiedAt)
                        tablet.base = it.archive
                    }
                    else -> Unit
                }
                val mine = tablet.local ?: return@repeat
                val before = entry
                val after = ServerMerge.notebook(before, mine, tablet.base, tablet.wroteLast, now)
                if (before != null && before.archive != mine.archive && before.archive != tablet.base) {
                    owed[before.archive] = now + retention
                    owed[mine.archive] = now + retention
                }
                val there = after.versions.map { it.archive }.toSet()
                assertTrue("seed $seed: this device's state is on the server", mine.archive in there)
                val missing = owed.filterValues { it > now }.keys - there
                assertTrue("seed $seed: lost $missing", missing.isEmpty())
                assertFalse("seed $seed: deleted", after.deleted)
                assertTrue("seed $seed: nothing out of nowhere", (there - (before?.versions.orEmpty().map { it.archive }.toSet() + mine.archive)).isEmpty())
                entry = after
                tablets.forEach { it.wroteLast = it === tablet }
                tablet.base = mine.archive
            }
        }
    }
}
