package de.finnbusse.betternotes.feature.editor.canvas

import android.util.Log
import de.finnbusse.betternotes.core.data.IntegrityEvent
import de.finnbusse.betternotes.core.data.IntegrityEvents
import de.finnbusse.betternotes.core.data.PageRepository
import de.finnbusse.betternotes.core.data.TrashStore
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.data.newId
import de.finnbusse.betternotes.core.data.safety.ArrivalNotes
import de.finnbusse.betternotes.core.data.safety.elementsOn
import de.finnbusse.betternotes.core.engine.EnginePage
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.engine.PageStore
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The page rows of the document and the canvas that shows it, as far as [RoomCommit] needs them.
 * Called on the main thread.
 */
internal interface RoomPages {
    /** A new page called [id] behind the page [pageId], as large and with the same paper; throws when it cannot be written. */
    suspend fun addBehind(pageId: String, id: String): PageEntity

    /**
     * Takes the page [pageId] out of the document again, and for good: there was never anything on it
     * but copies of what is where it came from. Throws when that cannot be written, and when the
     * pen is on it or [untouched] is not true to the end: then it stays, with all that is on it.
     */
    suspend fun remove(pageId: String, untouched: () -> Boolean)

    /**
     * The elements [copies] have come to the new page [target], but may still have to go again:
     * whoever shows the page waits with them. Called before [changed] says the same.
     */
    fun copied(target: EnginePage, copies: LongArray)

    /** One step of the engine changed [page] in the area [dirty]; it is safe already or will be. */
    fun changed(page: EnginePage, dirty: FloatArray)

    /**
     * All of it is done. Returns when the canvas holds the new page [pageId] open itself: the steps
     * of the engine that undo needs are lost when nobody does.
     */
    suspend fun taken(pageId: String)
}

/** What has become of a step over two pages. */
internal enum class RoomResult {
    DONE,

    /** It could not be written. Nothing has changed, and it can be tried again. */
    NOT_WRITTEN,

    /** It is not possible any more: its page is closed, or was written on meanwhile. Nothing has changed. */
    OVER,
}

/** Points of [RoomCommit] where tests cut the power. */
internal enum class RoomStage { PAGE_ADDED, COPIED, TARGET_SAVED, SOURCE_CHANGED }

/**
 * One step for undo that spans two pages: on [source] the lines moved down, and those that no longer
 * fitted went to a page made for them. [RoomCommit.undo] and [RoomCommit.redo] take it back and
 * bring it back. Main thread.
 */
internal class RoomStep internal constructor(
    val source: String,
    /** The lines that go to the other page, as they are called on [source]; fewer when some are erased before they go. */
    internal var goes: LongArray,
    internal val rise: Float,
) {

    /** The page the lines went to; null while there is none. */
    var target: String? = null
        internal set

    /** The lines there. */
    internal var copies = LongArray(0)

    /** When they came there, see [History.mark]. */
    internal var mark = 0

    /** Undo took the copies from the page with a step of the engine, and its redo brings them back. */
    internal var takenBack = false

    /** The pages that have to stay open for it. */
    val pages: List<String> get() = listOfNotNull(source, target)

    /** The page [pageId] was deleted; what went there is in the trash with it. */
    fun onPageGone(pageId: String) {
        if (pageId != target) return
        target = null
        takenBack = false
    }
}

/**
 * Writes what no longer fits on a page after room was made on it to a new page, and takes that back.
 *
 * In this order: a note of what goes where ([ArrivalNotes]), the row of the new page, the copy on it,
 * its file; only when all of that is on the disk the lines leave the page they were on, and the rest
 * of it moves down. Whatever ends the app in between, and whatever cannot be written, every line is
 * on one of the two pages or on both, never on none; and with the note the next start takes the
 * copies from the one that was to get them, and that page with them. If something cannot be written
 * the new page goes again, and the page is as it was.
 *
 * Main thread; only opening and saving pages waits elsewhere. One call at a time.
 */
