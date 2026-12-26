package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.util.LongSparseArray
import de.finnbusse.betternotes.feature.editor.render.Cut
import de.finnbusse.betternotes.feature.editor.render.EnginePixels
import de.finnbusse.betternotes.feature.editor.render.GpuUploads
import de.finnbusse.betternotes.core.Count
import de.finnbusse.betternotes.core.Meter
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.feature.editor.render.InkGround
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.ArrayDeque

/** One cached tile. Mutated on the main thread only. */
class Tile(val key: Long) {
    /** Rendered pixels; null for an empty tile (when [ready]). */
    var bitmap: Bitmap? = null

    /** True once content is available (possibly [stale]). */
    var ready = false

    /** Content is outdated; keep showing it until the re-render arrives. */
    var stale = false

    /** Page revision the content was rendered from. */
    var revision = -1L

    /** The latest change of the page that is seen here: all of them unless it is [stale]. */
    val upTo: Long get() = if (stale) revision else Long.MAX_VALUE

    /** Render flags the content was rendered with, and the state of the page (`NativeEngine.updateTile`; ink and highlighter tiles). */
    var flags = 0
    var view = 0L

    /** Page areas of an ink tile whose content must not be shown: nobody knew what lies under it. */
    var hidden: List<RectF> = emptyList()

    /** What the engine needs to bring [bitmap] up to date instead of drawing it again (ink and highlighter tiles). */
    var base: TileBase? = null

    /** Where a highlighter tile lies on the other ground than the paper (made when it is first drawn across a border). */
    val cut by lazy(LazyThreadSafetyMode.NONE) { Cut() }

    var lastUsedFrame = 0L

    /** Incremented by every invalidation; a render result is stale when this changed meanwhile. */
    var invalidation = 0
}

/** A rendered [bitmap] and what it was rendered from: the state [view] of the page (`NativeEngine.updateTile`), drawn with [flags] over [backdrop]. */
class TileBase(val bitmap: Bitmap, val view: Long, val flags: Int, val backdrop: ByteBuffer?)

/**
 * Tiles that change in one frame, of one canvas or of both halves: ink has gone from one page to
 * another, and every frame shows it on one of them, however long it takes to draw it there. What has
 * not come after [PATIENCE_MS] is not waited for. Main thread.
 */
internal class TilesAtOnce(private val main: Handler) {
    private val waits = HashSet<Pair<TileCache, Long>>()
    private var caches: Collection<TileCache> = emptyList()
    private val come = ArrayList<() -> Unit>()
    private val giveUp = Runnable { finish() }

    /** All of them are known; they can come. */
    fun begin(tiles: Map<TileCache, Collection<Long>>) {
        caches = tiles.keys
        for ((cache, keys) in tiles) {
            cache.atOnce?.finish()
            cache.atOnce = this
            for (key in keys) waits += cache to key
        }
        if (waits.isEmpty()) finish() else main.postDelayed(giveUp, PATIENCE_MS)
    }

    /** The tile [key] is there: [install] is called when all the others are. False when nobody waits for it. */
    fun take(cache: TileCache, key: Long, install: () -> Unit): Boolean {
        if (!waits.remove(cache to key)) return false
        come += install
        if (waits.isEmpty()) finish()
        return true
    }

    /** The tiles of [cache] that are [gone] do not come any more. */
    fun forget(cache: TileCache, gone: (Long) -> Boolean) {
        if (waits.removeAll { it.first === cache && gone(it.second) } && waits.isEmpty()) finish()
    }

    fun finish() {
        main.removeCallbacks(giveUp)
        for (cache in caches) if (cache.atOnce === this) cache.atOnce = null
        waits.clear()
        val all = come.toList()
        come.clear()
        all.forEach { it() }
    }

    private companion object {
        const val PATIENCE_MS = 250L
    }
}

