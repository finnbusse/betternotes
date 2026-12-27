package de.finnbusse.betternotes.feature.editor.canvas

import de.finnbusse.betternotes.core.engine.EnginePage
import de.finnbusse.betternotes.feature.editor.graph.GraphBuilder

/**
 * Coordination between controllers that show the same document at the same time (in both halves of
 * the split view, or in two windows of the app). `PageStore` hands every controller the same engine
 * page, so content, selection and the engine undo stacks are shared; this object keeps the
 * editor-side state consistent:
 *
 * - one [History] per open document, shared by all its controllers, so undo in either of them
 *   always pops the newest step of the document (matching the shared engine stacks). A page's
 *   engine undo stack lives only while some controller holds the page; when the last holder
 *   lets go (a half or a window closes), the page's entries leave the shared history as well;
 * - change signals: after a controller mutates a page, every other controller showing that page
 *   invalidates the dirty tiles, re-reads the box elements and re-checks its selection.
 *
 * Main thread only.
 */
internal object SharedPages {
    /**
     * A page changed through [source]. [dirty] is the page area (pt) or null for "selection only",
     * [layer] the only layer of tiles that changed there or null for both.
     */
    class Change(val pageId: String, val dirty: FloatArray?, val source: CanvasEditorController, val layer: Int? = null)

    private class SharedHistory(val history: History) {
        var users = 0
    }

    private val controllers = ArrayList<CanvasEditorController>()
    private val histories = HashMap<String, SharedHistory>()

    /** Bytes of tiles all canvases on screen keep together; each live controller gets its share. */
    val TILE_BUDGET: Long = (Runtime.getRuntime().maxMemory() / 4).coerceIn(48L shl 20, 192L shl 20)

    private fun shareTileBudget() {
        if (controllers.isEmpty()) return
        val share = TILE_BUDGET / controllers.size
        for (c in controllers) c.tiles.budgetBytes = share
    }

    /** Registers [c] and returns the history of its document. */
    fun attach(c: CanvasEditorController): History {
        controllers += c
        shareTileBudget()
        val shared = histories.getOrPut(c.docId) { SharedHistory(History()) }
        shared.users++
        return shared.history
    }

    /** Unregisters [c] after it released its pages; drops history entries of pages no one holds any more. */
    fun detach(c: CanvasEditorController) {
        controllers.remove(c)
        shareTileBudget()
        val shared = histories[c.docId] ?: return
        if (--shared.users <= 0) {
            histories.remove(c.docId)
            return
        }
        for (pageId in shared.history.pages()) {
            if (loadedPage(c.docId, pageId) == null) shared.history.dropPage(pageId)
        }
    }

    /** The engine page [pageId] of [docId] as held by any live controller, or null when none has it loaded. */
    fun loadedPage(docId: String, pageId: String): EnginePage? =
        controllers.firstNotNullOfOrNull { if (it.docId == docId) it.loadedEngine(pageId) else null }

    /** Number of live controllers of [docId] (tests, diagnostics). */
    fun controllerCount(docId: String): Int = controllers.count { it.docId == docId }

    /** The controller that speaks for all that show the page [pageId]. */
    fun holder(docId: String, pageId: String): CanvasEditorController? =
        controllers.firstOrNull { it.docId == docId && it.loadedEngine(pageId) != null }

    /** Somebody is just writing on the page [pageId], in whichever window: see [CanvasEditorController.isWrittenOn]. */
    fun isWrittenOn(docId: String, pageId: String): Boolean = controllers.any { it.docId == docId && it.isWrittenOn(pageId) }

    /** Where lines are just going from one page of [docId] to another, in whichever window: undo and redo wait for that ([MakeRoom.defer]). */
    fun movesLines(docId: String): MakeRoom? = controllers.firstOrNull { it.docId == docId && it.makeRoom.isBusy }?.makeRoom

