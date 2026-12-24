package de.finnbusse.betternotes.feature.editor.render

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.feature.editor.canvas.waitUntil
import de.finnbusse.betternotes.feature.editor.canvas.warmUpNativeGraphics
import de.finnbusse.betternotes.testing.testContainer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode
import java.util.Collections

/** Bitmaps go to the GPU from the thread that made them, a few MB per frame. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GpuUploadsTest {
    private lateinit var app: AppContainer

    @Before
    fun setUp() {
        app = testContainer()
        warmUpNativeGraphics()
    }

    @After
    fun tearDown() = app.db.close()

    @Test
    fun aFrameGetsNoMoreThanItsShare() {
        var now = 5 * GpuUploads.FRAME_NANOS + 1_000_000L
        val perFrame = HashMap<Long, Int>()
        val uploads = GpuUploads(
            prepare = { perFrame.merge(now / GpuUploads.FRAME_NANOS, it.allocationByteCount, Int::plus) },
            nanoTime = { now },
            pause = { nanos -> now += nanos },
        )
        // Three layers of a row of six tiles at once.
        repeat(18) { uploads.upload(Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)) }
        assertEquals("6 MB in each of three frames", listOf(6 shl 20, 6 shl 20, 6 shl 20), perFrame.toSortedMap().values.toList())

        // A picture that is larger than a frame's share has one for itself, and nobody waits after it.
        uploads.upload(Bitmap.createBitmap(2048, 2048, Bitmap.Config.ARGB_8888))
        uploads.upload(Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888))
        assertEquals(listOf(16 shl 20, 1 shl 20), perFrame.toSortedMap().values.toList().takeLast(2))
        assertEquals("one frame after the other", 5L, perFrame.keys.min())
        assertEquals(9L, perFrame.keys.max())
    }

    @Test
    fun aPictureIsOnItsWayBeforeItIsAskedForAgain() {
        val file = app.files.assetFile("doc", "a.png")
        file.parentFile!!.mkdirs()
        file.outputStream().use { Bitmap.createBitmap(300, 200, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }
        val prepared = Collections.synchronizedList(ArrayList<Bitmap>())
        val images = ImageCache(app.context, app.files, 8 shl 20, GpuUploads(prepare = { prepared += it }))
        var loaded = false
        images.onLoaded = { loaded = true }
        val key = images.key("doc", "a.png", 512)
        assertNull(images.get("doc", "a.png", 512, key))
        waitUntil(message = "the image") { loaded }
        val bitmap = images.get("doc", "a.png", 512, key)
        assertNotNull(bitmap)
        assertTrue(prepared.single() === bitmap)
        // What a rasteriser asks for is drawn in software and never uploaded.
        images.clear()
        assertNotNull(images.getBlocking("doc", "a.png", 512))
        assertEquals(1, prepared.size)
    }
}