/** What the tile workers need to know about a page. Called on worker threads; must be thread-safe. */
interface TileSource {
    /** Engine handle of the page in [slot], or 0 when it is not loaded / closing. */
    fun engineHandle(slot: Int): Long

    /**
     * Render flags for the ink layers of [slot]: `RENDER_SKIP_SELECTED` while it has a selection.
     * (The paper, also a render flag, comes with the [ground].)
     */
    fun renderFlags(slot: Int): Int

    /** What the ink of [slot] is seen on, so that neutral ink is drawn readable there. */
    fun ground(slot: Int): InkGround

    /** Renders the PDF background region (pt) of [slot] into [dst]; false when the page has none or failed. */
    fun renderPdf(slot: Int, region: RectF, dst: Bitmap): Boolean
}

/**
 * Tile cache and render pipeline: tiles are rendered by a small thread pool into pooled direct
 * buffers and copied into pooled bitmaps; empty tiles cost no bitmap. Results are installed on
 * the main thread, replacing old content only when the new one is ready (no flashing). Least
 * recently drawn tiles are evicted beyond a byte budget and beyond [MAX_TILES] entries. Released
 * bitmaps are quarantined for a few frames before reuse so the render thread never sees them
 * change mid-frame.
 *
 * A stale tile is brought up to date from its old pixels, which the engine completes with what
 * changed. New bitmaps go to the GPU ([GpuUploads]) before they are installed. A PDF renders one
 * tile at a time whatever happens, so only one worker ever waits for it; the others draw ink.
 */
