package de.finnbusse.betternotes.feature.editor.canvas

import android.view.View
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.WatchedDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * What a save of written ink costs the open editor: one commit, and no layout and no redraw,
 * because ink moves no page.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class SaveCostTest {
    private val database = WatchedDatabase()
    private lateinit var app: AppContainer
    private lateinit var doc: DocumentEntity
    private var harness: CanvasHarness? = null
    private val h get() = harness!!
    private val pagesLayer: View get() = h.view.getChildAt(0)

    @Before
    fun setUp() {
        app = database.container()
        resetSettings(app)
        doc = newNotebook(app)
        runBlocking { repeat(2) { app.pages.addPage(doc.id) } }
    }

    @After
    fun tearDown() {
        harness?.close()
        app.db.close()
    }

    private fun open() {
        harness = CanvasHarness(app, doc.id)
        waitUntil(message = "opened") { h.controller.isOpened && h.controller.slots.all { it.engine != null } }
        settle()
    }

    /** Lets everything come to rest: tiles, scheduled writes, the flows of the database. */
    private fun settle() {
        h.renderPages()
        repeat(3) {
            h.advance(1000)
            waitUntil(message = "tiles") { h.controller.isRenderIdle }
            Thread.sleep(20)
        }
        h.idle()
    }

    private fun row(index: Int = 0) = h.controller.pages.value[index]

    /** Saves the page and waits until the editor knows about it. */
    private fun save() {
        val version = row().thumbVersion
        runBlocking { assertTrue(app.pageStore.flush(row().id)) }
        waitUntil(message = "saved") { row().thumbVersion > version }
    }

    @Test
    fun twentySavesAreTwentyCommitsAndNothingIsLaidOutOrDrawnAgain() {
        open()
        var layouts = 0
        var redraws = 0
        var commits = 0
        repeat(20) { i ->
            h.stroke(trace(100f, 80f + 30f * i, 400f, 90f + 30f * i))
            h.renderPages()
            settle()
            shadowOf(pagesLayer).clearWasInvalidated()
            val layout = h.controller.viewport.layout
            database.forget()
            save()
            settle()
            if (h.controller.viewport.layout !== layout) layouts++
            if (shadowOf(pagesLayer).wasInvalidated()) redraws++
            commits += database.commits
        }
        assertEquals("commits, layouts and redraws of 20 saves", listOf(20, 0, 0), listOf(commits, layouts, redraws))
        // The rows say what they said before: page and notebook changed, the thumbnail is out of date.
        val saved = runBlocking { app.pages.getPages(doc.id) }
        assertEquals(listOf(20, 0, 0), saved.map { it.thumbVersion.toInt() })
        assertEquals(saved[0].modifiedAt, runBlocking { app.library.getDocument(doc.id) }!!.modifiedAt)
    }

    @Test
    fun whatMovesAPageIsStillLaidOut() {
        open()
        val pages = h.controller.pages.value
        fun assertLaidOut(what: String, change: suspend () -> Unit) {
            val layout = h.controller.viewport.layout
            shadowOf(pagesLayer).clearWasInvalidated()
            runBlocking { change() }
            waitUntil(message = what) { h.controller.viewport.layout !== layout }
            assertTrue(what, shadowOf(pagesLayer).wasInvalidated())
            settle()
        }
        assertLaidOut("a larger page") {
            app.pages.updatePaper(listOf(pages[1].id), PaperTemplate.GRID, 0xFFFFF8E7.toInt(), 14f, 842f, 1191f)
        }
        assertEquals(842f, h.controller.viewport.layout.width(1), 0f)
        assertEquals(PaperTemplate.GRID, h.slot(1).entity.template)
        assertLaidOut("a page more") { app.pages.addPage(doc.id) }
        assertEquals(4, h.controller.viewport.layout.count)
        assertLaidOut("another order") { app.pages.movePage(doc.id, 0, 2) }
        assertEquals(pages[0].id, h.slot(2).id)
        assertEquals(2, h.slot(2).index)
    }

    @Test
    fun thePlaceInTheNotebookIsWrittenOnlyWhenItIsAnotherOne() {
        open()
        suspend fun stored() = app.library.observeDocument(doc.id).first()!!.let { it.lastPageIndex to it.viewState }
        h.controller.scrollToPage(1, animate = false)
        runBlocking { h.controller.flush() }
        settle()
        val there = runBlocking { stored() }
        assertEquals(1, there.first)

        database.forget()
        runBlocking { h.controller.flush() }
        settle()
        assertEquals("nothing moved", 0, database.commits)

        // Another window left its own place meanwhile: the last one to leave decides, as before.
        runBlocking { app.library.setViewState(doc.id, 0, null) }
        waitUntil(message = "row") { h.controller.document.value?.viewState == null }
        runBlocking { h.controller.flush() }
        assertEquals(there, runBlocking { stored() })

        h.controller.scrollToPage(2, animate = false)
        runBlocking { h.controller.flush() }
        assertEquals(2, runBlocking { stored() }.first)
    }
}
