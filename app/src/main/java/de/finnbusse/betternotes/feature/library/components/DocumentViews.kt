package de.finnbusse.betternotes.feature.library.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.graphics.graphicsLayer
import de.finnbusse.betternotes.feature.library.DragPayload
import de.finnbusse.betternotes.feature.library.LibraryDragState
import de.finnbusse.betternotes.feature.library.documentDrag
import de.finnbusse.betternotes.feature.library.folderDropTarget
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.data.db.FolderEntity
import de.finnbusse.betternotes.core.data.db.TagEntity
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.ui.DocumentThumbnail
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.core.ui.theme.BnPalette
import de.finnbusse.betternotes.core.ui.theme.BnTheme

/** What can be done with a document from its context menu or the selection bar. */
enum class DocumentAction { SELECT, FAVORITE, RENAME, TAGS, COLOR, MOVE, DUPLICATE, EXPORT, DELETE }

enum class FolderAction { RENAME, COLOR, MOVE, DELETE }

/** "vor 5 Min. · 12 Seiten", "Gestern · PDF · 86 Seiten", "Sa. · Whiteboard" (+ folder when given). */
@Composable
fun documentMeta(doc: DocumentEntity, folderName: String? = null): String {
    val parts = ArrayList<String>(4)
    parts += relativeTime(doc.modifiedAt)
    when (doc.type) {
        DocumentType.WHITEBOARD -> parts += stringResource(R.string.type_whiteboard)
        DocumentType.PDF -> {
            parts += stringResource(R.string.type_pdf)
            parts += pluralStringResource(R.plurals.page_count, doc.pageCount, doc.pageCount)
        }
        DocumentType.NOTEBOOK -> parts += pluralStringResource(R.plurals.page_count, doc.pageCount, doc.pageCount)
    }
    if (folderName != null) parts += folderName
    return parts.joinToString(" · ")
}

/**
 * The first page of a document as a small sheet of paper: its own paper colour, a soft shadow
 * and – when the user chose one – the cover colour as a slim spine on the left.
 */
@Composable
fun DocumentPreview(
    doc: DocumentEntity,
    modifier: Modifier = Modifier,
    radius: Dp = 12.dp,
    widthPx: Int = 480,
) {
    val shape = RoundedCornerShape(radius)
    val shadow = Color.Black.copy(alpha = 0.08f)
    Box(
        modifier
            .shadow(1.dp, shape, ambientColor = shadow, spotColor = shadow)
            .clip(shape)
            .background(Color(doc.defaultPaperColor)),
    ) {
        DocumentThumbnail(doc.id, Modifier.fillMaxSize(), widthPx)
        if (doc.coverColor != NEUTRAL_COLOR) {
            Box(Modifier.align(Alignment.CenterStart).fillMaxHeight().width(4.dp).background(BnPalette.tone(doc.coverColor).accent))
        }
    }
}

/** Round check mark of the multi-select mode. */
@Composable
fun SelectionMark(selected: Boolean, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Box(
        modifier
            .size(22.dp)
            .background(if (selected) scheme.primary else BnTheme.floating, CircleShape)
            .then(if (selected) Modifier else Modifier.border(1.dp, scheme.outline, CircleShape)),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) BnIcon(R.drawable.ms_check, null, Modifier.size(16.dp), scheme.onPrimary)
    }
}

/** Calls [onContextClick] on a secondary (right) mouse click. */
private fun Modifier.contextClick(onContextClick: () -> Unit): Modifier = pointerInput(onContextClick) {
    awaitEachGesture {
        val event = awaitPointerEvent(PointerEventPass.Initial)
        if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
            event.changes.forEach { it.consume() }
            onContextClick()
        }
    }
}

/**
 * Document card of the grid (the specimen's card): preview, title, one meta line. Tags show as
 * small dots, a favourite as a small star. A long press or right click opens [menu].
 */
