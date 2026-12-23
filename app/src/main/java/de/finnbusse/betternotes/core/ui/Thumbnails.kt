package de.finnbusse.betternotes.core.ui

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.data.db.PageEntity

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
    val settings by app.settings.settings.collectAsStateWithLifecycle()
    val look = remember(settings.adaptInk) { store.look }
    val bitmap by produceState(store.peek(page, widthPx), page.id, page.thumbVersion, widthPx, look) {
        value = store.load(page, widthPx)
    }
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
    val first by remember(docId) { pages.observeFirstPage(docId) }.collectAsStateWithLifecycle(initialValue = null)
    val page = first
    if (page != null) PageThumbnail(page, modifier, widthPx, contentScale) else Box(modifier)
}
