package de.finnbusse.betternotes.feature.editor

import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.engine.PageStore
import de.finnbusse.betternotes.feature.editor.canvas.waitUntil
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.WatchedDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The editor behind another app: it asks for nothing any more, and what was written is on disk. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
internal class CoveredEditorTest : SplitViewTestBase() {
    private val database = WatchedDatabase()

    @Before
    fun setUp() = setUp(container = database.container())

    private fun cover() = compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)

    @Test
    fun aCoveredEditorReadsNothingForTheScreen() {
        show(SplitViewState())
        compose.onNodeWithText("Vokabeln").assertIsDisplayed()
        // It does ask while it is seen; otherwise the count below would say nothing.
        database.forget()
        rename("Vokabeln A")
        waitUntil(message = "the tabs are read") { compose.waitForIdle(); database.queries(TABS) == 1 }

        cover()
        database.forget()
        for (i in 1..20) rename("Vokabeln $i")
        assertEquals(0, database.queries(TABS))

        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        waitUntil(message = "the new title") { compose.waitForIdle(); runCatching { compose.onNodeWithText("Vokabeln 20").assertIsDisplayed() }.isSuccess }
        assertEquals(1, database.queries(TABS))
    }

    @Test
    fun aCoveredListOfNotebooksIsNotReadAgain() {
        show(SplitViewState())
        compose.onNodeWithContentDescription(text(R.string.editor_tab_open)).performClick()
        waitUntil(message = "the list") { compose.waitForIdle(); database.queries(NOTEBOOKS) >= 2 }
        cover()
        database.forget()
        for (i in 1..20) rename("Vokabeln $i")
        assertEquals(0, database.queries(NOTEBOOKS))
    }

    private fun rename(title: String) {
        runBlocking { app.library.renameDocument(b.id, title) }
        // Room tells its flows about a change from another thread.
        repeat(5) {
            Thread.sleep(5)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun coveringTheEditorSavesAtOnce() {
        // A store that never saves on its own after a pause: what reaches the disk was sent there.
        val nobody = CoroutineScope(Job().apply { cancel() })
        val store = PageStore(app.files, app.db.pageDao(), app.db.documentDao(), nobody)
        AppContainer::class.java.getDeclaredField("pageStore\$delegate").apply { isAccessible = true }.set(app, lazyOf(store))
        show(SplitViewState())
        val page = left().controller.pages.value[0]
        write(left(), line(100f))
        Thread.sleep(50)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("not on disk yet", store.hasUnsavedChanges(a.id))
        cover()
        waitUntil(message = "the page is on disk") { !store.hasUnsavedChanges(a.id) }
        assertTrue(app.files.pageFile(a.id, page.id).length() > 0)
    }

    private companion object {
        const val TABS = "FROM open_tabs"
        const val NOTEBOOKS = "FROM documents WHERE trashedAt IS NULL"
    }
}
