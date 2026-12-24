package de.finnbusse.betternotes.app

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.feature.settings.TabletCopyTestBase
import de.finnbusse.betternotes.feature.settings.backup.CopyOutcome
import de.finnbusse.betternotes.feature.settings.backup.SyncOutcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Compressing, hashing and verifying wait until the pen has rested for two seconds, and keep nobody waiting meanwhile. */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class PenFirstTest : TabletCopyTestBase() {
    @Test
    fun thePenRestsAfterTwoSeconds() {
        var now = 10_000L
        val presence = UserPresence { now }
        assertEquals("no window yet", 0, presence.writesFor(2_000))
        presence.shown()
        assertEquals("nothing to write in", 0, presence.writesFor(2_000))
        val open = presence.open("d")
        assertEquals(2_000, presence.writesFor(2_000))
        now += 1_500
        assertEquals(500, presence.writesFor(2_000))
        presence.touched()
        assertEquals(2_000, presence.writesFor(2_000))
        now += 2_000
        assertEquals(0, presence.writesFor(2_000))
        presence.touched()
        presence.hidden()
        assertEquals("the app was left", 0, presence.writesFor(2_000))
        presence.shown()
        open.close()
        assertEquals("the notebook was closed", 0, presence.writesFor(2_000))
    }

    @Test
    fun whoWaitsForThePenLetsOthersHaveTheLibrary() = runBlocking {
        var strokes = 5
        var locked = 0
        val upkeep = Upkeep(app, sleep = {
            if (app.restoreLock.isLocked) locked++
            if (strokes-- > 0) app.presence.touched()
            Thread.sleep(it)
        })
        assertFalse("nobody writes", upkeep.letThePenGoFirst())
        app.presence.shown()
        app.presence.open("d")
        app.restoreLock.withLock {
            val before = System.nanoTime()
            assertTrue(withTimeout(20_000) { async(Dispatchers.IO) { upkeep.letThePenGoFirst(locked = true) }.await() })
            assertTrue("five strokes and two seconds", System.nanoTime() - before > 2_500_000_000)
            assertEquals("free all the time", 0, locked)
            assertTrue("and the caller has it again", app.restoreLock.isLocked)
            // It gives up when it is asked to, and still has the lock then.
            app.presence.touched()
            var asked = 0
            val stopped = runCatching { upkeep.letThePenGoFirst(locked = true) { if (asked++ == 2) error("stopped") } }
            assertEquals("stopped", stopped.exceptionOrNull()?.message)
            assertTrue(app.restoreLock.isLocked)
        }
        assertFalse(app.restoreLock.isLocked)
    }

    @Test
    fun whileSomebodyWritesNothingIsPackedAndNothingIsKeptFromHim() = runBlocking {
        val id = notebook("Mathe")
        notebook("Deutsch")
        val read = ArrayList<String>()
        backup.onFileRead = { read += it }
        app.presence.shown()
        app.presence.open(id)
        val copying = async(Dispatchers.Default) { copy.run() }
        repeat(15) {
            app.presence.touched()
            delay(100)
        }
        assertEquals("nothing is written", emptySet<String>(), storage.entries.keys)
        // The descriptions of what is being written need the library: they get it at once.
        withTimeout(1_000) { app.restoreLock.withLock { } }
        assertFalse(copying.isCompleted)
        assertEquals("he puts the pen away", CopyOutcome.Done, withTimeout(30_000) { copying.await() })

        // "Back up now", and he goes on writing.
        app.presence.touched()
        val syncing = async(Dispatchers.Default) { backup.sync() }
        repeat(15) {
            app.presence.touched()
            delay(100)
        }
        withTimeout(1_000) { app.restoreLock.withLock { } }
        app.presence.hidden()
        assertEquals(SyncOutcome.Done, withTimeout(30_000) { syncing.await() })
        assertEquals(emptyList<String>(), read)
    }
}
