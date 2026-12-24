package de.finnbusse.betternotes.core.ui

import android.app.Application
import android.content.ComponentCallbacks2
import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

/** The thumbnails kept in memory are given back when Android asks for memory, and come back from the disk. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ThumbnailMemoryTest {
    private lateinit var app: AppContainer
    private lateinit var pages: List<PageEntity>

    @Before
    fun setUp() {
        app = testContainer()
        pages = List(10) { i ->
            PageEntity("p$i", "doc", i, 595f, 595f, PaperTemplate.BLANK, 0, 24f, createdAt = 0, modifiedAt = 0)
        }
        val picture = Bitmap.createBitmap(WIDTH, WIDTH, Bitmap.Config.ARGB_8888)
        for (page in pages) {
            val file = app.files.thumbFile(page.docId, page.id, page.thumbVersion, WIDTH, app.thumbnails.look)
            file.parentFile!!.mkdirs()
            file.outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @After
    fun tearDown() = app.db.close()

    private fun load() = runBlocking { for (page in pages) assertNotNull(app.thumbnails.load(page, WIDTH)) }

    /** MB of thumbnails in memory: each is 4 MB. */
    private fun inMemory() = 4 * pages.count { app.thumbnails.peek(it, WIDTH) != null }

    @Test
    fun androidGetsTheMemoryItAsksFor() {
        val application = app.context as Application
        load()
        assertEquals(40, inMemory())
        application.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        assertEquals("out of sight: the latest stay", 12, inMemory())
        assertNotNull(app.thumbnails.peek(pages.last(), WIDTH))
        load()
        application.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        assertEquals("in the background", 0, inMemory())
        load()
        assertEquals("from the disk", 40, inMemory())
        application.onLowMemory()
        assertEquals("short of memory", 0, inMemory())
    }

    private companion object {
        const val WIDTH = 1024
    }
}
