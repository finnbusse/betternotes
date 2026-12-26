package de.finnbusse.betternotes.feature.editor.chrome

import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import de.finnbusse.betternotes.core.ui.StepContent
import de.finnbusse.betternotes.core.ui.components.DelayedLoading
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.data.DocumentFiles
import de.finnbusse.betternotes.core.data.DurableFiles
import de.finnbusse.betternotes.core.model.ImagePayload
import de.finnbusse.betternotes.core.ui.components.BnChip
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.core.ui.components.BnSnackbarHost
import de.finnbusse.betternotes.core.ui.components.EmptyState
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** A built-in vector sticker; [id] is what `ImagePayload.asset` stores after `sticker:`, [title] what it is called. */
internal data class Sticker(val id: String, @DrawableRes val drawable: Int, @StringRes val title: Int)

internal data class StickerCategory(@StringRes val title: Int, val stickers: List<Sticker>)

/** The built-in stickers (`res/drawable/sticker_<id>.xml`), grouped for the sticker sheet. */
internal object StickerCatalog {
    val categories: List<StickerCategory> = listOf(
        StickerCategory(
            R.string.editor_stickers_marks,
            listOf(
                Sticker("check", R.drawable.sticker_check, R.string.editor_sticker_name_check),
                Sticker("cross", R.drawable.sticker_cross, R.string.editor_sticker_name_cross),
                Sticker("star", R.drawable.sticker_star, R.string.editor_sticker_name_star),
                Sticker("heart", R.drawable.sticker_heart, R.string.editor_sticker_name_heart),
                Sticker("exclamation", R.drawable.sticker_exclamation, R.string.editor_sticker_name_exclamation),
                Sticker("question", R.drawable.sticker_question, R.string.editor_sticker_name_question),
                Sticker("bulb", R.drawable.sticker_bulb, R.string.editor_sticker_name_bulb),
                Sticker("pin", R.drawable.sticker_pin, R.string.editor_sticker_name_pin),
                Sticker("flag", R.drawable.sticker_flag, R.string.editor_sticker_name_flag),
                Sticker("important", R.drawable.sticker_important, R.string.editor_sticker_name_important),
                Sticker("todo", R.drawable.sticker_todo, R.string.editor_sticker_name_todo),
                Sticker("sparkle", R.drawable.sticker_sparkle, R.string.editor_sticker_name_sparkle),
                Sticker("target", R.drawable.sticker_target, R.string.editor_sticker_name_target),
                Sticker("clock", R.drawable.sticker_clock, R.string.editor_sticker_name_clock),
            ),
        ),
        StickerCategory(
            R.string.editor_stickers_arrows,
            listOf(
                Sticker("arrow_right", R.drawable.sticker_arrow_right, R.string.editor_sticker_name_arrow_right),
                Sticker("arrow_left", R.drawable.sticker_arrow_left, R.string.editor_sticker_name_arrow_left),
                Sticker("arrow_up", R.drawable.sticker_arrow_up, R.string.editor_sticker_name_arrow_up),
                Sticker("arrow_down", R.drawable.sticker_arrow_down, R.string.editor_sticker_name_arrow_down),
                Sticker("arrow_curve", R.drawable.sticker_arrow_curve, R.string.editor_sticker_name_arrow_curve),
                Sticker("arrow_double", R.drawable.sticker_arrow_double, R.string.editor_sticker_name_arrow_double),
            ),
        ),
        StickerCategory(
            R.string.editor_stickers_numbers,
            listOf(
                Sticker("num_1", R.drawable.sticker_num_1, R.string.editor_sticker_name_num_1),
                Sticker("num_2", R.drawable.sticker_num_2, R.string.editor_sticker_name_num_2),
                Sticker("num_3", R.drawable.sticker_num_3, R.string.editor_sticker_name_num_3),
                Sticker("num_4", R.drawable.sticker_num_4, R.string.editor_sticker_name_num_4),
                Sticker("num_5", R.drawable.sticker_num_5, R.string.editor_sticker_name_num_5),
            ),
        ),
        StickerCategory(
            R.string.editor_stickers_tapes,
            listOf(
                Sticker("tape_yellow", R.drawable.sticker_tape_yellow, R.string.editor_sticker_name_tape_yellow),
                Sticker("tape_mint", R.drawable.sticker_tape_mint, R.string.editor_sticker_name_tape_mint),
                Sticker("tape_rose", R.drawable.sticker_tape_rose, R.string.editor_sticker_name_tape_rose),
                Sticker("banner_blue", R.drawable.sticker_banner_blue, R.string.editor_sticker_name_banner_blue),
                Sticker("banner_red", R.drawable.sticker_banner_red, R.string.editor_sticker_name_banner_red),
                Sticker("label", R.drawable.sticker_label, R.string.editor_sticker_name_label),
            ),
        ),
        StickerCategory(
            R.string.editor_stickers_faces,
            listOf(
                Sticker("smile", R.drawable.sticker_smile, R.string.editor_sticker_name_smile),
                Sticker("laugh", R.drawable.sticker_laugh, R.string.editor_sticker_name_laugh),
                Sticker("love", R.drawable.sticker_love, R.string.editor_sticker_name_love),
                Sticker("think", R.drawable.sticker_think, R.string.editor_sticker_name_think),
                Sticker("sad", R.drawable.sticker_sad, R.string.editor_sticker_name_sad),
            ),
        ),
    )

