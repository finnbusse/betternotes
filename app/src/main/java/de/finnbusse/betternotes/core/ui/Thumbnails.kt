package de.finnbusse.betternotes.core.ui

import android.graphics.Bitmap
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.data.db.PageEntity
import java.io.File

/**
 * Live thumbnail of a page. What is in memory of the page is shown at once, a newer picture takes its
 * place; only where there was none, the paper colour is seen first and the picture fades in.
 * Size and clip it from outside; [contentScale] decides how the page fills the box.
 */
@Composable
fun PageThumbnail(
    page: PageEntity,
    modifier: Modifier = Modifier,
    widthPx: Int = 480,
    contentScale: ContentScale = ContentScale.Crop,
    alignment: Alignment = Alignment.TopCenter,
) = PagePicture(rememberThumbnail(page, widthPx), page, modifier, contentScale, alignment)

@Composable
private fun rememberThumbnail(page: PageEntity, widthPx: Int): Bitmap? {
    val app = LocalAppContainer.current
    val store = app.thumbnails
    val settings by app.settings.settings.collectAsStateWithLifecycle()
    val look = remember(settings.adaptInk) { store.look }
    var bitmap by remember(page.id) { mutableStateOf(store.peekAny(page, widthPx)) }
    LaunchedEffect(page.id, page.thumbVersion, widthPx, look) { bitmap = store.load(page, widthPx) }
    return bitmap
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
        val fading = fadingIn(bitmap != null)
        if (bitmap != null) {
            Image(
                bitmap = remember(bitmap) { bitmap.asImageBitmap() },
                contentDescription = null,
                modifier = Modifier.fillMaxSize().then(fading),
                contentScale = contentScale,
                alignment = alignment,
            )
        }
    }
}

/** What is there from the start is simply there; what comes later fades in. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun fadingIn(there: Boolean): Modifier {
    val late = remember { !there }
    if (!late) return Modifier
    val shown = animateFloatAsState(if (there) 1f else 0f, MaterialTheme.motionScheme.defaultEffectsSpec(), label = "thumbnail")
    return Modifier.graphicsLayer { alpha = shown.value }
}

/**
 * Thumbnail of the first page of a document (empty box for documents without pages), with a slim
 * [spine] in the cover colour if it has one; in the library the page lifts out of it when it opens.
 */
@Composable
fun DocumentThumbnail(
    docId: String,
    modifier: Modifier = Modifier,
    widthPx: Int = 480,
    contentScale: ContentScale = ContentScale.Crop,
    spine: Color = Color.Unspecified,
) {
    val firstPages by LocalAppContainer.current.firstPages.collectAsStateWithLifecycle()
    val page = firstPages[docId]
    if (page == null) {
        Box(modifier)
        return
    }
    val bitmap = rememberThumbnail(page, widthPx)
    val aspect = if (bitmap != null) bitmap.width.toFloat() / bitmap.height else page.width / page.height.coerceAtLeast(1f)
    PagePicture(bitmap, page, modifier.flightPicture(docId, bitmap, Color(page.paperColor), aspect, page.isInfinite, spine), contentScale, Alignment.TopCenter)
}