    /** A graph is opened in [docId]: no line waits any more, in whichever window, to pull the page from under it. */
    fun closeRoom(docId: String) = controllers.toList().forEach { if (it.docId == docId) it.makeRoom.close(atOnce = true) }

    /** Text that is just being typed on one of [pageIds] goes onto its page, before something happens to the page. */
    fun finishTyping(docId: String, pageIds: Collection<String>) = controllers.toList().forEach { if (it.docId == docId) it.finishTyping(pageIds) }

    /**
     * Something is about to happen to pages of [docId]: a knob that is being pulled there goes back first, in
     * whichever window. That of [but] goes on. Also before anything is selected: a graph that becomes ink
     * afterwards would take that away, and only its frame would stay.
     */
    fun dropPulls(docId: String, but: CanvasEditorController? = null) {
        for (i in controllers.indices.reversed()) {
            val c = controllers.getOrNull(i) ?: continue
            if (c !== but && c.docId == docId) c.knobs.drop()
        }
    }

    /** What knobs of [docId] have been let go at is ink now, in whichever window, and no step comes from there later on. */
    fun finishValues(docId: String) {
        for (i in controllers.indices.reversed()) controllers.getOrNull(i)?.let { if (it.docId == docId) it.knobs.finish() }
    }

    /** See [CanvasInput.partErase]: of the erasers that are on their way in [docId], in whichever window. */
    fun partErase(docId: String, pageId: String?) {
        for (i in controllers.indices.reversed()) controllers.getOrNull(i)?.let { if (it.docId == docId) it.input.partErase(pageId) }
    }

    /** The graph that is open in the window of [c], in whichever half of it: there is one at a time, as there is one keyboard. */
    fun graphIn(c: CanvasEditorController): GraphBuilder? = inWindow(c).firstOrNull { it.graphs.session != null }?.graphs

    /** The canvases in the window of [c], itself first. One that is on its way out is none of them: the graph on it goes with its notebook. */
    fun inWindow(c: CanvasEditorController): List<CanvasEditorController> {
        val root = c.host?.rootView
        return listOf(c) + controllers.filter { it !== c && !it.isLeaving && root != null && it.host?.rootView === root }
    }

    /** Whoever has the ink of a graph on the page [pageId] open, in whichever window. */
    fun graphOn(docId: String, pageId: String): GraphBuilder? = controllers.firstOrNull { it.docId == docId && it.graphs.hasInkOn(pageId) }?.graphs

    /** Whether a graph that is not ink yet is being built on the page [pageId], in whichever window, and some of it lies below the height [below] (pt). */
    fun hasNewGraph(docId: String, pageId: String, below: Float): Boolean = controllers.any { it.docId == docId && it.graphs.isNewOn(pageId, below) }

    /** Pages of [docId] have changed: see [GraphBuilder.look]. */
    fun lookAtGraphs(docId: String) = controllers.toList().forEach { if (it.docId == docId) it.graphs.look() }

    /** A graph in [docId] has gone a step, or is not open any more. */
    fun stepsChanged(docId: String) = controllers.toList().forEach { if (it.docId == docId) it.onStepsChanged() }

    /** The last thing a pen did in [docId], in whichever window, was a line that has selected something: see [CanvasInput.returnLoop]. */
    fun holdsLoop(docId: String): Boolean = controllers.any { it.docId == docId && it.input.holdsLoop }

    /** That line is ink again; false when there is none. */
    fun returnLoop(docId: String): Boolean = controllers.toList().any { it.docId == docId && it.returnLoop() }

    /** That line does not come back any more. */
    fun dropLoops(docId: String) = controllers.toList().forEach { if (it.docId == docId) it.input.dropLoop() }

    /** There is such a line now, or it is there no more. */
    fun loopChanged(docId: String) = controllers.toList().forEach { if (it.docId == docId) it.updateHistoryFlags() }

    fun publish(change: Change) {
        for (c in controllers.toList()) {
            if (c !== change.source && c.docId == change.source.docId) c.onSharedChange(change)
        }
    }
}