    val all: List<Sticker> = categories.flatMap { it.stickers }

    /** Drawable of the built-in sticker [id], or null for unknown ids. */
    @DrawableRes
    fun drawableFor(id: String): Int? = all.firstOrNull { it.id == id }?.drawable

    /** The asset string to store for a built-in sticker. */
    fun asset(sticker: Sticker): String = ImagePayload.STICKER_PREFIX + sticker.id
}

/** The user's own stickers: PNG files in `DocumentFiles.stickersDir`. All functions are main-safe. */
internal class UserStickers(private val files: DocumentFiles) {
    suspend fun list(): List<File> = withContext(Dispatchers.IO) {
        files.stickersDir.listFiles { file -> file.isFile && file.extension.equals("png", ignoreCase = true) }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()
    }

    /** Stores [bitmap] as a new sticker; null when writing failed (e.g. disk full). */
    suspend fun save(bitmap: Bitmap): File? = withContext(Dispatchers.IO) {
        val file = File(files.stickersDir, "sticker_${System.currentTimeMillis()}.png")
        runCatching {
            DurableFiles.write(file, bitmap, Bitmap.CompressFormat.PNG, 100)
            file
        }.getOrNull()
    }

    suspend fun delete(file: File) = withContext(Dispatchers.IO) { file.delete() }

    suspend fun load(file: File, maxSizePx: Int = 256): Bitmap? = withContext(Dispatchers.IO) {
        runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSizePx) sample *= 2
            BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
        }.getOrNull()
    }
}

/**
 * Sticker sheet: built-in categories, emoji (when [onEmoji] is given; placed as a large text box)
 * and the user's own stickers (with delete).
 */
@Composable
internal fun StickerSheet(onDismiss: () -> Unit, onInsert: (assetOrPath: String) -> Unit, onEmoji: ((String) -> Unit)? = null) {
    EditorSheet(onDismiss) { StickerSheetContent(onInsert, onEmoji = onEmoji) }
}

/** Index of the emoji tab in [StickerSheetContent] (after the user's own stickers at `categories.size`). */
internal val EmojiTab: Int get() = StickerCatalog.categories.size + 1

@Composable
internal fun StickerSheetContent(
    onInsert: (assetOrPath: String) -> Unit,
    modifier: Modifier = Modifier,
    initialCategory: Int = 0,
    onEmoji: ((String) -> Unit)? = null,
) {
    val app = LocalAppContainer.current
    val store = remember(app) { UserStickers(app.files) }
    val scope = rememberCoroutineScope()
    // Index into the built-in categories; categories.size = the user's own stickers, EmojiTab = emoji.
    var category by remember { mutableStateOf(initialCategory) }
    var editing by remember { mutableStateOf(false) }
    var own by remember { mutableStateOf<List<File>?>(null) }
    LaunchedEffect(store) { own = store.list() }
    val snackbar = remember { SnackbarHostState() }
    val deleted = stringResource(R.string.undo_sticker_deleted)
    val undo = stringResource(R.string.action_undo)

    /** Takes [file] out of the sheet; it is deleted only when the way back was not taken. */
    fun delete(file: File) {
        own = own.orEmpty() - file
        if (own.isNullOrEmpty()) editing = false
        snackbar.currentSnackbarData?.dismiss()
        scope.launch {
            var back = false
            try {
                back = snackbar.showSnackbar(deleted, actionLabel = undo, duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed
            } finally {
                // Also when the sheet was closed meanwhile.
                if (!back) app.scope.launch { store.delete(file) }
            }
            if (back) own = (own.orEmpty() + file).sortedByDescending { it.lastModified() }
        }
    }

    Box(modifier) {
        StickerSheetBody(
            category = category,
            onCategory = { category = it },
            editing = editing,
            onEditing = { editing = it },
            own = own,
            store = store,
            onInsert = onInsert,
            onDelete = ::delete,
            onEmoji = onEmoji,
        )
        BnSnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(horizontal = 16.dp, vertical = 12.dp))
    }
}

