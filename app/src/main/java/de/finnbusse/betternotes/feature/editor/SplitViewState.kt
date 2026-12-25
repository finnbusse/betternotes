package de.finnbusse.betternotes.feature.editor

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue

/** One of the two halves in reading order: [START] is the left one (the right one in RTL) or the upper one. */
enum class SplitSide {
    START,
    END;

    val other: SplitSide get() = if (this == START) END else START
}

/**
 * What the tab of [docId], held over the half on [side], is about to do there.
 *
 * @property brings it is on neither half yet: it covers what lies there. Otherwise the halves only move.
 * @property lands it was let go, and its card is still on its way.
 */
internal data class SplitOffer(val docId: String, val side: SplitSide, val brings: Boolean, val lands: Boolean = false)

/**
 * Two documents at once inside the editor (tablets): which document lies beside the editor's own
 * one and on which side, where the divider is, which half was touched last and which half is still
 * waiting for a document. Sides belong to this layout and not to the notebooks' controllers, so
 * [swap] moves two sheets and nothing else. Saved with the instance state (rotation, process death).
 *
 * The editor's own document is not kept here: it is what the editor is opened with. Functions that
 * depend on it take it as `own` and return what the editor has to show as its own from then on.
 *
 * | [secondDocId] | [choosing] | on screen |
 * |---|---|---|
 * | null | null | the own document alone |
 * | null | a side | the own document, and a half that waits for one |
 * | set | null | two documents |
 * | set | a side | two documents, one of them covered by the chooser |
 */
