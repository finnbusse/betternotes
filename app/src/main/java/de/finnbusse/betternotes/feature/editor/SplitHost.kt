package de.finnbusse.betternotes.feature.editor

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.toOffset
import de.finnbusse.betternotes.feature.editor.chrome.SplitChooserState
import de.finnbusse.betternotes.feature.editor.chrome.TabLiftState
import de.finnbusse.betternotes.feature.editor.chrome.TabPair

/** A notebook on screen: its document and controller, and the half of the window it lies in. */
internal data class SplitPane(
    val docId: String,
    val controller: EditorController,
    val side: SplitSide = SplitSide.START,
    private val half: SplitHalf? = null,
    private val desk: SplitDesk? = null,
) {
    /**
     * Where the half lies (px of the editor), also while it moves: read it while laying out or in an
     * event. Null when this is the only one there can be: it has the whole editor.
     */
    val bounds: IntRect? get() = if (half == null) null else desk?.boundsOf(half)

    val origin: Offset get() = bounds?.topLeft?.toOffset() ?: Offset.Zero

    /**
     * How far (0..1) what belongs to the half has gone from it: it is about to close, still comes in, is
     * cleared for a tab that is held over it or passes the other one.
     */
    val fade: Float
        get() = desk?.scene?.places?.firstOrNull { it.half === half }
            ?.let { maxOf(desk.fadeOf(it), it.half.cleared.value.coerceIn(0f, 1f), (desk.crossing * 4f).coerceIn(0f, 1f)) } ?: 0f

    /** The side it is seen on now: while the halves change places they pass each other in the middle. */
    val sideNow: SplitSide get() = if (half == null) side else if (half.lead.value < 0.5f) SplitSide.START else SplitSide.END
}

/** Nothing on its pages is typed in, cropped or selected any more. */
internal fun EditorController.endEditing() {
    if (textEdit.value != null) finishTextEditing()
    if (cropping.value) finishCrop(false)
    if (selection.value != null) clearSelection()
}

/**
 * What the chrome can know and ask of the two halves of the editor. Everything asked for here is
 * done at once, and the [desk] shows it: halves come in at their edge, go out there, pass each other.
 *
 * Only the active notebook has a selection, a text box that is being edited or a picture that is
 * being cropped: whatever makes another one the active one ends that.
 */
