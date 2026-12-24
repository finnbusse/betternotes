package de.finnbusse.betternotes.core.data

import android.os.SystemClock
import android.util.Log
import de.finnbusse.betternotes.core.data.LibraryCheck.Companion.LOW_STORAGE_BYTES
import de.finnbusse.betternotes.core.engine.NativeEngine
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs

/**
 * A page as it was saved at [savedAt] and stayed until [keptAt], when something else took its place;
 * [file] is a complete page file of its own.
 */
data class EarlierState(val docId: String, val pageId: String, val savedAt: Long, val keptAt: Long, val file: File)

/** The header of a page file: two files with the same one have the same content. */
internal data class PageFileHead(val rawLength: Long, val packedLength: Long, val checksum: Int) {
    /** Nothing but the two counters in front of the elements (`storage.rs`, `encode`). */
    val isEmpty: Boolean get() = rawLength <= EMPTY_LENGTH

    companion object {
        private const val LENGTH = 20
        private const val EMPTY_LENGTH = 11
        private val MAGIC = "BNPG".toByteArray()

        /** The header of [file], or null when it is missing, cut off or not a page file. */
        fun of(file: File): PageFileHead? {
            val bytes = ByteArray(LENGTH)
            try {
                file.inputStream().use { input ->
                    var read = 0
                    while (read < LENGTH) read += input.read(bytes, read, LENGTH - read).also { if (it < 0) return null }
                }
            } catch (e: IOException) {
                return null
            }
            if (MAGIC.indices.any { bytes[it] != MAGIC[it] }) return null
            val fields = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val head = PageFileHead(fields.getInt(8).toLong() and 0xFFFFFFFFL, fields.getInt(12).toLong() and 0xFFFFFFFFL, fields.getInt(16))
            return head.takeIf { file.length() == LENGTH + it.packedLength }
        }
    }
}

/**
 * Earlier states of pages (`docs/DATA-SAFETY.md`, "Earlier states of a page"), kept as page files:
 *
 * ```
 * <filesDir>/earlier/<docId>/<pageId>/<keptAt>-<savedAt>.bnp    a state, see [EarlierState]
 * <cacheDir>/earlier/<pageId>.bnp                               the fullest state while something is being erased
 * ```
 *
 * `PageStore` asks around every save ([before], [after]). After the new ink is on disk, the file it
 * replaced (the engine's `.prev`) is copied when it is worth keeping. What was written and erased
 * between two saves goes into the page file first (`NativeEngine.pageSaveErased`), so it is a file
 * that is replaced, too. Kept is a file when
 * - it had stood for [Limits.sessionGapMs]: the page as it was before this session;
 * - somebody has been writing on the page for [Limits.everyMs] since the last kept state;
 * - much is gone from it at once, or little by little without anything new in between ([isMuchLess]).
 *
 * Everything here is a copy: no function touches a page file, and a page whose own file cannot be
 * read loses none of its states. They give way by age ([keepers]; counted from [EarlierState.keptAt]
 * by the [RetentionClock], so a wrong date deletes nothing), by number and size, and when storage
 * gets low.
 *
 * All functions are blocking.
 */
