package de.finnbusse.betternotes.feature.library

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.model.DocumentType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.abs

/** What is let go is done at once, and only its picture still flies. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1280dp-h800dp-land-mdpi")
class DragMotionTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val stage = LibraryStage(compose)

    private fun folderOf(title: String): String? = stage.document(title).folderId?.let { id -> runBlocking { stage.app.library.getFolder(id)?.name } }

    /** The database works on its own threads; the clock of the pictures stands still meanwhile. */
    private fun waitWithoutFrames(message: String, condition: () -> Boolean) {
        repeat(200) {
            if (condition()) return
            ShadowLooper.idleMainLooper()
            Thread.sleep(10)
        }
        throw AssertionError(message)
    }

    /** Takes the notebook [title] and holds it over the picture of the folder [folder]. */
    private fun holdOver(title: String, folder: String) = with(stage) {
        val from = at(title)!!.center
        hold(from)
        drag(at(folder)!!.center + Offset(0f, -60f) - from)
    }

    @Test
    fun theNotebookIsInTheFolderBeforeItsPictureIs() = with(stage) {
        val algebra = "Lineare Algebra – Zusammenfassung"
        show()
        holdOver(algebra, "Reisen")
        assertEquals("taken, and over the folder", listOf(HapticFeedbackType.LongPress, HapticFeedbackType.SegmentTick), felt)
        assertEquals(null, folderOf(algebra))
        release()
        waitWithoutFrames("it is not in the folder") { folderOf(algebra) == "Reisen" }
        assertEquals("the picture has not moved yet", 2, felt.size)
        framesUntil("the folder to take it", max = 40) { felt.size > 2 }
        settle()
        assertEquals("once", listOf(HapticFeedbackType.LongPress, HapticFeedbackType.SegmentTick, HapticFeedbackType.Confirm), felt)
        assertEquals(null, at(algebra))
    }

    @Test
    fun aHeldNotebookMovesByItselfNotByComposing() = with(stage) {
        show()
        hold(at("Biologie LK")!!.center)
        drag(Offset(-60f, 80f))
        val changes = changes { drag(Offset(-120f, 20f), steps = 30) }
        assertTrue("$changes changes in 30 frames", changes <= 3)
        release()
        settle()
    }

    @Test
    fun theNextOneCanBeTakenWhileTheLastOneStillFlies() = with(stage) {
        show()
        holdOver("Biologie LK", "Reisen")
        release()
        repeat(3) { frame() }
        holdOver("Rezepte", "Uni")
        release()
        settle()
        assertEquals("Reisen", folderOf("Biologie LK"))
        assertEquals("Uni", folderOf("Rezepte"))
    }

    @Test
    fun letGoAnywhereElseItGoesHomeAlsoWhenTheListWentOn() = with(stage) {
        show(list = true)
        val before = at("Biologie LK")!!
        hold(before.center)
        // Near the lower end the list goes on by itself.
        drag(Offset(0f, 790f - before.center.y))
        repeat(60) { frame() }
        assertTrue("the list went on", at("Biologie LK").let { it == null || it.top < before.top - 20f })
        drag(Offset(300f, -300f))
        release()
        settle(20)
        assertEquals(null, folderOf("Biologie LK"))
        assertEquals(listOf(HapticFeedbackType.LongPress), felt.filter { it != HapticFeedbackType.SegmentTick })
        // It is itself again: a tap opens it.
        pull(400f)
        settle()
        tap(at("Biologie LK")!!.center)
        settle(4)
        assertEquals(listOf("Biologie LK"), opened)
    }

    @Test
    fun fromFarAwayNothingSwingsOutAtTheOtherSideOfTheFolder() = with(stage) {
        show(list = true)
        button("Sortieren und mehr").performClick()
        settle(4)
        first("Auswählen").performClick()
        settle(4)
        last("Biologie LK").performClick()
        last("Rezepte").performClick()
        settle(4)
        val from = at("Biologie LK")!!.center
        hold(from)
        // Near the end of the row, far from the small picture of the folder at its start.
        drag(Offset(1150f, at("Reisen")!!.center.y) - from)
        repeat(20) { frame() }
        release()
        val way = ArrayList<Float>()
        repeat(80) {
            frame()
            at("2")?.let { way += it.center.x }
        }
        assertTrue("it flew there: $way", way.size > 10 && way.first() - way.last() > 300f)
        assertTrue("and not beyond: $way", way.min() > way.last() - 6f)
        settle()
        assertEquals(listOf("Reisen", "Reisen"), listOf(folderOf("Biologie LK"), folderOf("Rezepte")))
    }

    /** The folder may lie where the message comes up. */
    @Test
    fun theMessageComesOnceThePictureIsInTheFolder() = with(stage) {
        show()
        holdOver("Biologie LK", "Reisen")
        release()
        waitWithoutFrames("it is not in the folder") { folderOf("Biologie LK") == "Reisen" }
        framesUntil("the message", max = 60) {
            has("Nach „Reisen“ verschoben").also { said -> assertTrue("it is still flying", !said || HapticFeedbackType.Confirm in felt) }
        }
        settle()
    }

    @Test
    fun whatIsSelectedGoesTogether() = with(stage) {
        show()
        button("Sortieren und mehr").performClick()
        settle(4)
        first("Auswählen").performClick()
        settle(4)
        last("Biologie LK").performClick()
        last("Rezepte").performClick()
        settle(4)
        holdOver("Biologie LK", "Reisen")
        assertTrue("their number is on the picture", has("2"))
        release()
        repeat(80) {
            frame()
            Thread.sleep(2)
            assertEquals("the bar goes as it is", 0, count("0 ausgewählt"))
        }
        settle()
        assertEquals(listOf("Reisen", "Reisen"), listOf(folderOf("Biologie LK"), folderOf("Rezepte")))
    }

    private fun whileTheDatabaseIsBusy(block: () -> Unit) {
        val busy = CountDownLatch(1)
        val done = CountDownLatch(1)
        val work = thread {
            stage.app.db.runInTransaction {
                busy.countDown()
                done.await(30, TimeUnit.SECONDS)
            }
        }
        busy.await(10, TimeUnit.SECONDS)
        try {
            block()
        } finally {
            done.countDown()
            work.join()
        }
    }

    /** What the folder shows and where the notebook is does not depend on how long writing it takes. */
    @Test
    fun aBusyDatabaseIsNotToBeSeen() = with(stage) {
        show()
        val folder = at("Reisen")!!.let { Rect(it.left + 10f, it.top + 10f, it.right - 10f, it.top + 130f) }
        val card = at("Biologie LK")!!
        val empty = picture(folder)
        holdOver("Biologie LK", "Reisen")
        repeat(20) { frame() }
        val away = picture(card)
        whileTheDatabaseIsBusy {
            release()
            framesUntil("the picture to arrive", max = 60) { felt.size > 2 }
            repeat(60) { frame() }
            val filled = differs(picture(folder), empty)
            assertTrue("it lies in the folder: $filled", filled > 0.1f)
            assertEquals("and has not come back to where it was", 0f, differs(picture(card), away), 0.01f)
        }
        val before = picture(folder)
        settle()
        assertEquals("nothing happens when it is written", 0f, differs(picture(folder), before), 0.01f)
        assertEquals("Reisen", folderOf("Biologie LK"))
        assertEquals(null, at("Biologie LK"))
    }

    private fun picture(place: Rect): Bitmap =
        compose.onRoot().captureToImage().asAndroidBitmap().copy(Bitmap.Config.ARGB_8888, false)
            .let { Bitmap.createBitmap(it, place.left.toInt(), place.top.toInt(), place.width.toInt(), place.height.toInt()) }

    /** How much of [a] looks different in [b], 0..1. */
    private fun differs(a: Bitmap, b: Bitmap): Float {
        fun px(bitmap: Bitmap) = IntArray(bitmap.width * bitmap.height).also { bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height) }
        val x = px(a)
        val y = px(b)
        fun channel(at: Int, shift: Int) = abs((x[at] shr shift and 255) - (y[at] shr shift and 255))
        return x.indices.count { maxOf(channel(it, 0), channel(it, 8), channel(it, 16)) > 12 } / x.size.toFloat()
    }

    /** Taken where the list cuts it off, a card comes out from under that edge and goes back under it. */
    @Test
    fun whatIsCutOffNeverLiesOnTheTitleAndNeverPops() = with(stage) {
        show { repeat(24) { library.createDocument(DocumentType.NOTEBOOK, "Heft $it") } }
        pull(-430f)
        settle()
        // Down to where the list begins: that may scroll meanwhile.
        val header = Rect(264f, 20f, 1250f, 86f)
        val name = (0..23).map { "Heft $it" }.first { title -> at(title).let { it != null && it.top > 125f && it.top < 230f } }
        val clean = picture(header)
        val from = at(name)!!.center
        hold(from)
        assertEquals("on its card it is as much as that is", 0f, differs(picture(header), clean), 0.001f)
        // Up over the title, and let go there.
        val lifted = ArrayList<Float>()
        val to = Offset(from.x, 150f)
        repeat(8) {
            drag((to - from) / 8f, steps = 1)
            lifted += differs(picture(header), clean)
        }
        repeat(4) { frame() }
        val held = differs(picture(header), clean)
        assertTrue("in the hand it lies on everything: $held", held > 0.01f)
        assertTrue("it does not appear all at once: $held, $lifted", lifted.first() < held / 2f)
        release()
        val way = List(50) {
            frame()
            differs(picture(header), clean)
        }
        val under = way.indexOf(0f)
        assertTrue("it is under the edge as soon as it is back: $held, $way", under in 2..8 && way.drop(under).all { it == 0f })
        assertTrue("and slips there, it does not vanish: $held, $way", way[under - 1] < held / 2f)
    }
}
