package de.finnbusse.betternotes.feature.editor.chrome

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.data.db.FolderEntity
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PagePanelLogicTest {
    private fun doc(id: String, title: String, folder: String? = null, opened: Long? = null, type: DocumentType = DocumentType.NOTEBOOK, trashed: Boolean = false) =
        DocumentEntity(
            id = id,
            folderId = folder,
            type = type,
            title = title,
            coverColor = 0,
            createdAt = 0,
            modifiedAt = 0,
            lastOpenedAt = opened,
            trashedAt = if (trashed) 1L else null,
        )

    private fun folder(id: String, name: String, parent: String? = null) = FolderEntity(id, parent, name, 0, 0, 0)

    private val folders = listOf(folder("school", "Schule"), folder("physics", "Physik", parent = "school"), folder("empty", "Leer"))
    private val documents = listOf(
        doc("current", "Analysis II", opened = 50),
        doc("bio", "Biologie LK", opened = 40),
        doc("board", "Ideen", opened = 60, type = DocumentType.WHITEBOARD),
        doc("mech", "Mechanik", folder = "physics", opened = 30),
        doc("optics", "Optik", folder = "physics"),
        doc("latin", "Latein", folder = "school"),
        doc("old", "Altes Heft", trashed = true, opened = 70),
        doc("diary", "Tagebuch"),
    )

    @Test
    fun rootShowsRecentsThenFoldersAndNotebooks() {
        val entries = notebookPickerEntries(documents, folders, excludeDocId = "current", query = "", folderId = null)
        assertEquals(
            listOf(
                PickerEntry.Section(recent = true),
                PickerEntry.Notebook(documents[1], null, recent = true),
                PickerEntry.Notebook(documents[3], "Physik", recent = true),
                PickerEntry.Section(recent = false),
                PickerEntry.Folder(folders[0], 3),
                PickerEntry.Notebook(documents[1], null),
                PickerEntry.Notebook(documents[7], null),
            ),
            entries,
        )
        // Keys must be unique for the lazy list, also when a notebook is both recent and in the root.
        assertEquals(entries.size, entries.map { it.key }.toSet().size)
    }

    @Test
    fun foldersOpenWithAWayUpAndHideEmptyOnes() {
        val school = notebookPickerEntries(documents, folders, "current", "", "school")
        assertEquals(listOf(PickerEntry.Up(folders[0]), PickerEntry.Folder(folders[1], 2), PickerEntry.Notebook(documents[5], null)), school)
        val physics = notebookPickerEntries(documents, folders, "current", "", "physics")
        assertEquals(listOf("Mechanik", "Optik"), physics.filterIsInstance<PickerEntry.Notebook>().map { it.document.title })
    }

    @Test
    fun searchFindsNotebooksEverywhereButNeverWhiteboardsTrashOrTheSource() {
        val hits = notebookPickerEntries(documents, folders, "current", " i ", null).filterIsInstance<PickerEntry.Notebook>().map { it.document.id }
        assertEquals(listOf("bio", "mech", "optics", "latin"), hits.filter { it != "diary" })
        assertFalse("board" in hits)
        assertFalse("old" in hits)
        assertFalse("current" in notebookPickerEntries(documents, folders, "current", "Analysis", null).map { it.key.substringAfter('-') })
        assertTrue(notebookPickerEntries(documents, folders, "current", "Chemie", null).isEmpty())
    }

    @Test
    fun whatBeginsWithTheSearchComesFirst() {
        val library = listOf(
            doc("german", "Deutsch", opened = 90),
            doc("history", "Geschichte", opened = 80),
            doc("chemistry", "Chemie", opened = 10),
            doc("organic", "Organische Chemie", opened = 20),
            doc("labs", "Praktikum (Chemie)", opened = 30),
            doc("china", "China", opened = 5),
        )
        val hits = notebookPickerEntries(library, emptyList(), "", "ch", null).filterIsInstance<PickerEntry.Notebook>().map { it.document.id }
        assertEquals(listOf("chemistry", "china", "labs", "organic", "german", "history"), hits)
    }

    @Test
    fun withoutRecentsThereAreNoSections() {
        val entries = notebookPickerEntries(documents.map { it.copy(lastOpenedAt = null) }, folders, "current", "", null)
        assertTrue(entries.none { it is PickerEntry.Section })
    }

    @Test
    fun rowsHaveLargeCornersOnlyAtTheEndsOfTheirGroup() {
        val entries = listOf(
            PickerEntry.Section(recent = true),
            PickerEntry.Notebook(doc("a", "A"), null, recent = true),
            PickerEntry.Section(recent = false),
            PickerEntry.Folder(folder("f", "F"), 1),
            PickerEntry.Notebook(doc("b", "B"), null),
            PickerEntry.Notebook(doc("c", "C"), null),
        )
        fun shape(top: Int, bottom: Int) = RoundedCornerShape(top.dp, top.dp, bottom.dp, bottom.dp)
        assertEquals(shape(20, 20), pickerRowShape(entries, 1))
        assertEquals(shape(20, 6), pickerRowShape(entries, 3))
        assertEquals(shape(6, 6), pickerRowShape(entries, 4))
        assertEquals(shape(6, 20), pickerRowShape(entries, 5))
    }

    @Test
    fun selectionActionsBeyondTheSlotsGoBehindMore() {
        val actions = listOf("duplicate", "bookmark", "delete", "export", "paper", "move", "copy")
        assertEquals(actions to emptyList<String>(), splitForSlots(actions, 7))
        assertEquals(actions.take(4) to actions.drop(4), splitForSlots(actions, 5))
        assertEquals(actions.take(2) to actions.drop(2), splitForSlots(actions, 3))
        assertEquals(emptyList<String>() to actions, splitForSlots(actions, 1))
    }

    @Test
    fun currentPageScrollsIntoViewOnlyWhenHidden() {
        assertNull(currentItemScrollTarget(12, 10..15))
        assertEquals(40, currentItemScrollTarget(40, 10..15))
        assertEquals(3, currentItemScrollTarget(3, 10..15))
        assertEquals(499, currentItemScrollTarget(499, null))
        assertNull(currentItemScrollTarget(-1, null))
    }

    @Test
    fun thePicturesAreAsHighAsThePagesOfTheNotebook() {
        val a4 = 595f / 842f
        fun pages(vararg shapes: Pair<Int, Pair<Float, Float>>) = shapes.flatMap { (count, size) ->
            List(count) { PageEntity("p", "d", it, size.first, size.second, PaperTemplate.GRID, PaperColors.WHITE, spacing = 14f, createdAt = 0, modifiedAt = 0) }
        }
        val upright = 595f to 842f
        val slide = 842f to 474f
        assertEquals(a4, pictureShape(emptyList()), 0.001f)
        assertEquals(a4, pictureShape(pages(24 to upright)), 0.001f)
        assertEquals("a few of another shape are fitted in", a4, pictureShape(pages(10 to upright, 30 to slide)), 0.001f)
        assertEquals("slides are not as high as paper", 842f / 474f, pictureShape(pages(12 to slide)), 0.001f)
        assertEquals("a square page", 1f, pictureShape(pages(3 to (700f to 700f))), 0.001f)
        assertEquals("a whiteboard", 4f / 3f, pictureShape(pages(1 to (0f to 0f))), 0.001f)
        // Among many slides one sheet of notes does not make all cards high, and stays large enough to be recognised.
        val mixed = pictureShape(pages(1 to upright, 23 to slide))
        assertEquals(842f / 474f, mixed, 0.02f)
        assertTrue(a4 / mixed >= 0.39f)
    }

    @Test
    fun panelWidthLeavesRoomForThePage() {
        assertEquals(PagePanelDefaults.NarrowWidth, pagePanelWidth(expanded = false, windowWidth = 840.dp))
        assertEquals(288.dp, pagePanelWidth(expanded = true, windowWidth = 640.dp))
        assertTrue(pagePanelWidth(expanded = true, windowWidth = 400.dp) >= PagePanelDefaults.NarrowWidth)
    }

    @Test
    fun panelGrowsWithTheWindow() {
        // Cells between the panel's 12 dp margins, 8 dp apart, as the adaptive grid counts them.
        fun columns(expanded: Boolean, window: Dp): Int {
            val cell = if (expanded) PagePanelDefaults.GridCell else PagePanelDefaults.NarrowCell
            return ((pagePanelWidth(expanded, window) - 24.dp + 8.dp) / (cell + 8.dp)).toInt()
        }
        assertEquals(listOf(1, 2, 2), listOf(840.dp, 1280.dp, 1700.dp).map { columns(expanded = false, it) })
        assertEquals(listOf(2, 3, 4), listOf(840.dp, 1280.dp, 1700.dp).map { columns(expanded = true, it) })
        assertTrue("a fifth of a large screen, not a sliver", pagePanelWidth(false, 1700.dp) > 1700.dp * 0.2f)
        assertTrue(pagePanelWidth(true, 3000.dp) <= PagePanelDefaults.ExpandedMaxWidth)
    }

    @Test
    fun swipeTowardsTheEdgeCloses() {
        assertTrue(swipeCloses(offsetPx = 100f, widthPx = 300f, velocity = 0f))
        assertFalse(swipeCloses(offsetPx = 40f, widthPx = 300f, velocity = 0f))
        assertTrue(swipeCloses(offsetPx = 20f, widthPx = 300f, velocity = 2000f))
        assertFalse(swipeCloses(offsetPx = 0f, widthPx = 300f, velocity = 2000f))
    }
}
