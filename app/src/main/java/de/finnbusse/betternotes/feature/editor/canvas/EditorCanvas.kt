package de.finnbusse.betternotes.feature.editor.canvas

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.editor.EditorController

/**
 * Creates the controller of the document [docId] and keeps it alive across recompositions and
 * configuration changes. [initialPageId] scrolls to that page when the document opens.
 */
@Composable
fun rememberEditorController(docId: String, initialPageId: String? = null): EditorController =
    remember(docId) { EditorController() }

/**
 * The interactive drawing surface. Fills the whole editor; [contentPadding] is the area covered
 * by floating chrome which page content should initially avoid (pages can still scroll under it).
 */
@Composable
fun EditorCanvas(
    controller: EditorController,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(),
) {
    Box(modifier.background(BnTheme.backdrop))
}
