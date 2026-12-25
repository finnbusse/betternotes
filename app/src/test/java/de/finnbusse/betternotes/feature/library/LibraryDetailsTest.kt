package de.finnbusse.betternotes.feature.library

import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The small things of the library that can be measured: where something stands, and what a tap does not do. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1707dp-h971dp-land-hdpi")
class LibraryDetailsTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val stage = LibraryStage(compose)

    private val density get() = compose.activity.resources.displayMetrics.density

    /** px in dp, to a tenth. */
    private val Float.dp get() = Math.round(this / density * 10) / 10f

    private fun choose() = with(stage) {
        button("Sortieren und mehr").performClick()
        settle(6)
        last("Auswählen").performClick()
        settle(6)
    }

    @Test
    fun aFolderDoesNotEndTheChoice() = with(stage) {
        show()
        choose()
        last("Biologie LK").performClick()
        settle(6)
        val privat = at("Privat")!!.center
        tap(privat)
        settle()
        assertNull("no folder is opened", nav.folderId)
        assertTrue("the notebook is still chosen", has("1 ausgewählt"))
        // What is held over it goes in all the same.
        hold(at("Biologie LK")!!.center + Offset(0f, -60f * density))
        drag(privat - at("Biologie LK")!!.center + Offset(0f, 20f * density))
        settle(4)
        release()
        settle(20)
        assertEquals(ids.privat, document("Biologie LK").folderId)
        button("Auswahl beenden").takeIf { says("Auswahl beenden") > 0 }?.performClick()
        settle()
        last("Privat").performClick()
        settle()
        assertEquals(ids.privat, nav.folderId)
    }

    @Test
    fun theTilesOfAMenuHaveRoomForTheirWords() = with(stage) {
        show()
        openMenuOf("Biologie LK")
        val row = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Role)).fetchSemanticsNodes().filter { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == "Verschieben" }
        }
        assertEquals(93.3f, row.single().boundsInRoot.width.dp, 0.4f)
    }
}
