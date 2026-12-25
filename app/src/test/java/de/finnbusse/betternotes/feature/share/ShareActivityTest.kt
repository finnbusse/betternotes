package de.finnbusse.betternotes.feature.share

import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.ExifInterface
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentDialog
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.lifecycle.Lifecycle
import androidx.room.withTransaction
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.MainActivity
import de.finnbusse.betternotes.app.LibraryState
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.feature.editor.canvas.waitUntil
import de.finnbusse.betternotes.feature.pdf.NativePdfToolkit
import de.finnbusse.betternotes.feature.pdf.PdfToolkit
import de.finnbusse.betternotes.feature.widget.WidgetTestLibrary
import de.finnbusse.betternotes.testing.waitFor
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/** Files from the share menu of another app, up to the moment the notebook opens. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w800dp-h1280dp-port-mdpi")
class ShareActivityTest : ShareTestBase() {
    private fun sizes(docId: String) = pages(docId).map { it.width to it.height }

    private fun ActivityScenario<ShareActivity>.back() =
        compose.runOnUiThread { (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed() }

    private fun ActivityScenario<ShareActivity>.waitForTheEnd() = compose.waitFor("the end") {
        var isOver = state == Lifecycle.State.DESTROYED
        if (!isOver) onActivity { isOver = it.isFinishing }
        isOver
    }

    private fun shareId(): String = IncomingShare.folder(app).list()!!.single()

    @Test
    fun aWorksheetLiesBehindThePageThatWasOpenWithOneTap() {
        val maths = library.add("Analysis II", 5, pages = 5, last = 2, ink = WidgetTestLibrary::integrals)
        library.add("Physik", 60)
        val before = pages(maths).map { it.id }
        val untouched = wholeLibrary()
        share(pdf("Blatt 7.pdf")).use { scenario ->
            waitForText("Nach Seite 3")
            assertTrue(isShown("Blatt 7.pdf"))
            compose.onAllNodesWithText("Auf Seite 3 legen").assertCountEquals(0)
            settle()
            assertEquals("nothing happens before a place was chosen", untouched, wholeLibrary())
            tap("Analysis II")
            val opened = opened()
            scenario.waitForTheEnd()
            val after = pages(maths)
            assertEquals(before.take(3) + after.slice(3..6).map { it.id } + before.drop(3), after.map { it.id })
            assertEquals(WORKSHEET, sizes(maths).slice(3..6))
            assertEquals(listOf(0, 1, 2, 3), after.slice(3..6).map { it.pdfPageIndex })
            assertEquals(MainActivity.ACTION_OPEN, opened.action)
            assertEquals(maths, opened.getStringExtra(MainActivity.EXTRA_DOC_ID))
            assertEquals(after[3].id, opened.getStringExtra(MainActivity.EXTRA_PAGE_ID))
            // What is printed there can be found.
            assertEquals(listOf(after[3].id), runBlocking { app.search.search("Kerning", maths) }.map { it.pageId })
            assertTrue(app.files.assetFile(maths, after[3].pdfAsset!!).isFile)
        }
        waitUntilNothingIsStaged()
    }

    @Test
    fun severalFilesKeepTheirOrder() {
        val maths = library.add("Analysis II", 5, pages = 2, last = 0)
        val shared = arrayOf(
            picture("IMG_1.jpg", 400, 200),
            pdf("Blatt.pdf"),
            picture("Skizze.png", 100, 300, format = Bitmap.CompressFormat.PNG),
        )
        share(*shared, type = "*/*").use {
            waitForText("3 Dateien")
            tap("Analysis II")
            opened()
        }
        val expected = listOf(595f to 842f, A4 to A4 / 2) + WORKSHEET + listOf(A4 / 3 to A4, 595f to 842f)
        sizes(maths).zip(expected).forEachIndexed { i, (is_, should) ->
            assertTrue("page $i is $is_, not $should", abs(is_.first - should.first) < 1f && abs(is_.second - should.second) < 1f)
        }
        assertEquals(expected.size, pages(maths).size)
    }

    @Test
    fun aPhotoIsUprightAndNoLargerThanItHasToBe() {
        val maths = library.add("Analysis II", 5)
        // Held upright, as the camera saves it: lying, with a note to turn it.
        share(picture("IMG_1.jpg", 5000, 2500, turned = ExifInterface.ORIENTATION_ROTATE_90), type = "image/jpeg").use {
            tap("Analysis II")
            opened()
        }
        val page = pages(maths)[1]
        assertEquals(A4, page.height, 1f)
        assertEquals(A4 / 2, page.width, 1f)
        val pdf = String(app.files.assetFile(maths, page.pdfAsset!!).readBytes(), Charsets.ISO_8859_1)
        assertEquals("2048 x 4096", Regex("/Width (\\d+) /Height (\\d+)").find(pdf)!!.destructured.let { (w, h) -> "$w x $h" })
    }

    @Test
    fun closingTheSheetLeavesNothingBehind() {
        library.add("Analysis II", 5, pages = 3, ink = WidgetTestLibrary::integrals)
        val before = wholeLibrary()
        share(pdf("Blatt.pdf"), picture("Bild.jpg", 300, 200), type = "*/*").use { scenario ->
            waitForText("2 Dateien")
            compose.waitFor("the copies") { staged().containsAll(listOf("0", "1")) }
            scenario.back()
            scenario.waitForTheEnd()
        }
        waitUntilNothingIsStaged()
        assertEquals(before, wholeLibrary())
        noneOpened()
    }

    @Test
    fun closingItWhileTheFilesAreStillOnTheirWayIsTheSame() {
        library.add("Analysis II", 5, pages = 3)
        val before = wholeLibrary()
        val hold = CountDownLatch(1).also { OtherApp.hold = it }
        share(pdf("Blatt.pdf")).use { scenario ->
            // The sheet does not wait for a file that takes long, and neither has the user to.
            tap("Analysis II")
            letPass(1_000)
            waitForText("Wird eingefügt …")
            scenario.back()
            scenario.waitForTheEnd()
        }
        hold.countDown()
        letEnd()
        waitUntilNothingIsStaged()
        assertEquals(before, wholeLibrary())
        noneOpened()
    }

    @Test
    fun turningTheTabletReadsAndInsertsNothingAgain() {
        val maths = library.add("Analysis II", 5)
        share(pdf("Blatt.pdf")).use { scenario ->
            waitForText("Nach Seite 1")
            compose.waitFor("the copy") { "0" in staged() }
            scenario.recreate()
            settle()
            assertEquals(1, OtherApp.opens.get())
            tap("Analysis II")
            opened()
        }
        letEnd()
        assertEquals(1, OtherApp.opens.get())
        assertEquals(1 + 4, pages(maths).size)
        noneOpened()
    }

    @Test
    fun aProcessThatEndsBeforeTheChoiceLosesNothing() {
        val maths = library.add("Analysis II", 5)
        share(pdf("Blatt.pdf")).use { scenario ->
            waitForText("Nach Seite 1")
            compose.waitFor("the copy") { "0" in staged() }
            IncomingShare.forgetAll()
            // In a new process there is no permission left to read it once more.
            OtherApp.isDenied = true
            scenario.recreate()
            tap("Analysis II")
            opened()
        }
        assertEquals(1 + 4, pages(maths).size)
        waitUntilNothingIsStaged()
    }

    @Test
    fun aProcessThatEndsWhileTheFileIsBroughtThereGoesOnWithIt() {
        val maths = library.add("Analysis II", 5)
        share(pdf("Blatt.pdf"), picture("Bild.jpg", 300, 200), type = "*/*").use { scenario ->
            waitForText("Nach Seite 1")
            compose.waitFor("the copies") { staged().containsAll(listOf("0", "1", "1.pdf")) }
            settle()
            val id = shareId()
            IncomingShare.forgetAll()
            OtherApp.isDenied = true
            // The files are in the notebook, the pages that show them are not.
            for ((name, index) in listOf("0" to 0, "1.pdf" to 1)) File(IncomingShare.folder(app), "$id/$name").renameTo(app.files.assetFile(maths, "pdf-$id-$index.pdf"))
            scenario.recreate()
            tap("Analysis II")
            opened()
        }
        assertEquals(1 + 5, pages(maths).size)
        assertEquals(2, app.files.assetsDir(maths).list()!!.size)
        assertTrue(pages(maths).mapNotNull { it.pdfAsset }.all { app.files.assetFile(maths, it).isFile })
    }

    @Test
    fun aProcessThatEndsAfterTheChoiceDoublesNothing() {
        for (place in listOf("notebook", "new")) {
            val maths = library.add("Heft $place", 5, pages = 2)
            val intent = intent(listOf(pdf("Blatt $place.pdf")), "application/pdf")
            val state = Bundle()
            val first = Robolectric.buildActivity(ShareActivity::class.java, intent).setup()
            compose.waitFor("the copy") { "0" in staged() }
            settle()
            val share = IncomingShare.of(app, shareId(), emptyList(), null)
            val document = runBlocking { app.library.getDocument(maths)!! }
            // In the background the app is not opened, so the process can end between the two.
            first.pause().stop().saveInstanceState(state)
            compose.runOnUiThread { share.choose(if (place == "new") SharePlace.NewNotebook else SharePlace.After(document, 1)) }
            waitUntil(20_000, "the pages") { share.stage is ShareStage.Done }
            letEnd()
            noneOpened()
            first.destroy()
            IncomingShare.forgetAll()

            val second = Robolectric.buildActivity(ShareActivity::class.java, intent).setup(state)
            val opened = opened()
            val made = documents().filter { it.title == "Blatt new" }
            if (place == "new") {
                assertEquals(made.single().id, opened.getStringExtra(MainActivity.EXTRA_DOC_ID))
                assertEquals(4, made.single().pageCount)
            } else {
                assertEquals(emptyList<Any>(), made)
                assertEquals(maths, opened.getStringExtra(MainActivity.EXTRA_DOC_ID))
                assertEquals(pages(maths)[1].id, opened.getStringExtra(MainActivity.EXTRA_PAGE_ID))
            }
            assertEquals(if (place == "new") 2 else 6, pages(maths).size)
            second.pause().stop().destroy()
            waitUntilNothingIsStaged()
            noneOpened()
        }
    }

    /** While the file is on its way to a notebook, [away] takes the notebook away. The question comes back, and the file is still there. */
    private fun assertAskedAgain(away: (docId: String, letItArrive: () -> Unit) -> Unit) {
        val maths = library.add("Analysis II", 5)
        val physics = library.add("Physik", 60)
        val hold = CountDownLatch(1).also { OtherApp.hold = it }
        share(pdf("Blatt.pdf")).use {
            tap("Analysis II")
            letPass(1_000)
            waitForText("Wird eingefügt …")
            away(maths, hold::countDown)
            compose.waitFor("the question without it") { isShown("Wohin?") && isShown("Physik") && !isShown("Analysis II") }
            noneOpened()
            tap("Physik")
            opened()
        }
        assertEquals(WORKSHEET, sizes(physics).drop(1))
        assertTrue(pages(maths).none { it.pdfAsset != null })
        assertEquals("nothing of it is left there", emptyList<String>(), app.files.peekDocDir(maths).resolve("assets").list().orEmpty().toList())
        waitUntilNothingIsStaged()
    }

    @Test
    fun aNotebookThatWasPutInTheTrashMeanwhileGetsNothing() = assertAskedAgain { maths, letItArrive ->
        runBlocking { app.library.trashDocuments(listOf(maths)) }
        letItArrive()
    }

    @Test
    fun aNotebookThatWasDeletedMeanwhileGetsNothing() = assertAskedAgain { maths, letItArrive ->
        runBlocking {
            app.library.trashDocuments(listOf(maths))
            app.library.deleteDocumentsPermanently(listOf(maths))
        }
        letItArrive()
    }

    /** The file lies in the notebook already, its pages do not. */
    @Test
    fun aNotebookThatGoesInTheLastMomentGivesTheFileBack() = assertAskedAgain { maths, letItArrive ->
        val begun = CountDownLatch(1)
        val arrived = CountDownLatch(1)
        app.scope.launch(Dispatchers.IO) {
            app.db.withTransaction {
                begun.countDown()
                arrived.await(20, TimeUnit.SECONDS)
                app.library.trashDocuments(listOf(maths))
            }
        }
        begun.await(20, TimeUnit.SECONDS)
        letItArrive()
        compose.waitFor("the file in the notebook") { app.files.assetsDir(maths).list().orEmpty().isNotEmpty() }
        arrived.countDown()
    }

    @Test
    fun aLibraryThatStaysClosedSaysSo() {
        val maths = library.add("Analysis II", 5)
        app.libraryState.value = LibraryState.BLOCKED
        try {
            share(pdf("Blatt.pdf")).use {
                waitForText("Deine Notizen sind sicher")
                letPass(1_000)
                assertTrue(isShown("Erneut versuchen"))
                assertFalse(isShown("Wohin?"))
                tap("Erneut versuchen")
                tap("Analysis II")
                opened()
            }
        } finally {
            app.libraryState.value = LibraryState.READY
        }
        assertEquals(5, pages(maths).size)
    }

    @Test
    fun theRecentAppsDoNotShareAgain() {
        library.add("Analysis II", 5)
        val again = intent(listOf(pdf("Blatt.pdf")), "application/pdf").addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
        ActivityScenario.launch<ShareActivity>(again).use { assertEquals(Lifecycle.State.DESTROYED, it.state) }
        assertEquals(0, OtherApp.opens.get())
    }

    private fun assertRefused(intent: Intent, title: String) {
        val before = wholeLibrary()
        ActivityScenario.launch<ShareActivity>(intent).use { scenario ->
            waitForText(title)
            assertFalse(isShown("Wohin?"))
            tap("Schließen")
            scenario.waitForTheEnd()
        }
        waitUntilNothingIsStaged()
        assertEquals(before, wholeLibrary())
        noneOpened()
    }

    @Test
    fun whatCannotBeTakenIsSaidAndChangesNothing() {
        library.add("Analysis II", 5)
        val good = pdf("Blatt.pdf")
        val empty = OtherApp.offer("Leer.pdf", ByteArray(0))
        val broken = OtherApp.offer("Kaputt.pdf", "%PDF-1.7\nthis is all there is".toByteArray())
        val text = OtherApp.offer("Aufsatz.pdf", "Es war einmal".toByteArray())
        val locked = pdf("Zeugnis.pdf", fixture = "locked.pdf")
        for (uri in listOf(empty, broken, text)) assertRefused(intent(listOf(uri), "application/pdf"), "Diese Datei lässt sich nicht lesen")
        assertRefused(intent(listOf(locked), "application/pdf"), "Dieses PDF ist geschützt")
        assertRefused(intent(listOf(OtherApp.uri("weg.pdf")), "application/pdf"), "Import fehlgeschlagen")
        assertRefused(intent(emptyList(), "application/pdf"), "Import fehlgeschlagen")
        assertRefused(Intent(context, ShareActivity::class.java).setAction(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, "no address"), "Import fehlgeschlagen")
        OtherApp.isDenied = true
        assertRefused(intent(listOf(good), "application/pdf"), "Import fehlgeschlagen")
    }

    /** Another app could name files only this one may read, and have them brought where it can see them. */
    @Test
    fun ownPrivateFilesAreNotTaken() {
        val maths = library.add("Analysis II", 5, ink = WidgetTestLibrary::integrals)
        val secret = File(app.files.assetsDir(maths), "secret.pdf").apply { writeBytes(OtherApp.files.getValue(pdf("Blatt.pdf").lastPathSegment!!).readBytes()) }
        val own = Uri.Builder().scheme("content").authority("${context.packageName}.files").path("docs/$maths/assets/${secret.name}").build()
        for (uri in listOf(own, own.buildUpon().encodedAuthority("0@${own.authority}").build(), Uri.fromFile(secret), Uri.parse("file:///proc/self/../../${secret.path}"))) {
            assertRefused(intent(listOf(uri), "application/pdf"), "Import fehlgeschlagen")
        }
    }

    @Test
    fun aLockedFileDoesNotKeepTheOthersOut() {
        val maths = library.add("Analysis II", 5)
        share(pdf("Zeugnis.pdf", fixture = "locked.pdf"), pdf("Blatt.pdf"), OtherApp.uri("weg.pdf")).use {
            tap("Analysis II")
            opened()
        }
        assertEquals(1 + 4, pages(maths).size)
        val left = ShareArrivals.of(app).waiting.single().leftOut
        assertEquals(listOf("Zeugnis.pdf", "weg.pdf"), left.map { it.name })
    }

    @Test
    fun ofAWholeGalleryTheFirstThirtyAreTaken() {
        val maths = library.add("Analysis II", 5)
        val uris = List(31) { picture("Bild $it.jpg", 40 + it, 40) }
        share(*uris.toTypedArray(), type = "image/*").use {
            waitForText("Die ersten 30 von 31 Dateien")
            tap("Analysis II")
            opened()
        }
        assertEquals(1 + 30, pages(maths).size)
        assertEquals(30, OtherApp.opens.get())
    }

    @Test
    fun withoutANotebookThereIsOnlyANewOne() {
        share(pdf("Blatt 7.pdf")).use {
            waitForText("Neues Notizheft")
            compose.onAllNodesWithText("Anderes Heft …").assertCountEquals(0)
            tap("Neues Notizheft")
            opened()
        }
        val made = documents().single()
        assertEquals("Blatt 7", made.title)
        assertEquals(WORKSHEET, sizes(made.id))
        waitUntilNothingIsStaged()
    }

    @Test
    fun aNotebookIsCalledWhatTheFileIsCalled() {
        for ((name, title) in listOf("Aufgaben 3/4.pdf" to "Aufgaben 3/4", "../../../../databases/x.pdf" to "x", "Blatt 7.PDF" to "Blatt 7")) {
            pdf("s.pdf")
            OtherApp.names["s.pdf"] = name
            share(OtherApp.uri("s.pdf")).use {
                tap("Neues Notizheft")
                opened()
            }
            assertEquals(1, documents().count { it.title == title })
        }
    }

    /** To lie on a board a photo does not have to become a page first. */
    @Test
    fun photosForAWhiteboardDoNotWaitForPages() {
        library.add("Ideen", 5, DocumentType.WHITEBOARD)
        val hold = CountDownLatch(1)
        val slow = object : PdfToolkit by NativePdfToolkit {
            override fun inspect(path: String) = hold.await(20, TimeUnit.SECONDS).let { NativePdfToolkit.inspect(path) }
        }
        val share = IncomingShare.of(app, null, List(3) { picture("$it.jpg", 300, 400) }, "image/*", slow)
        try {
            share.choose(SharePlace.On(documents().single(), 0))
            waitUntil(message = "the pictures without their pages") { share.stage is ShareStage.Done }
            assertEquals(3, (share.stage as ShareStage.Done).arrival.pictures.size)
        } finally {
            hold.countDown()
        }
    }

    @Test
    fun photosGetANotebookWithANameAndNotWithANumber() {
        share(picture("IMG_20261224_101502.jpg", 300, 200), type = "image/jpeg").use {
            tap("Neues Notizheft")
            opened()
        }
        assertEquals("Notizheft", documents().single().title)
    }

    @Test
    fun anotherNotebookIsChosenFromAllOfThem() {
        library.add("Analysis II", 5)
        library.add("Ideen", 7, DocumentType.WHITEBOARD)
        val physics = library.add("Physik", 60, pages = 4, last = 1)
        share(pdf("Blatt.pdf")).use {
            tap("Anderes Heft …")
            waitForText("Zuletzt geöffnet")
            // A PDF has no place on a whiteboard.
            compose.onAllNodesWithText("Ideen").assertCountEquals(0)
            tap("Physik")
            opened()
        }
        assertEquals(WORKSHEET, sizes(physics).slice(2..5))
    }

    @Test
    fun onAWhiteboardPicturesAreLaidAndPdfsAreNotOffered() {
        library.add("Ideen", 5, DocumentType.WHITEBOARD)
        share(pdf("Blatt.pdf")).use { scenario ->
            waitForText("Neues Notizheft")
            settle()
            assertFalse(isShown("Ideen"))
            assertFalse(isShown("Anderes Heft …"))
            scenario.back()
            scenario.waitForTheEnd()
        }
        waitUntilNothingIsStaged()
        share(picture("a.jpg", 300, 200), picture("b.jpg", 200, 300), type = "image/*").use {
            waitForText("Auf das Whiteboard")
            tap("Ideen")
            // Where on the board only the editor knows, which looks at it.
            assertNull(opened().getStringExtra(MainActivity.EXTRA_PAGE_ID))
        }
        assertEquals(2, ShareArrivals.of(app).waiting.single().pictures.size)
    }

    @Test
    fun aPdfThatWasCalledAPictureIsNotLostOnAPage() {
        library.add("Analysis II", 5)
        val hold = CountDownLatch(1).also { OtherApp.hold = it }
        share(pdf("Blatt.jpg"), type = "image/jpeg").use {
            tap("Auf Seite 1 legen")
            hold.countDown()
            waitForText("Diese Datei lässt sich nicht lesen")
        }
        noneOpened()
    }

    @Test
    fun theShareMenuOffersOneAppAndOpenWithIsStillThere() {
        fun activities(action: String, type: String): List<String> = context.packageManager
            .queryIntentActivities(Intent(action).setType(type).setPackage(context.packageName).addCategory(Intent.CATEGORY_DEFAULT), PackageManager.MATCH_DEFAULT_ONLY)
            .map { it.activityInfo.name.substringAfterLast('.') }
        for (action in listOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE)) {
            for (type in listOf("application/pdf", "image/jpeg", "image/png", "image/*")) assertEquals("$action $type", listOf("ShareActivity"), activities(action, type))
            for (type in listOf("text/plain", "video/mp4", "application/zip")) assertEquals("$action $type", emptyList<String>(), activities(action, type))
        }
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(OtherApp.uri("a.pdf"), "application/pdf").setPackage(context.packageName)
        assertEquals(listOf("MainActivity"), context.packageManager.queryIntentActivities(view, 0).map { it.activityInfo.name.substringAfterLast('.') })
    }
}
