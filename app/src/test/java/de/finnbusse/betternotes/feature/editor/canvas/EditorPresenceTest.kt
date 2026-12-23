package de.finnbusse.betternotes.feature.editor.canvas

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The canvas says which notebook is open and which of its pages are in view, so that background work leaves them alone. */
@RunWith(AndroidJUnit4::class)
class EditorPresenceTest {
    private lateinit var app: AppContainer

    @Before
    fun setUp() {
        app = testContainer()
        resetSettings(app)
    }

    @After
    fun tearDown() = app.db.close()

    @Test
    fun anOpenNotebookAndItsVisiblePagesAreKnown() {
        val docId = newNotebook(app).id
        val pages = runBlocking {
            repeat(3) { app.pages.addPage(docId) }
            app.pages.getPages(docId).map { it.id }
        }
        assertFalse(app.presence.isOpen(docId))
        val harness = CanvasHarness(app, docId)
        waitUntil(message = "first page in view") { app.presence.isOnScreen(pages[0]) }
        assertTrue(app.presence.isOpen(docId))
        assertFalse(app.presence.isOnScreen(pages[3]))

        val before = app.presence.changes.value
        harness.controller.scrollToPage(3, animate = false)
        waitUntil(message = "last page in view") { app.presence.isOnScreen(pages[3]) }
        assertFalse(app.presence.isOnScreen(pages[0]))
        assertTrue("a page that was left is announced", app.presence.changes.value > before)

        assertNull(app.presence.closedAt(docId))
        harness.close()
        assertFalse(app.presence.isOpen(docId))
        assertFalse(app.presence.isOnScreen(pages[3]))
        assertNotNull(app.presence.closedAt(docId))
    }
}
