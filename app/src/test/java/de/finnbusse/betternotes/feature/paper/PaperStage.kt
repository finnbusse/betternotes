package de.finnbusse.betternotes.feature.paper

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.github.takahirom.roborazzi.captureScreenRoboImage
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.model.OwnPaper
import de.finnbusse.betternotes.core.model.OwnSheet
import de.finnbusse.betternotes.core.ui.theme.accentColorScheme
import de.finnbusse.betternotes.feature.library.LibraryNavigator
import de.finnbusse.betternotes.feature.library.LibraryShell
import de.finnbusse.betternotes.feature.library.LibraryTestData
import de.finnbusse.betternotes.feature.library.components.LocalLibraryClock
import de.finnbusse.betternotes.feature.pdf.OwnPapers
import de.finnbusse.betternotes.feature.pdf.PaperResult
import de.finnbusse.betternotes.feature.pdf.RemovedPaper
import de.finnbusse.betternotes.testing.TestApp
import kotlinx.coroutines.flow.MutableStateFlow
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/** A phone 384 dp wide, as many are whose display is set a little larger than it was delivered. */
internal const val PHONE = "de-w384dp-h832dp-port-369dpi"
internal const val NARROW_PHONE = "de-w360dp-h800dp-port-xhdpi"
internal const val WIDE_PHONE = "de-w411dp-h891dp-port-420dpi"
internal const val LARGE_TABLET = "de-w1707dp-h971dp-land-hdpi"

/** The colours of a phone with a blue wallpaper; without it the ink of the app. */
@Composable
internal fun Wallpaper(blue: Boolean, dark: Boolean, content: @Composable () -> Unit) {
    if (!blue) return content()
    MaterialExpressiveTheme(accentColorScheme(androidx.compose.ui.graphics.Color(0xFF3F6FD8), dark), content = content)
}

/** The library with its sheets, for everything that has to do with choosing a paper. */
internal class PaperStage(private val rule: ComposeContentTestRule, val app: AppContainer) {
    val opened = ArrayList<String>()

    fun library(dark: Boolean = false, blue: Boolean = false) {
        LibraryTestData.seed(app)
        rule.setContent {
            TestApp(app, dark) {
                Wallpaper(blue, dark) {
                    CompositionLocalProvider(LocalLibraryClock provides LibraryTestData.clock) {
                        LibraryShell(LibraryNavigator(), onOpenDocument = { id, _ -> opened += id })
                    }
                }
            }
        }
        settle()
    }

    fun settle(rounds: Int = 12) {
        repeat(rounds) {
            rule.waitForIdle()
            Thread.sleep(25)
            ShadowLooper.idleMainLooper(60, TimeUnit.MILLISECONDS)
        }
        rule.waitForIdle()
    }

    /** Opens the sheet for a new one from the start screen, which says less about it on a phone. */
    fun new(vararg names: String) = tap(names.first(::shown))

    private fun said(words: String) = hasText(words) or hasContentDescription(words)

    /** What lies uppermost of all that says [words] and can be tapped. */
    fun find(words: String): SemanticsNodeInteraction =
        rule.onAllNodes(said(words) and SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick)).onLast()

    fun tap(words: String) {
        val node = find(words)
        runCatching { node.performScrollTo() }
        node.performClick()
        settle()
    }

    fun shown(words: String): Boolean = rule.onAllNodes(said(words)).fetchSemanticsNodes().isNotEmpty()

    fun chosen(words: String): Boolean = find(words).fetchSemanticsNode().config.let {
        it.getOrNull(SemanticsProperties.Selected) == true || it.getOrNull(SemanticsProperties.ToggleableState)?.toString() == "On"
    }

    fun field(words: String): SemanticsNodeInteraction = rule.onAllNodes(hasSetTextAction() and hasContentDescription(words)).onLast()

    fun keep(name: String) {
        settle()
        captureScreenRoboImage("build/outputs/roborazzi/papier/$name.png")
    }
}

/** Puts [papers] in the place of the collection of this app. */
internal fun AppContainer.withPapers(papers: OwnPapers) = put("ownPapers", papers)

/** Puts [value] in the place of the lazy [part] of this app. */
internal fun AppContainer.put(part: String, value: Any) = javaClass.getDeclaredField("$part\$delegate").apply { isAccessible = true }.set(this, lazyOf(value))

/** A collection in memory; its sheets look like letter paper. */
internal class PapersInMemory(vararg first: OwnPaper) : OwnPapers {
    override val papers = MutableStateFlow(first.toList())
    val forgotten = ArrayList<String>()
    var next: PaperResult? = null

    override fun has(id: String) = papers.value.any { it.id == id }
    override suspend fun add(uri: Uri, onProgress: (Float) -> Unit): PaperResult = next!!.also { if (it is PaperResult.Added) papers.value += it.paper }

    override suspend fun picture(sheet: OwnSheet, widthPx: Int): Bitmap? = if (has(sheet.paper)) letterhead(sheet, widthPx) else null

    private fun letterhead(sheet: OwnSheet, widthPx: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(widthPx, (widthPx * sheet.height / sheet.width).toInt(), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val ink = Paint(Paint.ANTI_ALIAS_FLAG)
        canvas.drawColor(Color.WHITE)
        canvas.scale(widthPx / sheet.width, widthPx / sheet.width)
        if (sheet.page == 0) {
            ink.color = 0xFF1F5E9C.toInt()
            canvas.drawRoundRect(48f, 40f, 104f, 96f, 14f, 14f, ink)
            ink.textSize = 30f
            canvas.drawText("Muster GmbH", 120f, 79f, ink)
        }
        ink.color = 0xFFB9C6D6.toInt()
        canvas.drawRect(48f, sheet.height - 70f, sheet.width - 48f, sheet.height - 68f, ink)
        return bitmap
    }

    override suspend fun choose(id: String, page: Int) = change(id) { it.copy(chosen = page) }
    override suspend fun rename(id: String, name: String) = change(id) { it.copy(name = name) }
    override suspend fun remove(id: String): RemovedPaper? = papers.value.firstOrNull { it.id == id }?.let {
        papers.value -= it
        RemovedPaper(it)
    }

    override suspend fun putBack(removed: RemovedPaper) {
        papers.value += removed.paper
    }

    override suspend fun forget(removed: RemovedPaper) {
        forgotten += removed.paper.id
    }

    private fun change(id: String, to: (OwnPaper) -> OwnPaper) {
        papers.value = papers.value.map { if (it.id == id) to(it) else it }
    }

    companion object {
        fun letter(id: String = "ab12", name: String = "Briefpapier", pages: Int = 2, width: Float = 595f, height: Float = 842f) =
            OwnPaper(id, name, List(pages) { OwnSheet(id, it, width, height) })
    }
}
