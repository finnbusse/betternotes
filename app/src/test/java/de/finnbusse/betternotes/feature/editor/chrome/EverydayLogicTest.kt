package de.finnbusse.betternotes.feature.editor.chrome

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.MainActivity
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.OwnSheet
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.library.QuickCreate
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EverydayLogicTest {
    private val text = SystemClip(SystemClip.Kind.TEXT, timestamp = 2_000, ours = false)
    private val image = SystemClip(SystemClip.Kind.IMAGE, timestamp = 2_000, ours = false)

    @Test
    fun pasteTakesTheSystemClipboardWhenTheEngineIsEmpty() {
        assertEquals(PasteSource.SYSTEM_TEXT, pasteSource(engineHasClip = false, engineCopiedAt = 0, system = text))
        assertEquals(PasteSource.SYSTEM_IMAGE, pasteSource(engineHasClip = false, engineCopiedAt = 5_000, system = image))
        assertEquals(PasteSource.NONE, pasteSource(engineHasClip = false, engineCopiedAt = 0, system = null))
        // Our own picture of a selection is still useful when the engine lost its clip (new process).
        assertEquals(PasteSource.SYSTEM_IMAGE, pasteSource(false, 0, image.copy(ours = true)))
    }

    @Test
    fun pasteTakesWhicheverWasCopiedLast() {
        assertEquals(PasteSource.SYSTEM_TEXT, pasteSource(engineHasClip = true, engineCopiedAt = 1_000, system = text))
        assertEquals(PasteSource.ENGINE, pasteSource(engineHasClip = true, engineCopiedAt = 3_000, system = text))
        assertEquals(PasteSource.ENGINE, pasteSource(engineHasClip = true, engineCopiedAt = 1_000, system = null))
        // The image we published for our own copy never replaces the ink in the engine clipboard.
        assertEquals(PasteSource.ENGINE, pasteSource(true, 1_000, image.copy(ours = true, timestamp = 9_000)))
        // Unknown clip time: keep the engine's content, which we know was copied in this app.
        assertEquals(PasteSource.ENGINE, pasteSource(true, 1_000, text.copy(timestamp = 0)))
        // An engine clip of unknown age (copied before this process tracked it) loses to a dated clip.
        assertEquals(PasteSource.SYSTEM_IMAGE, pasteSource(true, 0, image))
    }

    @Test
    fun systemClipboardIsDescribedAndRead() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = context.getSystemService(ClipboardManager::class.java)
        manager.setPrimaryClip(ClipData.newPlainText("note", "Hallo Welt"))
        val clip = SystemClipboard.describe(context)!!
        assertEquals(SystemClip.Kind.TEXT, clip.kind)
        assertFalse(clip.ours)
        assertEquals("Hallo Welt", SystemClipboard.text(context))
        manager.setPrimaryClip(ClipData(SystemClipboard.LABEL, arrayOf("image/png"), ClipData.Item(android.net.Uri.parse("content://x/y.png"))))
        val ours = SystemClipboard.describe(context)!!
        assertEquals(SystemClip.Kind.IMAGE, ours.kind)
        assertTrue(ours.ours)
        assertEquals("content://x/y.png", SystemClipboard.imageUri(context).toString())
        manager.setPrimaryClip(ClipData("data", arrayOf("application/json"), ClipData.Item("{}")))
        assertNull(SystemClipboard.describe(context))
    }

    @Test
    fun readModeRemembersTheToolBeforeIt() {
        val chrome = EditorChromeState()
        assertFalse(chrome.readMode)
        chrome.toolBeforeReading = Tool.HIGHLIGHTER
        assertTrue(chrome.readMode)
        chrome.toolBeforeReading = null
        assertFalse(chrome.readMode)
    }

    @Test
    fun launcherShortcutsCreateDocumentsWithTheDefaultPaper() = runBlocking {
        assertEquals(DocumentType.NOTEBOOK, MainActivity.shortcutType(MainActivity.ACTION_NEW_NOTEBOOK))
        assertEquals(DocumentType.WHITEBOARD, MainActivity.shortcutType(MainActivity.ACTION_NEW_WHITEBOARD))
        assertNull(MainActivity.shortcutType("android.intent.action.MAIN"))

        val settings = AppSettings(defaultTemplate = PaperTemplate.GRID, defaultPaperColor = 0xFFFFF8E7.toInt())
        assertEquals(PageSpec(595f, 842f, PaperTemplate.GRID, 0xFFFFF8E7.toInt()), QuickCreate.specFor(DocumentType.NOTEBOOK, settings))
        // An own paper is what they begin with, as long as it is there.
        val own = OwnSheet("ab12", 0, 420f, 595f).spec()
        assertEquals(own, QuickCreate.specFor(DocumentType.NOTEBOOK, settings.withDefaultPaper(own)) { true })
        assertEquals(PaperTemplate.GRID, QuickCreate.specFor(DocumentType.NOTEBOOK, settings.withDefaultPaper(own)).template)
        val board = QuickCreate.specFor(DocumentType.WHITEBOARD, settings)
        assertEquals(PaperTemplate.GRID, board.template)
        assertEquals(0f, board.width)
        assertEquals(PaperTemplate.DOTTED, QuickCreate.specFor(DocumentType.WHITEBOARD, settings.copy(defaultTemplate = PaperTemplate.RULED)).template)

        val app = testContainer()
        val first = app.library.getDocument(QuickCreate.create(app, DocumentType.NOTEBOOK))!!
        val second = app.library.getDocument(QuickCreate.create(app, DocumentType.NOTEBOOK))!!
        val board2 = app.library.getDocument(QuickCreate.create(app, DocumentType.WHITEBOARD))!!
        assertEquals(DocumentType.NOTEBOOK, first.type)
        assertTrue(first.title != second.title)
        assertEquals(DocumentType.WHITEBOARD, board2.type)
        assertEquals(1, app.pages.getPages(first.id).size)
        assertTrue(app.pages.getPages(board2.id).single().isInfinite)
    }
}
