package de.finnbusse.betternotes.feature.share

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureScreenRoboImage
import de.finnbusse.betternotes.MainActivity
import de.finnbusse.betternotes.app.LibraryState
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.model.AccentColor
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.ThemeMode
import de.finnbusse.betternotes.core.ui.theme.BetterNotesTheme
import de.finnbusse.betternotes.feature.widget.WidgetTestLibrary
import de.finnbusse.betternotes.testing.Backdrops
import de.finnbusse.betternotes.testing.waitFor
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The sheet over the app the files come from, and the notebook they went to (`share_*.png`). */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1280dp-h800dp-land-mdpi")
class SharePicturesTest : ShareTestBase() {
    /** The worksheet as some other app shows it. */
    private class Viewer(context: Context, private val night: Boolean) : View(context) {
        override fun onDraw(canvas: Canvas) {
            canvas.drawColor(if (night) 0xFF202124.toInt() else 0xFFE4E6EA.toInt())
            val w = width.toFloat()
            val scale = (w * 0.86f / 595f).coerceAtMost(1.25f)
            canvas.save()
            canvas.translate((w - 595f * scale) / 2f, 72f * resources.displayMetrics.density)
            canvas.scale(scale, scale)
            canvas.clipRect(0f, 0f, 595f, 842f)
            Backdrops.printedPage(canvas, bar = true)
            canvas.restore()
            canvas.drawRect(0f, 0f, w, 56f * resources.displayMetrics.density, Paint().apply { color = if (night) 0xFF2B2C30.toInt() else Color.WHITE })
        }
    }

