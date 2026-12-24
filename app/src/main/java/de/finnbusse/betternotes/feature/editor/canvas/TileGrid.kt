package de.finnbusse.betternotes.feature.editor.canvas

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow

/**
 * Tile addressing. Tiles are [TILE_PX] square at a quantised "level" scale
 * `2^(level / 2)` px per pt (half-octave steps); a tile at (col, row) covers the page-local
 * region `[col * size, (col + 1) * size)` with `size = TILE_PX / levelScale` pt.
 */
object TileGrid {
    const val TILE_PX = 512

    const val LAYER_INK = 0
    const val LAYER_HIGHLIGHT = 1
    const val LAYER_PDF = 2

    private const val LEVEL_OFFSET = 32
    private const val COORD_OFFSET = 1 shl 19
    private const val COORD_MASK = (1L shl 20) - 1

    /** Smallest level whose scale is >= [scale] (tiles are never magnified when settled). */
    fun levelFor(scale: Float): Int {
        val raw = ln(scale.toDouble()) / ln(2.0) * 2.0
        return ceil(raw - 1e-3).toInt().coerceIn(-LEVEL_OFFSET + 1, LEVEL_OFFSET - 1)
    }

    fun levelScale(level: Int): Float = 2.0.pow(level / 2.0).toFloat()

    fun tileSizePt(level: Int): Float = TILE_PX / levelScale(level)

    /** First tile index covering coordinate [v] (pt). */
    fun index(v: Float, sizePt: Float): Int = floor(v / sizePt).toInt()

    /** Last tile index covering the half-open range ending at [v]. */
    fun lastIndex(v: Float, sizePt: Float): Int {
        val f = v / sizePt
        val i = floor(f).toInt()
        return if (f == i.toFloat()) i - 1 else i
    }

    /**
     * Packs a tile address into a Long: page slot (16 bit), layer (2), level (6), col (20), row (20).
     * Columns and rows are signed (infinite pages may extend to negative coordinates).
     */
    fun key(pageSlot: Int, layer: Int, level: Int, col: Int, row: Int): Long =
        ((pageSlot.toLong() and 0xFFFF) shl 48) or
            ((layer.toLong() and 0x3) shl 46) or
            (((level + LEVEL_OFFSET).toLong() and 0x3F) shl 40) or
            (((col + COORD_OFFSET).toLong() and COORD_MASK) shl 20) or
            ((row + COORD_OFFSET).toLong() and COORD_MASK)

    fun slotOf(key: Long): Int = ((key ushr 48) and 0xFFFF).toInt()
    fun layerOf(key: Long): Int = ((key ushr 46) and 0x3).toInt()
    fun levelOf(key: Long): Int = ((key ushr 40) and 0x3F).toInt() - LEVEL_OFFSET

    /** The page slot and the layer of [key] together. */
    fun pageLayer(key: Long): Long = key ushr 46

    /** So many levels can be told apart; [levelIndex] counts them from 0. */
    const val LEVELS = 64
    fun levelIndex(level: Int): Int = level + LEVEL_OFFSET
    fun levelIndex(key: Long): Int = levelIndex(levelOf(key))

    fun colOf(key: Long): Int = ((key ushr 20) and COORD_MASK).toInt() - COORD_OFFSET
    fun rowOf(key: Long): Int = (key and COORD_MASK).toInt() - COORD_OFFSET

    /** Page-local origin (pt) of the tile [key]. */
    fun originX(key: Long): Float = colOf(key) * tileSizePt(levelOf(key))
    fun originY(key: Long): Float = rowOf(key) * tileSizePt(levelOf(key))

    /** True when the tile [key] intersects the page-local rect. */
    fun intersects(key: Long, l: Float, t: Float, r: Float, b: Float): Boolean {
        val size = tileSizePt(levelOf(key))
        val x = colOf(key) * size
        val y = rowOf(key) * size
        return x < r && x + size > l && y < b && y + size > t
    }

    /**
     * Tile column/row ranges covering the page-local rect `(l,t)-(r,b)` at [level], clipped to
     * `[0, pageW) x [0, pageH)` unless the page is infinite (pageW <= 0). Writes
     * `[col0, row0, col1, row1]` into [out]; empty when `col0 > col1`.
     */
    fun range(level: Int, l: Float, t: Float, r: Float, b: Float, pageW: Float, pageH: Float, out: IntArray) {
        var cl = l
        var ct = t
        var cr = r
        var cb = b
        if (pageW > 0f && pageH > 0f) {
            cl = maxOf(cl, 0f); ct = maxOf(ct, 0f); cr = minOf(cr, pageW); cb = minOf(cb, pageH)
        }
        if (cl >= cr || ct >= cb) { out[0] = 0; out[1] = 0; out[2] = -1; out[3] = -1; return }
        val size = tileSizePt(level)
        out[0] = index(cl, size)
        out[1] = index(ct, size)
        out[2] = lastIndex(cr, size)
        out[3] = lastIndex(cb, size)
    }
}
