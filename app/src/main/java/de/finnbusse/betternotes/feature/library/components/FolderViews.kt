package de.finnbusse.betternotes.feature.library.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.data.db.FolderEntity
import de.finnbusse.betternotes.core.ui.moving
import de.finnbusse.betternotes.core.ui.theme.BnPalette
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.library.DragLogic
import de.finnbusse.betternotes.feature.library.DragSource
import de.finnbusse.betternotes.feature.library.DropMouth
import de.finnbusse.betternotes.feature.library.FolderNode
import de.finnbusse.betternotes.feature.library.LibraryActions
import de.finnbusse.betternotes.feature.library.LibraryData
import de.finnbusse.betternotes.feature.library.LibraryDragState
import de.finnbusse.betternotes.feature.library.folderDropTarget
import de.finnbusse.betternotes.feature.library.sheets.onFolderAction
import de.finnbusse.betternotes.feature.library.spot
import kotlin.math.roundToInt

/**
 * A folder as a thing one can put paper into: the sheets of the notebooks in it stick out behind
 * its pocket. [open] (0..1) tips the pocket forward and lifts the sheets, for what is about to be
 * dropped. The folder's own colour is all the colour there is.
 *
 * @param papers the notebooks to show, the front one first; without any the folder is flat
 * @param mouth where something dropped goes in
 * @param coming those of [papers] that are not in it yet: their place is kept
 */