    private fun sheet(name: String, vararg uris: Uri, type: String = "application/pdf", night: Boolean = false, waitFor: String, then: () -> Unit = {}) {
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            val share = IncomingShare.of(app, null, uris.toList(), type)
            scenario.onActivity { activity ->
                activity.enableEdgeToEdge()
                activity.setContent {
                    AndroidView({ Viewer(it, night) }, Modifier.fillMaxSize())
                    BetterNotesTheme(if (night) ThemeMode.DARK else ThemeMode.LIGHT, dynamicColor = false, accent = AccentColor.INK) {
                        CompositionLocalProvider(LocalAppContainer provides app) { ShareSheet(share, onDismiss = {}) }
                    }
                }
            }
            waitForText(waitFor)
            then()
            // The covers are drawn beside the main thread.
            settle(40)
            captureScreenRoboImage("build/outputs/roborazzi/$name.png")
            share.discard()
        }
    }

    private fun worksheet() = pdf("AB 07 Integralfunktion.pdf")

    private fun photo(name: String = "IMG_20261223_101502.jpg"): Uri = picture(name, 300, 400)

    @Test
    fun aPdfOnATabletLyingAndDark() {
        library.seed()
        sheet("share_pdf_tablet", worksheet(), waitFor = "Nach Seite 12")
        sheet("share_pdf_tablet_dark", worksheet(), night = true, waitFor = "Nach Seite 12")
    }

    @Test
    @Config(qualifiers = PHONE)
    fun aPdfOnAPhoneUprightAndDark() {
        library.seed()
        sheet("share_pdf_phone", worksheet(), waitFor = "Nach Seite 12")
        sheet("share_pdf_phone_dark", worksheet(), night = true, waitFor = "Nach Seite 12")
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-port-xhdpi")
    fun aPdfInEnglish() {
        library.seed()
        sheet("share_pdf_phone_english", worksheet(), waitFor = "After page 12")
    }

    @Test
    fun aPhotoOnATablet() {
        library.seed()
        sheet("share_photo_tablet", photo(), type = "image/jpeg", waitFor = "Auf Seite 12 legen")
    }

    @Test
    @Config(qualifiers = PHONE)
    fun severalPhotosOnAPhone() {
        library.seed()
        sheet("share_photos_phone", *Array(3) { photo("$it.jpg") }, type = "image/*", waitFor = "3 Dateien")
        library.open(library.id(WidgetTestLibrary.IDEAS), ago = 1)
        sheet("share_photos_board_phone", *Array(3) { photo("$it.jpg") }, type = "image/*", waitFor = "Auf das Whiteboard")
    }

    @Test
    fun withoutNotebooksOnATablet() = sheet("share_no_notebooks_tablet", worksheet(), waitFor = "Neues Notizheft")

    @Test
    @Config(qualifiers = PHONE)
    fun withoutNotebooksOnAPhone() = sheet("share_no_notebooks_phone", worksheet(), night = true, waitFor = "Neues Notizheft")

    @Test
    @Config(qualifiers = "de-w360dp-h640dp-port-xhdpi")
    fun longNamesOnASmallPhone() {
        library.seed()
        library.open(library.id(WidgetTestLibrary.LONG), ago = 1)
        sheet("share_long_names_small_phone", OtherApp.offer("Arbeitsblatt zur Plattentektonik und zum Vulkanismus in Island (Lösung).jpg", OtherApp.files.getValue(photo().lastPathSegment!!).readBytes()), type = "image/jpeg", waitFor = "Auf Seite 102 legen")
    }

    @Test
    fun whileItIsBroughtThere() {
        library.seed()
        OtherApp.hold = CountDownLatch(1)
        sheet("share_working_tablet", worksheet(), waitFor = "Nach Seite 12") {
            tap(WidgetTestLibrary.ANALYSIS)
            letPass(1_000)
            waitForText("Wird eingefügt …")
        }
    }

    @Test
    @Config(qualifiers = PHONE)
    fun aLockedPdf() {
        library.seed()
        sheet("share_locked_phone", pdf("Zeugnis.pdf", fixture = "locked.pdf"), waitFor = "Dieses PDF ist geschützt")
    }

    @Test
    fun aLibraryThatStaysClosed() {
        app.libraryState.value = LibraryState.BLOCKED
        try {
            sheet("share_closed_tablet", worksheet(), waitFor = "Erneut versuchen")
        } finally {
            app.libraryState.value = LibraryState.READY
        }
    }

    @Test
    fun anotherNotebook() {
        library.seed()
        sheet("share_other_notebook_tablet", worksheet(), waitFor = "Nach Seite 12") {
            tap("Anderes Heft …")
            waitForText("Zuletzt geöffnet")
        }
    }

    @Test
    fun theNotebookWithTheNewPages() {
        Backdrops.fakePdf(app, Backdrops.FakePdf { _, _, canvas -> Backdrops.printedPage(canvas, w = 600f, h = 800f, bar = true) })
        val maths = library.add(WidgetTestLibrary.ANALYSIS, 5, pages = 4, last = 2, ink = WidgetTestLibrary::integrals)
        runBlocking { app.settings.update { it.copy(dynamicColor = false, accent = AccentColor.INK) } }
        val intent = share(worksheet()).use {
            tap(WidgetTestLibrary.ANALYSIS)
            opened()
        }
        ActivityScenario.launch<MainActivity>(intent).use { activity ->
            activity.waitForEditor(maths, page = 3)
            waitForText("4 Seiten eingefügt")
            activity.drawPages()
            captureScreenRoboImage("build/outputs/roborazzi/share_arrived_tablet.png")
        }
    }

    @Test
    fun photosOnAWhiteboard() {
        val board = library.add(WidgetTestLibrary.IDEAS, 5, DocumentType.WHITEBOARD, ink = WidgetTestLibrary::mindMap)
        runBlocking { app.settings.update { it.copy(dynamicColor = false, accent = AccentColor.INK) } }
        val drawn = listOf(Backdrops.nightPhoto(), Backdrops.worksheet(), Backdrops.busyPhoto(3)).mapIndexed { i, bitmap ->
            OtherApp.offer("$i.png", ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray())
        }
        val intent = share(*drawn.toTypedArray(), type = "image/*").use {
            tap(WidgetTestLibrary.IDEAS)
            opened()
        }
        ActivityScenario.launch<MainActivity>(intent).use { activity ->
            activity.waitForEditor(board)
            compose.waitFor("the pictures") { IncomingShare.folder(app).list().orEmpty().isEmpty() }
            activity.drawPages()
            captureScreenRoboImage("build/outputs/roborazzi/share_board_arrived_tablet.png")
        }
    }

    private companion object {
        const val PHONE = "de-w412dp-h915dp-port-xhdpi"
    }
}