class EarlierStates(
    private val files: DocumentFiles,
    private val clock: RetentionClock,
    private val limits: Limits = Limits(),
    private val wall: () -> Long = System::currentTimeMillis,
    private val uptime: () -> Long = SystemClock::elapsedRealtime,
    private val freeBytes: () -> Long = files::freeBytes,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) {
    class Limits(
        /** A page nobody changed for this long: the next change begins a new session. */
        val sessionGapMs: Long = 10 * MINUTE_MS,
        val everyMs: Long = 20 * MINUTE_MS,
        /** Every state is kept for this long, then one of each day until [keepMs]. */
        val allMs: Long = DAY_MS,
        val keepMs: Long = 30 * DAY_MS,
        val statesPerPage: Int = 50,
        val bytesPerPage: Long = 30L shl 20,
        /** All states of all pages together; less when storage is low, see [SHARE_OF_FREE]. */
        val totalBytes: Long = 300L shl 20,
    )

    /** What a save is about to replace. */
    internal class Replaced(val head: PageFileHead, val savedAt: Long)

    /** What is known of a page since the app has been running. */
    private class Watch(var keptAt: Long) {
        /** The state before something began to disappear. [peakKept] = it is among the states, else it is the draft. */
        var peak: Replaced? = null
        var peakKept = false

        /** The least there was on the page since [peak]. */
        var low = 0L
    }

    private val watches = object : LinkedHashMap<String, Watch>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Watch>): Boolean {
            if (size <= WATCHED_PAGES) return false
            files.earlierDraft(eldest.key).delete()
            return true
        }
    }

    /** Pages with states that belonged to nobody at the last [tidy]: no row, no page file, not in the trash. */
    private var orphans: Set<String> = emptySet()

    /** Bytes of all states; -1 until they were counted. */
    private var total = -1L

    // ---------------------------------------------------------------- keeping

    /** Looks at the page file a save is about to replace; null when there is none that can be read. */
    internal fun before(docId: String, pageId: String): Replaced? {
        val file = files.pageFile(docId, pageId)
        return Replaced(PageFileHead.of(file) ?: return null, file.lastModified())
    }

    /** The page was saved and is safe; [replaced] is what [before] had said. Never throws. */
    @Synchronized
    internal fun after(docId: String, pageId: String, replaced: Replaced?) {
        try {
            val up = uptime()
            val watch = watches.getOrPut(pageId) { Watch(up) }
            val now = PageFileHead.of(files.pageFile(docId, pageId)) ?: return
            watch.peak?.let { peak ->
                watch.low = minOf(watch.low, now.rawLength)
                // Written on again: what disappears next disappears from the new content.
                if (now.rawLength >= peak.head.rawLength || now.rawLength > watch.low + watch.low / 10 + GROWN_BYTES) forgetPeak(pageId, watch)
            }
            if (replaced == null || replaced.head.isEmpty || replaced.head == now) return
            // Much is gone since the draft was made: it is the fullest state, more than what this save replaced.
            val peak = watch.peak
            if (peak != null && !watch.peakKept && isMuchLess(peak.head, now) && keep(docId, pageId, files.earlierDraft(pageId), peak) != null) {
                watch.keptAt = up
                watch.peakKept = true
                files.earlierDraft(pageId).delete()
            }
            val source = files.previousPageFile(docId, pageId)
            val stood = wall() - replaced.savedAt
            when {
                stood !in 0 until limits.sessionGapMs || up - watch.keptAt >= limits.everyMs || (watch.peak?.let { !watch.peakKept } != false && isMuchLess(replaced.head, now)) -> {
                    if (keep(docId, pageId, source, replaced) == null) return
                    watch.keptAt = up
                    // A draft from before still has more on it.
                    if (watch.peak == null || watch.peakKept) {
                        forgetPeak(pageId, watch)
                        if (now.rawLength < replaced.head.rawLength) {
                            watch.peak = replaced
                            watch.peakKept = true
                            watch.low = now.rawLength
                        }
                    }
                }
                watch.peak == null && now.rawLength < replaced.head.rawLength -> {
                    // Perhaps the beginning of erasing everything stroke by stroke. A copy in the cache is
                    // enough until that is certain.
                    val draft = files.earlierDraft(pageId)
                    if (freeBytes() < LOW_STORAGE_BYTES || PageFileHead.of(source) != replaced.head) return
                    draft.parentFile?.mkdirs()
                    source.copyTo(draft, overwrite = true)
                    watch.peak = replaced
                    watch.peakKept = false
                    watch.low = now.rawLength
                }
            }
        } catch (e: Exception) {
            // The page itself is saved; whatever is wrong here must not look like a failed save.
            Log.w(TAG, "an earlier state was not kept: ${e.javaClass.simpleName}")
        }
    }

    private fun forgetPeak(pageId: String, watch: Watch) {
        if (watch.peak != null && !watch.peakKept) files.earlierDraft(pageId).delete()
        watch.peak = null
        watch.peakKept = false
    }

    /** At least a quarter is gone, or everything. */
    private fun isMuchLess(from: PageFileHead, to: PageFileHead): Boolean =
        from.rawLength - to.rawLength >= maxOf(MUCH_BYTES, from.rawLength / 4) || (to.isEmpty && from.rawLength >= SOMETHING_BYTES)

    /**
     * Makes the page as it lies on disk now an earlier state, because it is about to be replaced by
     * another one. Null when there is nothing on it.
     */
    @Synchronized
    @Throws(IOException::class)
    fun keepPresent(docId: String, pageId: String): EarlierState? {
        val file = files.pageFile(docId, pageId)
        if (!file.exists()) return null
        val head = PageFileHead.of(file) ?: throw IOException("the page file cannot be read")
        if (head.isEmpty) return null
        return keep(docId, pageId, file, Replaced(head, file.lastModified()), always = true) ?: throw IOException("the page could not be kept")
    }

    private fun keep(docId: String, pageId: String, source: File, state: Replaced, always: Boolean = false): EarlierState? {
        // Ink needs the last bytes more than its history does.
        if (!always && freeBytes() < LOW_STORAGE_BYTES) return null
        if (PageFileHead.of(source) != state.head || NativeEngine.pageFileCheck(source.path, true) != NativeEngine.FILE_VALID) return null
        val now = wall()
        val dir = files.earlierDir(docId, pageId)
        val target = File(dir, "$now-${state.savedAt}${DocumentFiles.PAGE_EXTENSION}")
        // The page was the same before: it is that state again, of a later time.
        val same = statesIn(docId, pageId).firstOrNull { other -> PageFileHead.of(other.file).let { it != null && isLike(it, other.file, state.head, source) } }
        if (same != null) {
            // Kept a moment ago already ([keepPresent]): whoever holds that state finds its file.
            if (same.savedAt == state.savedAt || !same.file.renameTo(target)) return same
        } else {
            DurableFiles.copy(source, target)
            if (total >= 0) total += target.length()
        }
        DurableFiles.syncDirectory(dir)
        clock.observe()
        thin(docId, pageId)
        giveWay(except = target)
        return EarlierState(docId, pageId, state.savedAt, now, target)
    }

    // ---------------------------------------------------------------- giving way

    /**
     * Which of [states] stay by age: all of the last day, then for each day the last one, and the
     * fullest one as well when that has clearly more on it (it is the one before the mistake).
     */
    internal fun keepers(states: List<EarlierState>): Set<EarlierState> {
        val zone = zone()
        val (young, old) = states.partition { ageOf(it) < limits.allMs }
        val kept = young.toHashSet()
        old.filter { ageOf(it) < limits.keepMs }.groupBy { dayOf(it.savedAt, zone) }.values.forEach { day ->
            val last = day.maxBy { it.savedAt }
            kept += last
            val fullest = day.maxBy { lengthOf(it) }
            if (lengthOf(fullest) - lengthOf(last) >= maxOf(MUCH_BYTES, lengthOf(fullest) / 4)) kept += fullest
        }
        return kept
    }

    private fun lengthOf(state: EarlierState): Long = PageFileHead.of(state.file)?.rawLength ?: 0

    /** The shorter of what the date and what the device itself says. */
    private fun ageOf(state: EarlierState): Long = minOf(wall() - state.keptAt, clock.age(state.keptAt))

    private fun dayOf(stamp: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(stamp).atZone(zone).toLocalDate()

    private fun thin(docId: String, pageId: String) {
        val states = statesIn(docId, pageId).sortedByDescending { it.keptAt }
        val kept = keepers(states)
        var count = 0
        var size = 0L
        val going = states.filter { state ->
            if (state !in kept) return@filter true
            count++
            size += state.file.length()
            // Within the limits of one page, whatever its size, the newest one stays.
            count > 1 && (count > limits.statesPerPage || size > limits.bytesPerPage)
        }
        if (going.isNotEmpty() && mayGo(docId, pageId)) going.forEach(::drop)
    }

    /** Drops the oldest states of all pages until they are within their share. Also when a page could not be saved for want of storage. */
    @Synchronized
    fun giveWay(except: File? = null) {
        val used = bytes()
        var over = used - minOf(limits.totalBytes, (freeBytes() + used) / SHARE_OF_FREE)
        if (over <= 0) return
        val expendable = HashMap<String, Boolean>()
        for (state in all().sortedBy { it.keptAt }) {
            if (over <= 0) return
            if (state.file == except) continue
            if (!expendable.getOrPut(state.pageId) { mayGo(state.docId, state.pageId) }) continue
            over -= state.file.length()
            drop(state)
        }
    }

    /**
     * Storage is low: drops the oldest states until there is [enough], in the order of all parts
     * (`StorageOrder`). The same rule as ever: never a state that may be the only copy ([mayGo]).
     */
    @Synchronized
    fun giveWayUntil(enough: () -> Boolean) {
        if (enough()) return
        val expendable = HashMap<String, Boolean>()
        for (state in all().sortedBy { it.keptAt }) {
            if (enough()) return
            if (expendable.getOrPut(state.pageId) { mayGo(state.docId, state.pageId) }) drop(state)
        }
    }

    private fun drop(state: EarlierState) {
        val length = state.file.length()
        if (state.file.delete() && total >= 0) total -= length
    }

    /**
     * Whether states of this page may go: only while the page itself is there whole, in its notebook or
     * in the trash, so that they are not the only copy of anything, or when nobody has the page any more.
     */
    private fun mayGo(docId: String, pageId: String): Boolean {
        if (pageId in orphans) return true
        val name = pageId + DocumentFiles.PAGE_EXTENSION
        return listOf(File(File(files.peekDocDir(docId), "pages"), name), File(File(files.trashDir(docId), pageId), name)).any {
            it.isFile && NativeEngine.pageFileCheck(it.path, true) == NativeEngine.FILE_VALID
        }
    }

    /** Once after the start: what is past its time goes, and copies that were cut short. [pageIds] = all pages of the library. */
    @Synchronized
    fun tidy(pageIds: Set<String>) {
        clock.observe()
        orphans = files.earlierRoot.listFiles { f -> f.isDirectory }.orEmpty().flatMapTo(HashSet()) { doc ->
            doc.list().orEmpty().filter { it !in pageIds && files.pageFiles(doc.name, it).isEmpty() && !File(files.trashDir(doc.name), it).exists() }
        }
        files.earlierDrafts.listFiles()?.forEach { if (it.name.removeSuffix(DocumentFiles.PAGE_EXTENSION) !in watches) it.delete() }
        for (doc in files.earlierRoot.listFiles { f -> f.isDirectory }.orEmpty()) {
            for (page in doc.listFiles { f -> f.isDirectory }.orEmpty()) {
                page.listFiles { f -> f.name.startsWith(".") }?.forEach { it.delete() }
                thin(doc.name, page.name)
                if (page.list().isNullOrEmpty()) page.delete()
            }
            if (doc.list().isNullOrEmpty()) doc.delete()
        }
        total = -1
        giveWay()
    }

    // ---------------------------------------------------------------- looking

    /** The earlier states of a page that differ from how it is now, newest first. */
    @Synchronized
    fun of(docId: String, pageId: String): List<EarlierState> {
        val page = files.pageFile(docId, pageId)
        val present = PageFileHead.of(page)
        return statesIn(docId, pageId).filter { state ->
            val head = PageFileHead.of(state.file)
            head != null && (present == null || !isLike(head, state.file, present, page))
        }
    }

    /** The same content; a page that went back to a state differs from it only in the counter in front. */
    private fun isLike(a: PageFileHead, aFile: File, b: PageFileHead, bFile: File): Boolean =
        a == b || (abs(a.rawLength - b.rawLength) < MAX_COUNTER_BYTES && NativeEngine.pageFilesAlike(aFile.path, bFile.path))

    fun has(docId: String, pageId: String): Boolean = statesIn(docId, pageId).isNotEmpty()

    /** Images the earlier states of a page show; null when one of them cannot be read. */
    internal fun assetsOf(docId: String, pageId: String): Set<String>? {
        val names = LinkedHashSet<String>()
        for (state in statesIn(docId, pageId)) {
            if (NativeEngine.pageFileCheck(state.file.path, true) != NativeEngine.FILE_VALID) return null
            names += try {
                imageAssetsOf(state.file)
            } catch (e: IllegalStateException) {
                return null
            }
        }
        return names
    }

    private fun statesIn(docId: String, pageId: String): List<EarlierState> = files.earlierDir(docId, pageId).listFiles().orEmpty().mapNotNull { file ->
        val (kept, saved) = NAME.matchEntire(file.name)?.destructured ?: return@mapNotNull null
        EarlierState(docId, pageId, saved.toLongOrNull() ?: return@mapNotNull null, kept.toLongOrNull() ?: return@mapNotNull null, file)
    }.sortedByDescending { it.savedAt }

    private fun all(): List<EarlierState> = files.earlierRoot.listFiles { f -> f.isDirectory }.orEmpty().flatMap { doc ->
        doc.list().orEmpty().flatMap { statesIn(doc.name, it) }
    }

    private fun bytes(): Long {
        if (total < 0) total = sizeBytes()
        return total
    }

    /** Bytes of all earlier states. */
    fun sizeBytes(): Long = files.earlierRoot.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    // ---------------------------------------------------------------- following the page

    /** The page was deleted for good. */
    @Synchronized
    fun forget(docId: String, pageId: String) {
        watches.remove(pageId)
        files.earlierDraft(pageId).delete()
        files.earlierDir(docId, pageId).deleteRecursively()
        File(files.earlierRoot, docId).let { if (it.list().isNullOrEmpty()) it.delete() }
        total = -1
    }

    /** The notebook was deleted for good; only its pages [except] still lie in the trash. */
    @Synchronized
    fun forgetDocument(docId: String, except: Set<String> = emptySet()) {
        File(files.earlierRoot, docId).list().orEmpty().filter { it !in except }.forEach { forget(docId, it) }
    }

    /** The page went into another notebook under a new id: its states and their images go along. */
    @Synchronized
    fun move(docId: String, pageId: String, toDocId: String, toPageId: String) {
        val from = files.earlierDir(docId, pageId)
        if (!from.isDirectory) return
        assetsOf(docId, pageId)?.forEach { files.ensureAsset(toDocId, it, from = docId) }
        val to = files.earlierDir(toDocId, toPageId)
        // Where this fails, the states stay behind and run out there.
        if (to.exists() || !DurableFiles.makeDirectory(to.parentFile!!) || !DurableFiles.rename(from, to)) return
        DurableFiles.syncDirectory(to.parentFile!!)
        from.parentFile?.let { if (it.list().isNullOrEmpty()) it.delete() else DurableFiles.syncDirectory(it) }
        watches.remove(pageId)
        files.earlierDraft(pageId).delete()
    }

    companion object {
        private const val TAG = "EarlierStates"
        private val NAME = Regex("(\\d+)-(-?\\d+)\\.bnp")
        private const val MINUTE_MS = 60_000L
        private const val DAY_MS = 24 * 60 * MINUTE_MS

        /** Less than this (about five strokes) is not "much", and less than that not worth a state of its own. */
        private const val MUCH_BYTES = 1024L
        private const val SOMETHING_BYTES = 400L
        private const val GROWN_BYTES = 512L

        /** A counter of the page format has at most this many bytes. */
        private const val MAX_COUNTER_BYTES = 10L

        /** Earlier states take at most this part (one tenth) of the storage that would be free without them. */
        private const val SHARE_OF_FREE = 10
        private const val WATCHED_PAGES = 32
    }
}