internal class RoomCommit(
    private val docId: String,
    private val store: PageStore,
    private val pages: RoomPages,
    private val arrivals: ArrivalNotes,
    /** The steps of the document. The pen can be on the page the lines go to before they are there for good, in another window. */
    private val history: History = History(),
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    /** Test hook: called at each [RoomStage]; throwing an Error is the end of the app at that point. */
    internal var fault: ((RoomStage) -> Unit)? = null

    /** One step at a time in the document; and nobody takes a note away while the next one is written. */
    private suspend fun <T> inTurn(block: suspend () -> T): T = withContext(NonCancellable) { history.turn.withLock { block() } }

    /** Pages whose note could not go yet, because they or the page the lines came from could not be written; with that page. */
    private val unsettled = HashMap<String, String>()

    /**
     * Moves the elements [stays] of [source] by [dy], and [goes] to a new page behind it, where they
     * lie [rise] pt higher than now. As soon as that is done [moved] gets the step for undo. Goes on
     * when the caller is cancelled. Both pages can be used all the while: what has left [source]
     * before the lines go does not come to the new page either.
     */
    suspend fun overflow(
        source: EnginePage, stays: LongArray, dy: Float, goes: LongArray, rise: Float, moved: (RoomStep) -> Unit,
    ): RoomResult = inTurn {
        val step = RoomStep(source.pageId, goes, rise)
        // held for itself: the editor may close meanwhile
        val held = opened(source.pageId) ?: return@inTurn RoomResult.OVER
        try {
            when {
                give(step, held, null, moved) { d -> NativeEngine.spreadApply(held.handle, stays, dy, step.goes, d) } -> RoomResult.DONE
                goes.none { isOn(held, it) } -> RoomResult.OVER
                else -> RoomResult.NOT_WRITTEN
            }
        } finally {
            store.release(held)
        }
    }

    /** Copies the lines of [step] to a page, a new one if there is none, and lets [take] remove them from [source] when they are safe there. */
    private suspend fun give(
        step: RoomStep, source: EnginePage, existing: EnginePage?, moved: (RoomStep) -> Unit, take: (dirty: FloatArray) -> Boolean,
    ): Boolean {
        val id = existing?.pageId ?: newId()
        val note = noteOf(step, existing)
        if (attempt { withContext(io) { arrivals.coming(id, note) } } == null) return false
        if (existing == null) {
            if (attempt { pages.addBehind(source.pageId, id) } == null) {
                settled(id)
                return false
            }
            fault?.invoke(RoomStage.PAGE_ADDED)
        }
        val target = existing ?: attempt { withContext(io) { store.acquire(docId, id) } }
        var copies = LongArray(0)
        var done = false
        fun copy(target: EnginePage) {
            copies = NONE
            step.goes = step.goes.filter { isOn(source, it) }.toLongArray()
            val dirty = FloatArray(4)
            step.mark = history.mark()
            attempt { copies = NativeEngine.pageCopyElements(source.handle, step.goes, target.handle, floatArrayOf(1f, 0f, 0f, 1f, 0f, -step.rise), dirty) }
            if (copies.isEmpty()) return
            if (existing == null) pages.copied(target, copies)
            show(target, dirty)
        }
        if (target != null) {
            copy(target)
            fault?.invoke(RoomStage.COPIED)
            if (copies.size == step.goes.size && store.flush(id)) {
                fault?.invoke(RoomStage.TARGET_SAVED)
                val dirty = FloatArray(4)
                store.moveContent(listOf(source, target)) {
                    if (step.goes.any { !isOn(source, it) }) {
                        // somebody was faster than the disk
                        clear(step, target, copies, FloatArray(4))
                        copy(target)
                    }
                    done = copies.size == step.goes.size && copies.isNotEmpty() && attempt { take(dirty) && hasLeft(step, source) } ?: false
                    listOf(target, source)
                }
                if (done) show(source, dirty)
            }
        }
        if (done) {
            step.target = id
            step.copies = copies
            step.takenBack = false
            moved(step)
            history.order(step)
            fault?.invoke(RoomStage.SOURCE_CHANGED)
            if (existing == null) pages.taken(id)
            inOnePlace(source.pageId, id)
        } else {
            withdraw(step, id, target, copies, new = existing == null)
        }
        if (existing == null && target != null) store.release(target)
        return done
    }

    /** What there is to know while the lines of [step] are between its page and [target], or a new one. */
    private fun noteOf(step: RoomStep, target: EnginePage?): ArrivalNotes.Note {
        val others = target?.let { attempt { elementsOn(it) } }?.filter { it !in step.copies }
        return ArrivalNotes.Note(docId, step.source, step.goes.toList(), others.orEmpty())
    }

    /**
     * Nothing is between the pages [source] and [target] any more, as soon as both are on the disk as
     * they are now. When they cannot be written the note stays, for [settle] or the next start.
     */
    private suspend fun inOnePlace(source: String, target: String) {
        unsettled[target] = source
        if (store.flush(source) && store.flush(target)) settled(target)
    }

    private suspend fun settled(target: String) {
        withContext(io) { arrivals.settled(target) }
        unsettled -= target
    }

    /** Everything is being saved: the disk may have room again for what could not be written. A step under way looks after itself. */
    suspend fun settle() {
        if (unsettled.isEmpty() || !history.turn.tryLock()) return
        try {
            for ((target, source) in unsettled.toMap()) inOnePlace(source, target)
        } finally {
            history.turn.unlock()
        }
    }

    /** The lines of [step] are not on [source] any more. If they are, what was done there was another step, and is taken back. */
    private fun hasLeft(step: RoomStep, source: EnginePage): Boolean {
        if (step.goes.none { isOn(source, it) }) return true
        NativeEngine.undo(source.handle, FloatArray(4))
        return false
    }

    /** Nothing was moved: the page the lines were to go to is as it was before, and is gone if it was [new]. */
    private suspend fun withdraw(step: RoomStep, id: String, target: EnginePage?, copies: LongArray, new: Boolean) {
        val dirty = FloatArray(4)
        if (target != null && copies.isNotEmpty()) {
            attempt { clear(step, target, copies, dirty) }
            show(target, dirty)
        }
        if (new) {
            // whoever has the document open beside this canvas sees the page already, and may have written on it
            val untouched = target?.let(::untouched) ?: { true }
            // what cannot be written is a page with nothing on it
            if (target != null && !store.flush(id) && untouched()) store.discard(id)
            if (attempt { pages.remove(id, untouched) } != null) return settled(id)
            // a page that stays is written on like any other
            store.revive(id)
        }
        // the lines never left the page they are on
        inOnePlace(step.source, id)
    }

    /** True for as long as there is nothing on [page], and nothing was written there and taken back either. */
    private fun untouched(page: EnginePage): () -> Boolean {
        val now = NativeEngine.pageRevision(page.handle)
        return { attempt { NativeEngine.pageRevision(page.handle) == now && NativeEngine.pageElementCount(page.handle, NativeEngine.KIND_ALL) == 0 } == true }
    }

    /**
     * Takes [step] back: every line is where it was before, and the new page goes with it, unless
     * something else was written on it meanwhile. The lines are back when this first suspends.
     * False when the page is not open any more, and with it the steps of the engine.
     */
    suspend fun undo(step: RoomStep): Boolean = inTurn {
        val source = opened(step.source) ?: return@inTurn false
        val target = step.target?.let(::opened)
        try {
            val dirty = FloatArray(4)
            if (target == null) {
                val back = attempt { NativeEngine.undo(source.handle, dirty) } ?: false
                if (back) show(source, dirty)
                return@inTurn back
            }
            val left = FloatArray(4)
            var back = false
            var written = true
            val note = noteOf(step, target)
            store.moveContent(listOf(source, target), first = { arrivals.coming(target.pageId, note) }) {
                // written there and taken back since: redo can still bring it
                written = attempt { NativeEngine.canRedo(target.handle) } ?: true
                back = attempt { NativeEngine.undo(source.handle, dirty) } ?: false
                if (back) step.takenBack = attempt { clear(step, target, step.copies, left) } ?: false
                listOf(source, target)
            }
            if (back) {
                show(source, dirty)
                show(target, left)
            }
            val untouched = untouched(target)
            // the lines are on the disk where they came from before the page goes, and it stays when somebody writes there meanwhile
            if (back && !written && untouched() && store.flush(step.source) && attempt { pages.remove(target.pageId, untouched) } != null) {
                step.onPageGone(target.pageId)
            }
            inOnePlace(step.source, target.pageId)
            back
        } finally {
            target?.let(store::release)
            store.release(source)
        }
    }

    /** Takes the [copies] of [step] from [target], and nothing else that lies there. True when the engine's redo brings them back. */
    private fun clear(step: RoomStep, target: EnginePage, copies: LongArray, dirty: FloatArray): Boolean {
        val undone = NativeEngine.undo(target.handle, dirty)
        val gone = undone && copies.none { isOn(target, it) }
        if (!gone) {
            // that was the step of something else
            if (undone) NativeEngine.redo(target.handle, dirty)
            NativeEngine.spreadApply(target.handle, NONE, 0f, copies, dirty)
        }
        history.cleared(step, target.pageId, over = !gone)
        return gone
    }

    /** Brings [step] back after [undo], on a new page when the old one is gone. Unless that is done, nothing has changed. */
    suspend fun redo(step: RoomStep): RoomResult = inTurn {
        val source = opened(step.source) ?: return@inTurn RoomResult.OVER
        val target = step.target?.let(::opened)
        try {
            var done = target != null && step.takenBack && bringBack(step, source, target)
            if (!done && (target == null || !step.takenBack)) done = give(step, source, target, {}) { d -> NativeEngine.redo(source.handle, d) }
            when {
                done -> RoomResult.DONE
                attempt { NativeEngine.canRedo(source.handle) } == true -> RoomResult.NOT_WRITTEN
                // the pen was on the page meanwhile, and that ends all redo there
                else -> RoomResult.OVER
            }
        } finally {
            target?.let(store::release)
            store.release(source)
        }
    }

    /**
     * The redo of [step] on both pages at once; on none of them when one refuses. When something
     * was written on [target] since, its redo is not that of these lines ([RoomStep.takenBack]).
     */
    private suspend fun bringBack(step: RoomStep, source: EnginePage, target: EnginePage): Boolean {
        val dirty = FloatArray(4)
        val there = FloatArray(4)
        var done = false
        val note = noteOf(step, target)
        store.moveContent(listOf(source, target), first = { arrivals.coming(target.pageId, note) }) {
            step.mark = history.mark()
            val came = attempt { NativeEngine.redo(target.handle, there) } ?: false
            step.takenBack = came && step.copies.all { isOn(target, it) }
            done = step.takenBack && attempt { NativeEngine.redo(source.handle, dirty) && hasLeft(step, source) } ?: false
            if (came && !done) attempt { NativeEngine.undo(target.handle, there) }
            listOf(target, source)
        }
        if (done) {
            step.takenBack = false
            history.order(step)
            show(target, there)
            show(source, dirty)
        }
        inOnePlace(source.pageId, target.pageId)
        return done
    }

    private fun isOn(page: EnginePage, id: Long): Boolean = NativeEngine.elementTime(page.handle, id) != 0L

    /** Holds a page that somebody has open already; never reads one from the disk. */
    private fun opened(pageId: String): EnginePage? =
        if (store.isOpen(pageId)) attempt { store.acquire(docId, pageId) } else null

    private fun show(page: EnginePage, dirty: FloatArray) {
        store.markChanged(page)
        if (!dirty[0].isNaN()) pages.changed(page, dirty)
    }

    /** [block], or null when the engine, the disk or the database refuses. */
    private inline fun <T> attempt(block: () -> T): T? = try {
        block()
    } catch (e: Exception) {
        Log.w(TAG, "making room failed: ${e.javaClass.simpleName}")
        null
    }

    private companion object {
        const val TAG = "RoomCommit"
        val NONE = LongArray(0)
    }
}

