package de.finnbusse.betternotes.feature.editor.canvas

import android.icu.text.BreakIterator
import android.os.Handler
import android.os.Looper
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.engine.EnginePage
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.ElementJson
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.TextFlow
import de.finnbusse.betternotes.core.model.TextPayload
import de.finnbusse.betternotes.feature.editor.render.BoxItem
import de.finnbusse.betternotes.feature.editor.render.InkContrast
import de.finnbusse.betternotes.feature.editor.render.Pagination
import de.finnbusse.betternotes.feature.editor.render.PaperGeometry
import de.finnbusse.betternotes.feature.editor.render.RichText
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** A frame of page text as stored on one page: payload JSON and box. */
internal class FrameRecord(val json: String, val m: FloatArray, val w: Float, val h: Float)

/**
 * One page's share of a page-text undo step. While the page lives with its engine undo stack,
 * the step is [steps] engine undo/redo steps. Once the page was deleted (and possibly
 * re-created) the part is [detached] and undo/redo set the frame to [before]/[after] directly
 * (re-creating or deleting the page as needed).
 */
internal class FlowPart(
    var pageId: String,
    var steps: Int,
    val before: FrameRecord?,
    var after: FrameRecord?,
    /** The page is owned by the flow (inserted for page text): it may be deleted when it holds nothing. */
    val ownsPage: Boolean,
    /** Previous page at record time (where a re-created page goes). */
    var anchor: String?,
    val spec: PageSpec,
    val position: Int,
) {
    var detached = false
}

/** One undo step of page text: everything one editing session changed on all pages of the story. */
internal class FlowGroup(val story: String, val parts: List<FlowPart>)

/**
 * Page text ("Seitentext"): a page-filling text frame per page whose text flows on to the next
 * pages like in a word processor (see [TextFlow] and [Pagination]).
 *
 * The frame being edited lives in the [TextEditor] overlay; every other frame of the story is in
 * the engine. When the edited text no longer fits, the lines that do not fit move to the next
 * page of the story (a new page with the same paper is inserted when there is none); deleting
 * text pulls lines back (after a short pause and always when editing ends). The caret follows
 * its text across pages. Everything one editing session changes on all pages is one undo step
 * ([FlowGroup]); while editing, undo/redo step through the typing of the session.
 */
internal class PageText(private val c: CanvasEditorController) {
    /** Geometry of the frame of a page (pt). */
    data class Geometry(val x: Float, val y: Float, val w: Float, val h: Float, val pitch: Float, val descent: Float, val fontSize: Float)

    private class Snapshot(val frames: Map<String, String>, val pageId: String, val caret: Int)

    private class Session(val story: String) {
        val steps = LinkedHashMap<String, Int>()
        val before = HashMap<String, FrameRecord?>()
        val owns = HashMap<String, Boolean>()
        val anchors = HashMap<String, String?>()
        val specs = HashMap<String, PageSpec>()
        val positions = HashMap<String, Int>()
        val created = HashSet<String>()
        var pendingPage: String? = null
        var pendingAfter: String? = null
        var closingAt: String? = null
        val undo = ArrayList<Snapshot>()
        val redo = ArrayList<Snapshot>()
        var burst = false
    }

    private var session: Session? = null
    private val main = Handler(Looper.getMainLooper())
    private var switching = false
    private var internal = false

    /** Pages re-created by undo/redo waiting for their frame: page id → frame. */
    private val recreating = HashMap<String, Pair<FrameRecord, FlowPart>>()
    private var recreatingJobs = 0

    /** Pages page text no longer needs that are still on their way into the trash. */
    private var deletingJobs = 0

    private val overflowCheck = Runnable { checkOverflow() }
    /** True while the pause pull-back of the edited frame is due (text changed, [idlePull] not yet run). */
    private var pullDue = false
    private val idlePull = Runnable {
        pullDue = false
        session?.burst = false
        if (c.textEditor.isFlow) reflow(c.textEditor.editingSlot ?: return@Runnable, null, 0)
    }

    val isEditing: Boolean get() = session != null && c.textEditor.isFlow

    /** True while the session holds [ps] (it must stay loaded). */
    fun holds(ps: PageSlot): Boolean {
        val s = session ?: return recreating.containsKey(ps.id)
        return ps.id in s.before || ps.id == s.pendingPage || recreating.containsKey(ps.id)
    }

    /** True when page [id] is awaited by page text (inserted for the flow or re-created by undo). */
    fun wants(id: String): Boolean = session?.pendingPage == id || recreating.containsKey(id)

    /** True while a page is being inserted or re-created for page text (the flow continues once it is there). */
    val busy: Boolean get() = session?.let { it.pendingPage != null || it.pendingAfter != null } == true || recreating.isNotEmpty() || recreatingJobs > 0 || deletingJobs > 0

    val canUndoInSession: Boolean get() = isEditing && session?.undo?.isNotEmpty() == true
    val canRedoInSession: Boolean get() = isEditing && session?.redo?.isNotEmpty() == true

    // ------------------------------------------------------------------ frames

