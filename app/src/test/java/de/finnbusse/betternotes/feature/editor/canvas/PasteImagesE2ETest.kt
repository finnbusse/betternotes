package de.finnbusse.betternotes.feature.editor.canvas

import android.content.ComponentCallbacks2
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.ImagePayload
import de.finnbusse.betternotes.testing.testContainer
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

/** An image that is pasted into another notebook is really there: its file comes along. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PasteImagesE2ETest {
    private lateinit var app: AppContainer

    @Before
    fun setUp() {
        warmUpNativeGraphics()
        app = testContainer()
        resetSettings(app)
    }

    private fun CanvasHarness.image() = slot().boxes.single { it.element.kind == NativeEngine.KIND_IMAGE }

    /** Red pixels where the image of the page lies. */
    private fun CanvasHarness.reds(): Int {
        val b = image().bounds
        return countPixels(renderPages(), b[0] + 4, b[1] + 4, b[2] - 4, b[3] - 4) { Color.red(it) > 200 && Color.green(it) < 60 }
    }

    /** A notebook with a red picture on its page, which is selected. */
    private fun notebookWithPicture(): CanvasHarness {
        val file = File(app.context.cacheDir, "red.png")
        val src = Bitmap.createBitmap(80, 40, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        file.outputStream().use { src.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val h = CanvasHarness(app, newNotebook(app).id)
        h.controller.insertImage(Uri.fromFile(file))
        waitUntil(message = "image") { h.count(NativeEngine.KIND_IMAGE) == 1 }
        return h
    }

    @Test
    fun aPictureCopiedFromOneNotebookIsShownInAnother() {
        val from = notebookWithPicture()
        val asset = from.image().image!!.asset
        from.controller.copySelection()
        from.close()

        val target = CanvasHarness(app, newNotebook(app).id)
        target.controller.paste(null)
        waitUntil(message = "pasted") { target.count(NativeEngine.KIND_IMAGE) == 1 }
        val own = app.files.assetFile(target.docId, asset)
        assertTrue("the file is in the notebook the image was pasted into", own.isFile)
        assertTrue(own.readBytes().contentEquals(app.files.assetFile(from.docId, asset).readBytes()))
        target.controller.clearSelection()
        waitUntil(message = "image pixels") { target.reds() > 500 }

        // and it stays when the notebook it came from is gone for good
        app.files.deleteDocument(from.docId)
        target.controller.images.clear()
        waitUntil(message = "image pixels without the source") { target.reds() > 500 }
        target.close()
    }

    @Test
    fun pastingInTheSameNotebookHappensAtOnce() {
        val h = notebookWithPicture()
        h.controller.copySelection()
        h.controller.paste(null)
        assertEquals(2, h.count(NativeEngine.KIND_IMAGE))
        h.close()
    }

    @Test
    fun nothingIsPastedWhenThePictureIsGone() {
        val from = notebookWithPicture()
        val asset = from.image().image!!.asset
        from.controller.copySelection()
        from.close()
        val target = CanvasHarness(app, newNotebook(app).id)
        assertTrue(app.files.assetFile(from.docId, asset).delete())
        target.controller.paste(null)
        repeat(20) { target.advance(50) }
        assertEquals(0, target.count(NativeEngine.KIND_IMAGE))
        target.close()
    }

    /** Up to 1.1 the file stayed behind; such a page gets it back when it is shown. */
    @Test
    fun aPicturePastedByAnOlderVersionFindsItsFileAgain() {
        val from = notebookWithPicture()
        val asset = from.image().image!!.asset
        val target = CanvasHarness(app, newNotebook(app).id)
        assertTrue(app.files.assetFile(from.docId, asset).isFile)
        target.controller.insertSticker(ImagePayload.STICKER_PREFIX + "arrow_curve") // a page with an image element ...
        val item = target.image()
        val payload = item.element.payload.replace(ImagePayload.STICKER_PREFIX + "arrow_curve", asset) // ... that names the picture
        assertTrue(NativeEngine.elementSetPayload(target.handle, item.id, payload))
        target.controller.undo()
        target.controller.redo()
        target.controller.clearSelection()
        waitUntil(message = "healed") { target.reds() > 200 }
        assertTrue(app.files.assetFile(target.docId, asset).isFile)
        from.close()
        target.close()
    }

    @Test
    fun aDeletedNotebookIsNotBroughtBackForAPicture() {
        val from = notebookWithPicture()
        val gone = newNotebook(app).id
        app.files.deleteDocument(gone)
        assertFalse(app.files.ensureAsset(gone, from.image().image!!.asset))
        assertFalse(app.files.peekDocDir(gone).exists())
        from.close()
    }

    /** Leaving the app for a moment does not throw the page away. */
    @Test
    @Suppress("DEPRECATION")
    fun thePageIsStillThereAfterSwitchingApps() {
        val h = CanvasHarness(app, newNotebook(app).id)
        h.stroke(trace(100f, 100f, 200f, 100f))
        h.renderPages()
        val shown = h.controller.tiles.usedBytes
        assertTrue(shown > 0)
        h.view.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        assertTrue("tiles on screen are kept", h.controller.tiles.usedBytes > 0)
        h.view.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        assertEquals(0L, h.controller.tiles.usedBytes)
        h.close()
    }
}
