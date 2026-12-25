package de.finnbusse.betternotes.feature.editor.graph

import android.util.Log
import java.util.concurrent.Executor
import java.util.concurrent.FutureTask

/**
 * Work on a page that is done one after the other beside the main thread, which takes each answer in
 * the same order. When something else is about to happen to the page, [settle] lets all of it be over
 * first: the page is then never left between two steps.
 *
 * Main thread, but for the work itself. Work that fails answers null.
 *
 * @param background does one [Runnable] after the other
 * @param main brings the answers back
 */
internal class Errands(private val background: Executor, private val main: Executor) {
    private class Errand<T>(work: () -> T?, private val answer: (T?) -> Unit) {
        val task = FutureTask {
            try {
                work()
            } catch (e: RuntimeException) {
                Log.w("Errands", "the page has refused something", e)
                null
            }
        }

        fun finish() = answer(task.get())
    }

    private val open = ArrayDeque<Errand<*>>()

    /** Nothing is on its way. */
    val isDone: Boolean get() = open.isEmpty()

    /** Does [work] after all that was given before, and then calls [answer] on the main thread. */
    fun <T> run(work: () -> T?, answer: (T?) -> Unit) {
        val errand = Errand(work, answer)
        open += errand
        background.execute {
            errand.task.run()
            // when the main thread does it just now, what comes after it still waits for it
            errand.task.get()
            main.execute { if (errand in open) finishTo(errand) }
        }
    }

    /** All that was given is done now, and answered. Does itself what nobody has begun. */
    fun settle() {
        while (open.isNotEmpty()) finishTo(open.first())
    }

    /** An answer may give more to do, but that comes behind everything here. */
    private fun finishTo(last: Errand<*>) {
        while (true) {
            val errand = open.removeFirstOrNull() ?: return
            errand.task.run()
            errand.finish()
            if (errand === last) return
        }
    }
}