    /** The page-text frame on [ps] (first one), or null. */
    fun frameOn(ps: PageSlot, story: String? = null): BoxItem? {
        c.refreshBoxes(ps)
        return ps.boxes.firstOrNull { val f = it.text?.flow; f != null && (story == null || f.story == story) }
    }

    fun isFrame(ps: PageSlot, id: Long): Boolean = ps.boxes.any { it.id == id && it.text?.flow != null }

    /** Removes page-text frames from the selection of [ps]. Returns the number of elements still selected. */
    fun excludeFromSelection(ps: PageSlot, ids: LongArray): LongArray {
        if (ids.isEmpty()) return ids
        c.refreshBoxes(ps)
        val frames = ps.boxes.filter { it.text?.flow != null }.map { it.id }.toSet()
        if (frames.isEmpty() || ids.none { it in frames }) return ids
        return ids.filter { it !in frames }.toLongArray()
    }

    private fun record(item: BoxItem?): FrameRecord? = item?.let { FrameRecord(it.element.payload, it.m.copyOf(), it.element.w, it.element.h) }

    private fun specOf(e: PageEntity) = PageSpec(e.width, e.height, e.template, e.paperColor, e.spacing)

    /** Records the state of [ps] before the session first changes it. */
    private fun touch(ps: PageSlot, created: Boolean = false) {
        val s = session ?: return
        if (ps.id in s.before) return
        s.before[ps.id] = if (created) null else record(frameOn(ps, s.story))
        s.owns[ps.id] = created || frameOn(ps, s.story)?.text?.flow?.ownsPage == true
        s.anchors[ps.id] = c.slots.getOrNull(ps.index - 1)?.id
        s.specs[ps.id] = specOf(ps.entity)
        s.positions[ps.id] = ps.index
        if (created) s.created += ps.id
    }

    private fun steps(ps: PageSlot, n: Int, dirty: FloatArray) {
        if (n <= 0) return
        val s = session
        if (s != null) s.steps[ps.id] = (s.steps[ps.id] ?: 0) + n
        c.applied(ps, dirty, n, record = s == null)
    }

    /** Called by the text editor for the engine steps of committing the edited frame. */
    fun recordSteps(ps: PageSlot, dirty: FloatArray, n: Int) {
        touch(ps)
        steps(ps, n, dirty)
        if (n == 0) c.applied(ps, dirty, 0)
    }

    private fun frameDirty(item: BoxItem): FloatArray = floatArrayOf(item.bounds[0] - 4f, item.bounds[1] - 4f, item.bounds[2] + 4f, item.bounds[3] + 4f)

    /** Writes [payload] into the frame [item] of [ps]. */
    private fun write(ps: PageSlot, item: BoxItem, payload: TextPayload) {
        val ep = ps.engine ?: return
        val json = ElementJson.encodeToString(TextPayload.serializer(), payload)
        if (json == item.element.payload) return
        touch(ps)
        if (c.engineCall { NativeEngine.elementSetPayload(ep.handle, item.id, json) } == true) steps(ps, 1, frameDirty(item))
    }

    private fun addFrame(ps: PageSlot, geometry: Geometry, payload: TextPayload): Long {
        val ep = ps.engine ?: return 0L
        val id = c.engineCall {
            NativeEngine.elementAdd(
                ep.handle, NativeEngine.KIND_TEXT, floatArrayOf(1f, 0f, 0f, 1f, geometry.x, geometry.y), geometry.w, geometry.h,
                ElementJson.encodeToString(TextPayload.serializer(), payload), System.currentTimeMillis(),
            )
        } ?: 0L
        if (id != 0L) steps(ps, 1, floatArrayOf(geometry.x - 4f, geometry.y - 4f, geometry.x + geometry.w + 4f, geometry.y + geometry.h + 4f))
        return id
    }

    private fun removeFrame(ps: PageSlot, item: BoxItem) {
        val ep = ps.engine ?: return
        touch(ps)
        val d = FloatArray(4)
        if (c.engineCall { NativeEngine.elementRemove(ep.handle, item.id, d) } == true) steps(ps, 1, frameDirty(item))
    }

    private fun isEmptyPage(ps: PageSlot): Boolean = (ps.engine?.let { ep -> c.engineCall { NativeEngine.pageElementCount(ep.handle, NativeEngine.KIND_ALL) } } ?: 1) == 0

    private fun deletePage(ps: PageSlot) {
        if (c.slots.size <= 1) return
        val id = ps.id
        deletingJobs++
        c.scope.launch {
            try {
                // What was on it is safe on the page it went to.
                c.app.pageStore.awaitMoved()
                c.app.pages.deletePages(c.docId, listOf(id))
            } finally {
                deletingJobs--
            }
        }
    }

    // ------------------------------------------------------------------ starting

