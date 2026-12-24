package de.finnbusse.betternotes.day

import android.app.Application
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.db.AppDatabase
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.DocumentType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Without this the counts of the school day would say nothing: the time in the app is the one of the test. */
@RunWith(VirtualTimeRunner::class)
@Config(application = Application::class)
class VirtualDayTest {
    @Before
    fun start() = VirtualDay.startAt(MORNING)

    @Test
    fun the_app_has_the_time_of_the_test() {
        assertEquals(MORNING, InTheApp.millis())
        assertEquals(MORNING, SystemClock.uptimeMillis())
        VirtualDay.advance(HOUR)
        assertEquals(MORNING + HOUR, InTheApp.millis())
        assertEquals((MORNING + HOUR) * 1_000_000, InTheApp.nanos())
        assertEquals(NativeEngine.ABI, NativeEngine.abiVersion())
    }

    @Test
    fun whoever_waits_on_the_pool_waits_in_this_time() {
        val order = ArrayList<String>()
        fun note(what: String) { order += "$what ${(InTheApp.millis() - MORNING) / 1000}" }
        val scope = CoroutineScope(Dispatchers.Default)
        scope.launch { delay(90 * 60_000L); note("long") }
        scope.launch(Dispatchers.IO) { delay(30_000); note("short"); withContext(Dispatchers.Default) { delay(1_000) }; note("again") }
        scope.launch(Dispatchers.IO) { Turns.sleep(30_500); note("slept") }
        VirtualDay.advance(29_999)
        assertEquals(emptyList<String>(), order)
        VirtualDay.advance(2 * HOUR)
        assertEquals(listOf("short 30", "slept 30", "again 31", "long 5400"), order)
    }

    @Test
    fun everything_that_was_started_is_done_when_the_clock_moves() {
        val app = AppContainer(ApplicationProvider.getApplicationContext(), AppDatabase.inMemory(ApplicationProvider.getApplicationContext()))
        repeat(50) { i ->
            app.scope.launch {
                val made = (1..3).map { async(Dispatchers.IO) { app.library.createDocument(DocumentType.NOTEBOOK, "Notiz $i.$it") } }.awaitAll()
                app.library.renameDocument(made.first().id, "Umbenannt $i")
            }
        }
        VirtualDay.advance(0)
        val titles = VirtualDay.doing { app.library.observeDocuments().first().map { it.title } }
        assertEquals(150, titles.size)
        assertTrue(titles.count { it.startsWith("Umbenannt") } == 50)
        assertEquals(MORNING, InTheApp.millis())
    }

    /** Robolectric leaves classes with `@RunWith` as they are: this one asks for the time as the app does. */
    private object InTheApp {
        fun millis() = System.currentTimeMillis()
        fun nanos() = System.nanoTime()
    }

    private companion object {
        const val MORNING = 1_772_000_000_000L
        const val HOUR = 3_600_000L
    }
}
