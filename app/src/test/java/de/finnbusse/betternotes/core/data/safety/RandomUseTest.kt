package de.finnbusse.betternotes.core.data.safety

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.data.DurableFiles
import de.finnbusse.betternotes.core.data.TrashItem
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.TextPayload
import de.finnbusse.betternotes.feature.settings.backup.BackupManager
import de.finnbusse.betternotes.feature.settings.backup.RestoreResult
import de.finnbusse.betternotes.testing.RealInk
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.random.Random

/**
 * Months of use in a minute: everything a user does with notebooks and pages, in a random order that
 * is the same every time, while the app is killed, the power fails, and the database is lost.
 *
 * Every text on a page is a number that exists once, so it is known at any moment what must be
 * where. What was confirmed is never lost, what was deleted for good never comes back, and what
 * nobody touched is as it was (`docs/DATA-SAFETY.md`, section 18).
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class RandomUseTest {
    private val library = SafeLibrary()

    @After
    fun tearDown() {
        DurableFiles.watcher = null
        library.close()
    }

    @Test
    fun nothingIsLostWhateverHappensInWhichOrder() {
        library.start()
        library.stop()
        val empty = DiskImage(library.context, File(library.context.cacheDir, "empty")).take()
        for (seed in 1..SEEDS) {
            val run = Use(seed)
            try {
                end(empty)
                run.go()
            } catch (e: Throwable) {
                throw AssertionError("seed $seed after\n  ${run.told.joinToString("\n  ")}\n${e.message}", e)
            }
        }
    }

    /**
     * The process ends without another word, with [disk] as what it leaves, and starts again. Pages
     * that were open are gone from the memory, which the next process would not have either.
     */
    private fun end(disk: DiskImage = DiskImage(library.context, File(library.context.cacheDir, "ended")).take(), between: () -> Unit = {}) {
        runBlocking { library.app.pageStore.invalidateAll(save = false) }
        library.restart {
            disk.put()
            between()
        }
    }

    /** What is written on a page. */
    private data class Sheet(val numbers: Set<Int>) {
        override fun toString() = numbers.sorted().joinToString("+", "[", "]")
    }

    private data class Book(val title: String, val folder: String?, val trashed: Boolean, val pages: List<Sheet>)

    /** The library as the user sees it; [trash] has the deleted pages. */
    private data class Shelf(val books: Map<String, Book>, val trash: List<Sheet>) {
        /** Sheets with something on them. */
        val live = books.values.flatMap { it.pages }.filter { it.numbers.isNotEmpty() }.sortedBy { it.toString() }
        val all = (live + trash).sortedBy { it.toString() }
    }

    private inner class Use(seed: Int) {
        private val random = Random(seed)
        private val app get() = library.app
        val told = ArrayList<String>()
        private var next = 1
        private var shelf = Shelf(emptyMap(), emptyList())

        /** The names and trash were described after the last change. */
        private var described = false
        private var backup: Pair<ByteArray, Shelf>? = null

        fun go() {
            repeat(3) { act { createNotebook() } }
            repeat(4) { act { write() } }
            repeat(STEPS) {
                val action = random.nextInt(100)
                when {
                    action < 24 -> act { write() }
                    action < 80 -> act { change() ?: write() }
                    action < 86 -> leave()
                    action < 90 -> restart()
                    action < 94 -> loseDatabase()
                    action < 97 -> takeBackup()
                    else -> bringBackup()
                }
            }
            leave()
            loseDatabase()
        }

        // ------------------------------------------------------------- looking

        private fun numbersOf(page: Long) = Sheet(NUMBER.findAll(NativeEngine.elementsJson(page, NativeEngine.KIND_TEXT)).map { it.groupValues[1].toInt() }.toSet())

        private fun numbersOf(item: TrashItem): Sheet {
            val dir = File(library.context.cacheDir, "look").apply { deleteRecursively(); mkdirs() }
            item.pageFiles.forEach { it.copyTo(File(dir, it.name)) }
            val page = NativeEngine.pageOpen(File(dir, "${item.id}.bnp").path)
            return numbersOf(page).also { NativeEngine.pageClose(page) }
        }

        private fun look(): Shelf = runBlocking {
            val rows = ArrayList<List<String?>>()
            app.db.openHelper.readableDatabase.query("SELECT d.id, d.title, f.name, d.trashedAt FROM documents d LEFT JOIN folders f ON f.id = d.folderId ORDER BY d.id").use { c ->
                while (c.moveToNext()) rows += List(4) { c.getString(it) }
            }
            val books = rows.associate { (id, title, folder, trashedAt) ->
                id!! to Book(title!!, folder, trashedAt != null, app.pages.getPages(id).map { page -> app.pageStore.withPage(id, page.id) { numbersOf(it.handle) } })
            }
            app.trash.refresh()
            Shelf(books, app.trash.items.value.filter { it.page != null }.map(::numbersOf).filter { it.numbers.isNotEmpty() }.sortedBy { it.toString() })
        }

        // -------------------------------------------------------------- acting

        /** Something the user does: what it is, to which notebooks, and which sheets there are when it is done. */
        private inner class Action(
            val what: String,
            val touched: Set<String>,
            val live: List<Sheet>,
            val trash: List<Sheet> = shelf.trash,
            /** Ends with the app being killed: what is confirmed is on the disk, and nothing else happens. */
            val dies: Boolean = false,
            val run: suspend () -> Unit,
        )

        private fun act(choose: () -> Action) {
            val action = choose()
            val before = shelf
            val live = action.live.filter { it.numbers.isNotEmpty() }.sortedBy { it.toString() }
            val trash = action.trash.filter { it.numbers.isNotEmpty() }.sortedBy { it.toString() }
            described = false
            val cut = if (!action.dies && random.nextInt(100) < CUTS) random.nextInt(14) else null
            told += action.what + if (cut == null) "" else ", cut at step $cut"
            if (cut == null) {
                runBlocking { action.run() }
                if (action.dies) end()
                val now = look()
                assertEquals("on pages", live, now.live)
                assertEquals("in the trash", trash, now.trash)
                assertEquals("what nobody touched", before.books - action.touched, now.books.filterKeys { it in before.books } - action.touched)
                shelf = now
                return
            }
            val disk = CutDisk(cut)
            DurableFiles.watcher = disk::on
            try {
                runBlocking { action.run() }
            } finally {
                DurableFiles.watcher = null
            }
            val finished = disk.takeIfNotYet()
            val undone = disk.cutPower(random)
            told += "  " + (if (finished) "after it was done" else "in the middle") + if (undone == 0) ": killed" else ": power cut, $undone changes of names were not on the disk"
            end(disk.image)
            val now = look()
            // A sheet that is there before and after is there now; none is there more often than that.
            val after = live + trash
            for (sheet in (before.all + after).toSet()) {
                val there = now.all.count { it == sheet }
                val counts = listOf(before.all.count { it == sheet }, after.count { it == sheet })
                assertTrue("$sheet is there $there times, not ${counts.min()} to ${counts.max()}: $now", there in counts.min()..counts.max())
            }
            assertEquals("nothing else is there", emptyList<Sheet>(), now.all.filter { it !in before.all && it !in after })
            assertEquals("what nobody touched", before.books - action.touched, now.books.filterKeys { it in before.books } - action.touched)
            if (finished) {
                // Whatever of it was not on the disk yet: what the user saw happen stays that way.
                assertEquals("on pages, it was done", live, now.live)
                assertEquals("in the trash, it was done", trash, now.trash)
            }
            shelf = now
        }

        private fun leave() {
            told += "leaves the app"
            library.leave()
            described = true
        }

        private fun restart() {
            told += "killed and started"
            end()
            assertEquals(shelf, look())
        }

        private fun loseDatabase() {
            val how = if (random.nextBoolean()) "lost" else "damaged"
            told += "the database is $how" + if (described) "" else ", with changes nobody described"
            end {
                if (how == "lost") library.deleteDatabase() else library.database.writeBytes(ByteArray(library.database.length().toInt()) { 7 })
            }
            val now = look()
            if (described) {
                assertEquals(shelf, now)
            } else {
                // Of two pages that are the same, one may have been made in the last seconds: it can be there once.
                assertEquals("every sheet is somewhere", shelf.all.toSet(), now.all.toSet())
                for (sheet in now.all.toSet()) assertTrue("$sheet is there too often", now.all.count { it == sheet } <= shelf.all.count { it == sheet })
            }
            shelf = now
        }

        private fun takeBackup() {
            told += "takes a backup"
            val bytes = ByteArrayOutputStream().also { out -> runBlocking { BackupManager(app).exportTo(out) } }.toByteArray()
            backup = bytes to shelf
        }

        private fun bringBackup() {
            val (bytes, then) = backup ?: return
            told += "brings the backup back"
            assertTrue(runBlocking { BackupManager(app).restoreFrom(ByteArrayInputStream(bytes), bytes.size.toLong()) } is RestoreResult.Success)
            assertEquals(then, look())
            end()
            assertEquals(then, look())
            shelf = then
            described = false
        }

        // --------------------------------------------------------- what there is to do

        private fun title(id: String) = shelf.books.getValue(id).title

        private fun open() = shelf.books.filterValues { !it.trashed }.keys.toList()

        private fun createNotebook(): Action {
            val title = "Heft ${next++}"
            return Action("creates $title", emptySet(), shelf.live) {
                val id = app.library.createDocument(DocumentType.NOTEBOOK, title).id
                app.pages.addPages(id, 1, List(2) { de.finnbusse.betternotes.core.data.NewPage(app.pages.defaultSpec(id, 1)) })
            }
        }

        private fun write(): Action {
            val id = open().randomOrNull(random) ?: return createNotebook()
            val pages = shelf.books.getValue(id).pages
            val index = random.nextInt(pages.size)
            val number = next++
            val dies = random.nextInt(3) == 0
            val live = shelf.live - pages[index] + Sheet(pages[index].numbers + number)
            return Action("writes $number on page $index of ${title(id)}" + if (dies) " and the app is killed at once" else "", setOf(id), live, dies = dies) {
                val page = app.pageStore.acquire(id, library.pageIds(id)[index])
                RealInk.text(page.handle, 40f, 20f * number % 700, 100f, 20f, TextPayload(text = "Nr. $number."))
                if (dies) {
                    NativeEngine.pageLog(page.handle, true)
                } else {
                    app.pageStore.markChanged(page, 0)
                    app.pageStore.release(page)
                    assertTrue(app.pageStore.flushAll())
                }
            }
        }

        private fun change(): Action? {
            val id = shelf.books.keys.randomOrNull(random) ?: return createNotebook()
            val book = shelf.books.getValue(id)
            val pages = book.pages
            fun some() = pages.indices.shuffled(random).take(1 + random.nextInt(minOf(2, pages.size - 1).coerceAtLeast(1)))
            fun sheets(at: List<Int>) = at.map { pages[it] }.filter { it.numbers.isNotEmpty() }
            suspend fun ids(at: List<Int>) = library.pageIds(id).let { all -> at.map(all::get) }
            val items = app.trash.items.value.filter { it.page != null }
            if (book.trashed) return when (random.nextInt(3)) {
                0 -> Action("deletes ${book.title} for good", setOf(id), minus(shelf.live, sheets(pages.indices.toList()))) { app.library.deleteTrashedDocuments(listOf(id)) }
                1 -> Action("empties the trash", shelf.books.filterValues { it.trashed }.keys, shelf.books.values.filter { !it.trashed }.flatMap { it.pages }, emptyList()) { app.library.emptyTrash() }
                else -> Action("brings ${book.title} back", setOf(id), shelf.live) { app.library.restoreDocuments(listOf(id)) }
            }
            return when (random.nextInt(14)) {
                0, 1, 2 -> some().takeIf { pages.size > it.size }?.let { at ->
                    Action("deletes ${sheets(at)} of ${book.title}", setOf(id), minus(shelf.live, sheets(at)), shelf.trash + sheets(at)) { app.pages.deletePages(id, ids(at)) }
                }
                3, 4 -> items.randomOrNull(random)?.let { item ->
                    val sheet = listOf(numbersOf(item)).filter { it.numbers.isNotEmpty() }
                    Action("brings $sheet back from the trash", setOf(item.docId), shelf.live + sheet, minus(shelf.trash, sheet)) { assertEquals(0, app.trash.restore(listOf(item)).failed) }
                }
                5 -> items.randomOrNull(random)?.let { item ->
                    val sheet = listOf(numbersOf(item)).filter { it.numbers.isNotEmpty() }
                    Action("deletes $sheet for good", emptySet(), shelf.live, minus(shelf.trash, sheet)) { app.trash.deleteForever(listOf(item)) }
                }
                6, 7, 8 -> (open() - id).randomOrNull(random)?.let { to ->
                    val at = some()
                    val move = random.nextInt(3) > 0
                    Action("${if (move) "moves" else "copies"} ${sheets(at)} from ${book.title} to ${title(to)}", setOf(id, to), if (move) shelf.live else shelf.live + sheets(at)) { app.pages.transferPages(id, ids(at), to, move = move) }
                }
                9 -> Action("puts the last page of ${book.title} first", setOf(id), shelf.live) { app.pages.movePage(id, pages.size - 1, 0) }
                10 -> listOf(random.nextInt(pages.size)).let { at -> Action("duplicates ${sheets(at)}", setOf(id), shelf.live + sheets(at)) { app.pages.duplicatePage(ids(at).single()) } }
                11 -> if (shelf.books.size > 7) null else Action("duplicates ${book.title}", emptySet(), shelf.live + sheets(pages.indices.toList())) { app.library.duplicateDocument(id, "Heft ${next++}") }
                12 -> "Heft ${next++}".let { name ->
                    Action("renames ${book.title} to $name and files it", setOf(id), shelf.live) {
                        app.library.renameDocument(id, name)
                        val folder = app.library.getFolders().firstOrNull { it.name == "Uni" } ?: app.library.createFolder("Uni")
                        app.library.moveDocuments(listOf(id), folder.id)
                    }
                }
                else -> Action("puts ${book.title} into the trash", setOf(id), shelf.live) { app.library.trashDocuments(listOf(id)) }
            }
        }

        private fun minus(from: List<Sheet>, what: List<Sheet>) = from.toMutableList().also { list -> what.forEach(list::remove) }
    }

    /**
     * The disk at one moment: everything the app keeps, taken before the change of names [at], or
     * when all is done. [cutPower] takes back changes of names that were not forced to the disk:
     * a file system keeps them in order, so it is always the last ones that are missing.
     */
    private inner class CutDisk(private val at: Int) {
        val image = DiskImage(library.context, File(library.context.cacheDir, "cut"))
        private val kept = File(library.context.cacheDir, "kept").apply { deleteRecursively(); mkdirs() }
        private var steps = 0
        private var taken = false

        /** The changes nobody synced yet, the latest last. */
        private val open = ArrayList<Pair<DurableFiles.Step, File?>>()

        @Synchronized
        fun on(step: DurableFiles.Step) {
            if (taken) return
            if (step === DurableFiles.Step.Synced) open.clear()
            if (steps++ == at) return take()
            when (step) {
                is DurableFiles.Step.Rename -> open += step to keep(step.to)
                is DurableFiles.Step.Delete -> open += step to keep(step.file)
                DurableFiles.Step.Synced -> Unit
            }
        }

        private fun keep(file: File): File? = file.takeIf { it.isFile }?.let { File(kept, "$steps").also { to -> Files.createLink(to.toPath(), it.toPath()) } }

        private fun take() {
            taken = true
            image.take()
        }

        /** True when the action came to its end before the moment did. */
        @Synchronized
        fun takeIfNotYet(): Boolean = !taken.also { if (!it) take() }

        fun cutPower(random: Random): Int {
            val lost = when (random.nextInt(5)) {
                0, 1 -> 0
                2, 3 -> open.size
                else -> random.nextInt(open.size + 1)
            }
            var undone = 0
            for ((step, content) in open.asReversed().take(lost)) {
                when (step) {
                    is DurableFiles.Step.Rename -> {
                        val from = image.of(step.from) ?: break
                        val to = image.of(step.to) ?: break
                        if (from.exists() || !to.exists() || from.parentFile?.isDirectory != true) break
                        Files.move(to.toPath(), from.toPath())
                        content?.let { Files.copy(it.toPath(), to.toPath(), StandardCopyOption.COPY_ATTRIBUTES) }
                    }
                    is DurableFiles.Step.Delete -> {
                        val file = image.of(step.file) ?: break
                        if (file.exists() || file.parentFile?.isDirectory != true) break
                        if (content != null) Files.copy(content.toPath(), file.toPath(), StandardCopyOption.COPY_ATTRIBUTES) else file.mkdir()
                    }
                    DurableFiles.Step.Synced -> Unit
                }
                undone++
            }
            return undone
        }
    }

    private companion object {
        const val SEEDS = 40
        const val STEPS = 40

        /** Of a hundred changes so many are cut short. */
        const val CUTS = 45
        val NUMBER = Regex("""Nr\. (\d+)\.""")
    }
}