    /** Starts page text on the page in the viewport centre: creates its frame or continues it at the end. */
    fun start() {
        val ps = c.slots.getOrNull(c.viewport.centerPage()) ?: return
        if (ps.infinite) return
        c.textEditor.finish()
        c.selectionState.clear()
        val ep = c.loadNow(ps) ?: return
        val existing = frameOn(ps)
        if (existing != null) {
            c.textEditor.edit(ps, existing.id, existing.text?.text?.length ?: 0)
            return
        }
        val g = geometry(ps.entity)
        val payload = TextPayload(
            fontSize = g.fontSize,
            color = InkContrast.textColor(paperOf(ps)),
            exactColor = !c.tools.adaptInk,
            padding = 0f,
            flow = TextFlow(story = UUID.randomUUID().toString(), pitch = g.pitch, descent = g.descent),
        )
        if (ep.handle == 0L) return
        session = Session(payload.flow!!.story)
        touch(ps)
        val id = addFrame(ps, g, payload)
        if (id == 0L) {
            session = null
            return
        }
        c.refreshBoxes(ps, force = true)
        c.textEditor.edit(ps, id, 0)
    }

    /** Edits the frame [id] of [ps] at the page point ([px], [py]). */
    fun editAt(ps: PageSlot, id: Long, px: Float, py: Float) {
        val item = ps.boxes.firstOrNull { it.id == id } ?: return
        val p = item.text ?: return
        val layout = c.boxPainter.layoutFor(item, p, item.element.w)
        val lx = px - item.m[4] - p.padding
        val ly = py - item.m[5] - p.padding
        val line = layout.getLineForVertical(ly.roundToInt().coerceAtLeast(0))
        val offset = if (ly > layout.height) p.text.length else layout.getOffsetForHorizontal(line, lx)
        c.textEditor.edit(ps, id, offset.coerceIn(0, p.text.length))
    }

    /** Removes the page text of the page in the viewport centre (its whole story) as one undo step. */
    fun remove() {
        val centre = c.slots.getOrNull(c.viewport.centerPage()) ?: return
        c.textEditor.finish()
        val story = frameOn(centre)?.text?.flow?.story ?: return
        session = Session(story)
        for ((ps, item) in storyPages(centre, story)) {
            removeFrame(ps, item)
            if (item.text?.flow?.ownsPage == true && isEmptyPage(ps)) deletePage(ps)
        }
        endSession()
    }

    // ------------------------------------------------------------------ editor callbacks

    fun onBegin(ps: PageSlot, story: String) {
        val s = session
        if (s == null || s.story != story) {
            if (s != null) endSession()
            session = Session(story)
        }
    }

    /** Before the text of the edited frame changes (user input): keeps an undo snapshot per typing burst. */
    fun beforeChange() {
        val s = session ?: return
        if (internal || s.burst) return
        s.undo += snapshot() ?: return
        if (s.undo.size > MAX_SNAPSHOTS) s.undo.removeAt(0)
        s.redo.clear()
        s.burst = true
        c.updateHistoryFlags()
    }

    fun onTextChanged() {
        if (internal) return
        main.removeCallbacks(overflowCheck)
        main.post(overflowCheck)
        main.removeCallbacks(idlePull)
        main.postDelayed(idlePull, IDLE_MS)
        pullDue = true
    }

    /** Font, base size, colour or its adaption of the edited frame changed: every page of the story follows. */
    fun onBoxStyleChanged(style: TextPayload) {
        val s = session ?: return
        val edited = c.textEditor.editingSlot ?: return
        // the whole story, also its pages that are not open (else the next reflow would bring the old style back)
        for ((ps, item) in storyPages(edited, s.story)) {
            if (ps === edited) continue
            val p = item.text ?: continue
            if (p.font != style.font || p.fontSize != style.fontSize || p.color != style.color || p.exactColor != style.exactColor) {
                write(ps, item, p.copy(font = style.font, fontSize = style.fontSize, color = style.color, exactColor = style.exactColor))
            }
        }
        onTextChanged()
    }

    /** The text editor closed a frame (after committing it). */
    fun onEditorClosed(ps: PageSlot) {
        main.removeCallbacks(overflowCheck)
        main.removeCallbacks(idlePull)
        pullDue = false
        if (switching) return
        endSession(ps)
    }

    /** The editor overlay was dropped without commit (its page went away). */
    fun onEditorCancelled() {
        main.removeCallbacks(overflowCheck)
        main.removeCallbacks(idlePull)
        pullDue = false
        if (!switching) finishGroup()
    }

    // ------------------------------------------------------------------ flow

    private fun checkOverflow() {
        val ed = c.textEditor
        if (!ed.isFlow || internal) return
        val ps = ed.editingSlot ?: return
        val item = ps.boxes.firstOrNull { it.id == ed.editingId } ?: return
        val p = ed.currentPayload() ?: return
        val lines = measure(p, item.element.w)
        if (lines.count == 0 || lines.bottoms[lines.count - 1] <= item.element.h + 0.5f) return
        reflow(ps, null, 0)
    }

    private fun measure(p: TextPayload, width: Float): Pagination.Lines =
        Pagination.Lines.of(RichText.layout(RichText.toSpannable(p), p, width))

    /** [ps] and the following pages that continue [story] (pages are loaded as needed). */
    private fun chain(ps: PageSlot, story: String): List<Pair<PageSlot, BoxItem>> {
        val out = ArrayList<Pair<PageSlot, BoxItem>>()
        var i = ps.index
        while (true) {
            val slot = c.slots.getOrNull(i) ?: break
            if (c.loadNow(slot) == null) break
            val item = frameOn(slot, story) ?: break
            out += slot to item
            i++
        }
        return out
    }

