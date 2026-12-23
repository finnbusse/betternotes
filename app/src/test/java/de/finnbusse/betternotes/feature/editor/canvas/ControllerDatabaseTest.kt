package de.finnbusse.betternotes.feature.editor.canvas

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The database refuses a write under an open editor (storage full, busy, closing): the place in
 * the notebook may then not be remembered, but that never takes the app down with ink on the page.
 *
 * `runTest` fails on every exception nobody caught, on whatever thread it was thrown. That is also
 * how such a leftover of one test once failed the next one that used it.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class ControllerDatabaseTest {
    private lateinit var app: AppContainer
    private lateinit var h: CanvasHarness

    @Before
    fun setUp() {
        app = testContainer()
        resetSettings(app)
        h = CanvasHarness(app, newNotebook(app).id)
    }

    @After
    fun tearDown() {
        h.close()
        app.db.close()
    }

    private fun viewState() = runBlocking { app.library.getDocument(h.docId)!!.viewState }

    /** Lets work on other threads finish and report back to the main thread. */
    private fun settleWork() = repeat(20) {
        Thread.sleep(10)
        h.idle()
    }

    @Test
    fun aRefusedWriteLeavesTheEditorAndItsInkAlone() = runTest {
        h.stroke(trace(100f, 100f, 300f, 120f))
        settleWork()
        val before = viewState()
        val sql = app.db.openHelper.writableDatabase
        sql.execSQL("CREATE TRIGGER refuse BEFORE UPDATE OF viewState ON documents BEGIN SELECT RAISE(ABORT, 'storage full'); END")

        // Moving the view schedules the place to be saved a moment later.
        h.pinch(400f, 400f, 200f, 400f)
        h.advance(2_000)
        settleWork()
        assertEquals("the write was refused", before, viewState())

        h.stroke(trace(100f, 300f, 300f, 320f))
        assertEquals(2, h.count(NativeEngine.KIND_STROKE))

        // The next time it works again.
        sql.execSQL("DROP TRIGGER refuse")
        h.pinch(400f, 400f, 400f, 200f)
        h.advance(2_000)
        waitUntil(message = "the place is remembered") { viewState() != before }
    }
}
