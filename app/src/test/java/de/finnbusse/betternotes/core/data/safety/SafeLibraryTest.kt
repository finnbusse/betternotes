package de.finnbusse.betternotes.core.data.safety

import android.app.Application
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.model.DocumentType
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch

/** The library of the tests ends as a process does: nothing of it is left that could stand in the way of the next one. */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class SafeLibraryTest {
    @Test
    fun itEndsInTheMiddleOfATransaction() {
        repeat(6) { round ->
            SafeLibrary().use { library ->
                library.start(background = false)
                runBlocking { library.app.library.createFolder("Vorher") }
                val under = CountDownLatch(1)
                val app = library.app
                app.scope.launch {
                    app.db.withTransaction {
                        app.library.createFolder("Mittendrin")
                        under.countDown()
                        // Longer than the end takes, and not to be interrupted: as if the tablet were slow.
                        Thread.sleep(20L * round)
                        app.library.createFolder("Danach")
                    }
                }
                under.await()
                library.restart(background = false)
                runBlocking { library.app.library.createDocument(DocumentType.NOTEBOOK, "Neu") }
                assertEquals(true, runBlocking { library.app.library.getFolders() }.any { it.name == "Vorher" })
            }
        }
    }
}
