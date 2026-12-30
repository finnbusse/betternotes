package de.finnbusse.betternotes.feature.library.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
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
import de.finnbusse.betternotes.core.data.db.TagEntity
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.ui.DocumentThumbnail
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.core.ui.components.BnListGroup
import de.finnbusse.betternotes.core.ui.theme.BnPalette
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.editor.chrome.MenuTile
import de.finnbusse.betternotes.feature.editor.chrome.PageMark
import de.finnbusse.betternotes.feature.editor.chrome.TileRow
import de.finnbusse.betternotes.feature.library.DragPayload
import de.finnbusse.betternotes.feature.library.DragSource
import de.finnbusse.betternotes.feature.library.LibraryDragState
import de.finnbusse.betternotes.feature.library.libraryDrag
import de.finnbusse.betternotes.feature.library.spot
import de.finnbusse.betternotes.feature.widget.canPinWidgets

/** What can be done with a document from its context menu or the selection bar. */
enum class DocumentAction { SELECT, PIN, RENAME, TAGS, COLOR, MOVE, DUPLICATE, HOME_SCREEN, EXPORT, DELETE }

enum class FolderAction { RENAME, COLOR, MOVE, HOME_SCREEN, DELETE }

/** "Vor 5 Min. · 12 Seiten", "Gestern · PDF · 86 Seiten", "Sa. · Whiteboard" (+ folder when given). */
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
        val spine = if (doc.coverColor != NEUTRAL_COLOR) BnPalette.tone(doc.coverColor).accent else Color.Unspecified
        DocumentThumbnail(doc.id, Modifier.fillMaxSize(), widthPx, spine = spine)
    }
}

/** Round check mark of the multi-select mode. */
@Composable
fun SelectionMark(selected: Boolean, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val ground = BnTheme.floating
    val chosen = rememberChosen(selected)
    Box(
        modifier.size(22.dp).drawBehind {
            if (!chosen.covers) {
                val line = 1.dp.toPx()
                drawCircle(ground)
                drawCircle(scheme.outline, (size.minDimension - line) / 2f, style = Stroke(line))
            }
        },
    ) {
        Box(Modifier.fillMaxSize().chosen(chosen).background(scheme.primary, CircleShape), contentAlignment = Alignment.Center) {
            BnIcon(R.drawable.ms_check, null, Modifier.size(16.dp), scheme.onPrimary)
        }
    }
}

/**
 * The mark of a notebook: springs in with the multi-select mode and goes as it was; in a row its room opens and closes.
 * On its picture it is the [PageMark] of that [paper], beside it the [SelectionMark].
 */
@Composable
private fun SelectingMark(selecting: Boolean, selected: Boolean, modifier: Modifier = Modifier, gap: Dp = 0.dp, paper: Int? = null) {
    val motion = MaterialTheme.motionScheme
    val last = remember { booleanArrayOf(selected) }
    if (selecting) last[0] = selected
    AnimatedVisibility(
        selecting,
        modifier,
        enter = expandHorizontally(motion.fastSpatialSpec(), Alignment.End, clip = false) { 0 } +
            scaleIn(motion.fastSpatialSpec(), 0.4f) + fadeIn(motion.fastEffectsSpec()),
        exit = shrinkHorizontally(motion.fastSpatialSpec(), Alignment.End, clip = false) { 0 } +
            scaleOut(motion.fastSpatialSpec(), 0.4f) + fadeOut(motion.fastEffectsSpec()),
        label = "selecting",
    ) {
        if (paper != null) PageMark(last[0], paper) else SelectionMark(last[0], Modifier.padding(start = gap))
    }
}

/** Calls [onContextClick] on a secondary (right) mouse click. */
internal fun Modifier.contextClick(onContextClick: () -> Unit): Modifier = pointerInput(onContextClick) {
    awaitEachGesture {
        val event = awaitPointerEvent(PointerEventPass.Initial)
        if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
            event.changes.forEach { it.consume() }
            onContextClick()
        }
    }
}

