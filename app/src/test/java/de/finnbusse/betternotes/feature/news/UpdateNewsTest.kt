package de.finnbusse.betternotes.feature.news

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File

/** Once after an update and never again, whatever happens in between. Every [app] is a new process with the note that is there. */
@RunWith(AndroidJUnit4::class)
class UpdateNewsTest {
    @get:Rule
    val folder = TemporaryFolder()
    private lateinit var note: File

    @Before
    fun nothingIsNoted() {
        note = File(folder.root, "news-seen")
    }

    private fun app(version: String, updated: Boolean = true) = UpdateNews({ note }, { updated }, checkNotNull(Version.of(version)))

    private fun UpdateNews.shown(isUsed: Boolean = true): List<String> = runBlocking { due(isUsed).map { it.version.toString() } }

    private fun UpdateNews.lookedAt() = runBlocking {
        show(due(true))
        close()
    }

    @Test
    fun anUpdateFromAVersionThatNotedNothing() {
        assertEquals(listOf("1.4.2", "1.4"), app("1.4.2").shown())
        app("1.4.2").lookedAt()
        assertEquals(emptyList<String>(), app("1.4.2").shown())
    }

    @Test
    fun theNextUpdateShowsOnlyWhatCameSince() {
        app("1.4.2").lookedAt()
        assertEquals(listOf("1.5"), app("1.5").shown())
        app("1.5").lookedAt()
        assertEquals(emptyList<String>(), app("1.5").shown())
        // Back to the older version and forward again: what was seen stays seen.
        assertEquals(emptyList<String>(), app("1.4.2").shown())
        assertEquals(emptyList<String>(), app("1.5").shown())
    }

    @Test
    fun aVersionIsTheSameWithAndWithoutItsLastZero() {
        app("1.4.2").lookedAt()
        assertEquals(listOf("1.5"), app("1.5.0").shown())
        app("1.5.0").lookedAt()
        assertEquals(emptyList<String>(), app("1.5.0").shown())
        assertEquals(emptyList<String>(), app("1.5").shown())
        // However the note says it.
        note.writeText("1.5.0 0")
        assertEquals(emptyList<String>(), app("1.5").shown())
    }

    @Test
    fun neverAfterTheFirstInstallation() {
        assertEquals(emptyList<String>(), app("1.4.2", updated = false).shown(isUsed = false))
        assertTrue(note.isFile)
        // The first notebook is written, and the app is started again.
        assertEquals(emptyList<String>(), app("1.4.2", updated = false).shown())
        // The next version is an update for this user like for everybody.
        assertEquals(listOf("1.5"), app("1.5").shown())
    }

    @Test
    fun notForAnEmptyLibrary() {
        assertEquals(emptyList<String>(), app("1.4.2").shown(isUsed = false))
        assertEquals("and not later either", emptyList<String>(), app("1.4.2").shown())
    }

    @Test
    fun killedWhileOpenTheyComeOnceMoreAndThenNeverAgain() {
        repeat(2) {
            val app = app("1.4.2")
            assertEquals(listOf("1.4.2", "1.4"), app.shown())
            runBlocking { app.show(app.due(true)) }
        }
        assertEquals(emptyList<String>(), app("1.4.2").shown())
        assertEquals("the next version is not affected", listOf("1.5"), app("1.5").shown())
    }

    @Test
    fun notShownYetIsNotSeen() {
        repeat(5) { assertEquals(listOf("1.4.2", "1.4"), app("1.4.2").shown()) }
    }

    @Test
    fun aLibraryThatComesFromAnOlderVersionIsLikeAnUpdate() {
        val app = app("1.4.2", updated = false)
        assertEquals(emptyList<String>(), app.shown(isUsed = false))
        runBlocking { app.onLibraryFrom("1.4.1") }
        assertEquals(listOf("1.4.2", "1.4"), app.shown())
        app.lookedAt()
        runBlocking { app.onLibraryFrom("1.4.1") }
        assertEquals("once", emptyList<String>(), app.shown())
    }

    @Test
    fun alsoWhenTheAppIsClosedBeforeAnythingWasShown() {
        app("1.4.2", updated = false).let { app -> runBlocking { app.onLibraryFrom("1.3.0") } }
        assertEquals(listOf("1.4.2", "1.4"), app("1.4.2", updated = false).shown())
    }

    @Test
    fun aLibraryOfThisVersionOrOneThatShowedItsNewsBringsNothingTwice() {
        val same = app("1.4.2", updated = false)
        same.shown(isUsed = false)
        runBlocking { same.onLibraryFrom("1.4.2") }
        assertEquals(emptyList<String>(), same.shown())
        note.delete()
        val newer = app("1.5", updated = false)
        newer.shown(isUsed = false)
        runBlocking { newer.onLibraryFrom("1.4.2") }
        assertEquals("only what came after it", listOf("1.5"), newer.shown())
    }

    @Test
    fun whoSawTheNewsAlreadyDoesNotGetThemWithABackup() {
        app("1.4.2").lookedAt()
        val app = app("1.4.2")
        runBlocking { app.onLibraryFrom("1.2.0") }
        assertEquals(emptyList<String>(), app.shown())
    }

    @Test
    fun aNoteNobodyCanReadIsNoNote() {
        note.writeText("?")
        assertEquals(listOf("1.4.2", "1.4"), app("1.4.2").shown())
        assertFalse(File(note.path + ".part").exists())
    }
}
