package de.finnbusse.betternotes.feature.library

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * Top-level destination outside the editor: adaptive navigation (rail on tablets, bar on compact
 * windows) with the sections Start, Notizen, Favoriten, Lernkarten, Suche, Papierkorb and
 * Einstellungen.
 *
 * @param onOpenDocument open a notebook / whiteboard / PDF in the editor, optionally at a page
 * @param onOpenDeck open the card browser of a flashcard deck
 * @param onStudyDeck start a study session
 * @param importPdfUri a PDF handed to the app by another app (VIEW/SEND intent) to import, or null
 */
@Composable
fun LibraryShell(
    onOpenDocument: (docId: String, pageId: String?) -> Unit,
    onOpenDeck: (deckId: String) -> Unit,
    onStudyDeck: (deckId: String) -> Unit,
    importPdfUri: android.net.Uri? = null,
    onImportHandled: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    Box(modifier)
}