/**
 * The card everything in the library shares, notebook or folder: a picture, the name, one line
 * about it. A long press or right click opens [menu]; a long press followed by a move drags.
 * Without [onClick] it answers to nothing, and one that stands [back] is only half there.
 */
@Composable
internal fun LibraryCard(
    title: String,
    meta: String,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    selecting: Boolean = false,
    dragged: Boolean = false,
    back: Boolean = false,
    menu: (@Composable (expanded: Boolean, onDismiss: () -> Unit) -> Unit)? = null,
    drag: LibraryDragState? = null,
    dragPayload: (() -> DragPayload)? = null,
    dragSource: DragSource? = null,
    titleMark: (@Composable () -> Unit)? = null,
    metaMark: (@Composable () -> Unit)? = null,
    picture: @Composable BoxScope.() -> Unit,
) {
    val press = rememberLibraryPress(onClick, selecting, dragged, back, menu != null, drag, dragPayload, dragSource)
    val container by animateColorAsState(
        if (selected || press.menuOpen) BnTheme.cardSelected else BnTheme.card,
        MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "card",
    )
    val scheme = MaterialTheme.colorScheme
    Box(modifier.graphicsLayer { alpha = press.alpha.value }) {
        Column(
            Modifier
                .clip(RoundedCornerShape(20.dp))
                .background(container)
                .then(press.modifier)
                .padding(10.dp),
        ) {
            Box(Modifier.fillMaxWidth().aspectRatio(PictureRatio).spot(dragSource?.picture), content = picture)
            Spacer(Modifier.height(10.dp))
            Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleSmallEmphasized,
                    color = scheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                titleMark?.invoke()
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
                metaMark?.invoke()
            }
            Spacer(Modifier.height(2.dp))
        }
        menu?.invoke(press.menuOpen) { press.menuOpen = false }
    }
}

/** The same as a row, for the list layout and the trash; place it inside a `BnListGroup`. */
@Composable
internal fun LibraryRow(
    title: String,
    meta: String,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    selecting: Boolean = false,
    dragged: Boolean = false,
    back: Boolean = false,
    menu: (@Composable (expanded: Boolean, onDismiss: () -> Unit) -> Unit)? = null,
    /** A plain tap opens [menu] instead of calling [onClick] (rows that cannot be opened). */
    clickOpensMenu: Boolean = false,
    drag: LibraryDragState? = null,
    dragPayload: (() -> DragPayload)? = null,
    dragSource: DragSource? = null,
    trailing: @Composable RowScope.() -> Unit = {},
    picture: @Composable BoxScope.() -> Unit,
) {
    val press = rememberLibraryPress(onClick, selecting, dragged, back, menu != null, drag, dragPayload, dragSource, clickOpensMenu)
    val container by animateColorAsState(
        if (selected || press.menuOpen) BnTheme.cardSelected else BnTheme.card,
        MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "row",
    )
    val scheme = MaterialTheme.colorScheme
    Box(modifier.graphicsLayer { alpha = press.alpha.value }) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(6.dp))
                .background(container)
                .then(press.modifier)
                .heightIn(min = 64.dp)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(width = 68.dp, height = 48.dp).spot(dragSource?.picture), content = picture)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    style = if (selected) MaterialTheme.typography.titleSmallEmphasized else MaterialTheme.typography.titleSmall,
                    color = scheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(meta, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            trailing()
        }
        menu?.invoke(press.menuOpen) { press.menuOpen = false }
    }
}

/** Width to height of the picture on a card. */
internal const val PictureRatio = 1.45f

/** How a card or row answers to fingers, pen and mouse. */
private class LibraryPress(val modifier: Modifier, val alpha: State<Float>, private val open: MutableState<Boolean>) {
    var menuOpen: Boolean by open
}

