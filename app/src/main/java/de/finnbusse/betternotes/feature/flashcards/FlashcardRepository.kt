package de.finnbusse.betternotes.feature.flashcards

import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.db.FlashcardEntity

/**
 * Flashcard decks (documents of type FLASHCARDS), their cards and the spaced-repetition
 * schedule. Placeholder until the flashcards implementation lands.
 */
class FlashcardRepository(private val app: AppContainer) {
    /**
     * Creates a card in [deckId] whose front shows the current engine clipboard (the lasso
     * selection the user just copied). Returns null when the clipboard is empty.
     */
    suspend fun addCardFromClipboard(deckId: String): FlashcardEntity? = null
}
