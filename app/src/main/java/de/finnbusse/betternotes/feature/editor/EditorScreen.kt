package de.finnbusse.betternotes.feature.editor

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import de.finnbusse.betternotes.feature.editor.canvas.EditorCanvas
import de.finnbusse.betternotes.feature.editor.canvas.rememberEditorController

/**
 * The editor for one document: canvas plus floating chrome.
 *
 * @param initialPageId page to show first (search hit, flashcard side), null = last viewed page
 * @param onBack leave the editor (back to the library)
 * @param onSwitchDocument another tab was chosen; the host navigates to that document
 * @param onOpenInNewWindow open [docId] in a second window (multi-window)
 */
@Composable
fun EditorScreen(
    docId: String,
    initialPageId: String?,
    onBack: () -> Unit,
    onSwitchDocument: (docId: String) -> Unit,
    onOpenInNewWindow: (docId: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val controller = rememberEditorController(docId, initialPageId)
    Box(modifier.fillMaxSize()) {
        EditorCanvas(controller, Modifier.fillMaxSize())
    }
}
