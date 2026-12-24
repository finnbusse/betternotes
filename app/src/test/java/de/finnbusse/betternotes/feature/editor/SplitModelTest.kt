package de.finnbusse.betternotes.feature.editor

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Which notebook lies in which half, and which of them stays when that changes. */
@RunWith(AndroidJUnit4::class)
class SplitModelTest {
    private val split = SplitViewState()
    private var own = "a"

    /** What lies on the left and on the right, the active one in capitals and a half that asks for a notebook as "?". */
    private fun shown(): String = SplitSide.entries.joinToString(" ") { side ->
        val doc = split.documentOn(side, own)
        when {
            split.choosing == side -> "?" + doc.orEmpty()
            doc == null -> "-"
            side == split.activeSide -> doc.uppercase()
            else -> doc
        }
    }

    private fun put(docId: String, side: SplitSide) {
        own = split.put(docId, side, own)
    }

    private fun tap(docId: String) {
        own = split.show(docId, own)
    }

    private fun pick(docId: String) {
        own = split.pick(docId, own)
    }

    private fun close(side: SplitSide): Boolean {
        own = split.closeSide(side, own) ?: return false
        return true
    }

    @Test
    fun aDroppedNotebookTakesTheHalfItIsDroppedOn() {
        put("b", SplitSide.END)
        assertEquals("a B", shown())
        assertTrue(close(SplitSide.END))
        assertEquals("a", own)

        put("b", SplitSide.START)
        assertEquals("B a", shown())
        assertEquals("the one that was open stays the editor's own", "a", own)
        // on the side of the editor's own one, which is replaced there
        put("c", SplitSide.END)
        assertEquals("b C", shown())
        put("d", SplitSide.START)
        assertEquals("D c", shown())
    }

    @Test
    fun aNotebookThatIsShownAlreadyChangesSides() {
        put("b", SplitSide.END)
        split.settleAt(1f / 3f)
        put("b", SplitSide.START)
        assertEquals("B a", shown())
        assertEquals("the halves keep their sizes", 1f / 3f, split.fraction, 0f)
        put("a", SplitSide.START)
        assertEquals("A b", shown())
        // back where it came from: nothing moves, it is the active one
        put("b", SplitSide.END)
        assertEquals("a B", shown())
        assertEquals("a", own)
    }

    @Test
    fun theOnlyNotebookGoesToOneHalfAndTheOtherOneAsks() {
        put("a", SplitSide.END)
        assertEquals("? A", shown())
        assertTrue(split.isSplit)
        assertFalse(split.isOpen)
        pick("b")
        assertEquals("B a", shown())
        assertEquals("a", own)
    }

    @Test
    fun theChooserOfAHalf() {
        split.choose(SplitSide.END)
        assertEquals("A ?", shown())
        assertFalse("nothing is left without the only notebook", close(SplitSide.START))
        assertEquals("A ?", shown())
        split.stopChoosing()
        assertEquals("A -", shown())
        assertFalse(split.isSplit)

        // also the one that is there already
        split.choose(SplitSide.START)
        pick("a")
        assertEquals("A a", shown())
        assertTrue(split.secondActive)
    }

    @Test
    fun choosingAnotherNotebookForAHalfThatHasOne() {
        split.open("b")
        split.choose(SplitSide.END)
        assertEquals("the other half is worked on meanwhile", "A ?b", shown())
        split.stopChoosing()
        assertEquals("A b", shown())
        split.choose(SplitSide.START)
        assertEquals("?a B", shown())
        pick("c")
        assertEquals("C b", shown())
        assertEquals("c", own)
        split.choose(SplitSide.END)
        assertTrue(close(SplitSide.START))
        assertEquals("the notebook under the chooser is still there", "b", own)
        assertEquals("B -", shown())
    }

    @Test
    fun droppedWhileAHalfAsks() {
        split.open("b")
        split.choose(SplitSide.END)
        // into the half that asks
        put("c", SplitSide.END)
        assertEquals("a C", shown())
        // beside it: there it is another notebook, and the question stays
        split.choose(SplitSide.END)
        put("d", SplitSide.START)
        assertEquals("D ?c", shown())
        // the one under the chooser goes to the other half
        put("c", SplitSide.START)
        assertEquals("C ?d", shown())
        // the one beside the chooser changes sides with it
        put("c", SplitSide.END)
        assertEquals("?d C", shown())
    }

    @Test
    fun aTabThatIsTapped() {
        split.open("b")
        tap("a")
        assertEquals("A b", shown())
        tap("c")
        assertEquals("C b", shown())
        tap("b")
        assertEquals("c B", shown())
        tap("d")
        assertEquals("c D", shown())
        split.choose(SplitSide.START)
        tap("b")
        assertEquals("into the half that asks", "B d", shown())
    }

    @Test
    fun changingPlacesTurnsNothingElse() {
        split.open("b")
        split.settleAt(2f / 3f)
        split.swap()
        assertEquals("B a", shown())
        assertEquals(2f / 3f, split.fraction, 0f)
        assertEquals("a", own)
        split.choose(SplitSide.START)
        split.swap()
        assertEquals("A ?b", shown())
    }

    @Test
    fun closing() {
        split.open("b", SplitSide.START)
        split.settleAt(2f / 3f)
        assertTrue(close(SplitSide.END))
        assertEquals("b", own)
        assertNull(split.secondDocId)
        assertEquals(1, split.promotions)
        assertEquals("the next split begins in the middle", 0.5f, split.fraction, 0f)
        assertEquals("B -", shown())
    }

    private fun restore(saved: Any) = SplitViewState.Saver.restore(saved)!!

