package de.finnbusse.betternotes.feature.editor.render

import android.graphics.Bitmap
import android.graphics.Canvas
import de.finnbusse.betternotes.core.data.db.PageEntity
import java.io.File

/** What to include when a page is drawn outside the interactive canvas. */
data class RenderOptions(
    /** Paper tint and rulings. */
    val paper: Boolean = true,
    /** The PDF page behind the ink (rasterised). */
    val pdfBackground: Boolean = true,
    /** Draw ink as vector paths (PDF export) instead of engine tiles. */
    val vectorInk: Boolean = false,
    /** Background of infinite pages and of areas outside the paper. Transparent = 0. */
    val backgroundColor: Int = 0,
    /**
     * Draw a page that cannot be read (damaged, newer version) as its empty paper instead of
     * failing (thumbnails). Exports leave it false: they never show an empty page in its place.
     */
    val allowReadOnly: Boolean = false,
    /** The shape of the picture of an infinite page; null: that of its content. */
    val board: BoardFrame? = null,
)

/**
 * A picture of an infinite page that has a given shape: paper is added around the content.
 *
 * @param ratio height by width of the picture
 * @param foot the part of its height at the bottom that is covered by something: the content stands above it
 * @param head the part of its height at the top that stays free in the same way
 */
data class BoardFrame(val ratio: Float, val foot: Float = 0f, val head: Float = 0f)

/**
 * Draws complete pages (paper, PDF background, images, text, highlighter, ink) outside the
 * interactive canvas: thumbnails, image and PDF export.
 *
 * Implemented by `CanvasPageRasterizer`, which must share its drawing code with the canvas so
 * that exports look exactly like the screen.
 */
interface PageRasterizer {
    /**
     * Names everything besides the page itself that decides how [render] draws it (settings, and
     * the rules of this version of the app). Pictures drawn with another look are outdated.
     */
    val look: String get() = ""

    /**
     * Renders the whole page [widthPx] wide (height follows the aspect ratio). Infinite pages
     * render their content bounds plus a small margin (or an empty 4:3 area when blank), in the
     * middle of [RenderOptions.board] if that is given.
     */
    suspend fun render(page: PageEntity, widthPx: Int, options: RenderOptions = RenderOptions()): Bitmap

    /**
     * Like [render] for a page that is not in its notebook as it is wanted: the paper of [page]
     * with what is in the first readable one of [content] (page files in the trash, an earlier
     * state), or the bare paper. The files are only read.
     */
    suspend fun renderFile(page: PageEntity, content: List<File>, widthPx: Int): Bitmap

    /**
     * Draws the page onto [canvas] in page units (pt) with the page's top-left at the origin.
     * Used with `PdfDocument` canvases, so text and (with [RenderOptions.vectorInk]) ink stay vector.
     */
    suspend fun draw(canvas: Canvas, page: PageEntity, options: RenderOptions = RenderOptions())
}