/** The rows of the document [docId] in the library, for whoever implements [RoomPages]. */
internal class RoomRows(
    private val docId: String,
    private val pages: PageRepository,
    private val trash: TrashStore,
    private val integrity: IntegrityEvents,
) {
    /** See [RoomPages.addBehind]. A page behind one of a PDF is blank. */
    suspend fun addBehind(pageId: String, id: String): PageEntity {
        val all = pages.getPages(docId)
        val at = all.indexOfFirst { it.id == pageId }
        check(at >= 0) { "the page is gone" }
        val e = all[at]
        val paper = if (e.pdfAsset == null) {
            PageSpec(e.width, e.height, e.template, e.paperColor, e.spacing)
        } else {
            PageSpec(e.width, e.height, PaperTemplate.BLANK, PaperColors.WHITE)
        }
        return pages.addPage(docId, at + 1, paper, id = id)
    }

    /** See [RoomPages.remove]. */
    suspend fun remove(pageId: String, untouched: () -> Boolean) {
        check(untouched()) { WRITTEN_ON }
        val deletion = pages.deletePages(docId, listOf(pageId))
        check(pageId !in deletion.kept) { "the page could not be deleted" }
        if (!untouched()) {
            // somebody wrote there in this moment
            pages.restorePages(deletion)
            error(WRITTEN_ON)
        }
        trash.deleteForever(deletion.items.filter { it.folder != null })
        // what could not be saved there is not missing anywhere
        for (e in integrity.pending.value) {
            if ((e is IntegrityEvent.SaveFailing && e.pageId == pageId) || (e is IntegrityEvent.SaveRecovered && e.pageId == pageId)) integrity.acknowledge(e)
        }
    }

    private companion object {
        const val WRITTEN_ON = "somebody writes on the page"
    }
}
