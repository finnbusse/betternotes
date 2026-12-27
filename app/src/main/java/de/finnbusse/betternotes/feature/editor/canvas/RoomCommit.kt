package de.finnbusse.betternotes.feature.editor.canvas

import android.util.Log
import de.finnbusse.betternotes.core.data.IntegrityEvent
import de.finnbusse.betternotes.core.data.IntegrityEvents
import de.finnbusse.betternotes.core.data.PageRepository
import de.finnbusse.betternotes.core.data.TrashStore
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.data.newId
import de.finnbusse.betternotes.core.data.safety.ArrivalNotes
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

    /** Where the page [pageId] is, which nobody has open. */
    suspend fun whereIs(pageId: String): RoomPlace

    /** The page [pageId] was deleted, and [copies] of it are on another one again: whoever puts it back gets the rest of it. */
    suspend fun leaveOut(pageId: String, copies: LongArray)

    /**
     * The elements [copies] have come to the page [target], but may still have to go again:
     * whoever shows the page waits with them. Called before [changed] says the same.
     */
    fun copied(target: EnginePage, copies: LongArray)

    /** One step of the engine changed [page] in the area [dirty]; it is safe already or will be. */
    fun changed(page: EnginePage, dirty: FloatArray)

    /** The same of two pages at once: what has left [from] is on [to]. Whoever shows them sees it on one of them all the time. */
    fun passed(from: EnginePage, left: FloatArray, to: EnginePage, came: FloatArray)

    /**
     * All of it is done. Returns when the canvas holds the new page [pageId] open itself: the steps
     * of the engine that undo needs are lost when nobody does.
     */
    suspend fun taken(pageId: String)
}

/** Where a page is that lines went to. One that was moved to another document has another name there, and yet another when it came back. */
internal sealed interface RoomPlace {
    data class Here(val pageId: String) : RoomPlace

    /** In another document. */
    data object Elsewhere : RoomPlace

    /** In no document; it may be put back. */
    data class Deleted(val pageId: String) : RoomPlace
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
 * fitted went to a page made for them; or what was selected there was pulled to a page that
 * [stays] whatever becomes of the step. [RoomCommit.undo] and [RoomCommit.redo] take it back and
 * bring it back. Main thread.
 */
internal class RoomStep internal constructor(
    val source: String,
    /** The lines that go to the other page, as they are called on [source]; fewer when some are erased before they go. */
    internal var goes: LongArray,
    /** From where they lie on [source] to where they lie there (pt). */
    internal val matrix: FloatArray,
    /** That page was there before, and is there afterwards. */
    val stays: Boolean = false,
) {
    /** They lie [rise] pt higher there. */
    internal constructor(source: String, goes: LongArray, rise: Float) : this(source, goes, Affine.translate(0f, -rise, Affine.identity()))

    /** The page the lines went to; null while there is none. What has become of it since is what [RoomCommit.find] finds out. */
    var target: String? = null
        internal set

    /** That page is in another document now, and the lines with it. */
    var isElsewhere = false
        internal set

    /** That page was deleted, with the lines on it. */
    internal var deleted: String? = null

    /** The lines there. */
    internal var copies = LongArray(0)

    /** When they came there, see [History.mark]. */
    internal var mark = 0

    /** Undo took the copies from the page with a step of the engine, and its redo brings them back. */
    internal var takenBack = false

    /** The pages that have to stay open for it. */
    val pages: List<String> get() = listOfNotNull(source, target)

    /** The steps of the engine on the page [pageId] are lost: it was closed, deleted or moved away. The lines are still where they went. */
    fun onStepsLost(pageId: String) {
        if (pageId == target) takenBack = false
    }

    /** The lines are on the page [pageId] of this document, or on none. */
    internal fun nowOn(pageId: String?) {
        target = pageId
        takenBack = false
        isElsewhere = false
        deleted = null
    }
}

/**
 * Writes what no longer fits on a page after room was made on it to a new page, moves what was
 * pulled to another page there, and takes both back.
 *
 * In this order: a note of what goes where ([ArrivalNotes]), the row of the new page, the copy on it,
 * its file; only when all of that is on the disk the lines leave the page they were on, and the rest
 * of it moves down. Whatever ends the app in between, and whatever cannot be written, every line is
 * on one of the two pages or on both, never on none; and with the note the next start takes the
 * copies from the one that was to get them, and that page with them if it was made for them. If
 * something cannot be written the new page goes again, and the page is as it was.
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
                on(held, goes).isEmpty() -> RoomResult.OVER
                else -> RoomResult.NOT_WRITTEN
            }
        } finally {
            store.release(held)
        }
    }

    /**
     * Moves the elements [ids] of [source] to [target], a page of the document that is there already:
     * to where [matrix] takes them. As soon as that is done [moved] gets the step for undo. Both pages
     * can be used all the while, and what has left [source] before they go does not come to the other
     * one either.
     */
    suspend fun move(source: EnginePage, target: EnginePage, ids: LongArray, matrix: FloatArray, moved: (RoomStep) -> Unit): RoomResult = inTurn {
        val step = RoomStep(source.pageId, ids, matrix, stays = true)
        // held for itself: the editor may close meanwhile
        val from = opened(source.pageId)
        val to = opened(target.pageId)
        try {
            when {
                from == null || to == null -> RoomResult.OVER
                give(step, from, to, moved) { d -> NativeEngine.spreadApply(from.handle, NONE, 0f, step.goes, d) } -> RoomResult.DONE
                on(from, ids).isEmpty() -> RoomResult.OVER
                else -> RoomResult.NOT_WRITTEN
            }
        } finally {
            to?.let(store::release)
            from?.let(store::release)
        }
    }

