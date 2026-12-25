package de.finnbusse.betternotes.feature.window

import android.content.ClipData
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.feature.pdf.PdfFixtures
import de.finnbusse.betternotes.feature.share.IncomingShare
import de.finnbusse.betternotes.feature.share.OtherApp
import de.finnbusse.betternotes.feature.share.ShareActivity
import de.finnbusse.betternotes.testing.Backdrops
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What another app shares with this one: the question where to, and what comes of it. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Windows.TABLET)
internal class ShareWindowTest : WindowWalk() {
    @Before
    fun openOtherApp() {
        Robolectric.setupContentProvider(OtherApp::class.java, OtherApp.AUTHORITY)
        OtherApp.reset()
        IncomingShare.forgetAll()
        library.fill()
    }

    @After
    fun forgetShares() {
        OtherApp.hold = null
        IncomingShare.forgetAll()
    }

    @Test
    fun tablet() = share("tablet")

    @Test
    @Config(qualifiers = Windows.PHONE)
    fun phone() = share("phone")

    private fun sent(vararg uris: Uri, type: String = "application/pdf"): Intent = Intent(context, ShareActivity::class.java).setType(type).apply {
        if (uris.size == 1) {
            setAction(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris.single())
        } else {
            setAction(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris.toList()))
        }
        clipData = ClipData.newRawUri(null, uris.first()).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
    }

    private fun pdf(name: String, fixture: String = "fixture.pdf") = OtherApp.offer(name, PdfFixtures.copy(fixture).readBytes())
    private fun picture(name: String) = OtherApp.offer(name, ByteArrayOutputStream().also { Backdrops.worksheet().compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray())

    private fun share(window: String) {
        runBlocking { app.library.openTab(library.id(PupilsLibrary.PHYSICS)) }
        walk(window, "share") {
            during(sent(pdf("Arbeitsblatt Optik.pdf"))) {
                part("a PDF") {
                    await(R.string.share_title)
                    keep(400, "share_pdf")
                    tap(R.string.share_other)
                    keep(401, "share_pdf_other")
                }
            }
            during(sent(picture("Tafel.jpg"), type = "image/jpeg")) {
                part("a picture") {
                    await(R.string.share_title)
                    keep(402, "share_picture")
                }
            }
            during(sent(picture("Tafel 1.jpg"), picture("Tafel 2.jpg"), pdf("Arbeitsblatt Optik zur Totalreflexion mit Lösungen und Zusatzaufgaben.pdf"), type = "*/*")) {
                part("several files") {
                    await(R.string.share_title)
                    keep(403, "share_several")
                }
            }
            val held = CountDownLatch(1)
            OtherApp.hold = held
            during(sent(pdf("Skript.pdf"))) {
                part("being brought in") {
                    await(R.string.share_title)
                    tap(R.string.library_new_notebook)
                    // Only work that takes its time is told.
                    letPass(400)
                    await(R.string.share_working)
                    keep(404, "share_working")
                }
                held.countDown()
                OtherApp.hold = null
                settle(10)
            }
            during(sent(pdf("Klausur 2025.pdf", "locked.pdf"))) {
                part("a locked file") {
                    await(R.string.library_import_locked_title)
                    keep(405, "share_locked")
                }
            }
        }
    }
}
