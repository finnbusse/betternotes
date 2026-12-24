package de.finnbusse.betternotes.core.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.testContainer
import de.finnbusse.betternotes.testing.waitFor
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A picture that is known is there in the first frame, and gives way to a newer one without a gap. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w400dp-h400dp-mdpi")
class ThumbnailFirstFrameTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val app: AppContainer = testContainer()
    private var page by mutableStateOf(PageEntity("p", "doc", 0, 100f, 100f, PaperTemplate.BLANK, Color.WHITE, 24f, createdAt = 0, modifiedAt = 0))

    @After
    fun tearDown() = app.db.close()

    /** The picture of [page] on the disk is all [color]. */
    private fun store(page: PageEntity, width: Int, color: Int) {
        val file = app.files.thumbFile(page.docId, page.id, page.thumbVersion, width, app.thumbnails.look)
        file.parentFile!!.mkdirs()
        val picture = Bitmap.createBitmap(width, width, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        file.outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun show(width: Int) = compose.setContent { TestApp(app) { PageThumbnail(page, Modifier.size(200.dp), width) } }

    private fun seen(): Int {
        val view = compose.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { view.draw(Canvas(bitmap)) }
        return bitmap.getPixel(100, 100)
    }

    @Test
    fun aPictureOfAnotherWidthStandsInAtOnce() {
        store(page, 64, Color.RED)
        store(page, 128, Color.BLUE)
        runBlocking { app.thumbnails.load(page, 64) }
        compose.mainClock.autoAdvance = false
        show(128)
        assertEquals("in the first frame", Color.RED, seen())
        compose.mainClock.autoAdvance = true
        compose.waitFor("the picture in its own width") { seen() == Color.BLUE }
    }

    @Test
    fun aNewerPictureTakesThePlaceOfTheOldOneInOneFrame() {
        store(page, 64, Color.RED)
        runBlocking { app.thumbnails.load(page, 64) }
        show(64)
        compose.waitForIdle()
        val newer = page.copy(thumbVersion = 1)
        store(newer, 64, Color.BLUE)
        compose.mainClock.autoAdvance = false
        page = newer
        val colors = ArrayList<Int>()
        while (colors.lastOrNull() != Color.BLUE && colors.size < 400) {
            compose.mainClock.advanceTimeByFrame()
            colors += seen()
            Thread.sleep(2)
        }
        assertEquals("never the paper, never a mixture", setOf(Color.RED, Color.BLUE), colors.toSet())
    }

    @Test
    fun aPictureThatIsNotKnownYetFadesIn() {
        store(page, 64, Color.BLUE)
        compose.mainClock.autoAdvance = false
        show(64)
        assertEquals("the paper first", Color.WHITE, seen())
        val colors = LinkedHashSet<Int>()
        repeat(400) {
            if (Color.BLUE in colors) return@repeat
            compose.mainClock.advanceTimeByFrame()
            colors += seen()
            Thread.sleep(2)
        }
        assertEquals(Color.BLUE, colors.last())
        assertNotEquals("in between", 2, colors.size)
    }
}