@Stable
class SplitViewState(
    secondDocId: String? = null,
    fraction: Float = 0.5f,
    secondActive: Boolean = false,
    secondLeads: Boolean = false,
    choosing: SplitSide? = null,
) {
    /** The document beside the editor's own one; null = there is none. */
    var secondDocId by mutableStateOf(secondDocId)
        private set

    /** Share of the window that belongs to the half standing first on screen (one of [SplitDefaults.SNAPS]). */
    var fraction by mutableFloatStateOf(fraction)
        private set

    /** True when the second document is the active one (top bar, toolbar and sheets act on it). */
    var secondActive by mutableStateOf(secondActive && secondDocId != null)
        internal set

    /** True when the second document stands first on screen, and the editor's own one last. */
    var secondLeads by mutableStateOf(secondLeads)
        private set

    /** The half in which a document is being chosen; null = none. */
    var choosing by mutableStateOf(choosing)
        private set

    /**
     * Goes up when the second document has taken the place of the editor's own one. With the same
     * document in both halves only this tells which of the two is the one that stayed.
     */
    internal var promotions by mutableIntStateOf(0)
        private set

    /** Two documents belong together, also while a narrow window shows only one of them. */
    val isOpen: Boolean get() = secondDocId != null

    /** The window is divided: two documents, or one and a half that waits for another. */
    val isSplit: Boolean get() = isOpen || choosing != null

    val secondSide: SplitSide get() = if (secondLeads) SplitSide.START else SplitSide.END
    val ownSide: SplitSide get() = secondSide.other
    val activeSide: SplitSide get() = if (secondActive) secondSide else ownSide

    /** What was asked for from outside (a widget), at [pageId] if a page was named. */
    data class Wanted(val docId: String, val pageId: String?)

    /** What was asked for and is still to be brought forward. */
    var wanted by mutableStateOf<Wanted?>(null)

    /** The tab that is held over one of the halves, or is on its way into it; null = none. It is not saved. */
    internal var offer by mutableStateOf<SplitOffer?>(null)
        private set

    /** The tab of [docId] is held over [side]; null = it is over neither half (any more). Nothing is decided yet. */
    internal fun offer(docId: String, side: SplitSide?, own: String) {
        offer = side?.let { SplitOffer(docId, it, brings = SplitViewState(this).run { put(docId, it, own) != own || secondDocId != this@SplitViewState.secondDocId }) }
    }

    /** It was let go there: what it brings is laid into the half ([put]), and seen once its card has [landed]. */
    internal fun letGo() {
        offer = offer?.copy(lands = true)
    }

    /** The card has reached the half it was let go for. */
    internal fun landed() {
        if (offer?.lands == true) offer = null
    }

    private constructor(of: SplitViewState) : this(of.secondDocId, of.fraction, of.secondActive, of.secondLeads, of.choosing)

    /** How it would be once the tab that is held has been let go. */
    internal fun withOffer(own: String): SplitViewState = offer?.let { SplitViewState(this).apply { put(it.docId, it.side, own) } } ?: this

    /** Shows [docId] beside the editor's own document, on [side], and makes it the active one. */
    fun open(docId: String, side: SplitSide = secondSide) {
        secondDocId = docId
        secondLeads = side == SplitSide.START
        secondActive = true
        choosing = null
    }

    /** The two halves change places. They keep their sizes and what was done in them; the active document stays the active one. */
    fun swap() {
        if (!isSplit) return
        secondLeads = !secondLeads
        choosing = choosing?.other
    }

    /**
     * Opens the chooser in the half on [side]. The document in it, if there is one, stays there
     * until another one is chosen; the other half is the active one meanwhile.
     */
    fun choose(side: SplitSide) {
        if (!isOpen) secondLeads = side == SplitSide.START
        choosing = side
        secondActive = isOpen && secondSide != side
    }

    /** Nothing was chosen: the document that was there is seen again; a half without one closes. */
    fun stopChoosing() {
        choosing = null
        if (!isOpen) fraction = 0.5f
    }

    /** Back to the editor's own document alone (the divider returns to the middle for next time). */
    fun close() {
        secondDocId = null
        secondActive = false
        secondLeads = false
        choosing = null
        wanted = null
        fraction = 0.5f
    }

    /** The document in the half on [side] is the one that is worked on from now on. */
    fun activate(side: SplitSide) = activate(side == secondSide)

    /** The document in the half on [side]; null = none. */
    fun documentOn(side: SplitSide, own: String): String? = if (side == secondSide) secondDocId else own

    /**
     * Lays [docId] into the half on [side]: a tab that was dropped there. What is already on screen
     * moves instead of being opened once more. Alone, the editor's own document goes to [side] and
     * the other half asks for a second one.
     */
    fun put(docId: String, side: SplitSide, own: String): String {
        if (!isSplit) {
            if (docId == own) choose(side.other) else open(docId, side)
            return own
        }
        val asked = choosing
        val covered = asked?.let { documentOn(it, own) }
        when {
            // the notebook under the chooser goes to the other half: the chooser stays where it is
            asked != null && side != asked && docId == covered && docId != documentOn(side, own) -> {
                secondLeads = !secondLeads
                secondActive = docId == secondDocId
                return own
            }
            docId == documentOn(side, own) -> if (asked == side) choosing = null
            docId == documentOn(side.other, own) && side.other != asked -> swap()
            else -> return replace(side, docId, own)
        }
        activate(docId == secondDocId && side == secondSide)
        return own
    }

    /**
     * Shows [docId], whose tab was tapped: a document of a half becomes the active one, any other
     * takes the place of the active one. While a half asks for a document, it goes there.
     */
    fun show(docId: String, own: String): String = when {
        docId == (if (secondActive) secondDocId else own) -> own
        choosing != null -> pick(docId, own)
        docId == own || docId == secondDocId -> own.also { activate(docId == secondDocId) }
        else -> replace(activeSide, docId, own)
    }

    /** Lays [docId] into the half that asks for a document: what was picked in the chooser, also what the other half shows already. */
    fun pick(docId: String, own: String): String = replace(choosing ?: return own, docId, own)

    private fun replace(side: SplitSide, docId: String, own: String): String {
        if (choosing == side) choosing = null
        val second = side == secondSide
        if (second) secondDocId = docId
        activate(second)
        return if (second) own else docId
    }

    private fun activate(second: Boolean) {
        // the half with the chooser has nothing to work on
        secondActive = second && isOpen && choosing != secondSide
    }

    /**
     * Closes the half on [side]; the other one takes the whole window. Null when that is not
     * possible: the other one waits for a document and has none.
     */
    fun closeSide(side: SplitSide, own: String): String? {
        if (!isSplit) return own
        val stays = documentOn(side.other, own) ?: return null
        val promoted = side == ownSide
        close()
        if (promoted) promotions++
        return stays
    }

    internal fun settleAt(snap: Float) {
        fraction = snap
    }

    companion object {
        val Saver: Saver<SplitViewState, Any> = listSaver(
            save = { listOf(it.secondDocId.orEmpty(), it.fraction, it.secondActive, it.secondLeads, it.choosing?.name.orEmpty()) },
            restore = { saved ->
                SplitViewState(
                    secondDocId = (saved[0] as String).ifEmpty { null },
                    fraction = saved[1] as Float,
                    secondActive = saved[2] as Boolean,
                    // not there in what an earlier version has saved
                    secondLeads = saved.getOrNull(3) as? Boolean ?: false,
                    choosing = (saved.getOrNull(4) as? String)?.let { name -> SplitSide.entries.find { it.name == name } },
                )
            },
        )
    }
}
