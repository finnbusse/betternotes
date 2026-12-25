package de.finnbusse.betternotes.feature.editor.graph

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ErrandsTest {
    /** Runs what it was given only when it is told to. */
    private class Later : Executor {
        val tasks = ArrayDeque<Runnable>()
        override fun execute(r: Runnable) {
            tasks += r
        }

        fun runAll() {
            while (true) (tasks.removeFirstOrNull() ?: return).run()
        }
    }

    private val background = Later()
    private val main = Later()
    private val errands = Errands(background, main)
    private val said = ArrayList<String>()

    private fun errand(name: String) = errands.run({ said += "$name works"; name }) { said += "$it answers" }

    @Test
    fun answersComeInTheOrderOfTheWork() {
        errand("a")
        errand("b")
        background.runAll()
        assertEquals(listOf("a works", "b works"), said)
        assertFalse(errands.isDone)
        main.runAll()
        assertEquals(listOf("a works", "b works", "a answers", "b answers"), said)
        assertTrue(errands.isDone)
    }

    @Test
    fun whoeverSettlesDoesWhatNobodyHasBegunAndNothingTwice() {
        errand("a")
        errand("b")
        errands.settle()
        assertEquals(listOf("a works", "a answers", "b works", "b answers"), said)
        background.runAll()
        main.runAll()
        assertEquals(4, said.size)
    }

    @Test
    fun whoeverSettlesWaitsForWorkThatIsUnderWay() {
        val pool = Executors.newSingleThreadExecutor()
        val begun = CountDownLatch(1)
        val go = CountDownLatch(1)
        val e = Errands(pool, main)
        var answer = 0
        e.run({ begun.countDown(); go.await(5, TimeUnit.SECONDS); 7 }) { answer = it ?: -1 }
        begun.await(5, TimeUnit.SECONDS)
        Thread { Thread.sleep(30); go.countDown() }.start()
        e.settle()
        assertEquals(7, answer)
        pool.shutdown()
    }

    @Test
    fun workThatFailsAnswersNothingAndTheNextGoesOn() {
        var failed = false
        errands.run<Int>({ throw IllegalStateException("closed") }) { failed = it == null }
        errand("b")
        errands.settle()
        assertTrue(failed)
        assertEquals(listOf("b works", "b answers"), said)
    }

    @Test
    fun anAnswerMayGiveMoreToDo() {
        errands.run({ 1 }) { errand("next") }
        errands.settle()
        assertEquals(listOf("next works", "next answers"), said)
        assertTrue(errands.isDone)
    }
}