@Composable
fun FolderPicture(
    folder: FolderEntity,
    papers: List<DocumentEntity>,
    modifier: Modifier = Modifier,
    radius: Dp = 12.dp,
    widthPx: Int = 320,
    mouth: DropMouth? = null,
    coming: Set<String> = emptySet(),
    open: () -> Float = { 0f },
) {
    val accent = BnPalette.tone(folder.colorIndex).accent
    val dark = BnTheme.isDark
    val back = if (dark) lerp(accent, Color.Black, 0.52f) else lerp(accent, Color.Black, 0.14f)
    val front = if (dark) lerp(accent, Color.Black, 0.36f) else lerp(accent, Color.White, 0.14f)
    val rim = Color.White.copy(alpha = if (dark) 0.10f else 0.22f)
    Box(modifier.spot(mouth?.picture).folderBack(back, radius)) {
        // They end inside the folder: nothing peeks out below the pocket.
        val sheets = Modifier.fillMaxSize().drawWithContent {
            clipRect(left = -size.width, top = -size.height, right = size.width * 2f, bottom = size.height - radius.toPx()) {
                this@drawWithContent.drawContent()
            }
        }
        Box(sheets) {
            // From the back to the front, each a little askew like paper that was put there by hand.
            for (index in papers.lastIndex.coerceAtMost(Sheets.lastIndex) downTo 0) {
                val paper = papers[index]
                key(paper.id) {
                    // One that comes in front of it sends it a place further back.
                    val back = animateFloatAsState(index.toFloat(), MaterialTheme.motionScheme.defaultSpatialSpec(), label = "sheet")
                    // One that comes in behind it rises from the pocket; the front one is there with its picture.
                    val away = paper.id in coming
                    val down = animateFloatAsState(if (away) 1f else 0f, MaterialTheme.motionScheme.defaultSpatialSpec(), label = "coming")
                    DocumentPreview(
                        paper,
                        Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth(SheetWidth)
                            .aspectRatio(PictureRatio)
                            .graphicsLayer {
                                val sheet = sheetAt(back.value)
                                val hidden = if (!away && index == 0 && mouth?.takesInFront == true) 0f else down.value
                                translationX = sheet.x * size.width
                                translationY = (sheet.y + Behind * hidden - Lift * open()) * size.height
                                rotationZ = sheet.turn * (1f + Askew * open())
                            },
                        radius = radius / 2,
                        widthPx = widthPx,
                    )
                }
            }
        }
        val height = animateFloatAsState(if (papers.isEmpty()) 0.8f else 0.54f, MaterialTheme.motionScheme.defaultSpatialSpec(), label = "pocket")
        val pocket = RoundedCornerShape(radius)
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .layout { measurable, constraints ->
                    val high = (constraints.maxHeight * height.value).roundToInt()
                    val placeable = measurable.measure(constraints.copy(minHeight = high, maxHeight = high))
                    layout(placeable.width, high) { placeable.place(0, 0) }
                }
                .graphicsLayer {
                    transformOrigin = TransformOrigin(0.5f, 1f)
                    cameraDistance = 14f * density
                    rotationX = -26f * open()
                }
                .spot(mouth?.flap)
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

/** How much an open folder lifts its sheets, in parts of their size, and by how much more askew they stand. */
private const val Lift = 0.07f
private const val Askew = 0.6f

/** How much further down one stands that is hidden by the pocket. */
private const val Behind = 0.6f

/** Where the sheets stand, in parts of their own size; the first is the front one. */
private val Sheets = listOf(Sheet(-0.01f, 0.24f, -1.6f), Sheet(0.035f, 0.16f, 3.2f), Sheet(-0.03f, 0.115f, -4.2f))
private const val SheetWidth = 0.8f

/** The place of a sheet on its way from one place to the next. */
private fun sheetAt(index: Float): Sheet {
    val at = index.coerceIn(0f, Sheets.lastIndex.toFloat())
    val a = Sheets[at.toInt()]
    val b = Sheets[(at.toInt() + 1).coerceAtMost(Sheets.lastIndex)]
    val part = at - at.toInt()
    return if (part == 0f) a else Sheet(lerp(a.x, b.x, part), lerp(a.y, b.y, part), lerp(a.turn, b.turn, part))
}

/** How the front sheet lies in a folder whose picture is at [folder] and [open] that far. */
internal fun frontSheet(folder: Rect, open: Float): Pose {
    val sheet = Sheets[0]
    val width = folder.width * SheetWidth
    val height = width / PictureRatio
    val center = Offset(folder.center.x + sheet.x * width, folder.top + (0.5f + sheet.y - Lift * open) * height)
    return Pose(center, width, sheet.turn * (1f + Askew * open), 0f)
}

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

/** What lies in [folder]: [papers], and from the moment it is let go over it what is dropped there. */
private fun LibraryDragState?.papersIn(folder: FolderEntity, papers: List<DocumentEntity>): List<DocumentEntity> {
    val dropped = this?.droppedInto(folder.id).orEmpty()
    return if (dropped.isEmpty()) papers else (dropped + papers).distinctBy { it.id }.sortedByDescending { it.modifiedAt }.take(Sheets.size)
}

/** Those of [papers] that something let go is still bringing in. */
@Composable
private fun comingPapers(folder: FolderEntity, papers: List<DocumentEntity>, drag: LibraryDragState?, mouth: DropMouth): Set<String> {
    val before = remember { arrayOf(papers) }
    val landing = drag?.landsIn(folder.id) == true
    if (!landing) before[0] = papers
    SideEffect { mouth.front = before[0].firstOrNull() }
    return if (landing) papers.mapTo(HashSet()) { it.id } - before[0].mapTo(HashSet()) { it.id } else emptySet()
}

/**
 * A folder as a card among the notebooks. Notebooks and folders held over it can be dropped into it.
 * While notebooks are chosen ([selecting]) it steps back and does not open, which would end the
 * choice; what is held over it still goes in.
 */
@Composable
fun FolderCard(
    node: FolderNode,
    papers: List<DocumentEntity>,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    menu: (@Composable (expanded: Boolean, onDismiss: () -> Unit) -> Unit)? = null,
    drag: LibraryDragState? = null,
    folders: List<FolderEntity> = emptyList(),
    selecting: Boolean = false,
) {
    val folder = node.folder
    val over = drag?.isOver(folder.id) == true
    val open = animateFloatAsState(if (over) 1f else 0f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "drop")
    val mouth = remember(open) { DropMouth { open.value } }
    LibraryCard(
        title = folder.name,
        meta = folderMeta(node.totalCount),
        onClick = onClick.takeUnless { selecting },
        modifier = modifier.folderDropTarget(drag, folder.id, mouth).graphicsLayer {
            scaleX = 1f + 0.03f * open.value
            scaleY = 1f + 0.03f * open.value
        },
        selected = over,
        dragged = drag?.isAway(folder.id) == true,
        back = selecting && !over,
        menu = menu,
        drag = drag,
        dragPayload = { DragLogic.payload(folder, folders, papers) },
        dragSource = remember { DragSource(12.dp, widthPx = 320) },
    ) {
        val shown = drag.papersIn(folder, papers)
        FolderPicture(folder, shown, Modifier.fillMaxSize(), mouth = mouth, coming = comingPapers(folder, shown, drag, mouth)) { open.value }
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
    selecting: Boolean = false,
) {
    val folder = node.folder
    val over = drag?.isOver(folder.id) == true
    val open = animateFloatAsState(if (over) 1f else 0f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "drop")
    val mouth = remember(open) { DropMouth { open.value } }
    LibraryRow(
        title = folder.name,
        meta = folderMeta(node.totalCount),
        onClick = onClick.takeUnless { selecting },
        modifier = modifier.folderDropTarget(drag, folder.id, mouth),
        selected = over,
        dragged = drag?.isAway(folder.id) == true,
        back = selecting && !over,
        menu = menu,
        drag = drag,
        dragPayload = { DragLogic.payload(folder, folders, papers.take(2)) },
        dragSource = remember { DragSource(6.dp, widthPx = 160) },
    ) {
        val shown = drag.papersIn(folder, papers).take(2)
        FolderPicture(folder, shown, Modifier.fillMaxSize(), radius = 6.dp, widthPx = 160, mouth = mouth, coming = comingPapers(folder, shown, drag, mouth)) { open.value }
    }
}

/** Folders as cards of a library grid, before the notebooks beside them. */
internal fun LazyGridScope.folderCards(folders: List<FolderNode>, data: LibraryData, actions: LibraryActions, selecting: Boolean = false) {
    items(folders, key = { "f:" + it.folder.id }, contentType = { "folder" }) { node ->
        FolderCard(
            node = node,
            papers = data.folderPapers[node.folder.id].orEmpty(),
            onClick = { actions.nav.openFolder(node.folder.id) },
            modifier = moving().padding(bottom = CardGap),
            menu = { expanded, dismiss -> FolderMenu(expanded, dismiss) { actions.onFolderAction(it, node.folder) } },
            drag = actions.drag,
            folders = data.folders,
            selecting = selecting,
        )
    }
}
