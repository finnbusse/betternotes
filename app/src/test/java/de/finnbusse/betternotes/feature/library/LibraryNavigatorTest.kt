package de.finnbusse.betternotes.feature.library

import androidx.compose.runtime.saveable.SaverScope
import de.finnbusse.betternotes.core.data.db.FolderEntity
import de.finnbusse.betternotes.core.model.DocumentType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryNavigatorTest {
    private val folders = listOf(FolderEntity("uni", null, "Uni", 0, 0, 0), FolderEntity("mathe", "uni", "Mathe", 0, 0, 0)).associateBy { it.id }

    private fun LibraryNavigator.backs(): Int {
        var steps = 0
        while (back(folders)) steps++
        return steps
    }

    @Test
    fun aFilterEndsWhereItWasChosen() {
        val nav = LibraryNavigator()
        nav.openTag("klausur")
        assertEquals(setOf("klausur"), nav.filter.tagIds)
        nav.openFolder("mathe")
        assertFalse("in a folder everything of it shows", nav.filter.isActive)
        nav.filter = DocumentFilter(type = DocumentType.PDF)
        nav.openFolder(null)
        assertFalse(nav.filter.isActive)
    }

    /** From another section the list begins at what narrows it; back from a notebook it stands where it was. */
    @Test
    fun aFilterIsShownToWhoComesToIt() {
        val nav = LibraryNavigator()
        nav.openTag("klausur")
        assertTrue("it is new", nav.showsFilter)
        nav.showsFilter = false // the list has done it
        nav.filter = nav.filter.copy(type = DocumentType.PDF)
        assertTrue("narrower than before", nav.showsFilter)
        nav.showsFilter = false
        nav.filter = nav.filter.copy(type = null)
        assertFalse("one chip less", nav.showsFilter)
        val saved = with(LibraryNavigator.Saver) { SaverScope { true }.save(nav) }!!
        val back = LibraryNavigator.Saver.restore(saved)!!
        assertEquals(nav.filter, back.filter)
        assertFalse("back from a notebook", back.showsFilter)
        back.open(LibrarySection.HOME)
        back.open(LibrarySection.NOTES)
        assertTrue("back from Start", back.showsFilter)
        back.openFolder(null)
        assertFalse("everything", back.showsFilter)
    }

    @Test
    fun backTakesTheFilterOffFirst() {
        val nav = LibraryNavigator()
        nav.openTag("klausur")
        assertTrue(nav.back(folders))
        assertEquals(LibrarySection.NOTES, nav.section)
        assertFalse(nav.filter.isActive)
        assertTrue(nav.back(folders))
        assertEquals(LibrarySection.HOME, nav.section)
        assertFalse(nav.back(folders))
    }

    @Test
    fun backClimbsOutOfFoldersAndThenToStart() {
        val nav = LibraryNavigator()
        nav.openFolder("mathe")
        assertTrue(nav.back(folders))
        assertEquals("uni", nav.folderId)
        assertTrue(nav.back(folders))
        assertNull(nav.folderId)
        assertEquals(1, nav.backs())
    }

    @Test
    fun searchTrashAndSettingsLeadBackToWhereOneCameFrom() {
        for (section in listOf(LibrarySection.SEARCH, LibrarySection.TRASH, LibrarySection.SETTINGS)) {
            val nav = LibraryNavigator()
            nav.openFolder("mathe")
            nav.open(section)
            assertEquals(LibrarySection.NOTES, nav.place)
            assertTrue(nav.back(folders))
            assertEquals(LibrarySection.NOTES, nav.section)
            assertEquals("mathe", nav.folderId)
        }
    }

    /** A page takes the place of the menu, and back leads to it; beside the menu a page is no step of its own. */
    @Test
    fun aPageOfTheSettingsIsAStepOnlyWhereItHidesTheMenu() {
        val nav = LibraryNavigator()
        nav.openSettings(SettingsPage.DATA)
        assertEquals(LibrarySection.SETTINGS, nav.section)
        assertTrue(nav.back(folders))
        assertEquals(LibrarySection.SETTINGS, nav.section)
        assertNull(nav.settingsPage)
        nav.openSettings(SettingsPage.DATA)
        nav.settingsSideBySide = true
        assertTrue(nav.back(folders))
        assertEquals(LibrarySection.HOME, nav.section)
        nav.open(LibrarySection.SETTINGS)
        assertNull("opened anew they begin with the menu", nav.settingsPage)
    }

    @Test
    fun thePageOfTheSettingsOutlivesTheApp() {
        val nav = LibraryNavigator()
        nav.openSettings(SettingsPage.PAPER)
        val saved = with(LibraryNavigator.Saver) { SaverScope { true }.save(nav) }!!
        assertEquals(SettingsPage.PAPER, LibraryNavigator.Saver.restore(saved)!!.settingsPage)
        // What a version before wrote there was whether the news were open.
        assertNull(LibraryNavigator.Saver.restore((saved as List<*>).dropLast(1) + true)!!.settingsPage)
    }
}
