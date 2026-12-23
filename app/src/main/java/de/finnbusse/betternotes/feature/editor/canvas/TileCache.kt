package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.util.LongSparseArray
import de.finnbusse.betternotes.feature.editor.render.Cut
import de.finnbusse.betternotes.feature.editor.render.EnginePixels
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

    /** Render flags the content was rendered with (ink and highlighter tiles). */
    var flags = 0

    /** Page areas of an ink tile whose content must not be shown: nobody knew what lies under it. */
    var hidden: List<RectF> = emptyList()

    /** Where a highlighter tile lies on the other ground than the paper (made when it is first drawn across a border). */
    val cut by lazy(LazyThreadSafetyMode.NONE) { Cut() }

    var lastUsedFrame = 0L

    /** Incremented by every invalidation; a render result is stale when this changed meanwhile. */
    var invalidation = 0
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
 * recently drawn tiles are evicted beyond a byte budget. Released bitmaps are quarantined for a
 * few frames before reuse so the render thread never sees them change mid-frame.
 */
class TileCache(private val source: TileSource, budgetBytes: Long) {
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
    private val main = Handler(Looper.getMainLooper())
    private val lock = Object()
    private val queue = LongSparseArray<Job>()
    private val bitmapPool = ArrayDeque<Bitmap>()
    private val quarantine = ArrayList<Bitmap>()
    private val quarantineFrame = ArrayList<Long>()
    private val inFlightPerSlot = HashMap<Int, Int>()
    private val pendingDrops = HashMap<Int, () -> Unit>()
    private var bytes = 0L

    /** What the tiles in memory take up right now. */
    val usedBytes: Long get() = bytes
    private var frame = 0L
    private var generation = 0L

    @Volatile private var shutdown = false

    /** Invoked on the main thread after a tile was installed. */
    var onTileReady: (() -> Unit)? = null

    private class Job(val key: Long, var generation: Long, var priority: Int, var distance: Float, var invalidation: Int)

    private val inFlight = HashSet<Long>()

    val frameNumber: Long get() = frame

    /** True when no tile render is queued or in flight (results are installed on the main thread). */
    val isIdle: Boolean get() = synchronized(lock) { queue.size() == 0 && inFlight.isEmpty() }

