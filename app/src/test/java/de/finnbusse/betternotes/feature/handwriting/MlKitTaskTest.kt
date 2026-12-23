package de.finnbusse.betternotes.feature.handwriting

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.tasks.Tasks
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** What becomes of a coroutine that waits for a task of ML Kit. */
@RunWith(AndroidJUnit4::class)
class MlKitTaskTest {
    private var result: String? = null
    private var error: Throwable? = null

    /** Whether the code after the failed call was reached in a coroutine that is still alive. */
    private var wentOn = false

    private fun waitFor(task: Task<String>): Job {
        val job = CoroutineScope(Dispatchers.Unconfined).launch {
            try {
                result = task.await()
            } catch (e: Throwable) {
                error = e
            }
            wentOn = coroutineContext[Job]!!.isActive
        }
        shadowOf(Looper.getMainLooper()).idle()
        return job
    }

    @Test
    fun aTaskThatWasCancelledIsAFailureAndDoesNotEndWhoeverWaits() {
        waitFor(Tasks.forCanceled())
        assertNotNull(error)
        assertFalse("taken for the end of the coroutine", error is CancellationException)
        assertTrue(wentOn)
    }

    @Test
    fun resultsAndFailuresArePassedOn() {
        waitFor(Tasks.forResult("wort"))
        assertEquals("wort", result)
        waitFor(Tasks.forException(IllegalStateException("model gone")))
        assertTrue(error is IllegalStateException)
        assertEquals("model gone", error?.message)
    }

    @Test
    fun whoeverIsCancelledDoesNotHearOfTheTaskAnyMore() {
        val source = TaskCompletionSource<String>()
        val job = waitFor(source.task)
        job.cancel()
        assertTrue(error is CancellationException)
        source.setException(IllegalStateException("late"))
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(job.isCancelled)
        assertEquals(null, result)
    }
}
