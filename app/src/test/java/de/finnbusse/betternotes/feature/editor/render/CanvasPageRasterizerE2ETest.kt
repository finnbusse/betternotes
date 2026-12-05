package de.finnbusse.betternotes.feature.editor.render

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.ElementJson
import de.finnbusse.betternotes.core.model.ImagePayload
import de.finnbusse.betternotes.core.model.TextPayload
import de.finnbusse.betternotes.feature.editor.canvas.isDark
import de.finnbusse.betternotes.feature.editor.canvas.newNotebook
import de.finnbusse.betternotes.feature.editor.canvas.warmUpNativeGraphics
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Thumbnail / export rendering of real engine pages (ink, text, image). */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class CanvasPageRasterizerE2ETest {
    private lateinit var app: AppContainer
    private lateinit var page: PageEntity

    @Before
    fun setUp() {
        warmUpNativeGraphics()
        app = testContainer()
        val doc = newNotebook(app)
        page = runBlocking { app.pages.getFirstPage(doc.id)!! }
        val assets = app.files.assetsDir(doc.id).apply { mkdirs() }
        Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
            .let { b -> File(assets, "red.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        val ep = app.pageStore.acquire(doc.id, page.id)
        val h = ep.handle
        val dirty = FloatArray(4)
        // a thick horizontal stroke at y = 100 from x = 50 to 300
        val s = NativeEngine.strokeBegin(h, NativeEngine.BRUSH_FELT, 0xFF1F1F1F.toInt(), 6f, 0f, 0, 0L)
        val pts = FloatArray(26 * 5) { i -> when (i % 5) { 0 -> 50f + (i / 5) * 10f; 1 -> 100f; 2 -> 0.5f; 3 -> 0f; else -> (i / 5) * 8f } }
        NativeEngine.strokeAdd(s, pts, 26, null, 0)
        assertTrue(NativeEngine.strokeEnd(s, dirty) != 0L)
        val text = ElementJson.encodeToString(TextPayload.serializer(), TextPayload(text = "Hello thumbnails", fontSize = 28f))
        NativeEngine.elementAdd(h, NativeEngine.KIND_TEXT, floatArrayOf(1f, 0f, 0f, 1f, 50f, 300f), 400f, 60f, text, 0L)
        val image = ElementJson.encodeToString(ImagePayload.serializer(), ImagePayload(asset = "red.png"))
        NativeEngine.elementAdd(h, NativeEngine.KIND_IMAGE, floatArrayOf(1f, 0f, 0f, 1f, 400f, 500f), 100f, 100f, image, 0L)
        app.pageStore.markChanged(ep, 0)
        app.pageStore.release(ep)
    }

    @After
    fun tearDown() = app.db.close()

    private fun count(bmp: Bitmap, scale: Float, l: Float, t: Float, r: Float, b: Float, p: (Int) -> Boolean): Int {
        var n = 0
        for (y in (t * scale).toInt() until (b * scale).toInt()) for (x in (l * scale).toInt() until (r * scale).toInt()) if (p(bmp.getPixel(x, y))) n++
        return n
    }

    private fun red(c: Int) = Color.red(c) > 200 && Color.green(c) < 60 && Color.blue(c) < 60

    private fun assertContent(bmp: Bitmap, scale: Float) {
        assertTrue("ink", count(bmp, scale, 60f, 95f, 290f, 105f, ::isDark) > 200 * scale * scale)
        assertTrue("text", count(bmp, scale, 50f, 300f, 450f, 360f, ::isDark) > 100 * scale * scale)
        assertTrue("image", count(bmp, scale, 405f, 505f, 495f, 595f, ::red) > 7000 * scale * scale)
        assertEquals("paper is empty elsewhere", 0, count(bmp, scale, 100f, 650f, 500f, 800f) { !(Color.red(it) > 240 && Color.green(it) > 240 && Color.blue(it) > 240) })
    }

    @Test
    fun renderMakesAThumbnailWithInkTextAndImage() = runBlocking {
        val bmp = app.rasterizer.render(page, 595)
        assertEquals(595, bmp.width)
        assertEquals(842, bmp.height)
        assertContent(bmp, 1f)
    }

    @Test
    fun drawWithVectorInkOntoABitmapCanvas() = runBlocking {
        val bmp = Bitmap.createBitmap(1190, 1684, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.scale(2f, 2f)
        app.rasterizer.draw(canvas, page, RenderOptions(vectorInk = true))
        assertContent(bmp, 2f)
        // raster ink path through draw() as well
        val bmp2 = Bitmap.createBitmap(595, 842, Bitmap.Config.ARGB_8888)
        app.rasterizer.draw(Canvas(bmp2), page, RenderOptions())
        assertContent(bmp2, 1f)
    }
}