@Composable
fun DocumentCard(
    doc: DocumentEntity,
    tags: List<TagEntity>,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    selecting: Boolean = false,
    folderName: String? = null,
    meta: String = documentMeta(doc, folderName),
    menu: (@Composable (expanded: Boolean, onDismiss: () -> Unit) -> Unit)? = null,
    drag: LibraryDragState? = null,
    dragPayload: (() -> DragPayload)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val haptics = rememberHaptics()
    var menuOpen by remember { mutableStateOf(false) }
    val container by animateColorAsState(
        if (selected || menuOpen) BnTheme.cardSelected else BnTheme.card,
        MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "card",
    )
    val dragging = drag?.payload?.ids?.contains(doc.id) == true
    // Draggable: a long press followed by a move drags; released in place it acts as before.
    val canDrag = drag != null && dragPayload != null
    val afterHold = {
        if (selecting) onClick() else if (menu != null) menuOpen = true
    }
    val alpha by animateFloatAsState(if (dragging) 0.4f else 1f, MaterialTheme.motionScheme.fastEffectsSpec(), label = "dragged")
    val openMenu = {
        if (menu != null && !selecting) {
            haptics.longPress()
            menuOpen = true
        } else if (selecting) {
            onClick()
        }
    }
    Box(modifier.graphicsLayer { this.alpha = alpha }) {
        Column(
            Modifier
                .clip(RoundedCornerShape(20.dp))
                .background(container)
                .contextClick(openMenu)
                .combinedClickable(onClick = onClick, onLongClick = if (canDrag) null else openMenu)
                // Inside the clickable, so it sees the gesture first; it opens the menu on release.
                .documentDrag(drag.takeIf { canDrag }, { dragPayload!!() }, onHold = { if (!selecting) haptics.longPress() }, onHoldReleased = afterHold)
                .padding(10.dp),
        ) {
            Box {
                DocumentPreview(doc, Modifier.fillMaxWidth().aspectRatio(1.45f))
                if (selecting) SelectionMark(selected, Modifier.align(Alignment.TopEnd).padding(8.dp))
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    doc.title,
                    style = MaterialTheme.typography.titleSmallEmphasized,
                    color = scheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (doc.favorite) {
                    Spacer(Modifier.width(6.dp))
                    BnIcon(R.drawable.ms_star_fill, stringResource(R.string.library_favorite), Modifier.size(16.dp), scheme.onSurfaceVariant)
                }
            }
            Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    meta,
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                TagDots(tags)
            }
            Spacer(Modifier.height(2.dp))
        }
        menu?.invoke(menuOpen) { menuOpen = false }
    }
}

@Composable
private fun TagDots(tags: List<TagEntity>) {
    if (tags.isEmpty()) return
    Spacer(Modifier.width(8.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        tags.take(3).forEach { ColorDot(BnPalette.tone(it.colorIndex).accent, size = 8.dp) }
    }
}

/**
 * Document row of the list layout and of the trash; place it inside a `BnListGroup`.
 * [trailing] replaces the star/tag marks (the trash puts its actions there).
 */
@Composable
fun DocumentRow(
    doc: DocumentEntity,
    tags: List<TagEntity>,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    selecting: Boolean = false,
    folderName: String? = null,
    meta: String = documentMeta(doc, folderName),
    menu: (@Composable (expanded: Boolean, onDismiss: () -> Unit) -> Unit)? = null,
    /** A plain tap opens [menu] instead of calling [onClick] (rows that cannot be opened). */
    clickOpensMenu: Boolean = false,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    drag: LibraryDragState? = null,
    dragPayload: (() -> DragPayload)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val haptics = rememberHaptics()
    var menuOpen by remember { mutableStateOf(false) }
    val container by animateColorAsState(
        if (selected || menuOpen) BnTheme.cardSelected else BnTheme.card,
        MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "row",
    )
    val dragging = drag?.payload?.ids?.contains(doc.id) == true
    // Draggable: a long press followed by a move drags; released in place it acts as before.
    val canDrag = drag != null && dragPayload != null
    val afterHold = {
        if (selecting) onClick() else if (menu != null) menuOpen = true
    }
    val alpha by animateFloatAsState(if (dragging) 0.4f else 1f, MaterialTheme.motionScheme.fastEffectsSpec(), label = "dragged")
    val openMenu = {
        if (menu != null && !selecting) {
            haptics.longPress()
            menuOpen = true
        } else if (selecting) {
            onClick()
        }
    }
    Box(modifier.graphicsLayer { this.alpha = alpha }) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(6.dp))
                .background(container)
                .contextClick(openMenu)
                .combinedClickable(onClick = if (clickOpensMenu) openMenu else onClick, onLongClick = if (canDrag) null else openMenu)
                .documentDrag(drag.takeIf { canDrag }, { dragPayload!!() }, onHold = { if (!selecting) haptics.longPress() }, onHoldReleased = afterHold)
                .heightIn(min = 64.dp)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DocumentPreview(doc, Modifier.size(width = 68.dp, height = 48.dp), radius = 8.dp, widthPx = 240)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    doc.title,
                    style = if (selected) MaterialTheme.typography.titleSmallEmphasized else MaterialTheme.typography.titleSmall,
                    color = scheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(meta, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (trailing != null) {
                Spacer(Modifier.width(8.dp))
                trailing()
            } else {
                TagDots(tags)
                if (doc.favorite) {
                    Spacer(Modifier.width(10.dp))
                    BnIcon(R.drawable.ms_star_fill, stringResource(R.string.library_favorite), Modifier.size(16.dp), scheme.onSurfaceVariant)
                }
                if (selecting) {
                    Spacer(Modifier.width(12.dp))
                    SelectionMark(selected)
                }
                Spacer(Modifier.width(4.dp))
            }
        }
        menu?.invoke(menuOpen) { menuOpen = false }
    }
}