    /** Copies the lines of [step] to a page, a new one if there is none, and lets [take] remove them from [source] when they are safe there. */
    private suspend fun give(
        step: RoomStep, source: EnginePage, existing: EnginePage?, moved: (RoomStep) -> Unit, take: (dirty: FloatArray) -> Boolean,
    ): Boolean {
        val id = existing?.pageId ?: newId()
        if (existing != null && !isFree(id)) return false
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
            step.goes = on(source, step.goes)
            val dirty = FloatArray(4)
            step.mark = history.mark()
            attempt { copies = NativeEngine.pageCopyElements(source.handle, step.goes, target.handle, step.matrix, dirty) }
            if (copies.isEmpty()) return
            pages.copied(target, copies)
            show(target, dirty)
        }
        if (target != null) {
            copy(target)
            fault?.invoke(RoomStage.COPIED)
            if (copies.size == step.goes.size && store.flush(id)) {
                fault?.invoke(RoomStage.TARGET_SAVED)
                val dirty = FloatArray(4)
                store.moveContent(listOf(source, target)) {
                    if (on(source, step.goes).size != step.goes.size) {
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
            step.nowOn(id)
            step.copies = copies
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
        val copies = step.copies.toHashSet()
        val others = target?.let { attempt { NativeEngine.elementIds(it.handle) } }?.filter { it !in copies }
        return ArrivalNotes.Note(docId, step.source, step.goes.toList(), others.orEmpty(), step.stays)
    }

    /**
     * Nothing is between the pages [source] and [target] any more, as soon as both are on the disk as
     * they are now. When they cannot be written the note stays, for [settle] or the next start, and this
     * is false.
     */
    private suspend fun inOnePlace(source: String, target: String): Boolean {
        unsettled[target] = source
        return (store.flush(source) && store.flush(target)).also { if (it) settled(target) }
    }

    /** There is one note for each page: what came to [target] before has to be in one place first. */
    private suspend fun isFree(target: String): Boolean {
        val last = withContext(io) { arrivals.read()[target] }
        return last == null || inOnePlace(last.from, target)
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
        if (on(source, step.goes).isEmpty()) return true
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

    /** The page the lines of a step are on, held open by [find] for the undo or redo it was looked for. */
    private var found: EnginePage? = null

    /** [undo] and [redo] know where the lines of [step] are; otherwise [find] has to say it first. */
    fun isAtHand(step: RoomStep): Boolean {
        val page = opened(step.target ?: return true) ?: return false
        store.release(page)
        return true
    }

    /**
     * Looks for the page the lines of [step] went to, which may have been closed, deleted, put back
     * or moved to another document since. If it is still in this one it is open until the next [undo]
     * or [redo] is done with it, or until [letGo].
     */
    suspend fun find(step: RoomStep) = inTurn {
        letGo()
        val target = step.target ?: return@inTurn
        when (val place = attempt { pages.whereIs(target) }) {
            is RoomPlace.Here -> {
                step.nowOn(place.pageId)
                found = attempt { withContext(io) { store.acquire(docId, place.pageId) } }
            }
            is RoomPlace.Deleted -> {
                step.nowOn(null)
                step.deleted = place.pageId
            }
            RoomPlace.Elsewhere -> step.isElsewhere = true
            null -> Unit
        }
    }

    /** The page [find] has found is not needed any more. */
    fun letGo() {
        found?.let(store::release)
        found = null
    }

    /**
     * Takes [step] back: every line is where it was before, and a page made for them goes with it, unless
     * something else was written on it meanwhile. The lines are back when this first suspends.
     * False when the page is not open any more, and with it the steps of the engine; or when the
     * lines are not to be had ([find]): they stay where they are then.
     */
    suspend fun undo(step: RoomStep): Boolean = inTurn {
        val source = opened(step.source) ?: return@inTurn false
        val target = step.target?.let(::opened)
        try {
            if (target == null && step.target != null) return@inTurn false
            val dirty = FloatArray(4)
            if (target == null) {
                var back = false
                store.moveContent(listOf(source)) {
                    back = attempt { NativeEngine.undo(source.handle, dirty) } ?: false
                    listOf(source)
                }
                if (back) show(source, dirty)
                val deleted = step.deleted
                if (back && deleted != null && store.flush(step.source)) attempt { pages.leaveOut(deleted, step.copies) }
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
            if (back) show(target, left, source, dirty)
            val untouched = untouched(target)
            // what was taken back there cannot be redone any more when the lines went with a step of their own
            val waits = written && step.takenBack
            // the lines are on the disk where they came from before the page goes, and it stays when somebody writes there meanwhile
            if (back && !step.stays && !waits && untouched() && store.flush(step.source) && attempt { pages.remove(target.pageId, untouched) } != null) {
                step.nowOn(null)
            }
            inOnePlace(step.source, target.pageId)
            back
        } finally {
            letGo()
            target?.let(store::release)
            store.release(source)
        }
    }

    /** Takes the [copies] of [step] from [target], and nothing else that lies there. True when the engine's redo brings them back. */
    private fun clear(step: RoomStep, target: EnginePage, copies: LongArray, dirty: FloatArray): Boolean {
        val undone = NativeEngine.undo(target.handle, dirty)
        val gone = undone && on(target, copies).isEmpty()
        if (!gone) {
            // that was the step of something else
            if (undone) NativeEngine.redo(target.handle, dirty)
            NativeEngine.spreadApply(target.handle, NONE, 0f, copies, dirty)
        }
        history.cleared(step, target.pageId, over = !gone)
        return gone
    }

    /**
     * Brings [step] back after [undo], on a new page when the one that was made for it is gone. Unless
     * that is done, nothing has changed. What was pulled to a page that is gone has nowhere to go.
     */
    suspend fun redo(step: RoomStep): RoomResult = inTurn {
        val source = opened(step.source) ?: return@inTurn RoomResult.OVER
        val target = step.target?.let(::opened)
        if (target == null && step.stays) {
            letGo()
            store.release(source)
            return@inTurn RoomResult.OVER
        }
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
            letGo()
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
            step.takenBack = came && on(target, step.copies).size == step.copies.size
            done = step.takenBack && attempt { NativeEngine.redo(source.handle, dirty) && hasLeft(step, source) } ?: false
            if (came && !done) attempt { NativeEngine.undo(target.handle, there) }
            listOf(target, source)
        }
        if (done) {
            step.takenBack = false
            history.order(step)
            show(source, dirty, target, there)
        }
        inOnePlace(source.pageId, target.pageId)
        return done
    }

    /** Those of [ids] that are on [page], in their order. One look at the page for all of them: there can be thousands. */
    private fun on(page: EnginePage, ids: LongArray): LongArray {
        if (ids.isEmpty()) return NONE
        val there = NativeEngine.elementIds(page.handle).apply { sort() }
        return ids.filter { there.binarySearch(it) >= 0 }.toLongArray()
    }

    /** Holds a page that somebody has open already, and that was not deleted or moved away in this moment; never reads one from the disk. */
    private fun opened(pageId: String): EnginePage? {
        val page = (if (store.isOpen(pageId)) attempt { store.acquire(docId, pageId) } else null) ?: return null
        if (!page.discarded) return page
        store.release(page)
        return null
    }

    /** What has [left] the page [from] [came] to [to]. */
    private fun show(from: EnginePage, left: FloatArray, to: EnginePage, came: FloatArray) {
        if (left[0].isNaN() || came[0].isNaN()) {
            show(to, came)
            return show(from, left)
        }
        store.markChanged(from)
        store.markChanged(to)
        pages.passed(from, left, to, came)
    }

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
        val page = pages.addPageBehind(pageId, id) { e ->
            if (e.pdfAsset == null) {
                PageSpec(e.width, e.height, e.template, e.paperColor, e.spacing)
            } else {
                PageSpec(e.width, e.height, PaperTemplate.BLANK, PaperColors.WHITE)
            }
        }
        return checkNotNull(page) { "the page is gone" }
    }

    /** See [RoomPages.whereIs]. */
    suspend fun whereIs(pageId: String): RoomPlace {
        trash.awaitDone()
        var id = pageId
        while (true) {
            pages.getPage(id)?.let { return if (it.docId == docId) RoomPlace.Here(id) else RoomPlace.Elsewhere }
            id = pages.movedTo(id) ?: return RoomPlace.Deleted(id)
        }
    }

    /** See [RoomPages.leaveOut]. */
    suspend fun leaveOut(pageId: String, copies: LongArray) = trash.leaveOut(pageId, copies)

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
