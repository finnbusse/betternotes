package de.finnbusse.betternotes.core.ui

import android.graphics.Bitmap
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.data.db.PageEntity
import java.io.File

/**
 * Live thumbnail of a page. Shows the paper colour until the bitmap is ready, then cross-fades.
 * Size and clip it from outside; [contentScale] decides how the page fills the box.
 */
@Composable
fun PageThumbnail(
    page: PageEntity,
    modifier: Modifier = Modifier,
    widthPx: Int = 480,
    contentScale: ContentScale = ContentScale.Crop,
    alignment: Alignment = Alignment.TopCenter,
) {
    val app = LocalAppContainer.current
    val store = app.thumbnails
    val settings by app.settings.settings.collectAsState()
    val look = remember(settings.adaptInk) { store.look }
    val bitmap by produceState(store.peek(page, widthPx), page.id, page.thumbVersion, widthPx, look) {
        value = store.load(page, widthPx)
    }
    PagePicture(bitmap, page, modifier, contentScale, alignment)
}

/**
 * Like [PageThumbnail] for content that is not (or no longer) what the notebook has on [page]:
 * a deleted page or an earlier state, read from [files]. [key] names that content.
 */
@Composable
fun PageFileThumbnail(
    key: String,
    page: PageEntity,
    files: List<File>,
    modifier: Modifier = Modifier,
    widthPx: Int = 480,
    contentScale: ContentScale = ContentScale.Crop,
) {
    val store = LocalAppContainer.current.thumbnails
    val bitmap by produceState(store.peekFile(key, widthPx), key, widthPx) {
        value = store.loadFile(key, page, files, widthPx)
    }
    PagePicture(bitmap, page, modifier, contentScale, Alignment.TopCenter)
}

@Composable
private fun PagePicture(bitmap: Bitmap?, page: PageEntity, modifier: Modifier, contentScale: ContentScale, alignment: Alignment) {
    Box(modifier.background(Color(page.paperColor))) {
        Crossfade(bitmap, label = "thumbnail") { current ->
            if (current != null) {
                Image(
                    bitmap = remember(current) { current.asImageBitmap() },
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = contentScale,
                    alignment = alignment,
                )
            }
        }
    }
}

/** Thumbnail of the first page of a document (empty box for documents without pages). */
@Composable
fun DocumentThumbnail(
    docId: String,
    modifier: Modifier = Modifier,
    widthPx: Int = 480,
    contentScale: ContentScale = ContentScale.Crop,
) {
    val pages = LocalAppContainer.current.pages
    val first by remember(docId) { pages.observeFirstPage(docId) }.collectAsState(initial = null)
    val page = first
    if (page != null) PageThumbnail(page, modifier, widthPx, contentScale) else Box(modifier)
}
