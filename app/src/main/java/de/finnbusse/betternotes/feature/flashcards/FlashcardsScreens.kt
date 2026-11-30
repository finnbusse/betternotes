package de.finnbusse.betternotes.feature.flashcards

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import de.finnbusse.betternotes.core.data.db.FlashcardEntity

/**
 * "Lernkarten" section shown inside the library shell's content pane: all decks with due
 * counts, today's progress and entry points to study or open a deck.
 */
@Composable
fun FlashcardsHomeScreen(
    onOpenDeck: (deckId: String) -> Unit,
    onStudyDeck: (deckId: String) -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(),
) = Unit

/**
 * Full-screen card browser of one deck: add (typed or handwritten), reorder, delete cards.
 * [onEditCard] opens a card side (a page of the deck document) in the editor.
 */
@Composable
fun DeckScreen(
    deckId: String,
    onBack: () -> Unit,
    onStudy: () -> Unit,
    onEditCard: (docId: String, pageId: String) -> Unit,
    modifier: Modifier = Modifier,
) = Unit

/** Full-screen study session with flip animation and spaced-repetition rating. */
@Composable
fun StudyScreen(deckId: String, onBack: () -> Unit, modifier: Modifier = Modifier) = Unit

/**
 * Sheet used by the editor's "Als Lernkarte" action: pick or create a deck, then create a card
 * from the engine clipboard via `FlashcardRepository.addCardFromClipboard`.
 */
@Composable
fun AddToDeckSheet(onDismiss: () -> Unit, onAdded: (FlashcardEntity) -> Unit) = Unit