    @Test
    fun whatIsSaved() {
        split.open("b", SplitSide.START)
        split.settleAt(2f / 3f)
        split.choose(SplitSide.START)
        val saved = with(SplitViewState.Saver) { SaverScope { true }.save(split) }!!
        val restored = restore(saved)
        assertEquals("b", restored.secondDocId)
        assertEquals(2f / 3f, restored.fraction, 0f)
        assertTrue(restored.secondLeads)
        assertFalse(restored.secondActive)
        assertEquals(SplitSide.START, restored.choosing)
    }

    /** Saved by a version that knew only the document, the divider and the active half. */
    @Test
    fun whatWasSavedWithThreeEntries() {
        val restored = restore(listOf("b", 1f / 3f, true))
        assertEquals("b", restored.secondDocId)
        assertEquals(1f / 3f, restored.fraction, 0f)
        assertTrue(restored.secondActive)
        assertFalse(restored.secondLeads)
        assertNull(restored.choosing)
        assertFalse(restore(listOf("", 0.5f, false)).isSplit)
    }

    @Test
    fun howTwoLieInAWindow() {
        assertEquals("a tablet", Orientation.Horizontal, splitAxis(1280.dp, 800.dp))
        assertEquals("upright", Orientation.Vertical, splitAxis(800.dp, 1280.dp))
        assertEquals(Orientation.Vertical, splitAxis(600.dp, 840.dp))
        assertEquals("a large one upright", Orientation.Vertical, splitAxis(900.dp, 1300.dp))
        assertEquals(Orientation.Horizontal, splitAxis(840.dp, 700.dp))
        assertEquals("wide, and not high enough for two", Orientation.Horizontal, splitAxis(1000.dp, 1000.dp))
        assertNull("a phone", splitAxis(411.dp, 891.dp))
        assertNull("half a tablet", splitAxis(640.dp, 800.dp))
        assertNull(splitAxis(599.dp, 1200.dp))
        assertNull(splitAxis(839.dp, 839.dp))
    }

    // ---------------------------------------------------------------- what stays

    private var scene = SplitScene()

    private fun lay(axis: Orientation? = Orientation.Horizontal): SplitScene {
        scene = scene.next(SplitWish(own, split, axis))
        return scene
    }

    private fun paper(side: SplitSide) = scene.places.first { !it.leaves && it.side == side }.paper

    @Test
    fun theSameSheetsAfterTheyHaveChangedPlaces() {
        split.open("b")
        lay()
        val a = paper(SplitSide.START)
        val b = paper(SplitSide.END)
        split.swap()
        lay()
        assertSame(a, paper(SplitSide.END))
        assertSame(b, paper(SplitSide.START))
    }

    @Test
    fun theNotebookThatStaysKeepsItsSheetWhoeverItBelongsTo() {
        split.open("b")
        lay()
        val b = paper(SplitSide.END)
        assertTrue(close(SplitSide.START))
        lay()
        assertEquals("b", own)
        assertSame(b, scene.active!!.paper)
        assertEquals("the other one is still on its way out", 1, scene.places.count { it.leaves })
        assertFalse(scene.isSplit)
        // and it is the one that stays when another one comes beside it
        put("c", SplitSide.START)
        lay()
        assertSame(b, paper(SplitSide.END))
        assertTrue(scene.isSplit)
    }

    @Test
    fun ofTheSameNotebookTwiceTheRightOneStays() {
        split.open("a")
        lay()
        val left = paper(SplitSide.START)
        val right = paper(SplitSide.END)
        assertNotSame(left, right)
        assertTrue(close(SplitSide.START))
        lay()
        assertSame(right, scene.active!!.paper)
        split.open("a")
        lay()
        val other = paper(SplitSide.END)
        assertTrue(close(SplitSide.END))
        lay()
        assertSame(right, scene.active!!.paper)
        assertNotSame(other, scene.active!!.paper)
    }

    @Test
    fun anotherNotebookLiesOnTheOneBefore() {
        split.open("b")
        lay()
        val a = paper(SplitSide.START)
        val b = paper(SplitSide.END)
        tap("c")
        lay()
        val half = scene.places.first { it.side == SplitSide.END }
        assertEquals(listOf("b", "c"), half.papers.map { it.docId })
        assertEquals("c", half.paper!!.docId)
        assertSame("the other half has nothing to do with it", a, paper(SplitSide.START))
        // back before the new one is all there
        tap("b")
        lay()
        assertSame(b, paper(SplitSide.END))
    }

    @Test
    fun turnedEverythingStaysAndIsInItsPlaceAtOnce() {
        split.open("b")
        lay()
        val papers = scene.papers
        lay(Orientation.Vertical)
        assertTrue(scene.isCut)
        assertEquals(papers, scene.papers)
        assertEquals(2, scene.places.size)
        lay(null)
        assertEquals("only the active one", listOf("b"), scene.papers.map { it.docId })
        assertSame(papers[1], scene.papers.single())
        lay()
        assertEquals(listOf("a", "b"), scene.places.sortedBy { it.side }.map { it.paper!!.docId })
        assertSame(papers[1], paper(SplitSide.END))
    }

    @Test
    fun theChooserLeavesWhatIsUnderIt() {
        split.open("b")
        lay()
        val b = paper(SplitSide.END)
        split.choose(SplitSide.END)
        lay()
        assertSame(b, paper(SplitSide.END))
        assertTrue(scene.places.first { it.side == SplitSide.END }.chooses)
        assertEquals("a", scene.active!!.paper!!.docId)
        split.stopChoosing()
        lay()
        assertSame(b, paper(SplitSide.END))
    }
}
