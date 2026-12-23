package de.finnbusse.betternotes.feature.editor.chrome

import de.finnbusse.betternotes.core.ui.components.DelayedLoading
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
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
import androidx.compose.foundation.rememberScrollState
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
import de.finnbusse.betternotes.core.model.ImagePayload
import de.finnbusse.betternotes.core.ui.components.BnChip
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.core.ui.components.BnSnackbarHost
import de.finnbusse.betternotes.core.ui.components.EmptyState
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** A built-in vector sticker; [id] is what `ImagePayload.asset` stores after `sticker:`. */
internal data class Sticker(val id: String, @DrawableRes val drawable: Int)

internal data class StickerCategory(@StringRes val title: Int, val stickers: List<Sticker>)

/** The built-in stickers (`res/drawable/sticker_<id>.xml`), grouped for the sticker sheet. */
internal object StickerCatalog {
    val categories: List<StickerCategory> = listOf(
        StickerCategory(
            R.string.editor_stickers_marks,
            listOf(
                Sticker("check", R.drawable.sticker_check),
                Sticker("cross", R.drawable.sticker_cross),
                Sticker("star", R.drawable.sticker_star),
                Sticker("heart", R.drawable.sticker_heart),
                Sticker("exclamation", R.drawable.sticker_exclamation),
                Sticker("question", R.drawable.sticker_question),
                Sticker("bulb", R.drawable.sticker_bulb),
                Sticker("pin", R.drawable.sticker_pin),
                Sticker("flag", R.drawable.sticker_flag),
                Sticker("important", R.drawable.sticker_important),
                Sticker("todo", R.drawable.sticker_todo),
                Sticker("sparkle", R.drawable.sticker_sparkle),
                Sticker("target", R.drawable.sticker_target),
                Sticker("clock", R.drawable.sticker_clock),
            ),
        ),
        StickerCategory(
            R.string.editor_stickers_arrows,
            listOf(
                Sticker("arrow_right", R.drawable.sticker_arrow_right),
                Sticker("arrow_left", R.drawable.sticker_arrow_left),
                Sticker("arrow_up", R.drawable.sticker_arrow_up),
                Sticker("arrow_down", R.drawable.sticker_arrow_down),
                Sticker("arrow_curve", R.drawable.sticker_arrow_curve),
                Sticker("arrow_double", R.drawable.sticker_arrow_double),
            ),
        ),
        StickerCategory(
            R.string.editor_stickers_numbers,
            listOf(
                Sticker("num_1", R.drawable.sticker_num_1),
                Sticker("num_2", R.drawable.sticker_num_2),
                Sticker("num_3", R.drawable.sticker_num_3),
                Sticker("num_4", R.drawable.sticker_num_4),
                Sticker("num_5", R.drawable.sticker_num_5),
            ),
        ),
        StickerCategory(
            R.string.editor_stickers_tapes,
            listOf(
                Sticker("tape_yellow", R.drawable.sticker_tape_yellow),
                Sticker("tape_mint", R.drawable.sticker_tape_mint),
                Sticker("tape_rose", R.drawable.sticker_tape_rose),
                Sticker("banner_blue", R.drawable.sticker_banner_blue),
                Sticker("banner_red", R.drawable.sticker_banner_red),
                Sticker("label", R.drawable.sticker_label),
            ),
        ),
        StickerCategory(
            R.string.editor_stickers_faces,
            listOf(
                Sticker("smile", R.drawable.sticker_smile),
                Sticker("laugh", R.drawable.sticker_laugh),
                Sticker("love", R.drawable.sticker_love),
                Sticker("think", R.drawable.sticker_think),
                Sticker("sad", R.drawable.sticker_sad),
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
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            file
        }.getOrElse {
            file.delete()
            null
        }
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
        SheetHeader(stringResource(R.string.editor_stickers_title)) {
            if (category == ownIndex && !own.isNullOrEmpty()) {
                BnChip(stringResource(R.string.editor_stickers_edit), selected = editing, onClick = { onEditing(!editing) })
            }
        }
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            StickerCatalog.categories.forEachIndexed { index, item ->
                BnChip(stringResource(item.title), selected = category == index, onClick = { onCategory(index) })
            }
            if (onEmoji != null) {
                BnChip(stringResource(R.string.editor_insert_emoji), selected = category == EmojiTab, onClick = { onCategory(EmojiTab) })
            }
            BnChip(stringResource(R.string.editor_stickers_own), selected = category == ownIndex, onClick = { onCategory(ownIndex) })
        }
        if (category == EmojiTab && onEmoji != null) {
            EmojiPicker(onEmoji, Modifier.padding(top = 8.dp, bottom = 16.dp))
        } else if (category < ownIndex) {
            val stickers = StickerCatalog.categories[category].stickers
            StickerGrid {
                items(stickers, key = { it.id }) { sticker ->
                    StickerTile(onClick = { onInsert(StickerCatalog.asset(sticker)) }) {
                        Image(painterResource(sticker.drawable), sticker.id.replace('_', ' '), Modifier.fillMaxSize())
                    }
                }
            }
        } else {
            when {
                own == null -> DelayedLoading(Modifier.fillMaxWidth().height(240.dp))
                own.isEmpty() -> Box(Modifier.fillMaxWidth().height(280.dp), Alignment.Center) {
                    EmptyState(
                        icon = R.drawable.ms_add_reaction,
                        title = stringResource(R.string.editor_stickers_own_empty_title),
                        message = stringResource(R.string.editor_stickers_own_empty_message),
                        titleStyle = MaterialTheme.typography.titleMediumEmphasized,
                    )
                }
                else -> StickerGrid {
                    items(own, key = { it.name }) { file ->
                        val bitmap by produceState<Bitmap?>(null, file) { value = store.load(file) }
                        StickerTile(
                            onClick = { if (editing) onDelete(file) else onInsert(file.absolutePath) },
                            badge = editing,
                        ) {
                            bitmap?.let { Image(remember(it) { it.asImageBitmap() }, null, Modifier.fillMaxSize()) }
                        }
                    }
                }
            }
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
