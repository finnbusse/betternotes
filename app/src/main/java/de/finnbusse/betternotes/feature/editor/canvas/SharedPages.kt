package de.finnbusse.betternotes.feature.editor.canvas

/**
 * Coordination between controllers that show the same document at the same time ("open in new
 * window"). `PageStore` hands every controller the same engine page, so content, selection and
 * the engine undo stacks are shared; this object keeps the editor-side state consistent:
 *
 * - one [History] per open document, shared by all its controllers, so undo in either window
 *   always pops the newest step of the document (matching the shared engine stacks);
 * - change signals: after a controller mutates a page, every other controller showing that page
 *   invalidates the dirty tiles, re-reads the box elements and re-checks its selection.
 *
 * Main thread only.
 */
internal object SharedPages {
    /** A page changed through [source]. [dirty] is the page area (pt) or null for "selection only". */
    class Change(val pageId: String, val dirty: FloatArray?, val source: CanvasEditorController)

    private class SharedHistory(val history: History) {
        var users = 0
    }

    private val controllers = ArrayList<CanvasEditorController>()
    private val histories = HashMap<String, SharedHistory>()

    /** Registers [c] and returns the history of its document. */
    fun attach(c: CanvasEditorController): History {
        controllers += c
        val shared = histories.getOrPut(c.docId) { SharedHistory(History()) }
        shared.users++
        return shared.history
    }

    fun detach(c: CanvasEditorController) {
        controllers.remove(c)
        val shared = histories[c.docId] ?: return
        if (--shared.users <= 0) histories.remove(c.docId)
    }

    /** Number of live controllers of [docId] (tests, diagnostics). */
    fun controllerCount(docId: String): Int = controllers.count { it.docId == docId }

    fun publish(change: Change) {
        for (c in controllers.toList()) {
            if (c !== change.source && c.docId == change.source.docId) c.onSharedChange(change)
        }
    }
}
