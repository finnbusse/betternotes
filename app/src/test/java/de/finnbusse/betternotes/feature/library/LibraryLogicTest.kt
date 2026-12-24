package de.finnbusse.betternotes.feature.library

import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.data.db.FolderEntity
import de.finnbusse.betternotes.core.data.db.TagEntity
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.LibrarySort
import de.finnbusse.betternotes.core.model.StartSort
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryLogicTest {
    private fun folder(id: String, parent: String? = null, name: String = id) = FolderEntity(id, parent, name, 0, 0, 0)

    private fun doc(
        id: String,
        folder: String? = null,
        type: DocumentType = DocumentType.NOTEBOOK,
        title: String = id,
        modified: Long = 0,
        created: Long = 0,
        trashedAt: Long? = null,
        opened: Long? = null,
        pinned: Boolean = false,
    ) = DocumentEntity(id, folder, type, title, 0, created, modified, opened, favorite = pinned, trashedAt = trashedAt)

    private val folders = listOf(folder("uni", name = "Uni"), folder("math", "uni", "Mathe"), folder("bio", "uni", "Bio"), folder("home", name = "Privat"))
    private val tagExam = TagEntity("t1", "Klausur", 0, 0)
    private val tagIdea = TagEntity("t2", "Idee", 1, 0)
    private val docs = listOf(
        doc("root", title = "Zettel", modified = 5, created = 1),
        doc("a", "uni", title = "Stundenplan", modified = 4, created = 2),
        doc("b", "math", title = "analysis", modified = 3, created = 3),
        doc("c", "math", DocumentType.PDF, "Skript", modified = 2, created = 4),
        doc("d", "bio", DocumentType.WHITEBOARD, "Zelle", modified = 1, created = 5),
        doc("orphan", "gone", title = "Verwaist", modified = 0, created = 6),
    )
    private val data = LibraryData(
        loaded = true,
        folders = folders,
        documents = docs,
        tags = listOf(tagExam, tagIdea),
        documentTags = mapOf("b" to listOf(tagExam), "c" to listOf(tagExam, tagIdea)),
    )

    @Test
    fun treeNestsSortsAndCounts() {
        val tree = LibraryLogic.buildFolderTree(folders, docs)
        assertEquals(listOf("Privat", "Uni"), tree.map { it.folder.name })
        val uni = tree[1]
        assertEquals(listOf("Bio", "Mathe"), uni.children.map { it.folder.name })
        assertEquals(1, uni.documentCount)
        assertEquals(4, uni.totalCount)
        assertEquals(1, uni.children[0].depth)
    }

    @Test
    fun treeKeepsFoldersWithMissingParentReachable() {
        val tree = LibraryLogic.buildFolderTree(listOf(folder("lost", "nowhere")), emptyList())
        assertEquals(listOf("lost"), tree.map { it.folder.id })
    }

    @Test
    fun treeSurvivesCycles() {
        val tree = LibraryLogic.buildFolderTree(listOf(folder("x", "y"), folder("y", "x")), emptyList())
        assertTrue(LibraryLogic.flatten(tree).size <= 2)
    }

    @Test
    fun flattenHonoursExpandedSet() {
        val tree = LibraryLogic.buildFolderTree(folders, docs)
        assertEquals(listOf("home", "uni", "bio", "math"), LibraryLogic.flatten(tree).map { it.folder.id })
        assertEquals(listOf("home", "uni"), LibraryLogic.flatten(tree, emptySet()).map { it.folder.id })
        assertEquals("math", LibraryLogic.findNode(tree, "math")?.folder?.id)
        assertNull(LibraryLogic.findNode(tree, "nope"))
    }

    @Test
    fun pathAndDescendants() {
        val byId = folders.associateBy { it.id }
        assertEquals(listOf("uni", "math"), LibraryLogic.folderPath("math", byId).map { it.id })
        assertTrue(LibraryLogic.folderPath(null, byId).isEmpty())
        assertEquals(setOf("uni", "math", "bio"), LibraryLogic.descendantIds("uni", folders))
    }

    @Test
    fun browsingShowsOnlyDirectChildrenAndOrphansAtRoot() {
        val root = LibraryLogic.visibleDocuments(data, null, DocumentFilter(), LibrarySort.MODIFIED)
        assertEquals(listOf("root", "orphan"), root.map { it.id })
        val math = LibraryLogic.visibleDocuments(data, "math", DocumentFilter(), LibrarySort.MODIFIED)
        assertEquals(listOf("b", "c"), math.map { it.id })
    }

    @Test
    fun pinnedDocumentsComeFirstInTheirFolderWhateverTheOrder() {
        val pinned = data.copy(documents = docs.map { if (it.id == "c") it.copy(favorite = true) else it })
        for (sort in LibrarySort.entries) {
            assertEquals(listOf("c", "b"), LibraryLogic.visibleDocuments(pinned, "math", DocumentFilter(), sort).map { it.id })
        }
        assertEquals("the top level does not change", listOf("root", "orphan"), LibraryLogic.visibleDocuments(pinned, null, DocumentFilter(), LibrarySort.MODIFIED).map { it.id })
    }

    @Test
    fun aFolderShowsTheNewestNotebooksInItAndBelowIt() {
        val papers = LibraryLogic.folderPapers(data.foldersById, docs)
        assertEquals(listOf("a", "b", "c"), papers["uni"]?.map { it.id })
        assertEquals(listOf("b", "c"), papers["math"]?.map { it.id })
        assertNull("nothing in it", papers["home"])
        assertEquals(setOf("uni", "math", "bio"), papers.keys)
    }

    private fun shelves(documents: List<DocumentEntity>, columns: Int, rows: Int = 1, type: DocumentType? = null) =
        LibraryLogic.startShelves(LibraryData(loaded = true, folders = folders, documents = documents), type, StartSort.OPENED, columns, rows)

    @Test
    fun startShowsEveryNotebookOnceAndPinnedOnesFirst() {
        val many = (1..9L).map { doc("n$it", if (it % 3 == 0L) "uni" else null, opened = it, pinned = it == 2L) }
        val start = shelves(many, columns = 4)
        assertEquals(listOf("n2", "n9", "n8", "n7"), start.next.map { it.id })
        assertEquals(listOf("home", "uni"), start.folders.map { it.folder.id })
        // What lies in a folder is found in the folder, not beside it.
        assertEquals(listOf("n5", "n4", "n1"), start.loose.map { it.id })
        assertEquals(listOf("n2", "n9", "n8", "n7", "n6", "n5"), shelves(many, columns = 3, rows = 2).next.map { it.id })
    }

    @Test
    fun manyPinnedNotebooksNeverCrowdOutTheLastOnes() {
        val many = (1..9L).map { doc("n$it", opened = it, pinned = it <= 5) }
        val next = shelves(many, columns = 4).next.map { it.id }
        assertEquals("whole rows: the pinned ones, then the last opened", listOf("n5", "n4", "n3", "n2", "n1", "n9", "n8", "n7"), next)
        assertEquals("only pinned ones", 5, shelves(many.take(5), columns = 4).next.size)
        assertEquals("one place is enough to stay in one row", listOf("n5", "n4", "n3", "n9"), shelves(many.drop(2), columns = 4).next.map { it.id })
    }

    @Test
    fun startFilteredByKindHasOneShelf() {
        val mixed = listOf(doc("p", "uni", DocumentType.PDF), doc("n"), doc("orphan", "gone"))
        val start = shelves(mixed, columns = 1, type = DocumentType.PDF)
        assertEquals(listOf("p"), start.next.map { it.id })
        assertTrue(start.folders.isEmpty() && start.loose.isEmpty())
        assertEquals("a notebook whose folder is gone lies at the top", listOf("orphan"), shelves(mixed, columns = 2).loose.map { it.id })
    }

    @Test
    fun filtersSearchSubFolders() {
        val pdfs = LibraryLogic.visibleDocuments(data, "uni", DocumentFilter(type = DocumentType.PDF), LibrarySort.MODIFIED)
        assertEquals(listOf("c"), pdfs.map { it.id })
        val exam = LibraryLogic.visibleDocuments(data, null, DocumentFilter(tagIds = setOf("t1")), LibrarySort.MODIFIED)
        assertEquals(listOf("b", "c"), exam.map { it.id })
        val both = LibraryLogic.visibleDocuments(data, null, DocumentFilter(tagIds = setOf("t1", "t2")), LibrarySort.MODIFIED)
        assertEquals(listOf("c"), both.map { it.id })
        val none = LibraryLogic.visibleDocuments(data, "home", DocumentFilter(type = DocumentType.PDF), LibrarySort.MODIFIED)
        assertTrue(none.isEmpty())
    }

    @Test
    fun sorting() {
        assertEquals(listOf("root", "a", "b", "c", "d", "orphan"), LibraryLogic.sort(docs, LibrarySort.MODIFIED).map { it.id })
        assertEquals(listOf("orphan", "d", "c", "b", "a", "root"), LibraryLogic.sort(docs, LibrarySort.CREATED).map { it.id })
        assertEquals(
            listOf("analysis", "Skript", "Stundenplan", "Verwaist", "Zelle", "Zettel"),
            LibraryLogic.sort(docs, LibrarySort.TITLE).map { it.title },
        )
    }

    @Test
    fun nextTitleCountsUp() {
        assertEquals("Notizheft", LibraryLogic.nextTitle("Notizheft", emptyList()))
        assertEquals("Notizheft 2", LibraryLogic.nextTitle("Notizheft", listOf("notizheft")))
        assertEquals("Notizheft 3", LibraryLogic.nextTitle("Notizheft", listOf("Notizheft", "Notizheft 2 ", "Notizheft 4")))
    }

    @Test
    fun trashRetention() {
        val day = 24 * 60 * 60 * 1000L
        val now = 100 * day
        val trash = listOf(doc("old", trashedAt = now - 31 * day), doc("new", trashedAt = now - 2 * day))
        assertEquals(listOf("old"), LibraryLogic.expiredTrash(trash, now))
        assertEquals(28, LibraryLogic.trashDaysLeft(now - 2 * day, now))
        assertEquals(0, LibraryLogic.trashDaysLeft(now - 90 * day, now))
        assertEquals(30, LibraryLogic.trashDaysLeft(now, now))
    }

    @Test
    fun dayParts() {
        assertEquals(DayPart.NIGHT, LibraryLogic.dayPart(2))
        assertEquals(DayPart.MORNING, LibraryLogic.dayPart(7))
        assertEquals(DayPart.DAY, LibraryLogic.dayPart(13))
        assertEquals(DayPart.EVENING, LibraryLogic.dayPart(20))
        assertEquals(DayPart.NIGHT, LibraryLogic.dayPart(23))
    }

    @Test
    fun relativeTimes() {
        val zone = ZoneOffset.UTC
        fun at(day: Int, hour: Int, minute: Int = 0) = LocalDateTime.of(2026, 11, day, hour, minute).toInstant(zone).toEpochMilli()
        val now = at(30, 19)
        assertEquals(RelativeTime.JustNow, LibraryLogic.relativeTime(now - 20_000, now, zone))
        assertEquals(RelativeTime.Minutes(5), LibraryLogic.relativeTime(at(30, 18, 55), now, zone))
        assertEquals(RelativeTime.Hours(3), LibraryLogic.relativeTime(at(30, 16), now, zone))
        assertEquals(RelativeTime.Yesterday, LibraryLogic.relativeTime(at(29, 10), now, zone))
        assertEquals(RelativeTime.Days(3), LibraryLogic.relativeTime(at(27, 22), now, zone))
        assertEquals(RelativeTime.Date(at(2, 9), true), LibraryLogic.relativeTime(at(2, 9), now, zone))
        // Late-evening work seen shortly after midnight is still "hours ago", not "yesterday".
        assertEquals(RelativeTime.Hours(2), LibraryLogic.relativeTime(at(29, 23), at(30, 1), zone))
        val lastYear = LocalDateTime.of(2025, 12, 24, 9, 0).toInstant(zone).toEpochMilli()
        assertFalse((LibraryLogic.relativeTime(lastYear, now, zone) as RelativeTime.Date).sameYear)
    }

    /** Whatever the clock and the notebooks say: until [LibraryLogic.nextTimeLabel] every label stays, and then one changes or an hour is full. */
    @Test
    fun theNextLabelIsNeverMissed() {
        val zone = ZoneId.of("Asia/Kolkata")
        val minute = 60_000L
        val day = 24 * 60 * minute
        val random = Random(5)
        val start = LocalDateTime.of(2026, 11, 30, 19, 20).atZone(zone).toInstant().toEpochMilli()
        fun hour(t: Long) = Instant.ofEpochMilli(t).atZone(zone).hour
        repeat(400) {
            val now = start + random.nextLong(400 * day)
            // Some a moment ago, some today, some long ago, and one from a tablet whose clock is ahead.
            val changed = List(random.nextInt(4)) { now - random.nextLong(longArrayOf(2 * minute, day, 40 * day)[random.nextInt(3)]) } + (now + random.nextLong(3 * minute))
            val trashed = List(random.nextInt(3)) { now - random.nextLong(30 * day) }
            fun labels(t: Long) = listOf(hour(t)) + changed.map { LibraryLogic.relativeTime(it, t, zone) } +
                trashed.flatMap { listOf(LibraryLogic.relativeTime(it, t, zone), (t - it) / day, LibraryLogic.trashDaysLeft(it, t)) }
            val next = LibraryLogic.nextTimeLabel(now, changed, trashed, zone)
            assertTrue(next > now)
            val before = labels(now)
            for (t in listOf(next - 1) + List(20) { now + random.nextLong(next - now) }) assertEquals(before, labels(t))
            // Not for nothing either; the one from the future waits in minutes until it is one old.
            assertTrue("$now", before != labels(next) || changed.any { it > next - minute })
        }
    }
}
