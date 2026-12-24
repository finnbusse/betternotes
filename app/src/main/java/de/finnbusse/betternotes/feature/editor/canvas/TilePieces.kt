package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Rect
import android.graphics.Region
import kotlin.math.roundToInt

/**
 * What is seen at the place of a tile that is missing or lacks what has changed since: the tiles of
 * any zoom level that are there, each with a part of the place, those that know more of the page
 * first. They never overlap, for ink on top of itself is darker. After a change of the zoom, ink
 * that was written before it is so on the screen until the new tiles are.
 *
 * One object is used again and again: [find] fills it.
 */
internal class TilePieces(private val c: CanvasEditorController) {
    class Piece {
        lateinit var tile: Tile

        /** Where the tile lies on the page (pt), and on the screen. */
        var left = 0f
        var top = 0f
        var size = 0f
        val at = Rect()

        /** The part of the place it shows. */
        val part = Rect()
    }

    private val all = ArrayList<Piece>()
    private val free = Region()
    private val taken = Region()
    private val range = IntArray(4)

    /** The place looked at, on the screen. */
    val place = Rect()

    var size = 0
        private set

    operator fun get(i: Int): Piece = all[i]

    /** Finds the pieces for the tile ([col], [row]) of [level] on [ps]. */
    fun find(ps: PageSlot, layer: Int, level: Int, col: Int, row: Int) {
        size = 0
        val edge = TileGrid.tileSizePt(level)
        placeOf(ps, col, row, edge, place)
        val own = c.tiles.get(TileGrid.key(ps.slot, layer, level, col, row))?.takeIf { it.ready }
        if (own != null) {
            add(ps, own, col, row, edge)
            all[0].part.set(place)
            if (!own.stale) return
        }
        for (step in LEVELS) {
            val other = level + step
            if (!c.tiles.hasLevel(other)) continue
            val otherEdge = TileGrid.tileSizePt(other)
            TileGrid.range(other, col * edge, row * edge, (col + 1) * edge, (row + 1) * edge, ps.clipW, ps.clipH, range)
            for (r in range[1]..range[3]) for (q in range[0]..range[2]) {
                val tile = c.tiles.get(TileGrid.key(ps.slot, layer, other, q, r)) ?: continue
                if (tile.ready && (own == null || tile.upTo > own.upTo)) add(ps, tile, q, r, otherEdge)
            }
        }
        if (own == null || size > 1) share()
    }

    private fun add(ps: PageSlot, tile: Tile, col: Int, row: Int, edge: Float) {
        if (size == all.size) all += Piece()
        val piece = all[size]
        piece.tile = tile
        piece.left = col * edge
        piece.top = row * edge
        piece.size = edge
        placeOf(ps, col, row, edge, piece.at)
        // those that know more come first; of equals the one of the nearer level, which was found first
        var i = size++
        while (i > 0 && all[i - 1].tile.upTo < tile.upTo) { all[i] = all[i - 1]; i-- }
        all[i] = piece
    }

    /** Gives every piece what is left of the place, and lets go of those that get nothing. */
    private fun share() {
        free.set(place)
        var n = 0
        for (i in 0 until size) {
            val piece = all[i]
            if (!piece.part.setIntersect(piece.at, place) || !taken.op(piece.part, free, Region.Op.INTERSECT)) continue
            all[i] = all[n]
            all[n++] = piece
            free.op(piece.part, Region.Op.DIFFERENCE)
            if (free.isEmpty) break
        }
        size = n
    }

    /** Where a tile lies on the screen: whole pixels, so that neighbours meet without a seam. */
    fun placeOf(ps: PageSlot, col: Int, row: Int, edge: Float, out: Rect) {
        val vp = c.viewport
        val left = c.pageLeft(ps)
        val top = c.pageTop(ps)
        out.set(
            vp.screenX(left + col * edge).roundToInt(), vp.screenY(top + row * edge).roundToInt(),
            vp.screenX(left + (col + 1) * edge).roundToInt(), vp.screenY(top + (row + 1) * edge).roundToInt(),
        )
    }

    private companion object {
        /** Levels to look at, the nearest first: from one end of the zoom of a page to the other. */
        val LEVELS = IntArray(20) { i -> (i / 2 + 1) * if (i % 2 == 0) -1 else 1 }
    }
}