@Composable
private fun rememberLibraryPress(
    onClick: (() -> Unit)?,
    selecting: Boolean,
    dragged: Boolean,
    back: Boolean,
    hasMenu: Boolean,
    drag: LibraryDragState?,
    dragPayload: (() -> DragPayload)?,
    dragSource: DragSource?,
    clickOpensMenu: Boolean = false,
): LibraryPress {
    val haptics = rememberHaptics()
    val menuOpen = remember { mutableStateOf(false) }
    val alpha = animateFloatAsState(
        when {
            dragged -> 0.4f
            back -> 0.5f
            else -> 1f
        },
        MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "there",
    )
    if (onClick == null) return LibraryPress(Modifier.combinedClickable(enabled = false) {}, alpha, menuOpen)
    // Draggable: a long press followed by a move drags; released in place it acts as before.
    val canDrag = drag != null && dragPayload != null && dragSource != null
    val openMenu = {
        if (selecting) {
            onClick()
        } else if (hasMenu) {
            haptics.longPress()
            menuOpen.value = true
        }
    }
    val modifier = Modifier
        .contextClick(openMenu)
        .combinedClickable(onClick = if (clickOpensMenu) openMenu else onClick, onLongClick = if (canDrag) null else openMenu)
        // Inside the clickable, so it sees the gesture first; it opens the menu on release.
        .libraryDrag(
            drag.takeIf { canDrag },
            { dragPayload!!() },
            dragSource,
            onHold = { if (!selecting) haptics.longPress() },
            onHoldReleased = { if (selecting) onClick() else if (hasMenu) menuOpen.value = true },
        )
    return LibraryPress(modifier, alpha, menuOpen)
}

