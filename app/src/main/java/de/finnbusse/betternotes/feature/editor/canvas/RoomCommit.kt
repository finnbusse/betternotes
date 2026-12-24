package de.finnbusse.betternotes.feature.editor.canvas

import android.util.Log
import de.finnbusse.betternotes.core.data.IntegrityEvent
import de.finnbusse.betternotes.core.data.IntegrityEvents
import de.finnbusse.betternotes.core.data.PageRepository
import de.finnbusse.betternotes.core.data.TrashStore
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.engine.EnginePage
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.engine.PageStore
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * The page rows of the document and the canvas that shows it, as far as [RoomCommit] needs them.
 * Called on the main thread.
 */
internal interface RoomPages {
    /** A new page behind the page [pageId], as large and with the same paper; throws when it cannot be written. */
    suspend fun addBehind(pageId: String): PageEntity

    /**
     * Takes the page [pageId] out of the document again, and for good: there was never anything on it
     * but copies of what is where it came from. Throws when that cannot be written.
     */
    suspend fun remove(pageId: String)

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

/** Points of [RoomCommit] where tests cut the power. */
internal enum class RoomStage { PAGE_ADDED, COPIED, TARGET_SAVED, SOURCE_CHANGED }

/**
 * One step for undo that spans two pages: on [source] the lines moved down, and those that no longer
 * fitted went to a page made for them. [RoomCommit.undo] and [RoomCommit.redo] take it back and
 * bring it back. Main thread.
 */
internal class RoomStep internal constructor(val source: String, internal val goes: LongArray, internal val rise: Float) {
    /** The page the lines went to; null while there is none. */
    var target: String? = null
        internal set