internal class SplitHost(
    val state: SplitViewState,
    /** How two notebooks lie in this window. Null: it has no room for two, and the second one waits. */
    val axis: Orientation?,
    /** The editor's own document. */
    private val own: String,
    val desk: SplitDesk,
    scene: SplitScene,
    /** How deep one has gone into the chooser. */
    val chooser: SplitChooserState,
    /** The tab that is lifted out of the strip. */
    val lift: TabLiftState,
    private val showOwn: (docId: String) -> Unit,
) {
    /** The notebooks one sees, in the order in which they lie on screen: one, or two. */
    val panes: List<SplitPane> = scene.places
        .filter { !it.leaves && !it.chooses }
        .sortedBy { it.side }
        .mapNotNull { place -> place.paper?.let { paper -> paper.controller?.let { SplitPane(paper.docId, it, place.side, place.half, desk) } } }

    /** The window is divided: two notebooks, or one and the chooser, or one and room for a tab that is held. */
    val isSplit: Boolean = axis != null && scene.isSplit

    /** The two documents that belong together in the order in which they lie, also while the window shows only one of them. */
    val pair: List<String>? = state.secondDocId?.let { if (state.secondLeads) listOf(it, own) else listOf(own, it) }

    /** One notebook lies above the other. */
    val isStacked: Boolean = axis == Orientation.Vertical

    /** The two notebooks one sees as the tab strip shows them; null when there are not two. */
    val tabPair: TabPair? = pair?.takeIf { axis != null && state.isOpen }?.let { TabPair(it[0], it[1], state.activeSide) }

    /** One sees [docId] already: its tab is laid somewhere else, not opened. */
    fun isShown(docId: String): Boolean = panes.any { it.docId == docId }

    /** The document that lies in the half on [side]; null when that has none, or there is no such half. */
    fun documentOn(side: SplitSide): String? = if (state.isSplit) state.documentOn(side, own) else null

    /**
     * The halves the tab of [docId] can be laid into from where it is now. The only notebook that is
     * open stays where it is, and what a half shows already is not laid there once more.
     */
    fun sidesFor(docId: String, tabs: Int): List<SplitSide> = when {
        axis == null || !state.isSplit && tabs < 2 -> emptyList()
        else -> SplitSide.entries.filter { it == state.choosing || documentOn(it) != docId }
    }

    /** Whether the notebook on [side] can have the window for itself: a half that asks for one has none. */
    fun canStayAlone(side: SplitSide): Boolean = documentOn(side) != null

    private inline fun change(act: () -> String?) {
        val before = desk.scene.active?.paper
        val second = state.secondActive
        val promotions = state.promotions
        val shows = act() ?: return
        val now = if (state.secondActive) state.secondDocId else shows
        val stays = before?.docId == now && (second == state.secondActive || promotions != state.promotions)
        if (!stays) before?.controller?.endEditing()
        if (shows != own) showOwn(shows)
    }

    /** The notebook on [side] becomes the active one. */
    fun activate(side: SplitSide) {
        if (state.isOpen && side != state.activeSide) change { state.activate(side); own }
    }

    /** A tab was tapped ([SplitViewState.show]). */
    fun show(docId: String) = change { state.show(docId, own) }

    /** Shows [docId] beside the notebook that is alone now, also that one once more, and makes it the active one. */
    fun open(docId: String, side: SplitSide = SplitSide.END) = change { state.open(docId, side); own }

    /** A notebook was dropped on [side]: opens the split, takes the place of what lies there, or changes sides ([SplitViewState.put]). */
    fun put(docId: String, side: SplitSide) = change { state.put(docId, side, own) }

    /** The tab of [docId] is held over [side], and the desk shows what comes of it; null = over neither half. */
    fun offer(docId: String, side: SplitSide?) = state.offer(docId, side, own)

    /** The tab is let go over [side]: what was shown is so from now on, and the half waits for the card ([landed]). */
    fun lay(docId: String, side: SplitSide) {
        state.letGo()
        put(docId, side)
    }

    /** The card has reached the half it was let go for, or nobody waits for it any more. */
    fun landed() = state.landed()

    /** The half that lies under [at] (px of the editor); [now] the one it was a moment ago, which keeps a little more than its own. */
    fun sideAt(at: Offset, now: SplitSide?): SplitSide = desk.sideAt(at, if (state.isSplit) state.fraction else 0.5f, now)

    /** The half on [side] as it is now. */
    fun placeOf(side: SplitSide): SplitPlace? = desk.scene.places.firstOrNull { !it.leaves && it.side == side }

    /** The half on [side] asks for another notebook. */
    fun choose(side: SplitSide) = change {
        chooser.all = false
        state.choose(side)
        own
    }

    /** A notebook was picked in the chooser. */
    fun pick(docId: String) = change { state.pick(docId, own) }

    /** The chooser is closed without a choice. */
    fun stopChoosing() = change { state.stopChoosing(); own }

    /** The two halves change places. */
    fun swap() = change { state.swap(); own }

    /** The half on [side] closes, the other one takes the whole window. */
    fun close(side: SplitSide) = change { state.closeSide(side, own) }

    /** Something is there that a step back takes away: the chooser, or a tab that is held. */
    val isInTheWay: Boolean get() = axis != null && (state.choosing != null || lift.isHeld)

    /** Back out of the chooser. False when nothing is being chosen. */
    fun leaveChooser(): Boolean {
        if (axis == null || state.choosing == null) return false
        if (!chooser.back()) stopChoosing()
        return true
    }

    /** The split ends; the active notebook stays. */
    fun end() = close(state.activeSide.other)

    /**
     * The tab of [docId] is being closed: when it is one of two different documents, the other one
     * stays, alone. False when what comes next is up to the caller.
     */
    fun closeNotebook(docId: String): Boolean {
        val pair = pair ?: return false
        if (docId !in pair) return false
        if (pair[0] == pair[1]) {
            state.close()
            return false
        }
        close(if (docId == pair[0]) SplitSide.START else SplitSide.END)
        return true
    }

    /** The editor's own notebook has been closed and [docId] takes its place. A half that asks for a notebook goes on asking. */
    fun follow(docId: String) = change { docId }

    /** Brings [docId] to the front, asked for from outside: a third notebook takes the place of both. */
    fun bring(docId: String) = change {
        val side = SplitSide.entries.firstOrNull { it == state.activeSide && state.documentOn(it, own) == docId }
            ?: SplitSide.entries.firstOrNull { state.documentOn(it, own) == docId }
        if (side == null) {
            state.close()
            docId
        } else {
            if (state.isOpen && state.choosing == side) state.stopChoosing()
            state.activate(side)
            own
        }
    }

    /** The divider was let go, or moved without a finger. */
    fun settle(settle: SplitSettle) {
        when (settle) {
            is SplitSettle.Snap -> {
                state.settleAt(settle.fraction)
                desk.settle(settle.fraction)
            }
            SplitSettle.KeepFirst -> close(SplitSide.END)
            SplitSettle.KeepSecond -> close(SplitSide.START)
        }
    }
}
