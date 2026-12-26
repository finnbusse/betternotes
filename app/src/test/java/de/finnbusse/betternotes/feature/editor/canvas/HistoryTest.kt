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
}