    /** Every page of [story] around [ps] (which holds a frame of it), first to last; pages are loaded as needed. */
    private fun storyPages(ps: PageSlot, story: String): List<Pair<PageSlot, BoxItem>> {
        var first = ps
        while (true) first = previous(first, story)?.first ?: break
        return chain(first, story)
    }

    /** The previous page of the story before [ps], or null. */
    private fun previous(ps: PageSlot, story: String): Pair<PageSlot, BoxItem>? {
        val prev = c.slots.getOrNull(ps.index - 1) ?: return null
        if (c.loadNow(prev) == null) return null
        return frameOn(prev, story)?.let { prev to it }
    }

    /**
     * Re-paginates the story from [start] on. When [start] is being edited, its text comes from
     * the editor; the caret (story offset [caret] or the editor's caret) follows its text, and
     * the editor moves to the page the caret ends up on. Returns false when a page has to be
     * inserted first (the flow continues once it is there).
     */
    private fun reflow(start: PageSlot, caret: Int?, prefer: Int): Boolean {
        val ed = c.textEditor
        val editing = ed.isFlow && ed.editingSlot === start
        val startItem = (if (editing) start.boxes.firstOrNull { it.id == ed.editingId } else null) ?: frameOn(start) ?: return true
        val story = startItem.text?.flow?.story ?: return true
        val base = (if (editing) ed.currentPayload() else startItem.text) ?: return true
        // The following pages of the story, opened only when the flow reaches them.
        val links = arrayListOf(start to startItem)
        var chainEnded = false
        fun link(k: Int): Pair<PageSlot, BoxItem>? {
            while (links.size <= k && !chainEnded) {
                val slot = c.slots.getOrNull(links.last().first.index + 1)
                val item = slot?.takeIf { c.loadNow(it) != null }?.let { frameOn(it, story) }
                if (slot == null || item == null) chainEnded = true else links += slot to item
            }
            return links.getOrNull(k)
        }
        // Page by page: pull the text of following pages in while the rest fits, cut where it no
        // longer does. Stops as soon as a page already holds exactly what flows onto it (the pages
        // after it are unchanged then), so a pause in typing costs about one page of layout.
        val slices = ArrayList<TextPayload>()
        val cuts = ArrayList<Pagination.Cut>()
        var rest = base
        var consumed = 1
        var offset = 0
        var unchangedFrom = -1
        while (true) {
            val k = slices.size
            val (_, item) = links[k]
            val measureK = { p: TextPayload -> measure(p, item.element.w) }
            val hint = (item.text?.text?.length ?: 0) * 3 / 2 + 256
            var cut = Pagination.cutFor(rest, item.element.h, measureK, hint)
            while (cut == null) {
                val next = link(consumed) ?: break
                rest = Pagination.join(rest, next.second.text ?: TextPayload())
                consumed++
                cut = Pagination.cutFor(rest, item.element.h, measureK, hint)
            }
            if (cut == null) {
                slices += rest
                break
            }
            val (a, b) = Pagination.split(rest, cut)
            slices += a
            cuts += Pagination.Cut(offset + cut.endA, offset + cut.startB)
            offset += cut.startB
            val following = link(k + 1)
            if (following == null) {
                // the text runs past the last page of the story: a page has to be inserted first
                requestPage(links.last().first)
                return false
            }
            if (consumed == k + 2 && following.second.text?.let { sameSlice(it, b) } == true) {
                unchangedFrom = k + 1
                break
            }
            if (consumed == k + 1) {
                rest = Pagination.join(b, following.second.text ?: TextPayload())
                consumed++
            } else {
                rest = b
            }
        }
        val caretStory = caret ?: if (editing) ed.caret() else -1
        val first = slices[0]
        val target = if (caretStory >= 0) Pagination.locate(caretStory, cuts, prefer) else null
        val written = if (unchangedFrom >= 0) unchangedFrom else consumed
        val changed = links.take(written)
        c.app.pageStore.moveContent(changed.mapNotNull { it.first.engine }) {
            // other pages: the new slices, then the pages whose text moved up entirely
            for (k in 1 until written) {
                val (ps, item) = links[k]
                val old = item.text ?: continue
                val slice = slices.getOrNull(k) ?: vacant(base)
                write(ps, item, slice.copy(flow = slice.flow?.copy(ownsPage = old.flow?.ownsPage == true), padding = old.padding))
            }
            if (editing) {
                internal = true
                try {
                    ed.replaceContent(first, if (target != null && target.first == 0) target.second else null)
                } finally {
                    internal = false
                }
                if (written > 1) ed.keepDraft()
            } else {
                write(start, startItem, first.copy(flow = first.flow?.copy(ownsPage = startItem.text?.flow?.ownsPage == true)))
            }
            val before = changed.mapIndexed { k, (_, item) -> if (k == 0) base.text else item.text?.text.orEmpty() }
            safeOrder(before, List(written) { k -> slices.getOrNull(k)?.text.orEmpty() }).mapNotNull { changed[it].first.engine }
        }
        if (target != null && (target.first != 0 || !editing)) {
            val (ps, _) = links.getOrNull(target.first) ?: return true
            val item = frameOn(ps, story) ?: return true
            moveEditor(ps, item.id, target.second)
        }
        return true
    }

