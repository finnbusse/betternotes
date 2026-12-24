package de.finnbusse.betternotes.feature.library

import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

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
        settle()
        assertEquals(listOf("Reisen", "Reisen"), listOf(folderOf("Biologie LK"), folderOf("Rezepte")))
    }
}
