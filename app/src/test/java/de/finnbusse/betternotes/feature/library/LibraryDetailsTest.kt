package de.finnbusse.betternotes.feature.library

import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.model.DocumentType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The small things of the library that can be measured: where something stands, and what a tap does not do. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1707dp-h971dp-land-hdpi")
class LibraryDetailsTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val stage = LibraryStage(compose)

    private val density get() = compose.activity.resources.displayMetrics.density

    /** px in dp, to a tenth. */
    private val Float.dp get() = Math.round(this / density * 10) / 10f

    private fun choose() = with(stage) {
        button("Sortieren und mehr").performClick()
        settle(6)
        last("Auswählen").performClick()
        settle(6)
    }

    @Test
    fun aFolderDoesNotEndTheChoice() = with(stage) {
        show()
        choose()
        last("Biologie LK").performClick()
        settle(6)
        val privat = at("Privat")!!.center
        tap(privat)
        settle()
        assertNull("no folder is opened", nav.folderId)
        assertTrue("the notebook is still chosen", has("1 ausgewählt"))
        // What is held over it goes in all the same.
        hold(at("Biologie LK")!!.center + Offset(0f, -60f * density))
        drag(privat - at("Biologie LK")!!.center + Offset(0f, 20f * density))
        settle(4)
        release()
        settle(20)
        assertEquals(ids.privat, document("Biologie LK").folderId)
        button("Auswahl beenden").takeIf { says("Auswahl beenden") > 0 }?.performClick()
        settle()
        last("Privat").performClick()
        settle()
        assertEquals(ids.privat, nav.folderId)
    }

    @Test
    fun theTilesOfAMenuHaveRoomForTheirWords() = with(stage) {
        show()
        openMenuOf("Biologie LK")
        val row = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Role)).fetchSemanticsNodes().filter { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == "Verschieben" }
        }
        assertEquals(93.3f, row.single().boundsInRoot.width.dp, 0.4f)
    }

    /** What is scrolled away goes under an edge that stands 8dp below the header, not right at its buttons. */
    @Test
    fun eightDpStayFreeUnderAHeader() = with(stage) {
        show()
        fun list() = compose.onAllNodes(hasScrollToNodeAction()).fetchSemanticsNodes().maxBy { it.boundsInRoot.width }.boundsInRoot
        assertEquals("the notes", 8f, (list().top - button("Suche").fetchSemanticsNode().boundsInRoot.bottom).dp, 0.7f)
        val edge = list().top
        first("Papierkorb").performClick()
        settle(20)
        assertEquals("the bin", edge, list().top, 1f)
        first("Einstellungen").performClick()
        settle(20)
        val page = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).fetchSemanticsNodes().maxBy { it.boundsInRoot.width }
        assertEquals("the settings", edge, page.boundsInRoot.top, 1f)
    }

    /** Search and the options have one place in Start and in the notes, and what is scrolled goes under the same edge. */
    @Test
    fun theButtonsOfStartStayWhileItsGreetingGoes() = with(stage) {
        show(LibraryNavigator(LibrarySection.HOME)) {
            repeat(8) { library.createFolder("Fach $it", null, it) }
            repeat(12) { library.createDocument(DocumentType.NOTEBOOK, "Heft $it") }
        }
        val names = listOf("Suche", "Sortieren und mehr")
        fun buttons() = names.map { button(it).fetchSemanticsNode().boundsInRoot }
        fun list() = compose.onAllNodes(hasScrollToNodeAction()).fetchSemanticsNodes().maxBy { it.boundsInRoot.width }.boundsInRoot
        fun greeting() = compose.onAllNodes(hasText("Guten", substring = true)).fetchSemanticsNodes(false).firstOrNull { it.layoutInfo.isPlaced }
        val (buttons, edge) = buttons() to list().top
        val words = greeting()!!
        val top = words.positionInRoot.y
        val under = at("Importieren")!!.bottom
        assertEquals("the greeting stands in their line", buttons[0].center.y, words.boundsInRoot.center.y, 6 * density)
        pull(-40f * density)
        settle()
        val way = under - at("Importieren")!!.bottom
        assertTrue("a part of it is scrolled: $way", way > 10 * density)
        assertEquals("the greeting goes with the list", top - way, greeting()!!.positionInRoot.y, 1f)
        repeat(3) {
            pull(-400f * density)
            settle()
        }
        assertNull("and is gone with it", greeting())
        assertEquals("the buttons stay", buttons, buttons())
        assertEquals("8dp stay free under them", 8f, (list().top - buttons[0].bottom).dp, 0.7f)
        assertEquals(edge, list().top)
        button("Sortieren und mehr").performClick()
        settle(6)
        assertTrue("they still do what they do", has("Zuletzt geöffnet"))
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        nav.open(LibrarySection.NOTES)
        settle(20)
        assertEquals("as in the notes", buttons, buttons())
        assertEquals(edge, list().top)
    }

    /** With large type the greeting may take more lines than the header has: the list makes room for them. */
    @Test
    @Config(qualifiers = "de-w800dp-h1280dp-port-mdpi")
    fun aLongGreetingLiesOverNothing() = with(stage) {
        RuntimeEnvironment.setFontScale(2f)
        show(LibraryNavigator(LibrarySection.HOME)) { settings.update { it.copy(displayName = "Maximiliane von Hohenlohe") } }
        val words = compose.onAllNodes(hasText("Guten", substring = true)).fetchSemanticsNodes().first().boundsInRoot
        val create = at("Whiteboard")!!
        assertTrue("$words over $create", words.height.dp > 100 && words.bottom < create.top)
        compose.runOnUiThread { runBlocking { app.settings.update { it.copy(displayName = "") } } }
    }

    @Test
    @Config(qualifiers = "+h1400dp")
    fun foldersAndTagsStandInOneOrder() = with(stage) {
        show {
            for (name in listOf("Kapitel 10", "Kapitel 2", "Übungen", "Zettel")) {
                library.createFolder(name, null, 0)
                library.createTag(name, 0)
            }
        }
        val names = listOf("Kapitel 2", "Kapitel 10", "Übungen", "Zettel")
        fun places(name: String) = compose.onAllNodesWithText(name).fetchSemanticsNodes(false).map { it.boundsInRoot }.filter { !it.isEmpty }
        for ((what, column) in listOf("folders" to 0, "tags" to 1)) {
            val tops = names.map { name -> places(name).filter { it.right.dp < 260f }.sortedBy { it.top }[column].top }
            assertEquals("the $what of the column", tops.sorted(), tops)
        }
        // The tags stand behind "Filtern", not over the list any more.
        button("Sortieren und mehr").performClick()
        settle(6)
        last("Filtern").performClick()
        settle(6)
        val filter = names.map { name -> compose.onNode(hasText(name) and hasAnyAncestor(isPopup())).fetchSemanticsNode().boundsInRoot.top }
        assertEquals("the tags to filter by", filter.sorted(), filter)
        last("Zettel").performClick()
        settle(6)
        nav.filter = DocumentFilter()
        settle()
        openMenuOf("Biologie LK")
        last("Verschieben").performClick()
        settle(20)
        val offered = names.map { name -> compose.onAllNodes(hasText(name) and hasAnyAncestor(isDialog())).onFirst().fetchSemanticsNode().boundsInRoot.top }
        assertEquals("the folders to move to", offered.sorted(), offered)
    }

    @Test
    fun anUnfoldedFolderStaysSoWhenTheColumnIsClosedInBetween() = with(stage) {
        show()
        fun column(name: String) = compose.onAllNodesWithText(name).fetchSemanticsNodes(false).any { it.boundsInRoot.right.dp in 1f..260f }
        assertFalse(column("Experimentalphysik"))
        button("Unterordner anzeigen").performClick()
        settle()
        assertTrue(column("Experimentalphysik"))
        button("Seitenleiste einklappen").performClick()
        settle(20)
        assertFalse(column("Experimentalphysik"))
        button("Seitenleiste ausklappen").performClick()
        settle(20)
        assertTrue(column("Experimentalphysik"))
    }

    /** The places the sheet marks as those where the notebooks are. */
    private fun marked() = compose.onAllNodes(isSelected() and hasAnyAncestor(isDialog())).fetchSemanticsNodes(false)
        .map { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString { it.text } }

    @Test
    fun theSheetForMovingMarksWhereAllOfThemAre() = with(stage) {
        show(LibraryNavigator(LibrarySection.NOTES).apply { filter = DocumentFilter(type = DocumentType.NOTEBOOK) })
        choose()
        last("Biologie LK").performClick()
        last("Einkaufsliste").performClick()
        settle(6)
        button("Verschieben").performClick()
        settle(20)
        assertEquals(listOf("Notizen"), marked())
        compose.activity.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        settle(20)
    }

    @Test
    fun aNewFolderIsMadeWhereTheNotebookIs() = with(stage) {
        show(LibraryNavigator(LibrarySection.NOTES))
        runBlocking { app.library.moveDocuments(listOf(document("Biologie LK").id), ids.privat) }
        nav.openFolder(ids.privat)
        settle(20)
        openMenuOf("Biologie LK")
        last("Verschieben").performClick()
        settle(20)
        assertEquals(listOf("Privat"), marked())
        last("Neuer Ordner").performClick()
        settle()
        compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput("Genetik")
        settle()
        last("Erstellen und verschieben").performClick()
        settle(20)
        val folder = runBlocking { app.library.getFolder(document("Biologie LK").folderId!!)!! }
        assertEquals("Genetik" to ids.privat, folder.name to folder.parentId)
    }

    @Test
    fun notebooksFromSeveralPlacesHaveNoPlaceMarked() = with(stage) {
        show { library.moveDocuments(listOf(library.observeDocuments().first().first { it.title == "Rezepte" }.id), null) }
        nav.filter = DocumentFilter(type = DocumentType.PDF)
        settle(20)
        assertTrue("the filter shows notebooks of every folder", has("Mietvertrag") && has("Skript Experimentalphysik"))
        choose()
        last("Mietvertrag").performClick()
        last("Skript Experimentalphysik").performClick()
        settle(6)
        button("Verschieben").performClick()
        settle(20)
        assertEquals(emptyList<String>(), marked())
    }

    @Test
    fun aQuestionNamesTheThingAndOnlySaysWhatHappens() = with(stage) {
        show()
        fun ask(folder: String) {
            openMenuOf(folder)
            last("Löschen").performClick()
            settle(20)
            assertTrue(has("„$folder“ löschen?"))
        }
        ask("Reisen")
        assertFalse(has("Auch die Unterordner werden gelöscht."))
        assertFalse(has("Die Hefte darin kommen in den Papierkorb."))
        last("Abbrechen").performClick()
        settle(20)
        ask("Privat")
        assertTrue(has("Die Hefte darin kommen in den Papierkorb."))
        last("Abbrechen").performClick()
        settle(20)
        ask("Uni")
        assertTrue(has("Auch die Unterordner werden gelöscht. Die Hefte darin kommen in den Papierkorb."))
        last("Abbrechen").performClick()
        settle(20)
        first("Papierkorb").performClick()
        settle(20)
        last("Scan 12").performClick()
        settle()
        last("Endgültig löschen").performClick()
        settle(20)
        assertTrue(has("„Scan 12“ endgültig löschen?"))
        last("Abbrechen").performClick()
        settle(20)
        button("Wiederherstellen").performClick()
        settle(20)
        assertTrue(has("„Scan 12“ wiederhergestellt") || has("„Alte Mitschrift“ wiederhergestellt"))
    }

    @Test
    fun aTagCannotTakeTheNameOfAnother(): Unit = with(stage) {
        show()
        button("Tags verwalten").performClick()
        settle(20)
        last("Klausur").performClick()
        settle(20)
        val save = compose.onNode(hasText("Speichern") and hasClickAction())
        save.assertIsEnabled()
        compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()) and hasText("Klausur")).performTextReplacement("wichtig ")
        settle(20)
        assertTrue(has("Diesen Tag gibt es schon."))
        save.assertIsNotEnabled()
        compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()) and hasText("wichtig ")).performTextReplacement("Wichtiger")
        settle(20)
        assertFalse(has("Diesen Tag gibt es schon."))
        save.assertIsEnabled()
    }

    @Test
    fun aTagNoNotebookHasIsNotAFilterThatIsTooNarrow() = with(stage) {
        show { library.createTag("Referat", 2) }
        val unused = runBlocking { app.library.observeTags().first().first { it.name == "Referat" }.id }
        nav.filter = DocumentFilter(tagIds = setOf(unused))
        settle(20)
        assertTrue(has("Kein Heft hat diesen Tag."))
        nav.filter = DocumentFilter(DocumentType.PDF, setOf(unused))
        settle(20)
        assertTrue(has("Kein Heft passt zu diesen Filtern."))
    }

    /** A sheet that has no room for all of it ends below the status bar, and scrolls. */
    @Test
    @Config(qualifiers = "de-w960dp-h600dp-land-hdpi")
    fun aHighSheetKeepsItsHandleInSight() = with(stage) {
        show()
        last("Notizen").performClick()
        settle()
        button("Neu erstellen").performClick()
        settle()
        last("Heft").performClick()
        settle(30)
        // The handle takes 48dp above the title.
        assertEquals(56f, at("Neues Heft")!!.top.dp, 1f)
        assertTrue(has("Erstellen"))
    }

    /** The rows below a tag that is deleted close up; nothing jumps. */
    @Test
    fun aRowThatGoesClosesItsGap() = with(stage) {
        show()
        button("Tags verwalten").performClick()
        settle(20)
        fun row(name: String) = compose.onAllNodes(hasText(name) and hasAnyAncestor(isDialog()), useUnmergedTree = true).fetchSemanticsNodes(false).minByOrNull { it.boundsInRoot.top }?.boundsInRoot
        val group = row("Idee")!!.top
        val step = row("Klausur")!!.top - group
        val last = row("Wichtig")!!.top
        last("Klausur").performClick()
        settle(20)
        last("Tag löschen").performClick()
        settle(20)
        last("Löschen").performClick()
        // Seen from the first row of the group: the sheet itself becomes lower as well.
        val tops = ArrayList<Float>()
        repeat(60) {
            frame()
            tops += row("Wichtig")!!.top - row("Idee")!!.top
        }
        settle()
        assertEquals(last - group - step, row("Wichtig")!!.top - row("Idee")!!.top, 1f)
        assertTrue("it is on its way for a while: $tops", tops.distinct().count { it < last - group - 1f && it > last - group - step + 1f } >= 4)
        assertTrue("and never the wrong way: $tops", tops.zipWithNext().all { (a, b) -> b <= a + 1f })
    }
}