    /** True when slice [a] (as stored) holds the same text, formatting and flow position as [b]. */
    private fun sameSlice(a: TextPayload, b: TextPayload): Boolean =
        a.text == b.text && a.spans == b.spans && a.paragraphs == b.paragraphs &&
            a.flow?.joined == b.flow?.joined && (a.flow?.listCarry ?: 0) == (b.flow?.listCarry ?: 0)

    private fun vacant(base: TextPayload): TextPayload =
        base.copy(text = "", spans = emptyList(), paragraphs = emptyList(), flow = base.flow?.copy(joined = true, listCarry = 0))

    /** Commits the edited frame and continues editing frame [id] of [ps] at [offset] (scrolled into view). */
    private fun moveEditor(ps: PageSlot, id: Long, offset: Int) {
        val ed = c.textEditor
        if (ed.editingSlot === ps && ed.editingId == id) {
            ed.setCaret(offset)
            return
        }
        switching = true
        try {
            ed.finish()
        } finally {
            switching = false
        }
        c.refreshBoxes(ps, force = true)
        ed.edit(ps, id, offset)
        ed.revealCaret()
    }

    private fun requestPage(after: PageSlot) {
        val s = session ?: return
        if (s.pendingPage != null || s.pendingAfter != null) return
        s.pendingAfter = after.id
        val spec = specOf(after.entity)
        val position = after.index + 1
        c.scope.launch {
            val page = c.app.pages.addPage(c.docId, position, spec)
            val now = session
            if (now === s) {
                s.pendingPage = page.id
                s.pendingAfter = null
                c.slot(page.id)?.let { ps -> if (ps.engine != null) onPageReady(ps) else c.requestPage(ps) }
            }
        }
    }

    /** An engine page was opened (called by the controller). */
    fun onPageReady(ps: PageSlot) {
        recreating.remove(ps.id)?.let { (record, part) -> restoreFrame(ps, record, part) }
        val s = session ?: return
        if (ps.id != s.pendingPage) return
        s.pendingPage = null
        val g = geometry(ps.entity)
        val ed = c.textEditor
        val story = s.story
        val prev = c.slots.getOrNull(ps.index - 1)
        val template = (if (ed.isFlow && ed.editingSlot === prev) ed.currentPayload() else null)
            ?: prev?.let { frameOn(it, story)?.text } ?: return
        touch(ps, created = true)
        addFrame(ps, g, vacant(template).copy(flow = template.flow?.copy(joined = true, listCarry = 0, ownsPage = true, pitch = g.pitch, descent = g.descent)))
        c.refreshBoxes(ps, force = true)
        val closing = s.closingAt?.let { c.slot(it) }
        val editingSlot = ed.editingSlot
        when {
            closing != null -> {
                s.closingAt = null
                endSession(closing)
            }
            editingSlot != null && ed.isFlow && frameOn(editingSlot, story) != null -> reflow(editingSlot, null, 0)
        }
    }

    // ------------------------------------------------------------------ keys at page boundaries

    /** Backspace at the very start of a continuation frame: joins it with the previous page. Returns true when handled. */
    fun backspaceAtStart(): Boolean {
        val ed = c.textEditor
        val ps = ed.editingSlot ?: return false
        val item = ps.boxes.firstOrNull { it.id == ed.editingId } ?: return false
        val story = item.text?.flow?.story ?: return false
        val (prev, prevItem) = previous(ps, story) ?: return false
        val cur = ed.currentPayload() ?: return false
        val prevPayload = prevItem.text ?: return false
        beforeChange()
        session?.burst = false
        switching = true
        try {
            ed.finish()
        } finally {
            switching = false
        }
        val newPrev: TextPayload
        val newCur: TextPayload
        if (cur.flow?.joined == true && prevPayload.text.isNotEmpty()) {
            // one user-perceived character: a flag or a family emoji goes as a whole
            val cut = lastGraphemeStart(prevPayload.text)
            newPrev = Pagination.slice(prevPayload, 0, cut)
            newCur = cur
        } else {
            newPrev = prevPayload
            newCur = cur.copy(flow = cur.flow?.copy(joined = true))
        }
        c.refreshBoxes(ps, force = true)
        frameOn(ps, story)?.let { write(ps, it, newCur) }
        write(prev, prevItem, newPrev)
        c.refreshBoxes(prev, force = true)
        reflow(prev, newPrev.text.length, 1)
        if (!c.textEditor.isEditing) frameOn(prev, story)?.let { c.textEditor.edit(prev, it.id, newPrev.text.length) }
        return true
    }

    private fun lastGraphemeStart(text: String): Int {
        val it = BreakIterator.getCharacterInstance()
        it.setText(text)
        val start = it.preceding(text.length)
        return if (start == BreakIterator.DONE) 0 else start
    }

    /** True when the edited frame continues the story of a previous page. */
    fun canJoinBackward(): Boolean {
        val ed = c.textEditor
        val ps = ed.editingSlot ?: return false
        val story = ps.boxes.firstOrNull { it.id == ed.editingId }?.text?.flow?.story ?: return false
        return previous(ps, story) != null
    }