@Composable
private fun StickerSheetBody(
    category: Int,
    onCategory: (Int) -> Unit,
    editing: Boolean,
    onEditing: (Boolean) -> Unit,
    own: List<File>?,
    store: UserStickers,
    onInsert: (assetOrPath: String) -> Unit,
    onDelete: (File) -> Unit,
    onEmoji: ((String) -> Unit)?,
) {
    val ownIndex = StickerCatalog.categories.size
    Column {
        // The chips below it have the room around them that they are touched in.
        SheetHeader(stringResource(R.string.editor_stickers_title), foot = 0.dp) {
            if (category == ownIndex && !own.isNullOrEmpty()) {
                BnChip(stringResource(R.string.editor_stickers_edit), selected = editing, onClick = { onEditing(!editing) })
            }
        }
        val groups = remember(onEmoji != null) {
            buildList {
                StickerCatalog.categories.forEachIndexed { index, item -> add(index to item.title) }
                if (onEmoji != null) add(EmojiTab to R.string.editor_insert_emoji)
                add(ownIndex to R.string.editor_stickers_own)
            }
        }
        StickerGroups(groups, category, onCategory)
        // One height for all groups: nothing jumps while they are looked through.
        val window = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
        StepContent(category, Modifier.fillMaxWidth().height(minOf(440.dp, window * 0.55f))) { shown ->
            when {
                shown == EmojiTab && onEmoji != null -> EmojiPicker(onEmoji, Modifier.fillMaxSize().padding(top = 8.dp))
                shown < ownIndex -> StickerGrid {
                    items(StickerCatalog.categories[shown].stickers, key = { it.id }) { sticker ->
                        StickerTile(onClick = { onInsert(StickerCatalog.asset(sticker)) }) {
                            Image(painterResource(sticker.drawable), stringResource(sticker.title), Modifier.fillMaxSize())
                        }
                    }
                }
                own == null -> DelayedLoading(Modifier.fillMaxSize())
                own.isEmpty() -> Box(Modifier.fillMaxSize(), Alignment.Center) {
                    EmptyState(
                        icon = R.drawable.ms_add_reaction,
                        title = stringResource(R.string.editor_stickers_own_empty_title),
                        message = stringResource(R.string.editor_stickers_own_empty_message),
                        titleStyle = MaterialTheme.typography.titleMediumEmphasized,
                    )
                }
                else -> StickerGrid {
                    itemsIndexed(own, key = { _, it -> it.name }) { index, file ->
                        val bitmap by produceState<Bitmap?>(null, file) { value = store.load(file) }
                        StickerTile(
                            onClick = { if (editing) onDelete(file) else onInsert(file.absolutePath) },
                            badge = editing,
                        ) {
                            val name = stringResource(R.string.editor_sticker_name_own, index + 1)
                            bitmap?.let { Image(remember(it) { it.asImageBitmap() }, name, Modifier.fillMaxSize()) }
                        }
                    }
                }
            }
        }
    }
}

/** The [groups] of stickers (index to title) as chips; the chosen one is brought in where the row is cut. */
@Composable
private fun StickerGroups(groups: List<Pair<Int, Int>>, category: Int, onCategory: (Int) -> Unit) {
    val at = groups.indexOfFirst { it.first == category }.coerceAtLeast(0)
    val row = rememberLazyListState((at - 1).coerceAtLeast(0))
    LaunchedEffect(at) {
        val seen = snapshotFlow { row.layoutInfo }.first { it.totalItemsCount > 0 }
        val chip = seen.visibleItemsInfo.firstOrNull { it.index == at }
        val beyond = chip?.let { it.offset + it.size - (seen.viewportEndOffset - seen.afterContentPadding) } ?: 0
        when {
            chip == null -> row.animateScrollToItem(at)
            chip.offset < 0 -> row.animateScrollBy(chip.offset.toFloat())
            beyond > 0 -> row.animateScrollBy(beyond.toFloat())
        }
    }
    LazyRow(
        Modifier.fillMaxWidth().fadingEdges(row),
        state = row,
        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(groups, key = { it.first }) { (index, title) ->
            BnChip(stringResource(title), selected = category == index, onClick = { onCategory(index) })
        }
    }
}

@Composable
private fun StickerGrid(content: LazyGridScope.() -> Unit) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(84.dp),
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
}

@Composable
private fun StickerTile(onClick: () -> Unit, badge: Boolean = false, content: @Composable () -> Unit) {
    Box(
        Modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(20.dp))
            .background(BnTheme.card)
            .clickable(onClick = onClick),
    ) {
        Box(Modifier.fillMaxSize().padding(14.dp)) { content() }
        if (badge) {
            Box(
                Modifier.align(Alignment.TopEnd).padding(6.dp).size(24.dp).background(BnTheme.floating, CircleShape),
                Alignment.Center,
            ) {
                BnIcon(R.drawable.ms_delete, stringResource(R.string.action_delete), Modifier.size(16.dp))
            }
        }
    }
}
