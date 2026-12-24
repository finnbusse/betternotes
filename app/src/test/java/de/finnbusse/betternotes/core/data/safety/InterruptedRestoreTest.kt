package de.finnbusse.betternotes.core.data.safety

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.app.LibraryState
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.feature.settings.backup.BackupManager
import de.finnbusse.betternotes.feature.settings.backup.RestoreResult
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * A restore touches three folders, the database, the page logs, the descriptions, the deletion
 * notes and the library it puts aside. Here the app is killed after every single change on disk,
 * and the disk is as it was at that instant when it starts again (`docs/DATA-SAFETY.md`, "Restore").
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class InterruptedRestoreTest {
    private class Killed : Error()

    private val library = SafeLibrary()
    private val app get() = library.app
    private val filesDir: File get() = library.context.filesDir
    private val images = File(library.context.cacheDir, "images").apply { mkdirs() }

    @After
    fun close() {
        library.close()
        images.deleteRecursively()
    }

    /** Everything the app has on disk, at this instant. */
    private fun image(name: String): File = File(images, name).also { to ->
        to.deleteRecursively()
        copy(filesDir, File(to, "files"))
        copy(library.database.parentFile!!, File(to, "databases"))
    }

    /** With the times of the files: the recovery tells by them what was written after the exchange. */
    private fun copy(from: File, to: File) {
        from.copyRecursively(to, overwrite = true)
        from.walk().filter { it.isFile }.forEach { File(to, it.relativeTo(from).path).setLastModified(it.lastModified()) }
    }

    private fun put(image: File) {
        for ((dir, from) in listOf(filesDir to "files", library.database.parentFile!! to "databases")) {
            dir.listFiles().orEmpty().forEach { it.deleteRecursively() }
            copy(File(image, from), dir)
        }
    }

    /** What the user has: notebooks, their pages with everything written on them, the trash, and the way back. */
    private fun content(): Map<String, Any> = runBlocking {
        app.trash.refresh()
        val documents = app.db.safetyDao().getDocuments()
        documents.associate { doc ->
            doc.title to app.pages.getPages(doc.id).map { page -> app.pageStore.withPage(doc.id, page.id) { NativeEngine.pageElementCount(it.handle, NativeEngine.KIND_STROKE) } }
        } + ("trash" to app.trash.items.value.map { it.id }.toSet()) + ("recordings" to app.db.recordingDao().let { dao -> documents.flatMap { dao.getForDocument(it.id) }.map { it.title } })
    }

    private fun leftovers() = filesDir.list().orEmpty().filter { it.endsWith(".bak") || it.endsWith(".undone") || it == "restore.journal" || it == "restore-staging" }

    private fun replaced() = runBlocking { BackupManager(app).replacedLibraries() }

    /** Runs [work] and ends the app at the [step]th change on disk; false when there are fewer. */
    private fun killedAt(step: Int, container: AppContainer, image: String, work: suspend (BackupManager) -> Unit): Boolean {
        var left = step
        val manager = BackupManager(container).apply {
            onStep = {
                if (--left == 0) image(image)
                if (left <= 0) throw Killed()
            }
        }
        return runCatching { runBlocking { work(manager) } }.exceptionOrNull() is Killed
    }

    /** Starts the app on [image] and says whether the restored library is there; otherwise the one before is. */
    private fun startsWhole(at: String, image: File, before: Map<String, Any>, after: Map<String, Any>): Boolean {
        library.restart { put(image) }
        assertEquals(at, LibraryState.READY, app.libraryState.value)
        val now = content()
        assertTrue("$at: $now", now == before || now == after)
        assertEquals(at, emptyList<String>(), leftovers())
        assertTrue(at, library.docs.walk().none { it.name.endsWith(".log") })
        // Neither of the two is asked about, repaired or rebuilt.
        assertEquals(at, 0, app.integrity.pending.value.size)
        if (now == before) {
            assertEquals("$at: it is where it was, not a second time", 0, replaced().size)
            return false
        }
        // The library before is kept once, and comes back with everything.
        assertTrue(at, runBlocking { BackupManager(app).restoreReplaced(replaced().single().id) } is RestoreResult.Success)
        assertEquals(at, before, content())
        return true
    }

    private fun prepare(): Triple<ByteArray, Map<String, Any>, Map<String, Any>> = runBlocking {
        library.start()
        library.fill()
        val archive = ByteArrayOutputStream().also { BackupManager(app).exportTo(it) }.toByteArray()
        val after = content()
        val notes = app.db.safetyDao().getDocuments().single { it.title == "Analysis II" }.id
        val pages = library.pageIds(notes)
        library.ink(notes, pages[1], 300f)
        app.earlierStates.keepPresent(notes, pages[1])
        app.pages.deletePages(notes, listOf(pages[0]))
        app.trash.deleteRecording("rec")
        val later = app.library.createDocument(DocumentType.NOTEBOOK, "Danach")
        library.ink(later.id, library.pageIds(later.id).single())
        library.leave()
        Triple(archive, content(), after)
    }

    @Test
    fun killedAtAnyPointARestoreLeavesOneWholeLibraryAndTheOtherOneIsNotGone() {
        val (archive, before, after) = prepare()
        val start = image("start")
        val outcomes = ArrayList<Boolean>()
        for (step in 1..100) {
            library.restart { put(start) }
            val killed = killedAt(step, app, "dead") { assertTrue(it.restoreFrom(ByteArrayInputStream(archive)) is RestoreResult.Success) }
            if (!killed) break
            library.stop()
            outcomes += startsWhole("step $step", File(images, "dead"), before, after)
        }
        println("restore: ${outcomes.size} steps, taken back ${outcomes.count { !it }}, finished ${outcomes.count { it }}")
        assertTrue(outcomes.size >= 15)
        assertEquals("first it is taken back, from the commit on it is finished", outcomes.sorted(), outcomes)
    }

    /** The app is killed again while the next start is putting things right, at every point of that. */
    @Test
    fun killedAgainWhilePuttingThingsRightNothingIsLostEither() {
        val (archive, before, after) = prepare()
        val start = image("start")
        var second = 0
        for (step in listOf(3, 5, 7, 8, 9, 10, 11)) {
            library.restart { put(start) }
            assertTrue(killedAt(step, app, "dead") { it.restoreFrom(ByteArrayInputStream(archive)) })
            library.stop()
            for (again in 1..100) {
                put(File(images, "dead"))
                val container = AppContainer(library.context)
                val killed = killedAt(again, container, "again") { it.recoverInterruptedRestore() }
                container.scope.cancel()
                container.db.close()
                if (!killed) break
                second++
                startsWhole("step $step, then $again", File(images, "again"), before, after)
                library.stop()
            }
        }
        println("recovery: $second steps")
        assertTrue(second >= 30)
    }

    /** Going back to the kept library is a restore as well, and what it was taken from only goes at the very end. */
    @Test
    fun killedOnTheWayBackToTheKeptLibraryItIsStillThere() {
        val (archive, before, after) = prepare()
        assertTrue(runBlocking { BackupManager(app).restoreFrom(ByteArrayInputStream(archive)) } is RestoreResult.Success)
        assertEquals(after, content())
        library.leave()
        val start = image("start")
        val id = replaced().single().id
        var finished = 0
        for (step in 1..100) {
            library.restart { put(start) }
            if (!killedAt(step, app, "dead") { it.restoreReplaced(id) }) break
            library.restart { put(File(images, "dead")) }
            val now = content()
            assertTrue("step $step: $now", now == before || now == after)
            assertEquals(emptyList<String>(), leftovers())
            if (now == before) finished++
            // Whichever of the two is not here now can be brought back.
            val ways = replaced().map { it.id }
            assertFalse("step $step", ways.isEmpty())
            val other = if (now == before) ways.single { it != id } else id
            assertTrue(runBlocking { BackupManager(app).restoreReplaced(other) } is RestoreResult.Success)
            assertEquals("step $step", if (now == before) after else before, content())
        }
        assertTrue(finished > 0)
    }
}
