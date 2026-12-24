package de.finnbusse.betternotes.feature.library.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.data.db.FolderEntity
import de.finnbusse.betternotes.core.ui.moving
import de.finnbusse.betternotes.core.ui.theme.BnPalette
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.library.DragLogic
import de.finnbusse.betternotes.feature.library.FolderNode
import de.finnbusse.betternotes.feature.library.LibraryActions
import de.finnbusse.betternotes.feature.library.LibraryData
import de.finnbusse.betternotes.feature.library.LibraryDragState
import de.finnbusse.betternotes.feature.library.folderDropTarget
import de.finnbusse.betternotes.feature.library.sheets.onFolderAction

/**
 * A folder as a thing one can put paper into: the sheets of the notebooks in it stick out behind
 * its pocket. [open] (0..1) tips the pocket forward and lifts the sheets, for what is about to be
 * dropped. The folder's own colour is all the colour there is.
 *
 * @param papers the notebooks to show, the front one first; without any the folder is flat
 */
@Composable
fun FolderPicture(
    folder: FolderEntity,
    papers: List<DocumentEntity>,
    modifier: Modifier = Modifier,
    radius: Dp = 12.dp,
    widthPx: Int = 320,
    open: () -> Float = { 0f },
) {
    val accent = BnPalette.tone(folder.colorIndex).accent
    val dark = BnTheme.isDark
    val back = if (dark) lerp(accent, Color.Black, 0.52f) else lerp(accent, Color.Black, 0.14f)
    val front = if (dark) lerp(accent, Color.Black, 0.36f) else lerp(accent, Color.White, 0.14f)
    val rim = Color.White.copy(alpha = if (dark) 0.10f else 0.22f)
    Box(modifier.folderBack(back, radius)) {
        // They end inside the folder: nothing peeks out below the pocket.
        val sheets = Modifier.fillMaxSize().drawWithContent {
            clipRect(left = -size.width, top = -size.height, right = size.width * 2f, bottom = size.height - radius.toPx()) {
                this@drawWithContent.drawContent()
            }
        }
        Box(sheets) {
            // From the back to the front, each a little askew like paper that was put there by hand.
            for (index in papers.lastIndex.coerceAtMost(Sheets.lastIndex) downTo 0) {
                val sheet = Sheets[index]
                DocumentPreview(
                    papers[index],
                    Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth(SheetWidth)
                        .aspectRatio(PictureRatio)
                        .graphicsLayer {
                            translationX = sheet.x * size.width
                            translationY = (sheet.y - 0.07f * open()) * size.height
                            rotationZ = sheet.turn * (1f + 0.6f * open())
                        },
                    radius = radius / 2,
                    widthPx = widthPx,
                )
            }
        }
        val height by animateFloatAsState(if (papers.isEmpty()) 0.8f else 0.54f, MaterialTheme.motionScheme.defaultSpatialSpec(), label = "pocket")
        val pocket = RoundedCornerShape(radius)
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .fillMaxHeight(height)
                .graphicsLayer {
                    transformOrigin = TransformOrigin(0.5f, 1f)
                    cameraDistance = 14f * density
                    rotationX = -26f * open()
                }
                .shadow(3.dp, pocket, ambientColor = Color.Black.copy(alpha = 0.25f), spotColor = Color.Black.copy(alpha = 0.25f))
                .background(front, pocket)
                .drawWithCache {
                    val line = 1.dp.toPx()
                    val r = CornerRadius(radius.toPx())
                    val edge = Path().apply {
                        addRoundRect(RoundRect(0f, 0f, size.width, size.height, r))
                        addRoundRect(RoundRect(0f, line, size.width, size.height + line, r))
                        fillType = PathFillType.EvenOdd
                    }
                    onDrawBehind { drawPath(edge, rim) }
                },
        )
    }
}

private class Sheet(val x: Float, val y: Float, val turn: Float)

/** Where the sheets stand, in parts of their own size; the first is the front one. */
private val Sheets = listOf(Sheet(-0.01f, 0.24f, -1.6f), Sheet(0.035f, 0.16f, 3.2f), Sheet(-0.03f, 0.115f, -4.2f))
private const val SheetWidth = 0.8f