/** A folder as a quiet card-toned tile; its colour only tints the icon. */
@Composable
fun FolderTile(
    folder: FolderEntity,
    count: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    menu: (@Composable (expanded: Boolean, onDismiss: () -> Unit) -> Unit)? = null,
    /** Accepts dragged documents while set; the tile lifts slightly while one hovers over it. */
    drag: LibraryDragState? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val haptics = rememberHaptics()
    var menuOpen by remember { mutableStateOf(false) }
    val openMenu = {
        if (menu != null) {
            haptics.longPress()
            menuOpen = true
        }
    }
    val dropHover = drag?.hovered == folder.id
    val scale by animateFloatAsState(if (dropHover) 1.04f else 1f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "drop")
    Box(modifier.folderDropTarget(drag, folder.id).graphicsLayer { scaleX = scale; scaleY = scale }) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(if (menuOpen || dropHover) BnTheme.cardSelected else BnTheme.card)
                .contextClick(openMenu)
                .combinedClickable(onClick = onClick, onLongClick = openMenu)
                .heightIn(min = 56.dp)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BnIcon(R.drawable.ms_folder, null, Modifier.size(22.dp), BnPalette.tone(folder.colorIndex).accent)
            Spacer(Modifier.width(14.dp))
            Text(
                folder.name,
                style = MaterialTheme.typography.titleSmall,
                color = scheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Text(count.toString(), style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
        }
        menu?.invoke(menuOpen) { menuOpen = false }
    }
}

@Composable
fun DocumentMenu(
    doc: DocumentEntity,
    expanded: Boolean,
    onDismiss: () -> Unit,
    onAction: (DocumentAction) -> Unit,
    selectable: Boolean = true,
) {
    LibraryMenu(expanded, onDismiss) {
        @Composable
        fun item(action: DocumentAction, label: Int, icon: Int, destructive: Boolean = false) {
            LibraryMenuItem(
                stringResource(label),
                icon,
                onClick = {
                    onDismiss()
                    onAction(action)
                },
                destructive = destructive,
            )
        }
        if (selectable) item(DocumentAction.SELECT, R.string.library_action_select, R.drawable.ms_check_circle)
        item(
            DocumentAction.FAVORITE,
            if (doc.favorite) R.string.library_action_unfavorite else R.string.library_action_favorite,
            if (doc.favorite) R.drawable.ms_star_fill else R.drawable.ms_star,
        )
        item(DocumentAction.RENAME, R.string.action_rename, R.drawable.ms_edit)
        item(DocumentAction.TAGS, R.string.library_action_tags, R.drawable.ms_label)
        item(DocumentAction.COLOR, R.string.library_action_color, R.drawable.ms_palette)
        item(DocumentAction.MOVE, R.string.library_action_move, R.drawable.ms_drive_file_move)
        item(DocumentAction.DUPLICATE, R.string.action_duplicate, R.drawable.ms_content_copy)
        item(DocumentAction.EXPORT, R.string.library_action_export, R.drawable.ms_ios_share)
        item(DocumentAction.DELETE, R.string.library_action_trash, R.drawable.ms_delete, destructive = true)
    }
}

@Composable
fun FolderMenu(expanded: Boolean, onDismiss: () -> Unit, onAction: (FolderAction) -> Unit) {
    LibraryMenu(expanded, onDismiss) {
        @Composable
        fun item(action: FolderAction, label: Int, icon: Int, destructive: Boolean = false) {
            LibraryMenuItem(
                stringResource(label),
                icon,
                onClick = {
                    onDismiss()
                    onAction(action)
                },
                destructive = destructive,
            )
        }
        item(FolderAction.RENAME, R.string.action_rename, R.drawable.ms_edit)
        item(FolderAction.COLOR, R.string.library_action_color, R.drawable.ms_palette)
        item(FolderAction.MOVE, R.string.library_action_move, R.drawable.ms_drive_file_move)
        item(FolderAction.DELETE, R.string.action_delete, R.drawable.ms_delete, destructive = true)
    }
}
