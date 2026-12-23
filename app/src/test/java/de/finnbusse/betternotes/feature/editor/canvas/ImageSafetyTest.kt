package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.DurableFiles
import de.finnbusse.betternotes.feature.editor.chrome.UserStickers
import de.finnbusse.betternotes.feature.settings.backup.BackupFiles
import de.finnbusse.betternotes.testing.testContainer
import java.io.File
import java.io.IOException
import java.nio.file.StandardWatchEventKinds.ENTRY_CREATE
import java.nio.file.StandardWatchEventKinds.ENTRY_MODIFY
import java.nio.file.WatchEvent
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

/**
 * Images and stickers (`docs/DATA-SAFETY.md`): a file with the name a page refers to is complete
 * from the moment it exists.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ImageSafetyTest {
    private val app: AppContainer = testContainer()
    private val assets = app.files.assetsDir("doc")

    @After
    fun tearDown() {
        app.scope.cancel()
        app.db.close()
    }

    private fun picture(w: Int, h: Int) = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
        for (x in 0 until w step 3) for (y in 0 until h step 2) setPixel(x, y, Color.rgb(x and 255, y and 255, 90))
    }

    private fun pictureFile(w: Int, h: Int): File =
        File(app.context.cacheDir, "picture-$w.png").apply { outputStream().use { picture(w, h).compress(Bitmap.CompressFormat.PNG, 100, it) } }

    /** Names in [dir] whose content changed while [work] ran, and those that appeared. */
    private fun watch(dir: File, work: () -> Unit): Pair<Set<String>, Set<String>> {
        val changed = HashSet<String>()
        val appeared = HashSet<String>()
        dir.toPath().fileSystem.newWatchService().use { watcher ->
            dir.toPath().register(watcher, ENTRY_CREATE, ENTRY_MODIFY)
            work()
            while (true) {
                val key = watcher.poll(300, TimeUnit.MILLISECONDS) ?: break
                for (event: WatchEvent<*> in key.pollEvents()) {
                    (if (event.kind() == ENTRY_MODIFY) changed else appeared) += event.context().toString()
                }
                key.reset()
            }
        }
        return changed to appeared
    }

    @Test
    fun anImageIsNeverThereInPart() {
        val asItIs = pictureFile(300, 200)
        val tooLarge = pictureFile(ImageImport.MAX_SIDE + 200, 40)
        for (source in listOf(asItIs, tooLarge)) {
            var imported: ImageImport.Imported? = null
            val (changed, appeared) = watch(assets) { imported = ImageImport.importUri(app.context, Uri.fromFile(source), assets) }
            val name = imported!!.name
            assertTrue("$appeared", name in appeared)
            assertFalse("$name was written in place", name in changed)
            assertTrue(File(assets, name).length() > 0)
            if (source == asItIs) assertArrayEquals(source.readBytes(), File(assets, name).readBytes())
        }
        assertEquals("nothing else is left", 2, assets.list()!!.size)
    }

    @Test
    fun aStickerIsNeverThereInPart() = runBlocking {
        val stickers = UserStickers(app.files)
        var saved: File? = null
        val (changed, appeared) = watch(app.files.stickersDir) { runBlocking { saved = stickers.save(picture(200, 200)) } }
        assertTrue(saved!!.name in appeared)
        assertFalse(saved!!.name in changed)
        assertEquals(listOf(saved!!), stickers.list())
        // A picture that cannot be written is no sticker.
        assertNull(stickers.save(picture(8, 8).apply { recycle() }))
        assertEquals(listOf(saved!!.name), app.files.stickersDir.list()!!.toList())
    }

    @Test
    fun aFileThatCouldNotBeWrittenIsNotThere() {
        val to = File(assets, "a.png")
        try {
            DurableFiles.write(to) { output ->
                output.write(ByteArray(1000))
                assertFalse("not before it is complete", to.exists())
                throw IOException("no space")
            }
            fail("the caller has to know")
        } catch (e: IOException) {
            assertEquals("no space", e.message)
        }
        assertEquals(0, assets.list()!!.size)
        // What was there before stays.
        to.writeText("before")
        runCatching { DurableFiles.write(to) { throw IOException("no space") } }
        assertEquals("before", to.readText())
        DurableFiles.write(to) { it.write("after".toByteArray()) }
        assertEquals("after", to.readText())
    }

    @Test
    fun whatAnInterruptedImportLeftIsNotBackedUpAndGoesLater() {
        val now = File(assets, ".import-now.part").apply { writeText("half of an image") }
        val old = File(assets, ".import-old").apply { writeText("half of an image"); setLastModified(1_000) }
        val image = File(assets, "real.png").apply { writeText("whole"); setLastModified(1_000) }
        assertFalse(BackupFiles.belongs(now))
        assertNotNull(ImageImport.importUri(app.context, Uri.fromFile(pictureFile(20, 20)), assets))
        assertTrue(now.exists() && image.exists())
        assertFalse(old.exists())
    }
}