    /** The lines there. */
    internal var copies = LongArray(0)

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
 * In this order: the row of the new page, the copy on it, its file; only when all of that is on the
 * disk the lines leave the page they were on, and the rest of it moves down. Whatever ends the app
 * in between, and whatever cannot be written, every line is on one of the two pages or on both,
 * never on none. If something cannot be written the new page goes again, and the page is as it was.
 *
 * Main thread; only opening and saving pages waits elsewhere. One call at a time.
 */
internal class RoomCommit(
    private val docId: String,
    private val store: PageStore,
    private val pages: RoomPages,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    /** Test hook: called at each [RoomStage]; throwing an Error is the end of the app at that point. */
    internal var fault: ((RoomStage) -> Unit)? = null

    /**
     * Moves the elements [stays] of [source] by [dy], and [goes] to a new page behind it, where they
     * lie [rise] pt higher than now. As soon as that is done [moved] gets the step for undo. False
     * when it could not be written and nothing was moved. Goes on when the caller is cancelled.
     */
    suspend fun overflow(
        source: EnginePage, stays: LongArray, dy: Float, goes: LongArray, rise: Float, moved: (RoomStep) -> Unit,
    ): Boolean = withContext(NonCancellable) {
        val step = RoomStep(source.pageId, goes, rise)
        // held for itself: the editor may close meanwhile
        val held = opened(source.pageId) ?: return@withContext false
        try {
            give(step, held, null, moved) { d -> NativeEngine.spreadApply(held.handle, stays, dy, goes, d) }
        } finally {
            store.release(held)
        }
    }

    /** Copies the lines of [step] to a page, a new one if there is none, and lets [take] remove them from [source] when they are safe there. */
    private suspend fun give(
        step: RoomStep, source: EnginePage, existing: EnginePage?, moved: (RoomStep) -> Unit, take: (dirty: FloatArray) -> Boolean,
    ): Boolean {
        val id = existing?.pageId ?: attempt { pages.addBehind(source.pageId).id } ?: return false
        if (existing == null) fault?.invoke(RoomStage.PAGE_ADDED)
        val target = existing ?: attempt { withContext(io) { store.acquire(docId, id) } }
        var copies = LongArray(0)
        var done = false
        if (target != null) {
            attempt {
                val dirty = FloatArray(4)
                copies = NativeEngine.pageCopyElements(source.handle, step.goes, target.handle, floatArrayOf(1f, 0f, 0f, 1f, 0f, -step.rise), dirty)
                if (copies.isNotEmpty()) {
                    if (existing == null) pages.copied(target, copies)
                    show(target, dirty)
                }
            }
            fault?.invoke(RoomStage.COPIED)
            if (copies.size == step.goes.size && store.flush(id)) {
                fault?.invoke(RoomStage.TARGET_SAVED)
                val dirty = FloatArray(4)
                store.moveContent(listOf(source, target)) {
                    done = attempt { take(dirty) } ?: false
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
            fault?.invoke(RoomStage.SOURCE_CHANGED)
            if (existing == null) pages.taken(id)
        } else {
            withdraw(id, target, copies.isNotEmpty(), new = existing == null)
        }
        if (existing == null && target != null) store.release(target)
        return done
    }

    /** Nothing was moved: the page the lines were to go to is as it was before, and is gone if it was [new]. */
    private suspend fun withdraw(id: String, target: EnginePage?, copied: Boolean, new: Boolean) {
        val dirty = FloatArray(4)
        if (target != null && copied && attempt { NativeEngine.undo(target.handle, dirty) } == true) show(target, dirty)
        if (!new) return
        // what cannot be written is a page with nothing on it
        if (target != null && !store.flush(id)) store.discard(id)
        // a page that stays is written on like any other
        if (attempt { pages.remove(id) } == null) store.revive(id)
    }

    /**
     * Takes [step] back: every line is where it was before, and the new page goes with it, unless
     * something else was written on it meanwhile. The lines are back when this first suspends.
     * False when the page is not open any more, and with it the steps of the engine.
     */
    suspend fun undo(step: RoomStep): Boolean = withContext(NonCancellable) {
        val source = opened(step.source) ?: return@withContext false
        val target = step.target?.let(::opened)
        try {
            val dirty = FloatArray(4)
            if (target == null) {
                val back = attempt { NativeEngine.undo(source.handle, dirty) } ?: false
                if (back) show(source, dirty)
                return@withContext back
            }
            val left = FloatArray(4)
            var back = false
            var written = true
            store.moveContent(listOf(source, target)) {
                // written there and taken back since: redo can still bring it
                written = attempt { NativeEngine.canRedo(target.handle) } ?: true
                back = attempt { NativeEngine.undo(source.handle, dirty) } ?: false
                if (back) attempt { clear(step, target, left) }
                listOf(source, target)
            }
            if (!back) return@withContext false
            show(source, dirty)
            show(target, left)
            if (!written && attempt { NativeEngine.pageElementCount(target.handle, NativeEngine.KIND_ALL) } == 0) {
                // the lines are on the disk where they came from before the page goes
                store.awaitMoved()
                if (store.flush(step.source) && attempt { pages.remove(target.pageId) } != null) step.onPageGone(target.pageId)
            }
            true
        } finally {
            target?.let(store::release)
            store.release(source)
        }
    }

    /** Takes the copies from [target], and nothing else that lies there. */
    private fun clear(step: RoomStep, target: EnginePage, dirty: FloatArray) {
        step.takenBack = NativeEngine.undo(target.handle, dirty) && step.copies.none { isOn(target, it) }
        if (step.takenBack) return
        // that was the step of something else
        NativeEngine.redo(target.handle, dirty)
        NativeEngine.spreadApply(target.handle, NONE, 0f, step.copies, dirty)
    }

    /** Brings [step] back after [undo], on a new page when the old one is gone. False when that could not be written: then nothing has changed. */
    suspend fun redo(step: RoomStep): Boolean = withContext(NonCancellable) {
        val source = opened(step.source) ?: return@withContext false
        val target = step.target?.let(::opened)
        try {
            if (target == null || !step.takenBack) return@withContext give(step, source, target, {}) { d -> NativeEngine.redo(source.handle, d) }
            val dirty = FloatArray(4)
            val there = FloatArray(4)
            var done = false
            store.moveContent(listOf(source, target)) {
                val arrived = attempt { NativeEngine.redo(target.handle, there) && step.copies.all { isOn(target, it) } } ?: false
                done = arrived && attempt { NativeEngine.redo(source.handle, dirty) } ?: false
                listOf(target, source)
            }
            if (done) {
                step.takenBack = false
                show(target, there)
                show(source, dirty)
            }
            done
        } finally {
            target?.let(store::release)
            store.release(source)
        }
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
    suspend fun addBehind(pageId: String): PageEntity {
        val all = pages.getPages(docId)
        val at = all.indexOfFirst { it.id == pageId }
        check(at >= 0) { "the page is gone" }
        val e = all[at]
        val paper = if (e.pdfAsset == null) {
            PageSpec(e.width, e.height, e.template, e.paperColor, e.spacing)
        } else {
            PageSpec(e.width, e.height, PaperTemplate.BLANK, PaperColors.WHITE)
        }
        return pages.addPage(docId, at + 1, paper)
    }

    /** See [RoomPages.remove]. */
    suspend fun remove(pageId: String) {
        val deletion = pages.deletePages(docId, listOf(pageId))
        check(pageId !in deletion.kept) { "the page could not be deleted" }
        trash.deleteForever(deletion.items.filter { it.folder != null })
        // what could not be saved there is not missing anywhere
        for (e in integrity.pending.value) {
            if ((e is IntegrityEvent.SaveFailing && e.pageId == pageId) || (e is IntegrityEvent.SaveRecovered && e.pageId == pageId)) integrity.acknowledge(e)
        }
    }
}