    /** True when the story continues with text on the next page. */
    fun canMoveForward(): Boolean {
        val ed = c.textEditor
        val ps = ed.editingSlot ?: return false
        val story = ps.boxes.firstOrNull { it.id == ed.editingId }?.text?.flow?.story ?: return false
        val next = c.slots.getOrNull(ps.index + 1) ?: return false
        if (c.loadNow(next) == null) return false
        val item = frameOn(next, story)?.text ?: return false
        return !Pagination.isVacant(item)
    }

    /** Arrow keys at the start/end of a frame move to the neighbouring page of the story. Returns true when handled. */
    fun moveAcross(forward: Boolean): Boolean {
        val ed = c.textEditor
        val ps = ed.editingSlot ?: return false
        val item = ps.boxes.firstOrNull { it.id == ed.editingId } ?: return false
        val story = item.text?.flow?.story ?: return false
        if (pullDue && pullBackBeforeLeaving(ps, story, forward)) return true
        if (forward) {
            val next = c.slots.getOrNull(ps.index + 1) ?: return false
            if (c.loadNow(next) == null) return false
            val nextItem = frameOn(next, story) ?: return false
            if (Pagination.isVacant(nextItem.text ?: return false)) return false
            moveEditor(next, nextItem.id, 0)
        } else {
            val (prev, prevItem) = previous(ps, story) ?: return false
            moveEditor(prev, prevItem.id, prevItem.text?.text?.length ?: 0)
        }
        return true
    }

    /**
     * The caret leaves [ps] while its pause pull-back is still due: the frame is committed and
     * [ps] reflowed now (no frame is edited meanwhile, so no typed text can be overwritten).
     * Returns true when the caret stays on [ps] (moving forward, the text that followed the caret
     * was pulled onto [ps]); otherwise no frame is edited and the caller moves on.
     */
    private fun pullBackBeforeLeaving(ps: PageSlot, story: String, forward: Boolean): Boolean {
        main.removeCallbacks(idlePull)
        pullDue = false
        session?.burst = false
        val ed = c.textEditor
        val before = ed.currentPayload()?.text?.length ?: return false
        switching = true
        try {
            ed.finish()
        } finally {
            switching = false
        }
        c.refreshBoxes(ps, force = true)
        reflow(ps, null, 0)
        c.refreshBoxes(ps, force = true)
        val now = frameOn(ps, story) ?: return false
        val stays = forward && (now.text?.text?.length ?: 0) > before
        if (stays || !forward && previous(ps, story) == null || forward && !canContinueAfter(ps, story)) {
            // the caret stays where it was, now in front of the text pulled back
            ed.edit(ps, now.id, before)
            ed.revealCaret()
            return true
        }
        return false
    }

    private fun canContinueAfter(ps: PageSlot, story: String): Boolean {
        val next = c.slots.getOrNull(ps.index + 1) ?: return false
        if (c.loadNow(next) == null) return false
        val item = frameOn(next, story)?.text ?: return false
        return !Pagination.isVacant(item)
    }

    // ------------------------------------------------------------------ in-session undo

    private fun snapshot(): Snapshot? {
        val s = session ?: return null
        val ed = c.textEditor
        val editing = ed.editingSlot ?: return null
        val frames = HashMap<String, String>()
        for (ps in c.slots) {
            if (ps.engine == null) continue
            val item = frameOn(ps, s.story) ?: continue
            frames[ps.id] = item.element.payload
        }
        ed.currentPayload()?.let { frames[editing.id] = ElementJson.encodeToString(TextPayload.serializer(), it) }
        return Snapshot(frames, editing.id, ed.caret())
    }

    /** Undo/redo while page text is edited: steps through the typing of the session. Returns true when handled. */
    fun stepInSession(undo: Boolean): Boolean {
        val s = session ?: return false
        if (!c.textEditor.isFlow) return false
        val from = if (undo) s.undo else s.redo
        val to = if (undo) s.redo else s.undo
        val target = from.removeLastOrNull() ?: return false
        snapshot()?.let { to += it }
        s.burst = false
        switching = true
        try {
            c.textEditor.finish()
        } finally {
            switching = false
        }
        var editSlot: PageSlot? = null
        var editId = 0L
        moving(s.story) {
            for (ps in c.slots) {
                if (ps.engine == null) continue
                val item = frameOn(ps, s.story) ?: continue
                val json = target.frames[ps.id]
                val payload = when {
                    json != null -> decode(json)
                    // not open when the snapshot was taken: as before the session's first change (a
                    // page the flow inserted had no frame then); pages the session never changed stay
                    ps.id in s.before -> s.before[ps.id]?.let { decode(it.json) } ?: item.text?.let { vacant(it) }
                    else -> null
                }
                if (payload != null) write(ps, item, payload)
                if (ps.id == target.pageId) {
                    editSlot = ps
                    editId = item.id
                }
            }
        }
        val ps = editSlot
        if (ps != null) {
            c.refreshBoxes(ps, force = true)
            c.textEditor.edit(ps, editId, target.caret)
            c.textEditor.revealCaret()
        }
        c.updateHistoryFlags()
        return true
    }

