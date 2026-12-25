package de.finnbusse.betternotes.feature.editor

import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.editor.chrome.likelyBeside
import de.finnbusse.betternotes.testing.Devices
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A half that asks for its notebook: in its own place, while one goes on writing in the other one. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-${Devices.TABLET}")
internal class SplitChooserE2ETest : SplitTouchBase() {
    private lateinit var c: DocumentEntity

    /** One notebook with a chooser beside it; two more are tabs, "Chemie" only lies in the library. */
    private fun ask() {
        open(SplitViewState()) { c = notebook("Chemie", PaperTemplate.DOTTED) }
        act { choose(SplitSide.END) }
        rest()
        awaitNode(hasText("Was kommt dazu?"))
        assertEquals("no dialog", 0, compose.onAllNodes(isDialog()).fetchSemanticsNodes().size)
    }

    private fun shown() = canvases().map { it.controller.docId }
    private fun isThere(text: String) = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
    private fun stepBack() {
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        rest()
    }

    @Test
    fun oneWritesOnBesideTheQuestion() {
        ask()
        val first = of(a.id)!!
        assertEquals(634, first.width)
        write(first, line(200f)) { frame() }
        waitUntil(message = "written") { frame(); count(first) == 1 }
        assertEquals("the question stays", SplitSide.END, split.choosing)
        awaitNode(onShelf("Vokabeln")).performClick()
        rest()
        assertEquals(listOf(a.id, b.id), shown())
        assertSame(first, of(a.id))
        assertTrue(split.secondActive)
        assertFalse(isThere("Was kommt dazu?"))
    }

    /** What is chosen fades in where the question was: at no time there is neither. */
    @Test
    fun theNotebookComesWhereTheQuestionWas() {
        ask()
        awaitNode(onShelf("Vokabeln")).performClick()
        var both = 0
        repeat(12) {
            frame()
            val place = split.run { this@SplitChooserE2ETest.of(b.id) }
            if (isThere("Was kommt dazu?") && place != null) both++
            assertTrue("frame $it", isThere("Was kommt dazu?") || place != null)
        }
        assertTrue("one fades over the other", both > 0)
    }

    @Test
    fun theWholeLibraryIsOneStepAway() {
        ask()
        awaitNode(hasText("Alle Hefte")).performClick()
        rest()
        assertFalse(isThere("Was kommt dazu?"))
        awaitNode(hasSetTextAction()).performTextInput("Chem")
        rest()
        awaitNode(hasText("Chemie") and hasSetTextAction().not()).performClick()
        rest()
        assertEquals(listOf(a.id, c.id), shown())
        assertTrue("it is a tab from now on", runBlocking { app.library.observeTabs().first().any { it.docId == c.id } })
    }

    /** Back goes the way one has come: out of the library, out of the question, and only then out of the editor. */
    @Test
    fun backGoesStepByStep() {
        ask()
        awaitNode(hasText("Alle Hefte")).performClick()
        rest()
        stepBack()
        assertTrue(isThere("Was kommt dazu?"))
        stepBack()
        assertFalse(split.isSplit)
        assertEquals(1280, canvases().single().width)
        assertFalse("the editor is still there", compose.activity.isFinishing)
    }

    @Test
    fun theCrossEndsIt() {
        ask()
        compose.onNode(hasContentDescription("Schließen")).performClick()
        rest()
        assertNull(split.choosing)
        assertEquals(listOf(a.id), shown())
        assertEquals(1280, canvases().single().width)
    }

    /** The only notebook is closed while the other half asks: the next tab takes its place, and the question stays. */
    @Test
    fun theCrossOfTheTabBesideTheQuestion() {
        ask()
        compose.onNode(hasContentDescription("Tab schließen")).performClick()
        rest()
        assertEquals(listOf(b.id), runBlocking { app.library.observeTabs().first().map { it.docId } })
        assertEquals(listOf(b.id), shown())
        assertEquals("where the other one was", 0f, placeOf(of(b.id)!!).left, 0f)
        assertEquals(SplitSide.END, split.choosing)
        assertTrue(isThere("Was kommt dazu?"))
    }

    /** Asked for another one, a half keeps its notebook until there is one. */
    @Test
    fun whatWasThereComesBack() {
        open(SplitViewState())
        act { open(b.id) }
        rest()
        val second = of(b.id)!!
        act { choose(SplitSide.END) }
        rest()
        assertTrue("it is asked for another one", isThere("Welches Heft stattdessen?"))
        assertEquals("its own notebook is not offered", 0, compose.onAllNodes(onShelf("Vokabeln")).fetchSemanticsNodes().size)
        compose.onNode(hasContentDescription("Schließen")).performClick()
        rest()
        assertSame(second, of(b.id))
        assertEquals(listOf(a.id, b.id), shown())
    }

    /** A tab that is tapped while a half asks is an answer. */
    @Test
    fun aTabAnswers() {
        ask()
        tab("Vokabeln").performClick()
        rest()
        assertNull(split.choosing)
        assertEquals(listOf(a.id, b.id), shown())
    }

    /** First what is open, then what was open last; the notebook beside it only when there is no other. */
    @Test
    fun whatIsLikely() {
        open(SplitViewState()) { c = notebook("Chemie", PaperTemplate.DOTTED) }
        val documents = runBlocking { app.library.observeDocuments().first() }
        val tabs = runBlocking { app.library.observeTabs().first() }
        assertEquals(listOf(b.id, c.id), likelyBeside(documents, tabs, beside = a.id).map { it.id })
        assertEquals(listOf(a.id, c.id), likelyBeside(documents, tabs, beside = b.id).map { it.id })
        assertEquals(listOf(c.id), likelyBeside(documents, tabs, beside = a.id, covered = b.id).map { it.id })
        assertEquals("beside itself", listOf(a.id), likelyBeside(documents.filter { it.id == a.id }, tabs, beside = a.id).map { it.id })
    }
}
