package de.finnbusse.betternotes.feature.library.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.feature.library.DragPayload
import de.finnbusse.betternotes.feature.library.LibraryDragState

/**
 * What is being dragged, as a small sheet just above the finger; several lie on top of each other
 * with their number. Over a folder it shrinks, ready to go in. Its position is read while drawing
 * only, so moving the finger does not recompose.
 */
@Composable
fun DragLabel(state: LibraryDragState) {
    var last by remember { mutableStateOf<DragPayload?>(null) }
    val payload = state.payload
    if (payload != null && payload != last) last = payload
    val shown = last ?: return
    val scale by animateFloatAsState(
        when {
            payload == null -> 0f
            state.hovered != null -> 0.62f
            else -> 1f
        },
        MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "dragged",
        finishedListener = { if (it == 0f) last = null },
    )
    var origin by remember { mutableStateOf(Offset.Zero) }
    Box(Modifier.fillMaxSize().onGloballyPositioned { origin = it.positionInRoot() }) {
        Box(
            Modifier
                .size(width = 124.dp, height = 124.dp / PictureRatio)
                .graphicsLayer {
                    val p = state.pointer - origin
                    translationX = p.x - size.width / 2f
                    translationY = p.y - size.height - 10.dp.toPx()
                    // It shrinks towards the finger, where the folder is.
                    transformOrigin = TransformOrigin(0.5f, 1.1f)
                    scaleX = scale.coerceAtLeast(0f)
                    scaleY = scale.coerceAtLeast(0f)
                    alpha = (scale * 2f).coerceIn(0f, 1f)
                },
        ) {
            val folder = shown.folder
            if (folder != null) {
                FolderPicture(folder, emptyList(), Modifier.fillMaxSize().graphicsLayer { rotationZ = -3f })
            } else {
                shown.documents.getOrNull(1)?.let { below ->
                    DocumentPreview(below, Modifier.fillMaxSize().graphicsLayer { rotationZ = 4f }.shadow(4.dp), radius = 10.dp, widthPx = 240)
                }
                shown.documents.firstOrNull()?.let { top ->
                    DocumentPreview(top, Modifier.fillMaxSize().graphicsLayer { rotationZ = -3f }.shadow(6.dp), radius = 10.dp, widthPx = 240)
                }
            }
            if (shown.ids.size > 1) {
                val scheme = MaterialTheme.colorScheme
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .graphicsLayer {
                            translationX = 8.dp.toPx()
                            translationY = -8.dp.toPx()
                        }
                        .background(scheme.primary, CircleShape)
                        .defaultMinSize(minWidth = 26.dp, minHeight = 26.dp)
                        .padding(horizontal = 7.dp),
                    Alignment.Center,
                ) {
                    Text(shown.ids.size.toString(), style = MaterialTheme.typography.labelMediumEmphasized, color = scheme.onPrimary)
                }
            }
        }
    }
}