    private fun decode(json: String): TextPayload? = runCatching { ElementJson.decodeFromString<TextPayload>(json) }.getOrNull()

    // ------------------------------------------------------------------ session end

    private fun endSession(at: PageSlot? = null) {
        val s = session ?: return
        if (at != null) {
            // pull back what fits (a page may have to be inserted first: the session ends once it is there)
            if (!reflow(at, null, 0)) {
                s.closingAt = at.id
                return
            }
            // drop frames that ended up empty, and the pages the flow inserted for them
            // (only pages this session changed can have ended up empty)
            val story = s.story
            val changed = s.before.keys.mapNotNull { c.slot(it) }.filter { it.index >= at.index }.sortedBy { it.index }
            for (ps in changed) {
                c.loadNow(ps) ?: continue
                val item = frameOn(ps, story) ?: continue
                val p = item.text
                if (p != null && (Pagination.isVacant(p) || (p.text.isEmpty() && nextHasNoText(ps, story)))) {
                    removeFrame(ps, item)
                    if (p.flow?.ownsPage == true && isEmptyPage(ps)) deletePage(ps)
                }
            }
        }
        finishGroup()
    }

    private fun nextHasNoText(ps: PageSlot, story: String): Boolean {
        val next = c.slots.getOrNull(ps.index + 1) ?: return true
        if (c.loadNow(next) == null) return true
        val item = frameOn(next, story) ?: return true
        return item.text?.text.isNullOrEmpty()
    }

    /** Pushes the session's changes as one undo step. */
    private fun finishGroup() {
        val s = session ?: return
        session = null
        val parts = ArrayList<FlowPart>()
        for ((pageId, before) in s.before) {
            val steps = s.steps[pageId] ?: 0
            val ps = c.slot(pageId)
            val after = ps?.takeIf { it.engine != null }?.let { record(frameOn(it, s.story)) }
            if (steps == 0 && before?.json == after?.json) continue
            if (pageId in s.created && after == null) continue
            parts += FlowPart(
                pageId, steps, before, after, s.owns[pageId] == true, s.anchors[pageId], s.specs[pageId] ?: continue,
                s.positions[pageId] ?: 0,
            )
        }
        if (parts.isNotEmpty()) c.history.pushGroup(FlowGroup(s.story, parts))
        c.updateHistoryFlags()
    }

    // ------------------------------------------------------------------ undo/redo of groups

    /** Undoes or redoes [group] (one page-text editing session). */
    fun step(group: FlowGroup, undo: Boolean) {
        val missing = ArrayList<Pair<FlowPart, FrameRecord>>()
        for (part in group.parts) c.slot(part.pageId)?.let(c::loadNow)
        moving(group.story) { stepParts(group, undo, missing) }
        if (missing.isNotEmpty()) recreate(missing.sortedBy { it.first.position })
    }

    private fun stepParts(group: FlowGroup, undo: Boolean, missing: MutableList<Pair<FlowPart, FrameRecord>>) {
        val parts = if (undo) group.parts.asReversed() else group.parts
        for (part in parts) {
            val target = if (undo) part.before else part.after
            val ps = c.slot(part.pageId)
            if (ps == null) {
                if (target != null) missing += part to target
                continue
            }
            if (c.loadNow(ps) == null) continue
            if (!part.detached) {
                c.engineSteps(ps, undo, part.steps)
            } else {
                setFrame(ps, group.story, target)
            }
            if (target == null && part.ownsPage && isEmptyPage(ps)) {
                part.detached = true
                deletePage(ps)
            }
        }
    }

    /**
     * Runs [change], which moves lines of [story] from page to page, so that they are on the disk
     * with at least one of the pages at every moment (`PageStore.moveContent`).
     */
    private fun moving(story: String, change: () -> Unit) = c.app.pageStore.moveContent(c.slots.mapNotNull { it.engine }) {
        fun texts() = c.slots.filter { it.engine != null }.associateWith { frameOn(it, story)?.text?.text.orEmpty() }
        val before = texts()
        change()
        val after = texts()
        val pages = before.keys.filter { before[it] != after[it] }.sortedBy { it.index }
        safeOrder(pages.map(before::getValue), pages.map { after[it].orEmpty() }).mapNotNull { pages[it].engine }
    }

    /** Sets the story frame of [ps] to [record] (or removes it) directly, outside any undo step. */
    private fun setFrame(ps: PageSlot, story: String, record: FrameRecord?) {
        val ep = ps.engine ?: return
        val item = frameOn(ps, story)
        val d = FloatArray(4)
        when {
            record == null && item != null -> c.engineCall { NativeEngine.elementRemove(ep.handle, item.id, d) }
            record != null && item != null -> c.engineCall { NativeEngine.elementSetPayload(ep.handle, item.id, record.json) }
            record != null -> c.engineCall { NativeEngine.elementAdd(ep.handle, NativeEngine.KIND_TEXT, record.m, record.w, record.h, record.json, System.currentTimeMillis()) }
            else -> Unit
        }
        c.applied(ps, CanvasEditorController.EVERYWHERE.copyOf(), 0)
        ps.engine?.let { c.app.pageStore.markChanged(it) }
    }