/** The back of the folder with its tab at the upper left. */
private fun Modifier.folderBack(color: Color, radius: Dp): Modifier = drawWithCache {
    val path = folderBackPath(size, radius.toPx())
    onDrawBehind { drawPath(path, color) }
}

private fun folderBackPath(size: Size, radius: Float): Path {
    val w = size.width
    val h = size.height
    val r = radius.coerceAtMost(h / 4f)
    val lip = h * 0.1f
    val tab = w * 0.36f
    val slope = w * 0.1f
    val small = r * 0.7f
    return Path().apply {
        moveTo(0f, small)
        quadraticTo(0f, 0f, small, 0f)
        lineTo(tab, 0f)
        cubicTo(tab + slope * 0.5f, 0f, tab + slope * 0.5f, lip, tab + slope, lip)
        lineTo(w - r, lip)
        quadraticTo(w, lip, w, lip + r)
        lineTo(w, h - r)
        quadraticTo(w, h, w - r, h)
        lineTo(r, h)
        quadraticTo(0f, h, 0f, h - r)
        close()
    }
}

@Composable
private fun folderMeta(count: Int): String =
    if (count == 0) stringResource(R.string.library_folder_empty) else pluralStringResource(R.plurals.library_folder_count, count, count)

/** A folder as a card among the notebooks. Notebooks and folders held over it can be dropped into it. */
@Composable
fun FolderCard(
    node: FolderNode,
    papers: List<DocumentEntity>,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    menu: (@Composable (expanded: Boolean, onDismiss: () -> Unit) -> Unit)? = null,
    drag: LibraryDragState? = null,
    folders: List<FolderEntity> = emptyList(),
) {
    val folder = node.folder
    val over = drag?.isOver(folder.id) == true
    val open = animateFloatAsState(if (over) 1f else 0f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "drop")
    LibraryCard(
        title = folder.name,
        meta = folderMeta(node.totalCount),
        onClick = onClick,
        modifier = modifier.folderDropTarget(drag, folder.id).graphicsLayer {
            scaleX = 1f + 0.03f * open.value
            scaleY = 1f + 0.03f * open.value
        },
        selected = over,
        dragged = drag?.payload?.folder?.id == folder.id,
        menu = menu,
        drag = drag,
        dragPayload = { DragLogic.payload(folder, folders) },
    ) {
        FolderPicture(folder, papers, Modifier.fillMaxSize()) { open.value }
    }
}

/** The same folder as a row of the list layout. */
@Composable
fun FolderRow(
    node: FolderNode,
    papers: List<DocumentEntity>,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    menu: (@Composable (expanded: Boolean, onDismiss: () -> Unit) -> Unit)? = null,
    drag: LibraryDragState? = null,
    folders: List<FolderEntity> = emptyList(),
) {
    val folder = node.folder
    val over = drag?.isOver(folder.id) == true
    val open = animateFloatAsState(if (over) 1f else 0f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "drop")
    LibraryRow(
        title = folder.name,
        meta = folderMeta(node.totalCount),
        onClick = onClick,
        modifier = modifier.folderDropTarget(drag, folder.id),
        selected = over,
        dragged = drag?.payload?.folder?.id == folder.id,
        menu = menu,
        drag = drag,
        dragPayload = { DragLogic.payload(folder, folders) },
    ) {
        FolderPicture(folder, papers.take(2), Modifier.fillMaxSize(), radius = 6.dp, widthPx = 160) { open.value }
    }
}

/** Folders as cards of a library grid, before the notebooks beside them. */
internal fun LazyGridScope.folderCards(folders: List<FolderNode>, data: LibraryData, actions: LibraryActions) {
    items(folders, key = { "f:" + it.folder.id }, contentType = { "folder" }) { node ->
        FolderCard(
            node = node,
            papers = data.folderPapers[node.folder.id].orEmpty(),
            onClick = { actions.nav.openFolder(node.folder.id) },
            modifier = moving().padding(bottom = CardGap),
            menu = { expanded, dismiss -> FolderMenu(expanded, dismiss) { actions.onFolderAction(it, node.folder) } },
            drag = actions.drag,
            folders = data.folders,
        )
    }
}