/** Marks a pinned notebook, on its card and in its row: [gap] opens for the pin, which goes in from above. */
@Composable
private fun PinMark(pinned: Boolean, gap: Dp) {
    val motion = MaterialTheme.motionScheme
    AnimatedVisibility(
        pinned,
        enter = expandHorizontally(motion.fastSpatialSpec(), Alignment.End, clip = false) { 0 },
        exit = shrinkHorizontally(motion.fastSpatialSpec(), Alignment.End, clip = false) { 0 },
        label = "pin",
    ) {
        // 1 held above the card, 0 in it, -1 pulled out.
        val held = transition.animateFloat({ motion.fastSpatialSpec() }, label = "held") {
            when (it) {
                EnterExitState.PreEnter -> 1f
                EnterExitState.Visible -> 0f
                EnterExitState.PostExit -> -1f
            }
        }
        val ink = transition.animateFloat({ motion.fastEffectsSpec() }, label = "ink") { if (it == EnterExitState.Visible) 1f else 0f }
        BnIcon(
            R.drawable.ms_keep_fill,
            stringResource(R.string.library_pinned),
            Modifier.padding(start = gap).size(16.dp).graphicsLayer {
                val h = held.value
                scaleX = 1f + (if (h > 0f) 0.6f else 0.4f) * h
                scaleY = scaleX
                translationY = -8.dp.toPx() * h.coerceAtLeast(0f)
                rotationZ = 20f * h.coerceAtLeast(0f)
                alpha = ink.value
            },
            MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** A notebook, whiteboard or PDF as a card: its first page, title and one meta line; tags show as small dots. */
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
    LibraryCard(
        title = doc.title,
        meta = meta,
        onClick = onClick,
        modifier = modifier,
        selected = selected,
        selecting = selecting,
        dragged = drag?.isAway(doc.id) == true,
        menu = menu,
        drag = drag,
        dragPayload = dragPayload,
        dragSource = remember { DragSource(12.dp, widthPx = 480) },
        titleMark = { PinMark(doc.favorite, gap = 6.dp) },
        metaMark = { TagDots(tags) },
    ) {
        DocumentPreview(doc, Modifier.fillMaxSize())
        SelectingMark(selecting, selected, Modifier.align(Alignment.TopEnd).padding(6.5.dp), paper = doc.defaultPaperColor)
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
 * [trailing] replaces the pin and tag marks (the trash puts its actions there).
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
    LibraryRow(
        title = doc.title,
        meta = meta,
        onClick = onClick,
        modifier = modifier,
        selected = selected,
        selecting = selecting,
        dragged = drag?.isAway(doc.id) == true,
        menu = menu,
        clickOpensMenu = clickOpensMenu,
        drag = drag,
        dragPayload = dragPayload,
        dragSource = remember { DragSource(8.dp, widthPx = 240) },
        trailing = {
            if (trailing != null) {
                Spacer(Modifier.width(8.dp))
                trailing()
            } else {
                TagDots(tags)
                // Its place is there without it as well: the dots of all rows stand below each other.
                Box(Modifier.padding(start = 8.dp).size(20.dp), Alignment.CenterEnd) { PinMark(doc.favorite, gap = 0.dp) }
                SelectingMark(selecting, selected, gap = 12.dp)
                Spacer(Modifier.width(4.dp))
            }
        },
    ) {
        DocumentPreview(doc, Modifier.fillMaxSize(), radius = 8.dp, widthPx = 240)
    }
}

/** Tiles for what one does to a notebook every day, rows for the rest; never a list to read through. */
@Composable
fun DocumentMenu(
    doc: DocumentEntity,
    expanded: Boolean,
    onDismiss: () -> Unit,
    onAction: (DocumentAction) -> Unit,
    selectable: Boolean = true,
) {
    fun pick(action: DocumentAction): () -> Unit = {
        onDismiss()
        onAction(action)
    }
    LibraryPopover(expanded, onDismiss) {
        TileRow {
            MenuTile(
                R.drawable.ms_keep,
                stringResource(if (doc.favorite) R.string.library_pinned else R.string.library_action_pin),
                pick(DocumentAction.PIN),
                description = stringResource(if (doc.favorite) R.string.library_action_unpin else R.string.library_action_pin),
                selected = doc.favorite,
                selectedIcon = R.drawable.ms_keep_fill,
            )
            MenuTile(R.drawable.ms_edit, stringResource(R.string.action_rename), pick(DocumentAction.RENAME))
            MenuTile(R.drawable.ms_drive_file_move, stringResource(R.string.library_action_move), pick(DocumentAction.MOVE))
        }
        TileRow {
            MenuTile(R.drawable.ms_label, stringResource(R.string.library_action_tags), pick(DocumentAction.TAGS))
            MenuTile(R.drawable.ms_palette, stringResource(R.string.library_action_color), pick(DocumentAction.COLOR))
            MenuTile(R.drawable.ms_ios_share, stringResource(R.string.action_share), pick(DocumentAction.EXPORT))
        }
        BnListGroup {
            if (selectable) LibraryMenuItem(stringResource(R.string.library_action_select), R.drawable.ms_checklist, pick(DocumentAction.SELECT))
            LibraryMenuItem(stringResource(R.string.action_duplicate), R.drawable.ms_library_add, pick(DocumentAction.DUPLICATE))
            if (canPinWidgets()) LibraryMenuItem(stringResource(R.string.widget_add), R.drawable.ms_add_to_home_screen, pick(DocumentAction.HOME_SCREEN))
            LibraryMenuItem(stringResource(R.string.library_action_trash), R.drawable.ms_delete, pick(DocumentAction.DELETE), destructive = true)
        }
    }
}

@Composable
fun FolderMenu(expanded: Boolean, onDismiss: () -> Unit, onAction: (FolderAction) -> Unit) = LibraryPopover(expanded, onDismiss) {
    FolderOptions {
        onDismiss()
        onAction(it)
    }
}

/** What can be done with a folder: the menu of its card, and a page of the menu where one is inside of it. */
@Composable
fun FolderOptions(onAction: (FolderAction) -> Unit) {
    TileRow {
        MenuTile(R.drawable.ms_edit, stringResource(R.string.action_rename), { onAction(FolderAction.RENAME) })
        MenuTile(R.drawable.ms_drive_file_move, stringResource(R.string.library_action_move), { onAction(FolderAction.MOVE) })
        MenuTile(R.drawable.ms_palette, stringResource(R.string.library_action_color), { onAction(FolderAction.COLOR) })
    }
    BnListGroup {
        if (canPinWidgets()) LibraryMenuItem(stringResource(R.string.widget_add), R.drawable.ms_add_to_home_screen, { onAction(FolderAction.HOME_SCREEN) })
        LibraryMenuItem(stringResource(R.string.action_delete), R.drawable.ms_delete, { onAction(FolderAction.DELETE) }, destructive = true)
    }
}
