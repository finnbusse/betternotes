package de.finnbusse.betternotes.core.data.safety

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** What a copy of the library reads instead of the pages between which something moves. */
class FilesBeforeTest {
    @get:Rule
    val folder = TemporaryFolder()
    private val cache by lazy { folder.newFolder("cache") }
    private val before by lazy { FilesBefore(cache) }
    private val page by lazy { folder.newFile("page.bnp").apply { writeText("both lines") } }

    private fun FilesBefore.Session.read(file: File) = open(file).use { it.readBytes().decodeToString() }

    @Test
    fun aPageIsReadAsItWasBeforeSomethingMoved() {
        before.begin().use { copy ->
            page.appendText(" and what was written since")
            assertEquals("both lines and what was written since", copy.read(page))
            before.keep(listOf(page, File(page.path + ".new")))
            page.writeText("one line")
            before.keep(listOf(page))
            page.writeText("no line")
            assertEquals("both lines and what was written since", copy.read(page))
            assertEquals(2, copy.moves)
            copy.startOver()
            assertEquals("no line", copy.read(page))
        }
        assertFalse(before.isAsked)
        assertEquals("nothing is left of it", emptyList<String>(), cache.list().orEmpty().toList())
    }

    @Test
    fun aPageThatIsGoneIsReadAsItWas() {
        before.begin().use { copy ->
            before.keep(listOf(page))
            page.delete()
            assertEquals("both lines", copy.read(page))
        }
    }

    @Test
    fun textThatIsBeingTypedStandsForThePageUnlessSomethingHasLeftIt() {
        before.begin().use { copy ->
            val other = folder.newFile("other.bnp").apply { writeText("another page") }
            before.keep(listOf(page))
            copy.take { dir -> listOf(page, other).associateWith { File(dir.apply { mkdirs() }, it.name).apply { writeText("typed") } } }
            assertEquals("both lines", copy.read(page))
            assertEquals("typed", copy.read(other))
        }
    }

    /** The system can end the app at any time, and nobody else tidies up what was kept until then. */
    @Test
    fun theNextCopyRemovesWhatAnEndedOneHasLeft() {
        File(cache, "backup-pages-1").apply { mkdirs() }.resolve("0").writeText("a page")
        val thumbs = File(cache, "thumbs").apply { mkdirs() }
        before.begin().use {
            assertFalse(File(cache, "backup-pages-1").exists())
            assertTrue(thumbs.exists())
            before.keep(listOf(page))
            val beside = before.begin()
            assertEquals("one that is being made keeps its pages", "both lines", it.read(page))
            beside.close()
        }
    }

    @Test
    fun aCopyThatHasEndedKeepsNothing() {
        val copy = before.begin()
        copy.close()
        copy.keep(listOf(page))
        assertEquals(emptyList<String>(), cache.list().orEmpty().toList())
    }
}