class TileCache(
    private val source: TileSource,
    budgetBytes: Long,
    private val uploads: GpuUploads = GpuUploads.shared,
    val workerCount: Int = WORKERS,
) {
    /**
     * Bytes of tile bitmaps this cache keeps at most. Canvases shown at the same time (split
     * view, second window) share one budget and are given their part of it (main thread).
     */
    var budgetBytes: Long = budgetBytes
        set(value) {
            field = value
            if (bytes > value && !shutdown) evict()
        }

    private val tiles = LongSparseArray<Tile>()

    /** How many of the [tiles] each zoom level has. */
    private val levels = IntArray(TileGrid.LEVELS)
    private val main = Handler(Looper.getMainLooper())
    private val lock = Object()
    private val queue = LongSparseArray<Job>()
    private val bitmapPool = ArrayDeque<Bitmap>()
    private val quarantine = ArrayList<Bitmap>()
    private val quarantineFrame = ArrayList<Long>()
    private val inFlightPerSlot = HashMap<Int, Int>()
    /** Who waits for the last render of a slot. A page can be dropped, come back and be dropped again meanwhile. */
    private val pendingDrops = HashMap<Int, ArrayList<() -> Unit>>()
    private var bytes = 0L

    /** Bitmaps a worker reads the pixels of: neither reused nor recycled meanwhile. */
    private val reading = HashSet<Bitmap>()

    /** A worker is waiting for a PDF tile. */
    private var pdfAtWork = false

    /** What the tiles in memory take up right now. */
    val usedBytes: Long get() = bytes
    private var frame = 0L
    private var generation = 0L

    /** Bytes of the tiles this frame and the one before it used, as [inUseFrame] began. */
    private var inUseBytes = 0L
    private var inUseFrame = -1L

    @Volatile private var shutdown = false

    /** Tiles of this cache that wait for each other. */
    internal var atOnce: TilesAtOnce? = null

    /** Invoked on the main thread after a tile was installed. */
    var onTileReady: (() -> Unit)? = null

    private class Job(val tile: Tile, var generation: Long, var priority: Int, var distance: Float, var invalidation: Int, var base: TileBase?)

    /** What a worker made of [job]: a new [bitmap], or none for an empty tile, or ([same]) nothing new. */
    private class Rendered(val job: Job) {
        var bitmap: Bitmap? = null
        var same = false
        var base: TileBase? = null
        var revision = -1L
        var ground: InkGround? = null
        var flags = 0
        var view = 0L
        var ok = true
    }

    private val inFlight = HashSet<Long>()

    val frameNumber: Long get() = frame

    /** True when no tile render is queued or in flight (results are installed on the main thread). */
    val isIdle: Boolean get() = synchronized(lock) { queue.size() == 0 && inFlight.isEmpty() }

    /** Starts a new frame: requests issued now outrank older ones; recycles quarantined bitmaps. */
    fun beginFrame() {
        if (tiles.size() > MAX_TILES || bytes > budgetBytes) evict()
        frame++
        synchronized(lock) {
            generation = frame
            var i = 0
            while (i < quarantine.size) {
                if (frame - quarantineFrame[i] >= 3 && quarantine[i] !in reading) {
                    val b = quarantine.removeAt(i)
                    quarantineFrame.removeAt(i)
                    if (bitmapPool.size < POOL_MAX && !b.isRecycled) bitmapPool.addLast(b) else b.recycle()
                } else {
                    i++
                }
            }
        }
    }

    fun get(key: Long): Tile? = tiles.get(key)

    /** False when no tile at all has this [level]. */
    fun hasLevel(level: Int): Boolean = levels.getOrElse(TileGrid.levelIndex(level)) { 0 } > 0

    /** Marks [tile] used this frame. */
    fun touch(tile: Tile) { tile.lastUsedFrame = frame }

    /** Keeps a prefetched [tile] as if it were used, as long as the budget is not exceeded. */
    fun keep(tile: Tile) { if (bytes <= budgetBytes) tile.lastUsedFrame = frame }

    /**
     * Requests (re-)rendering of [key] unless it is ready and not stale (content changes are
     * signalled through [invalidate]). [priority] 0 = visible, 1 = prefetch;
     * [distance] orders tiles of equal priority (closest to the viewport centre first). Of several
     * requests in one frame the most urgent one counts. A tile that is only prefetched pushes out
     * tiles nobody uses any more, but not its like: those would be asked for again, and so on for ever.
     */
    fun request(key: Long, priority: Int, distance: Float) {
        var tile = tiles.get(key)
        if (tile == null) {
            if (priority > 0 && !hasRoom()) return
            tile = Tile(key)
            tiles.put(key, tile)
            levels[TileGrid.levelIndex(key)]++
        } else if (tile.ready && !tile.stale) {
            return
        }
        if (tile.ready && !tile.stale) {
            tile.stale = true
            tile.invalidation++
        }
        tile.lastUsedFrame = frame
        synchronized(lock) {
            val job = queue.get(key)
            if (job != null) {
                if (job.generation != generation || priority < job.priority) {
                    job.priority = priority
                    job.distance = distance
                }
                job.generation = generation
                job.invalidation = tile.invalidation
                job.base = tile.base
            } else if (key !in inFlight) {
                queue.put(key, Job(tile, generation, priority, distance, tile.invalidation, tile.base))
                lock.notify()
            }
        }
    }

    /** One more tile fits into the budget, beside those that are being rendered and those in use. */
    private fun hasRoom(): Boolean {
        val coming = (synchronized(lock) { queue.size() + inFlight.size } + 1) * TILE_BYTES
        if (bytes + coming <= budgetBytes) return true
        if (inUseFrame != frame) {
            inUseFrame = frame
            inUseBytes = 0L
            for (i in 0 until tiles.size()) {
                val tile = tiles.valueAt(i)
                if (tile.lastUsedFrame >= frame - 1) inUseBytes += tile.bitmap?.allocationByteCount ?: 0
            }
        }
        return inUseBytes + coming <= budgetBytes
    }

    /** Marks tiles of [slot] intersecting the page-local rect as stale (all layers except PDF unless [includePdf]). */
    fun invalidate(slot: Int, l: Float, t: Float, r: Float, b: Float, includePdf: Boolean = false) {
        for (i in 0 until tiles.size()) {
            val key = tiles.keyAt(i)
            if (TileGrid.slotOf(key) != slot) continue
            if (!includePdf && TileGrid.layerOf(key) == TileGrid.LAYER_PDF) continue
            if (!TileGrid.intersects(key, l, t, r, b)) continue
            val tile = tiles.valueAt(i)
            tile.invalidation++
            if (tile.ready) tile.stale = true
        }
    }

    /** Marks tiles of one [layer] of [slot] intersecting the page-local rect as stale. */
    fun invalidateLayer(slot: Int, layer: Int, l: Float, t: Float, r: Float, b: Float) {
        for (i in 0 until tiles.size()) {
            val key = tiles.keyAt(i)
            if (TileGrid.slotOf(key) != slot || TileGrid.layerOf(key) != layer || !TileGrid.intersects(key, l, t, r, b)) continue
            val tile = tiles.valueAt(i)
            tile.invalidation++
            if (tile.ready) tile.stale = true
        }
    }

    /**
     * The page in [slot] is seen on [ground] now, and other than before only in [changes] (null:
     * anywhere): ink tiles there are stale, the others show what they hid if it is known by now.
     */
    fun onGround(slot: Int, ground: InkGround, changes: List<RectF>?) {
        for (i in 0 until tiles.size()) {
            val key = tiles.keyAt(i)
            if (TileGrid.slotOf(key) != slot || TileGrid.layerOf(key) != TileGrid.LAYER_INK) continue
            val tile = tiles.valueAt(i)
            if (changes == null || (ground.adapts && changes.any { TileGrid.intersects(key, it.left - 1f, it.top - 1f, it.right + 1f, it.bottom + 1f) })) {
                tile.invalidation++
                if (tile.ready) tile.stale = true
            } else if (!tile.stale) {
                tile.hidden = hidden(key, ground)
            }
        }
    }

    private fun hidden(key: Long, ground: InkGround): List<RectF> {
        val size = TileGrid.tileSizePt(TileGrid.levelOf(key))
        val l = TileGrid.colOf(key) * size
        val t = TileGrid.rowOf(key) * size
        return ground.hidden(l, t, l + size, t + size)
    }

    /** Marks every tile of [slot] stale. */
    fun invalidatePage(slot: Int) = invalidate(slot, -Float.MAX_VALUE, -Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE)

    /** Calls [action] for every tile of one [layer] of [slot] on the page-local rect that is there but out of date, of any level. */
    inline fun forEachStale(slot: Int, layer: Int, l: Float, t: Float, r: Float, b: Float, action: (Tile) -> Unit) {
        for (i in 0 until count) {
            val tile = tileAt(i)
            if (!tile.ready || !tile.stale || TileGrid.slotOf(tile.key) != slot || TileGrid.layerOf(tile.key) != layer) continue
            if (TileGrid.intersects(tile.key, l, t, r, b)) action(tile)
        }
    }

    @PublishedApi internal val count: Int get() = tiles.size()
    @PublishedApi internal fun tileAt(i: Int): Tile = tiles.valueAt(i)

    /** True when the tile [key] has everything up to [revision] of its page, whatever may have come since. */
    fun shows(key: Long, revision: Long): Boolean {
        val tile = tiles.get(key) ?: return false
        return tile.ready && tile.upTo >= revision
    }

    /** True when every tile of [slot]/[layer] at [level] intersecting the rect [shows] the [revision]. */
    fun isCurrent(slot: Int, layer: Int, level: Int, l: Float, t: Float, r: Float, b: Float, pageW: Float, pageH: Float, revision: Long, range: IntArray): Boolean {
        TileGrid.range(level, l, t, r, b, pageW, pageH, range)
        for (row in range[1]..range[3]) for (col in range[0]..range[2]) {
            if (!shows(TileGrid.key(slot, layer, level, col, row), revision)) return false
        }
        return true
    }

    /**
     * Drops all tiles of [slot] and calls [onIdle] on the main thread once no render of that
     * page is in flight (so its engine handle can be released safely).
     */
    fun dropPage(slot: Int, onIdle: () -> Unit) {
        removeWhere { TileGrid.slotOf(it) == slot }
        atOnce?.forget(this) { TileGrid.slotOf(it) == slot }
        synchronized(lock) {
            for (i in queue.size() - 1 downTo 0) if (TileGrid.slotOf(queue.keyAt(i)) == slot) queue.removeAt(i)
            if ((inFlightPerSlot[slot] ?: 0) > 0) {
                pendingDrops.getOrPut(slot) { ArrayList(1) } += onIdle
                return
            }
        }
        onIdle()
    }

    /** Drops tiles not used in the current frame (low memory) or everything when [all]. */
    fun trim(all: Boolean) {
        if (all) removeWhere { true } else removeWhere { tiles.get(it)?.lastUsedFrame != frame }
        synchronized(lock) {
            bitmapPool.forEach { it.recycle() }
            bitmapPool.clear()
        }
    }

    /**
     * From this frame on the pages are drawn at [level]: frees memory taken by the other levels. What
     * the latest frame has shown stays until the new tiles are there, and so do the tiles of a page
     * whose tiles of this level lack something: the others may have it ([TilePieces]).
     */
    fun dropOtherLevels(level: Int) {
        if (bytes < budgetBytes / 2) return
        val behind = HashSet<Long>()
        for (i in 0 until tiles.size()) {
            val key = tiles.keyAt(i)
            if (TileGrid.levelOf(key) == level && tiles.valueAt(i).run { ready && stale }) behind += TileGrid.pageLayer(key)
        }
        removeWhere {
            TileGrid.levelOf(it) != level && TileGrid.pageLayer(it) !in behind && (tiles.get(it)?.lastUsedFrame ?: 0) < frame - 1
        }
    }

    private inline fun removeWhere(predicate: (Long) -> Boolean) {
        var i = 0
        while (i < tiles.size()) {
            val key = tiles.keyAt(i)
            val tile = tiles.valueAt(i)
            if (predicate(key)) {
                release(tile)
                tiles.removeAt(i)
                levels[TileGrid.levelIndex(key)]--
                synchronized(lock) { queue.remove(key) }
            } else {
                i++
            }
        }
    }

    private fun release(tile: Tile) {
        val b = tile.bitmap ?: return
        tile.bitmap = null
        tile.base = null
        bytes -= b.allocationByteCount
        synchronized(lock) {
            queue.get(tile.key)?.base = null
            quarantine += b
            quarantineFrame += frame
        }
    }

    fun shutdown() {
        shutdown = true
        atOnce?.forget(this) { true }
        synchronized(lock) {
            queue.clear()
            lock.notifyAll()
        }
        removeWhere { true }
        synchronized(lock) {
            quarantine.forEach { if (it !in reading) it.recycle() }
            quarantine.clear()
            quarantineFrame.clear()
            bitmapPool.forEach { it.recycle() }
            bitmapPool.clear()
        }
    }

    // ------------------------------------------------------------------ workers

    private val buffers = ThreadLocal<ByteBuffer>()

    private fun takeJob(): Job? {
        synchronized(lock) {
            while (!shutdown) {
                var best = -1
                var i = 0
                while (i < queue.size()) {
                    val job = queue.valueAt(i)
                    if (generation - job.generation > 2) {
                        // no longer wanted
                        queue.removeAt(i)
                        continue
                    }
                    if (!(pdfAtWork && isPdf(job)) && (best < 0 || better(job, queue.valueAt(best)))) best = i
                    i++
                }
                if (best >= 0) {
                    val job = queue.valueAt(best)
                    queue.removeAt(best)
                    inFlight += job.tile.key
                    if (isPdf(job)) pdfAtWork = true
                    job.base?.let { reading += it.bitmap }
                    val slot = TileGrid.slotOf(job.tile.key)
                    inFlightPerSlot[slot] = (inFlightPerSlot[slot] ?: 0) + 1
                    return job
                }
                lock.wait()
            }
            return null
        }
    }

    private fun better(a: Job, b: Job): Boolean {
        if (a.generation != b.generation) return a.generation > b.generation
        if (a.priority != b.priority) return a.priority < b.priority
        if (workerCount == 1 && isPdf(a) != isPdf(b)) return isPdf(b)
        return a.distance < b.distance
    }

    private fun isPdf(job: Job) = TileGrid.layerOf(job.tile.key) == TileGrid.LAYER_PDF

    private fun obtainBitmap(): Bitmap = synchronized(lock) { bitmapPool.pollFirst() }
        ?: Bitmap.createBitmap(TileGrid.TILE_PX, TileGrid.TILE_PX, Bitmap.Config.ARGB_8888)

    private fun workLoop() {
        while (!shutdown) {
            val job = takeJob() ?: return
            val result = Rendered(job)
            try {
                render(job, result)
            } catch (e: IllegalStateException) {
                result.ok = false
            } catch (e: LinkageError) {
                result.ok = false
            }
            // The engine page may be let go from here on: that must not wait for the GPU.
            val dropped = synchronized(lock) { leave(job) }
            dropped?.forEach { main.post(it) }
            result.bitmap?.let { uploads.upload(it) }
            main.post { if (!waits(result)) install(result) }
        }
    }

    private fun render(job: Job, result: Rendered) {
        val key = job.tile.key
        val slot = TileGrid.slotOf(key)
        val layer = TileGrid.layerOf(key)
        val level = TileGrid.levelOf(key)
        val size = TileGrid.tileSizePt(level)
        val ox = TileGrid.colOf(key) * size
        val oy = TileGrid.rowOf(key) * size
        if (layer == TileGrid.LAYER_PDF) {
            Meter.sink?.add(Count.TILE)
            val bmp = obtainBitmap()
            if (source.renderPdf(slot, RectF(ox, oy, ox + size, oy + size), bmp)) result.bitmap = bmp else { recycleToPool(bmp); result.ok = false }
            return
        }
        val handle = source.engineHandle(slot)
        if (handle == 0L) {
            result.ok = false
            return
        }
        val ground = source.ground(slot)
        val backdrop = ground.native
        val flags = source.renderFlags(slot) or ground.flags
        result.ground = ground
        result.flags = flags
        result.revision = NativeEngine.pageRevision(handle)
        val buf = buffers.get() ?: ByteBuffer.allocateDirect(TileGrid.TILE_PX * TileGrid.TILE_PX * 4).order(ByteOrder.nativeOrder()).also { buffers.set(it) }
        buf.clear()
        val old = job.base?.takeIf { it.flags == flags && it.backdrop === backdrop }
        val view = longArrayOf(old?.view ?: 0L)
        if (old != null) EnginePixels.read(old.bitmap, buf)
        val engineLayer = if (layer == TileGrid.LAYER_HIGHLIGHT) NativeEngine.LAYER_HIGHLIGHT else NativeEngine.LAYER_INK
        val outcome = NativeEngine.updateTile(handle, engineLayer, ox, oy, TileGrid.levelScale(level), TileGrid.TILE_PX, TileGrid.TILE_PX, buf, flags, backdrop, view)
        result.view = view[0]
        when (outcome) {
            NativeEngine.TILE_SAME -> {
                result.same = true
                result.base = old?.let { TileBase(it.bitmap, view[0], flags, backdrop) }
            }
            NativeEngine.TILE_DRAWN -> {
                Meter.sink?.add(Count.TILE)
                val bmp = obtainBitmap()
                EnginePixels.copy(buf, bmp)
                result.bitmap = bmp
                result.base = TileBase(bmp, view[0], flags, backdrop)
            }
        }
    }

    /** The worker is done with the page of [job] and its old pixels; returns who waited for that. Called with the [lock]. */
    private fun leave(job: Job): List<() -> Unit>? {
        job.base?.let { reading -= it.bitmap }
        if (isPdf(job)) {
            pdfAtWork = false
            // Somebody may sleep although a PDF tile is queued.
            lock.notify()
        }
        val slot = TileGrid.slotOf(job.tile.key)
        val n = (inFlightPerSlot[slot] ?: 1) - 1
        if (n > 0) {
            inFlightPerSlot[slot] = n
            return null
        }
        inFlightPerSlot.remove(slot)
        return pendingDrops.remove(slot)
    }

    private fun recycleToPool(b: Bitmap) = synchronized(lock) { if (bitmapPool.size < POOL_MAX) bitmapPool.addLast(b) else b.recycle() }

    /** It has what others are waiting for as well: [atOnce] installs it. What was drawn before that is no news. */
    private fun waits(result: Rendered): Boolean {
        val tile = result.job.tile
        return tile.invalidation == result.job.invalidation && atOnce?.take(this, tile.key) { install(result) } == true
    }

    private fun install(result: Rendered) {
        val tile = result.job.tile
        val key = tile.key
        val slot = TileGrid.slotOf(key)
        val bitmap = result.bitmap
        synchronized(lock) { inFlight -= key }
        val wanted = tiles.get(key)
        if (wanted !== tile || shutdown) {
            bitmap?.let { b -> synchronized(lock) { quarantine += b; quarantineFrame += frame } }
            // The page was dropped and is back: this tile may show what it was before. Ask again.
            if (wanted != null && !shutdown) onTileReady?.invoke()
            return
        }
        // Keep old content; retry on a later frame if still needed.
        if (!result.ok) return
        if (!result.same) {
            release(tile)
            tile.bitmap = bitmap
            if (bitmap != null) bytes += bitmap.allocationByteCount
        }
        tile.base = result.base
        tile.ready = true
        tile.revision = result.revision
        tile.flags = result.flags
        tile.view = result.view
        val ground = result.ground
        tile.hidden = if (ground != null && TileGrid.layerOf(key) == TileGrid.LAYER_INK) hidden(key, ground) else emptyList()
        // Rendered for another ground than the page has by now (it changed while the tile was on
        // its way): show it until the tile for the new one arrives.
        val otherGround = TileGrid.layerOf(key) == TileGrid.LAYER_INK && ground !== source.ground(slot)
        tile.stale = tile.invalidation != result.job.invalidation || otherGround
        if (bytes > budgetBytes) evict()
        onTileReady?.invoke()
    }

    private fun evict() {
        // collect candidates not used in the current frame, oldest first
        val candidates = ArrayList<Tile>()
        for (i in 0 until tiles.size()) {
            val t = tiles.valueAt(i)
            if (t.lastUsedFrame < frame) candidates += t
        }
        candidates.sortBy { it.lastUsedFrame }
        for (t in candidates) {
            if (bytes <= budgetBytes * 85 / 100 && tiles.size() <= MAX_TILES * 85 / 100) break
            release(t)
            tiles.remove(t.key)
            levels[TileGrid.levelIndex(t.key)]--
            synchronized(lock) { queue.remove(t.key) }
        }
    }

    // Declared last: worker threads start immediately and use the fields above.
    private val workers: List<Thread> = List(workerCount) { index ->
        Thread({ workLoop() }, "bn-tiles-$index").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
            start()
        }
    }

    companion object {
        val WORKERS = (Runtime.getRuntime().availableProcessors() - 1).coerceIn(1, 3)
        const val POOL_MAX = 24
        private const val TILE_BYTES = TileGrid.TILE_PX * TileGrid.TILE_PX * 4L

        /** Tiles remembered at most: an empty one costs no bitmap, but an endless page has no end of them. */
        const val MAX_TILES = 2_000
    }
}
