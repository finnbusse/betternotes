package de.finnbusse.betternotes.feature.editor.canvas

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The order of the steps in a document of which two windows show the same pages while lines go from "old" to "new". */
class HistoryTest {
    private val history = History()
    private val step = RoomStep("old", longArrayOf(1L), 0f)

    /** What undo takes back one after the other: the page and how many steps of the engine, or "lines". */
    private fun undone() = generateSequence { history.popUndo() }.map { if (it.room != null) "lines" else "${it.pageId} ${it.steps}" }.toList()

    @Test
    fun whatWasWrittenBeforeTheLinesCameIsUndoneAfterThem() {
        history.push("new", 1)
        step.mark = history.mark()
        history.push("new", 2)
        history.push("old", 3)
        history.push("new", 4)
        step.target = "new"
        history.pushRoom(step)
        history.order(step)
        assertEquals(listOf("new 4", "new 2", "lines", "old 3", "new 1"), undone())
    }

    /** Redo puts the step at the end at once, and then it takes a while until the lines are there. */
    @Test
    fun aRedoneStepIsWhereItsLinesCame() {
        step.target = "new"
        history.pushRoom(step)
        history.push("new", 1)
        history.push("elsewhere", 1)
        step.mark = history.mark()
        history.push("new", 2)
        history.order(step)
        assertEquals(listOf("new 2", "elsewhere 1", "lines", "new 1"), undone())
    }

    @Test
    fun linesThatWereTakenAwayAgainAreNotSeenByUndo() {
        history.push("new", 1)
        step.mark = history.mark()
        history.push("new", 1)
        history.push("elsewhere", 1)
        history.push("new", 2)
        history.cleared(step, "new", over = true)
        assertEquals("the lines came, and went", listOf("new 5", "elsewhere 1", "new 1"), undone())
    }

    @Test
    fun whatWasTakenBackWhileTheLinesWereThereIsNotRedoneWithoutThem() {
        history.push("new", 1)
        history.push("elsewhere", 1)
        step.mark = history.mark()
        history.push("new", 2)
        history.popUndo()
        history.popUndo()
        history.cleared(step, "new", over = false)
        assertEquals("elsewhere", history.popRedo()?.pageId)
        assertFalse(history.canRedo)
        assertTrue(history.canUndo)
    }

    @Test
    fun aStepAfterTheLinesCameIsNotPartOfOneBefore() {
        history.push("new", 1)
        history.extendLast("new", 1)
        history.mark()
        history.extendLast("new", 1)
        history.extendLast("new", 1)
        assertEquals(listOf("new 2", "new 2"), undone())
    }

    /** The engine keeps a hundred steps of every page. A press that takes nothing back would only look broken. */
    @Test
    fun whatTheEngineHasForgottenIsNoStepAnyMore() {
        history.push("elsewhere", 1)
        repeat(98) { history.push("page", 1) }
        history.push("elsewhere", 1)
        history.push("page", 3)
        history.extendLast("page", 2)
        assertEquals(listOf("page 5", "elsewhere 1") + List(95) { "page 1" } + "elsewhere 1", undone())
        // one that is larger than that stays, as far as it can be taken back
        history.push("page", 1)
        history.push("page", 300)
        assertEquals(listOf("page 300"), undone())
    }

    /**
     * A step in the middle that cannot go back, as its lines are in another notebook: what was done there
     * before it cannot be taken back either. What was done since can still be done again.
     */
    @Test
    fun aStepThatCannotGoBackLeavesWhatWasTakenBackSince() {
        history.push("old", 1)
        history.push("elsewhere", 1)
        step.target = "new"
        history.pushRoom(step)
        history.push("old", 2)
        history.push("old", 3)
        repeat(3) { history.popUndo() }
        history.blocked(history.next(undo = false)!!, undone = true)
        assertEquals(listOf("old 2", "old 3"), generateSequence { history.popRedo() }.map { "${it.pageId} ${it.steps}" }.toList())
        assertEquals("what the engine cannot reach any more is no step", listOf("old 3", "old 2", "elsewhere 1"), undone())
    }

    /** The same the other way round: what came after it is out of reach, and what was done before it is not. */
    @Test
    fun aStepThatCannotComeAgainLeavesWhatWasDoneBeforeIt() {
        history.push("old", 1)
        step.target = "new"
        history.pushRoom(step)
        history.push("old", 2)
        history.push("elsewhere", 1)
        repeat(3) { history.popUndo() }
        history.blocked(history.popRedo()!!, undone = false)
        assertEquals(listOf("elsewhere"), generateSequence { history.popRedo() }.map { it.pageId }.toList())
        assertEquals(listOf("elsewhere 1", "old 1"), undone())
    }

    /** The engine keeps a hundred steps of a page, and lines that went away from it were one of them. */
    @Test
    fun linesWentTooLongAgoToComeBack() {
        history.push("old", 1)
        step.target = "new"
        history.pushRoom(step)
        repeat(99) { history.push("old", 1) }
        assertEquals("the first one is out of reach", 100, undone().size)
        repeat(100) { history.popRedo() }
        history.push("old", 1)
        assertEquals("and now the lines", List(100) { "old 1" }, undone())
    }
}