    /** Re-creates deleted pages of a group with their frames, front to back (one after the other, so each finds its anchor). */
    private fun recreate(pages: List<Pair<FlowPart, FrameRecord>>) {
        recreatingJobs++
        c.scope.launch {
            try {
                recreateNow(pages)
            } finally {
                recreatingJobs--
            }
        }
    }

    private suspend fun recreateNow(pages: List<Pair<FlowPart, FrameRecord>>) {
        for ((part, record) in pages) {
            val anchorIndex = part.anchor?.let { id -> c.app.pages.getPages(c.docId).indexOfFirst { it.id == id }.takeIf { it >= 0 } }
            val position = if (anchorIndex != null) anchorIndex + 1 else part.position
            val page = c.app.pages.addPage(c.docId, position, part.spec)
            c.history.remapPage(part.pageId, page.id)
            recreating[page.id] = record to part
            c.slot(page.id)?.let { ps -> if (ps.engine != null) onPageReady(ps) else c.requestPage(ps) }
        }
    }

    private fun restoreFrame(ps: PageSlot, record: FrameRecord, part: FlowPart) {
        val ep = ps.engine ?: return
        c.engineCall { NativeEngine.elementAdd(ep.handle, NativeEngine.KIND_TEXT, record.m, record.w, record.h, record.json, System.currentTimeMillis()) }
        part.detached = true
        c.applied(ps, CanvasEditorController.EVERYWHERE.copyOf(), 0)
        c.app.pageStore.markChanged(ep)
    }

    // ------------------------------------------------------------------ geometry

    companion object {
        /**
         * In which order pages of a story that follow one another are written after lines moved
         * between them, by their texts [before] and [after]: of two neighbours always first the
         * one that got lines from the other. Returns indices.
         */
        fun safeOrder(before: List<String>, after: List<String>): List<Int> {
            val order = ArrayList<Int>()
            for (k in before.indices) {
                if (k > 0 && !gaveToFront(before, after, k)) order.add(order.indexOf(k - 1), k) else order += k
            }
            return order
        }

        /** True when the first lines of page [k] are now on the page in front of it. */
        private fun gaveToFront(before: List<String>, after: List<String>, k: Int): Boolean {
            val lastBefore = before[k - 1].takeLast(LOOK)
            if (lastBefore.isNotEmpty() && lastBefore in after[k] && lastBefore !in after[k - 1]) return false
            val first = before[k].take(LOOK)
            return first.isNotEmpty() && (k until after.size).none { first in after[it] }
        }

        /** Characters by which lines are recognised on another page. */
        private const val LOOK = 32

        /** Page margin of page text (2 cm). */
        const val MARGIN = 56.7f
        const val IDLE_MS = 700L
        const val MAX_SNAPSHOTS = 100

        /** The paper ink and text of [ps] are seen on (see [InkContrast.paperOf]). */
        fun paperOf(ps: PageSlot): Int = InkContrast.paperOf(ps.entity)

        /** Frame geometry of page text on [page]: inside the margins, on the ruling of ruled paper. */
        fun geometry(page: PageEntity): Geometry {
            val w = page.width
            val h = page.height
            val s = page.spacing
            val ruled = page.pdfAsset == null && s >= 12f &&
                (page.template == PaperTemplate.RULED || page.template == PaperTemplate.RULED_MARGIN || page.template == PaperTemplate.CORNELL)
            if (ruled) {
                val fontSize = (s * 0.56f * 2f).roundToInt() / 2f
                val size = fontSize.coerceIn(9f, 18f)
                if (page.template == PaperTemplate.CORNELL) {
                    val header = PaperGeometry.cornellHeader(h, s)
                    val summary = PaperGeometry.cornellSummaryTop(h)
                    val left = PaperGeometry.marginX(page.template, w) + 12f
                    val right = w - min(MARGIN, w * 0.06f)
                    // lines at header + s + k * s up to summary - s / 2
                    val n = max(1, floor((summary - s * 0.5f - (header + s)) / s).toInt() + 1)
                    return Geometry(left, header, max(40f, right - left), n * s, s, 0f, size)
                }
                val left = if (page.template == PaperTemplate.RULED_MARGIN) PaperGeometry.marginX(page.template, w) + 12f else MARGIN
                val right = w - MARGIN
                val firstLine = PaperGeometry.ruledTop(s)
                val lastAllowed = min(h - s, h - MARGIN * 0.75f)
                val n = max(1, floor((lastAllowed - firstLine) / s).toInt() + 1)
                return Geometry(left, firstLine - s, max(40f, right - left), n * s, s, 0f, size)
            }
            val fontSize = 12f
            val pitch = (fontSize * 1.55f * 10f).roundToInt() / 10f
            val margin = min(MARGIN, min(w, h) * 0.1f)
            val n = max(1, floor((h - 2 * margin) / pitch).toInt())
            return Geometry(margin, margin, max(40f, w - 2 * margin), n * pitch, pitch, pitch * 0.3f, fontSize)
        }
    }
}