    /** Starts a new frame: requests issued now outrank older ones; recycles quarantined bitmaps. */
    fun beginFrame() {
        frame++
        synchronized(lock) {
            generation = frame
            var i = 0
            while (i < quarantine.size) {
                if (frame - quarantineFrame[i] >= 3) {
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

    /** Marks [tile] used this frame. */
    fun touch(tile: Tile) { tile.lastUsedFrame = frame }

    /**
     * Requests (re-)rendering of [key] unless it is ready and not stale (content changes are
     * signalled through [invalidate]). [priority] 0 = visible, 1 = prefetch;
     * [distance] orders tiles of equal priority (closest to the viewport centre first).
     */
    fun request(key: Long, priority: Int, distance: Float) {
        var tile = tiles.get(key)
        if (tile == null) {
            tile = Tile(key)
            tiles.put(key, tile)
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
                job.generation = generation
                job.priority = priority
                job.distance = distance
                job.invalidation = tile.invalidation
            } else if (key !in inFlight) {
                queue.put(key, Job(key, generation, priority, distance, tile.invalidation))
                lock.notify()
            }
        }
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

    /**
     * True when every tile of [slot]/[layer] at [level] intersecting the rect is ready, not
     * stale and rendered from at least [revision].
     */
    fun isCurrent(slot: Int, layer: Int, level: Int, l: Float, t: Float, r: Float, b: Float, pageW: Float, pageH: Float, revision: Long, range: IntArray): Boolean {
        TileGrid.range(level, l, t, r, b, pageW, pageH, range)
        for (row in range[1]..range[3]) for (col in range[0]..range[2]) {
            val tile = tiles.get(TileGrid.key(slot, layer, level, col, row)) ?: return false
            if (!tile.ready || tile.stale || tile.revision < revision) return false
        }
        return true
    }

    /**
     * Drops all tiles of [slot] and calls [onIdle] on the main thread once no render of that
     * page is in flight (so its engine handle can be released safely).
     */
    fun dropPage(slot: Int, onIdle: () -> Unit) {
        removeWhere { TileGrid.slotOf(it) == slot }
        synchronized(lock) {
            for (i in queue.size() - 1 downTo 0) if (TileGrid.slotOf(queue.keyAt(i)) == slot) queue.removeAt(i)
            if ((inFlightPerSlot[slot] ?: 0) > 0) {
                pendingDrops[slot] = onIdle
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

    /** Drops tiles of [slot] at levels other than [keepLevel] (after zoom settles, frees memory). */
    fun dropOtherLevels(keepLevel: Int) {
        if (bytes < budgetBytes / 2) return
        removeWhere { val lv = TileGrid.levelOf(it); lv != keepLevel && tiles.get(it)?.lastUsedFrame != frame }
    }

    private inline fun removeWhere(predicate: (Long) -> Boolean) {
        var i = 0
        while (i < tiles.size()) {
            val key = tiles.keyAt(i)
            val tile = tiles.valueAt(i)
            if (predicate(key)) {
                release(tile)
                tiles.removeAt(i)
                synchronized(lock) { queue.remove(key) }
            } else {
                i++
            }
        }
    }

    private fun release(tile: Tile) {
        val b = tile.bitmap ?: return
        tile.bitmap = null
        bytes -= b.allocationByteCount
        synchronized(lock) {
            quarantine += b
            quarantineFrame += frame
        }
    }

    fun shutdown() {
        shutdown = true
        synchronized(lock) {
            queue.clear()
            lock.notifyAll()
        }
        removeWhere { true }
        synchronized(lock) {
            quarantine.forEach { it.recycle() }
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
                    if (best < 0 || better(job, queue.valueAt(best))) best = i
                    i++
                }
                if (best >= 0) {
                    val job = queue.valueAt(best)
                    queue.removeAt(best)
                    inFlight += job.key
                    val slot = TileGrid.slotOf(job.key)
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
        return a.distance < b.distance
    }

    private fun obtainBitmap(): Bitmap = synchronized(lock) { bitmapPool.pollFirst() }
        ?: Bitmap.createBitmap(TileGrid.TILE_PX, TileGrid.TILE_PX, Bitmap.Config.ARGB_8888)

    private fun workLoop() {
        while (!shutdown) {
            val job = takeJob() ?: return
            var bitmap: Bitmap? = null
            var revision = -1L
            var ground: InkGround? = null
            var flags = 0
            var ok = true
            try {
                val key = job.key
                val slot = TileGrid.slotOf(key)
                val layer = TileGrid.layerOf(key)
                val level = TileGrid.levelOf(key)
                val scale = TileGrid.levelScale(level)
                val size = TileGrid.tileSizePt(level)
                val ox = TileGrid.colOf(key) * size
                val oy = TileGrid.rowOf(key) * size
                if (layer == TileGrid.LAYER_PDF) {
                    val bmp = obtainBitmap()
                    if (source.renderPdf(slot, RectF(ox, oy, ox + size, oy + size), bmp)) bitmap = bmp else { recycleToPool(bmp); ok = false }
                } else {
                    val handle = source.engineHandle(slot)
                    if (handle == 0L) {
                        ok = false
                    } else {
                        val seenOn = source.ground(slot)
                        ground = seenOn
                        flags = source.renderFlags(slot) or seenOn.flags
                        revision = NativeEngine.pageRevision(handle)
                        val buf = buffers.get() ?: ByteBuffer.allocateDirect(TileGrid.TILE_PX * TileGrid.TILE_PX * 4).order(ByteOrder.nativeOrder()).also { buffers.set(it) }
                        buf.clear()
                        val engineLayer = if (layer == TileGrid.LAYER_HIGHLIGHT) NativeEngine.LAYER_HIGHLIGHT else NativeEngine.LAYER_INK
                        val drawn = NativeEngine.renderTileOver(handle, engineLayer, ox, oy, scale, TileGrid.TILE_PX, TileGrid.TILE_PX, buf, flags, seenOn.native)
                        if (drawn != 0) {
                            val bmp = obtainBitmap()
                            EnginePixels.copy(buf, bmp)
                            bitmap = bmp
                        }
                    }
                }
            } catch (e: IllegalStateException) {
                ok = false
            } catch (e: LinkageError) {
                ok = false
            }
            val result = bitmap
            val rev = revision
            val drawnFor = ground
            val fl = flags
            val success = ok
            val slot = TileGrid.slotOf(job.key)
            val inv = job.invalidation
            main.post { install(job.key, result, rev, drawnFor, fl, success, slot, inv) }
        }
    }

    private fun recycleToPool(b: Bitmap) = synchronized(lock) { if (bitmapPool.size < POOL_MAX) bitmapPool.addLast(b) else b.recycle() }

    private fun install(key: Long, bitmap: Bitmap?, revision: Long, ground: InkGround?, flags: Int, success: Boolean, slot: Int, invalidation: Int) {
        val dropCallback = synchronized(lock) {
            inFlight -= key
            val n = (inFlightPerSlot[slot] ?: 1) - 1
            if (n <= 0) inFlightPerSlot.remove(slot) else inFlightPerSlot[slot] = n
            if (n <= 0) pendingDrops.remove(slot) else null
        }
        val tile = tiles.get(key)
        if (tile == null || shutdown || dropCallback != null) {
            bitmap?.let { b -> synchronized(lock) { quarantine += b; quarantineFrame += frame } }
            dropCallback?.invoke()
            return
        }
        if (!success) {
            bitmap?.let { recycleToPool(it) }
            // keep old content; retry on a later frame if still needed
            return
        }
        release(tile)
        tile.bitmap = bitmap
        if (bitmap != null) bytes += bitmap.allocationByteCount
        tile.ready = true
        tile.revision = revision
        tile.flags = flags
        tile.hidden = if (ground != null && TileGrid.layerOf(key) == TileGrid.LAYER_INK) hidden(key, ground) else emptyList()
        // Rendered for another ground than the page has by now (it changed while the tile was on
        // its way): show it until the tile for the new one arrives.
        val otherGround = TileGrid.layerOf(key) == TileGrid.LAYER_INK && ground !== source.ground(slot)
        tile.stale = tile.invalidation != invalidation || otherGround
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
            if (bytes <= budgetBytes * 85 / 100) break
            release(t)
            tiles.remove(t.key)
        }
    }

    // Declared last: worker threads start immediately and use the fields above.
    private val workers: List<Thread> = List(WORKERS) { index ->
        Thread({ workLoop() }, "bn-tiles-$index").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
            start()
        }
    }

    val workerCount: Int get() = workers.size

    companion object {
        val WORKERS = (Runtime.getRuntime().availableProcessors() - 1).coerceIn(1, 3)
        const val POOL_MAX = 24
    }
}
